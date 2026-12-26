package app.frame.comp

import app.frame.color.Display

/** The shaders of the tiles. Pictures are in S-Log3 codes, multiplied by their alpha. Places run from 0 to 1, with the top row first. */
private fun n(d: Double) = "%.9f".format(java.util.Locale.ROOT, d)

private val BASE = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
uniform sampler2D t0, t1, t2, t3;
uniform vec2 uSize;
uniform float uAspect;
out vec4 o;
#define HERE (gl_FragCoord.xy/uSize)
#define PIX ivec2(gl_FragCoord.xy)
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
float light(float v) { return v >= 171.2102946929/1023.0 ? pow(10.0, (v*1023.0 - 420.0)/261.5)*0.19 - 0.01 : (v*1023.0 - 95.0)*0.01125/(171.2102946929 - 95.0); }
float code(float v) { return v >= 0.01125 ? (420.0 + log2((v + 0.01)/0.19)*78.7193440498)/1023.0 : (v*(171.2102946929 - 95.0)/0.01125 + 95.0)/1023.0; }
vec3 light(vec3 c) { return vec3(light(c.r), light(c.g), light(c.b)); }
vec3 code(vec3 c) { return vec3(code(c.r), code(c.g), code(c.b)); }
// About as bright as a screen shows it, for each channel by itself, so that black is 0 and white is 1. The way back is exact.
vec3 shown(vec3 c) { vec3 x = max(light(c), 0.0); return pow(min(${n(Display.A)}*x/(x + ${n(Display.B)}), 1.0), vec3(1.0/2.4)); }
vec3 unshown(vec3 s) { vec3 x = pow(clamp(s, 0.0, 1.0), vec3(2.4)); return code(${n(Display.B)}*x/(${n(Display.A)} - x)); }
vec3 bare(vec4 c) { return c.a > 0.0 ? c.rgb/c.a : vec3(0.0); }
"""
private fun simple(code: String) = "$BASE\nvoid main() {\n$code\n}\n"

internal val SAME = simple("o = texture(t0, HERE);")
/** The colors as they are, for an engine that knows no alpha. */
internal val BARE = simple("vec4 c = texelFetch(t0, PIX, 0); o = vec4(bare(c), 1.0);")
internal val PREMULTIPLY = BASE + "uniform bool uAll;\nvoid main() { vec3 c = texelFetch(t0, PIX, 0).rgb; float a = uAll ? 1.0 : texelFetch(t1, PIX, 0).a; o = vec4(c*a, a); }\n"
internal val WITH_ALPHA = simple("o = vec4(texelFetch(t0, PIX, 0).rgb, texelFetch(t1, PIX, 0).a);")
internal val AS_ALPHA = simple("o = vec4(unshown(vec3(texelFetch(t0, PIX, 0).a)), 1.0);")

internal val SOFT = BASE + """
uniform float uSigma;
uniform vec2 uWay;
void main() {
    int n = int(ceil(uSigma*3.0)); vec4 s = texelFetch(t0, PIX, 0); float all = 1.0; ivec2 most = textureSize(t0, 0) - 1;
    for (int i = 1; i <= n; i++) { float w = exp(-0.5*float(i*i)/(uSigma*uSigma)); ivec2 d = ivec2(uWay)*i; s += w*(texelFetch(t0, min(PIX + d, most), 0) + texelFetch(t0, max(PIX - d, ivec2(0)), 0)); all += 2.0*w; }
    o = s/all;
}
"""
/** Enlarges without showing the pixels of the smaller picture. */
internal val SMOOTH = simple("""
    vec2 size = vec2(textureSize(t0, 0)), p = HERE*size - 0.5, i = floor(p), f = p - i;
    vec2 w0 = (1.0 - f)*(1.0 - f)*(1.0 - f)/6.0, w1 = (4.0 - 6.0*f*f + 3.0*f*f*f)/6.0, w3 = f*f*f/6.0, w2 = 1.0 - w0 - w1 - w3, a = w0 + w1, b = w2 + w3;
    vec2 p0 = (i - 0.5 + w1/a)/size, p1 = (i + 1.5 + w3/b)/size;
    p0 += 0.0; o = a.y*(a.x*texture(t0, vec2(p0.x, p0.y)) + b.x*texture(t0, vec2(p1.x, p0.y))) + b.y*(a.x*texture(t0, vec2(p0.x, p1.y)) + b.x*texture(t0, vec2(p1.x, p1.y)));""")

internal val BACK = BASE + """
uniform int uKind;
uniform vec3 uA, uB;
uniform vec2 uWay;
uniform float uStrength;
uniform bool uMasked;
const mat3 HOME = mat3(${app.frame.color.Gamut.REC709.to(app.frame.color.Gamut.S_GAMUT3_CINE).gl().joinToString { n(it.toDouble()) }});
// A color as it was chosen on a screen.
vec3 home(vec3 c) { vec3 x = mix(c/4.5, pow((c + 0.099296826809)/1.099296826809, vec3(1.0/0.45)), step(vec3(0.081242858), c)); x = HOME*x; return code(${n(Display.B)}*x/(${n(Display.A)} - x)); }
void main() {
    vec2 p = HERE - 0.5; p.x *= uAspect;
    float t = uKind == 1 ? dot(p, uWay) + 0.5 : length(p)/length(vec2(uAspect, 1.0)*0.5);
    vec3 c = home(uKind == 0 ? uA : mix(uA, uB, clamp(t, 0.0, 1.0)));
    float a = uStrength*(uMasked ? texelFetch(t0, PIX, 0).a : 1.0);
    o = vec4(c*a, a);
}
"""

internal val MOVED = BASE + """
uniform mat3 uWays[16];
uniform int uCount, uEdge;
uniform float uLess, uStrength;
vec4 at(mat3 m) {
    vec3 q = m*vec3(HERE, 1.0); if (q.z <= 0.0) return vec4(0.0);
    vec2 p = q.xy/q.z;
    // How many pixels of this picture one of the other covers, for edges without steps.
    vec2 size = max(vec2(length(vec2(m[0].x, m[1].x)/uSize), length(vec2(m[0].y, m[1].y)/uSize))/q.z, 1e-6);
    float show = 1.0;
    if (uEdge == 0) { vec2 e = clamp(min(p, 1.0 - p)/size + 0.5, 0.0, 1.0); show = e.x*e.y; }
    else if (uEdge == 1) p = fract(p); else if (uEdge == 2) p = 1.0 - abs(mod(p, 2.0) - 1.0);
    if (show <= 0.0) return vec4(0.0);
    return (uLess > 0.0 ? textureLod(t0, p, uLess) : textureLod(t0, p, 0.0))*show;
}
void main() { vec4 s = vec4(0.0); for (int i = 0; i < uCount; i++) s += at(uWays[i]); o = s*uStrength/float(uCount); }
"""

internal val MERGE = BASE + """
uniform int uMode;
uniform float uStrength;
uniform bool uLight, uMasked;
vec3 mixed(vec3 b, vec3 t) {
    if (uMode == 1) return b*t;
    if (uMode == 2) return b + t - b*t;
    if (uMode == 3) return mix(2.0*b*t, 1.0 - 2.0*(1.0 - b)*(1.0 - t), step(0.5, b));
    if (uMode == 4) return mix(b - (1.0 - 2.0*t)*b*(1.0 - b), b + (2.0*t - 1.0)*(mix(((16.0*b - 12.0)*b + 4.0)*b, sqrt(b), step(0.25, b)) - b), step(0.5, t));
    if (uMode == 5) return min(b + t, 1.0);
    if (uMode == 6) return min(b, t);
    if (uMode == 7) return max(b, t);
    return abs(b - t);
}
void main() {
    vec4 b = texelFetch(t0, PIX, 0), t = texelFetch(t1, PIX, 0)*(uStrength*(uMasked ? texelFetch(t2, PIX, 0).a : 1.0));
    if (t.a <= 0.0) { o = b; return; }
    vec3 c = t.rgb/t.a;
    if (uMode > 0) { vec3 u = bare(b); c = mix(c, unshown(mixed(shown(u), shown(c))), b.a); }
    float all = t.a + b.a*(1.0 - t.a);
    if (uLight) o = vec4(code((light(c)*t.a + light(bare(b))*b.a*(1.0 - t.a))/all)*all, all);
    else o = vec4(c*t.a + b.rgb*(1.0 - t.a), all);
}
"""

internal val CUT = BASE + "uniform bool uOutside;\nvoid main() { float m = texelFetch(t1, PIX, 0).a; o = texelFetch(t0, PIX, 0)*(uOutside ? 1.0 - m : m); }\n"

internal val CHANNELS = BASE + """
uniform ivec4 uFrom;
uniform int uHow;
float pick(int w, vec4 a, vec4 b, float own) {
    if (w == 0) return own; if (w <= 3) return a[w - 1]; if (w == 4) return a.a; if (w == 5) return dot(a.rgb, LUMA);
    if (w <= 8) return b[w - 6]; if (w == 9) return b.a; if (w == 10) return dot(b.rgb, LUMA); return w == 11 ? 0.0 : 1.0;
}
float put(float own, float x, int w) { if (w == 0) return own; if (uHow == 1) return min(own + x, 1.0); if (uHow == 2) return max(own - x, 0.0); if (uHow == 3) return own*x; if (uHow == 4) return max(own, x); if (uHow == 5) return min(own, x); return x; }
void main() {
    vec4 p = texelFetch(t0, PIX, 0), q = texelFetch(t1, PIX, 0); vec4 a = vec4(shown(bare(p)), p.a), b = vec4(shown(bare(q)), q.a), c;
    for (int i = 0; i < 4; i++) c[i] = put(a[i], pick(uFrom[i], a, b, a[i]), uFrom[i]);
    // What is left alone stays exactly as it was.
    vec3 r = unshown(c.rgb), old = bare(p); for (int i = 0; i < 3; i++) if (uFrom[i] == 0) r[i] = old[i];
    c.a = clamp(c.a, 0.0, 1.0); o = vec4(r*c.a, c.a);
}
"""

internal val CROP = BASE + """
uniform vec4 uCrop;
uniform float uSoft;
uniform bool uFull;
void main() {
    vec2 a = uCrop.xy, b = 1.0 - uCrop.zw; if (b.x <= a.x || b.y <= a.y) { o = vec4(0.0); return; }
    vec2 p = HERE, scale = vec2(1.0);
    // Enlarged until the shorter way fits, with its middle in the middle.
    if (uFull) { float k = min(1.0/(b.x - a.x), 1.0/(b.y - a.y)); p = (p - 0.5)/k + (a + b)*0.5; scale = vec2(k); }
    vec2 soft = max(vec2(uSoft/uAspect, uSoft), 1.0/uSize/scale), e = clamp(min(p - a, b - p)/soft + (uSoft > 0.0 ? 0.0 : 0.5), 0.0, 1.0);
    // A side that is not cut off stays sharp.
    if (a.x <= 0.0 && p.x < 0.5) e.x = p.x < 0.0 ? 0.0 : clamp((b.x - p.x)/soft.x, 0.0, 1.0); if (b.x >= 1.0 && p.x >= 0.5) e.x = p.x > 1.0 ? 0.0 : clamp((p.x - a.x)/soft.x, 0.0, 1.0);
    if (a.y <= 0.0 && p.y < 0.5) e.y = p.y < 0.0 ? 0.0 : clamp((b.y - p.y)/soft.y, 0.0, 1.0); if (b.y >= 1.0 && p.y >= 0.5) e.y = p.y > 1.0 ? 0.0 : clamp((p.y - a.y)/soft.y, 0.0, 1.0);
    o = texture(t0, p)*e.x*e.y;
}
"""

internal val MASKED = BASE + """
uniform bool uMasked;
uniform int uWhat;
void main() {
    vec4 a = texelFetch(t0, PIX, 0), b = texelFetch(t1, PIX, 0);
    if (uWhat == 1) b = vec4(bare(a.a > 0.0 ? a : b)*b.a, b.a); else if (uWhat == 2) b = vec4(bare(b)*a.a, a.a);
    o = uMasked ? mix(a, b, texelFetch(t2, PIX, 0).a) : b;
}
"""

private val KEY = """
uniform vec3 uScreen;
uniform int uKey;
// How much more of the screen's color there is than of the two others.
float over(vec3 c, float balance) { float p = c[(uKey + 1) % 3], q = c[(uKey + 2) % 3]; return c[uKey] - mix(min(p, q), max(p, q), balance); }
"""
internal val MATTE = BASE + KEY + """
uniform bool uPlated, uOut, uKeep;
uniform float uStrength, uBalance;
uniform vec2 uClean;
void main() {
    vec4 c = texelFetch(t0, PIX, 0), s = uPlated ? texelFetch(t1, PIX, 0) : vec4(uScreen, 1.0);
    float a = 1.0 - clamp(over(light(bare(c)), uBalance)/max(over(light(bare(s)), uBalance), 1e-4)*uStrength, 0.0, 1.0);
    a = clamp((a - uClean.x)/max(uClean.y - uClean.x, 0.01), 0.0, 1.0);
    if (uOut) a *= 1.0 - texelFetch(t2, PIX, 0).a;
    if (uKeep) a = max(a, texelFetch(t3, PIX, 0).a);
    o = vec4(a);
}
"""
internal val GROW = BASE + """
uniform float uSizeOf;
uniform vec2 uWay;
void main() {
    int n = int(ceil(abs(uSizeOf))); float part = abs(uSizeOf) - float(n - 1); vec4 c = texelFetch(t0, PIX, 0), r = c; ivec2 most = textureSize(t0, 0) - 1;
    for (int i = -n; i <= n; i++) { vec4 s = texelFetch(t0, clamp(PIX + ivec2(uWay)*i, ivec2(0), most), 0); vec4 x = uSizeOf > 0.0 ? max(c, s) : min(c, s); if (abs(i) == n) x = mix(c, x, part); r = uSizeOf > 0.0 ? max(r, x) : min(r, x); }
    o = r;
}
"""
internal val KEYED = BASE + KEY + """
uniform bool uPlated;
uniform vec3 uSpill;
void main() {
    vec4 c = texelFetch(t0, PIX, 0), s = uPlated ? texelFetch(t1, PIX, 0) : vec4(uScreen, 1.0); float a = texelFetch(t2, PIX, 0).a;
    if (a <= 0.0) { o = vec4(0.0); return; }
    vec3 l = light(bare(c)), back = light(bare(s));
    // The screen that shines through a half open place is taken out of it.
    vec3 f = max((l - (1.0 - a)*back)/a, 0.0); f = mix(f, l, step(0.999, a));
    float p = f[(uKey + 1) % 3], q = f[(uKey + 2) % 3], most = mix(max(p, q), (p + q)*0.5, uSpill.y), spill = max(f[uKey] - most, 0.0)*uSpill.x;
    f[uKey] -= spill; f += spill*LUMA[uKey]*uSpill.z;
    a *= c.a; o = vec4(code(f)*a, a);
}
"""
internal val LUMA = BASE + """
uniform int uBy;
uniform vec3 uRange;
uniform bool uInvert;
void main() {
    vec4 c = texelFetch(t0, PIX, 0); vec3 s = shown(bare(c)); float hi = max(max(s.r, s.g), s.b), lo = min(min(s.r, s.g), s.b);
    float v = uBy == 0 ? dot(s, LUMA) : uBy == 4 ? (hi > 0.0 ? (hi - lo)/hi : 0.0) : s[uBy - 1];
    float a = (uRange.x <= 0.0 ? 1.0 : smoothstep(uRange.x - uRange.z, uRange.x + uRange.z, v))*(uRange.y >= 1.0 ? 1.0 : 1.0 - smoothstep(uRange.y - uRange.z, uRange.y + uRange.z, v));
    o = c*(uInvert ? 1.0 - a : a);
}
"""
internal val SCREEN_ONLY = BASE + KEY + """
uniform float uReach, uAway;
float is(vec2 p) { vec4 c = texture(t0, p); return over(light(bare(c)), 0.5)/max(over(light(uScreen), 0.5), 1e-4); }
void main() {
    float least = is(HERE);
    if (uAway > 0.5) for (int k = 1; k <= 2; k++) for (int i = 0; i < 12; i++) { float z = float(i)*0.5235987756; least = min(least, is(HERE + vec2(cos(z), sin(z))*uAway*float(k)*0.5/uSize)); }
    float a = smoothstep(1.0 - uReach, 1.0 - uReach*0.8, least); o = vec4(bare(texelFetch(t0, PIX, 0))*a, a);
}
"""
/** Fills the gaps from smaller and smaller copies. */
internal val FILLED = BASE + """
uniform float uMost;
void main() {
    vec4 s = vec4(0.0);
    for (float l = 0.0; l <= uMost && s.a < 0.999; l += 1.0) { vec4 c = textureLod(t0, HERE, l); c /= max(c.a, 0.02)*1.0; float a = min(c.a, 1.0); s += vec4(c.rgb, a)*(1.0 - s.a); }
    o = s.a > 0.0 ? vec4(s.rgb/s.a, 1.0) : vec4(0.0);
}
"""

private val WAY = """
uniform highp sampler2D uLines;
uniform int uCount;
vec2 point(int i) { return texelFetch(uLines, ivec2(i, 0), 0).rg; }
"""
/** How far each place is from an outline, in heights of the picture, and more than 0 inside. */
internal val DISTANCE = BASE + WAY + """
uniform float uPixel;
void main() {
    vec2 p = gl_FragCoord.xy*uPixel; float d = 1e9, side = -1.0; vec2 a = point(uCount - 1);
    for (int i = 0; i < uCount; i++) {
        vec2 b = point(i), e = a - b, w = p - b, q = w - e*clamp(dot(w, e)/max(dot(e, e), 1e-12), 0.0, 1.0);
        d = min(d, dot(q, q)); bvec3 c = bvec3(p.y >= b.y, p.y < a.y, e.x*w.y > e.y*w.x); if (all(c) || all(not(c))) side = -side; a = b;
    }
    o = vec4(side*sqrt(d));
}
"""
internal val EDGE = BASE + """
uniform float uDiv, uSoft, uGrow, uShare;
void main() { float d = texture(t0, gl_FragCoord.xy/uDiv/vec2(textureSize(t0, 0))).r + uGrow; o = vec4(smoothstep(0.0, 1.0, d/uSoft + 0.5)*uShare); }
"""
internal val JOINED = BASE + """
uniform bool uBefore, uInvert;
uniform int uJoin;
uniform float uStrength;
void main() {
    float a = min(texelFetch(t0, PIX, 0).a, 1.0); if (uInvert) a = 1.0 - a; a *= uStrength;
    if (uBefore) { float b = texelFetch(t1, PIX, 0).a; a = uJoin == 0 ? a + b - a*b : uJoin == 1 ? b*(1.0 - a) : a*b; }
    o = vec4(vec3(a), a);
}
"""
internal val STROKE = BASE + WAY + """
uniform vec2 uBrush, uFrom;
uniform float uStrength;
uniform int uWhat;
uniform vec3 uColor;

void main() {
    vec2 p = HERE*vec2(uAspect, 1.0); float d = 1e9; vec2 a = point(0); if (uCount == 1) d = distance(p, a);
    for (int i = 1; i < uCount; i++) { vec2 b = point(i), e = b - a, w = p - a; d = min(d, length(w - e*clamp(dot(w, e)/max(dot(e, e), 1e-12), 0.0, 1.0))); a = b; }
    float edge = max(uBrush.x*uBrush.y, 1.0/uSize.y), s = 1.0 - smoothstep(uBrush.x - edge, uBrush.x, d); s *= uStrength;
    if (s <= 0.0) discard;
    if (uWhat == 0) { vec3 x = mix(uColor/4.5, pow((uColor + 0.099296826809)/1.099296826809, vec3(1.0/0.45)), step(vec3(0.081242858), uColor)); x = mat3(${app.frame.color.Gamut.REC709.to(app.frame.color.Gamut.S_GAMUT3_CINE).gl().joinToString { n(it.toDouble()) }})*x; o = vec4(code(${n(Display.B)}*x/(${n(Display.A)} - x))*s, s); }
    else if (uWhat == 1) o = vec4(s);
    else o = texture(t0, HERE + uFrom)*s;
}
"""
