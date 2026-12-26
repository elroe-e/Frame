package app.frame.gl

import app.frame.color.Display
import app.frame.color.Gamut
import app.frame.color.Hdr
import app.frame.color.Tone

/** Every pass draws one screen-covering triangle. Off-screen images keep their top row at y = 0. */
object Shaders {
    const val VERTEX = """#version 300 es
void main() {
    vec2 p = vec2(float((gl_VertexID & 1) << 2), float((gl_VertexID & 2) << 1));
    gl_Position = vec4(p - 1.0, 0.0, 1.0);
}
"""

    /** Texture position from the pixel position: exact at 1:1, where interpolated coordinates may blur slightly. */
    private const val UV = """
uniform mat3 uUv;
uniform vec4 uView;
vec2 uv() { return (uUv * vec3((gl_FragCoord.xy - uView.xy) * uView.zw, 1.0)).xy; }
"""

    private const val YUV = """
uniform mat3 uYuv;
uniform vec3 uYuvOffset;
uniform float uYuvAdd;
// Impossible colours that YUV can still spell are cut off here, so that no later step meets them.
vec4 code(vec3 yuv) { return vec4(clamp(uYuv * (yuv - uYuvOffset) + uYuvAdd, -0.1, 1.1), 1.0); }
"""

    /** Planes decoded by FFmpeg, read exactly, with chroma interpolated from its left-sited samples. */
    const val PLANAR = """#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;
uniform usampler2D uY;
uniform usampler2D uU;
uniform usampler2D uV;
uniform float uScale;
uniform ivec2 uSub;
uniform int uStep;
out vec4 o;
$YUV
vec2 chroma(ivec2 p) {
    p = clamp(p, ivec2(0), textureSize(uU, 0) - 1);
    return vec2(float(texelFetch(uU, p, 0).r), float(texelFetch(uV, p, 0).r));
}
vec3 at(ivec2 p) {
    vec2 c = vec2(p) / vec2(uSub);
    if (uSub.y == 2) c.y -= 0.25;
    vec2 f = fract(c);
    ivec2 i = ivec2(floor(c));
    vec2 uv = mix(mix(chroma(i), chroma(i + ivec2(1, 0)), f.x),
                  mix(chroma(i + ivec2(0, 1)), chroma(i + ivec2(1, 1)), f.x), f.y);
    return vec3(float(texelFetch(uY, p, 0).r), uv);
}
void main() {
    // A smaller picture averages the pixels that each of its own stands for.
    ivec2 p = ivec2(gl_FragCoord.xy) * uStep;
    vec3 sum = vec3(0.0);
    for (int y = 0; y < uStep; y++) for (int x = 0; x < uStep; x++) sum += at(p + ivec2(x, y));
    o = code(sum / float(uStep * uStep) * uScale);
}
"""

    /** Hardware-decoded frames read as raw YUV, so the phone's own colour conversion never touches them. */
    const val EXTERNAL_YUV = """#version 300 es
#extension GL_OES_EGL_image_external : require
#extension GL_EXT_YUV_target : require
precision highp float;
uniform __samplerExternal2DY2YEXT uTex;
out vec4 o;
$UV
$YUV
void main() { o = code(texture(uTex, uv()).xyz); }
"""

    /** Fallback where GL_EXT_YUV_target is missing: the driver has already converted to RGB. */
    const val EXTERNAL_RGB = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex;
uniform vec2 uRgb;
out vec4 o;
$UV
void main() { o = vec4(texture(uTex, uv()).rgb * uRgb.x + uRgb.y, 1.0); }
"""

    const val COPY = """#version 300 es
precision highp float;
uniform sampler2D uTex;
out vec4 o;
uniform float uDither;
$UV
float noise(vec2 p) { return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }
void main() { o = vec4(texture(uTex, uv()).rgb + (noise(gl_FragCoord.xy) - 0.5) * uDither, 1.0); }
"""

    /** Draws an [app.frame.Paint], see there. */
    const val PAINT = """#version 300 es
precision highp float;
uniform int uKind;
uniform vec3 uA, uB;
uniform vec2 uWay;
uniform float uAspect;
out vec4 o;
$UV
const vec3 BARS[7] = vec3[7](vec3(1.0), vec3(1.0, 1.0, 0.0), vec3(0.0, 1.0, 1.0), vec3(0.0, 1.0, 0.0), vec3(1.0, 0.0, 1.0), vec3(1.0, 0.0, 0.0), vec3(0.0, 0.0, 1.0));
void main() {
    vec2 at = uv(); vec2 q = (at - 0.5) * vec2(uAspect, 1.0);
    vec3 c = uA;
    if (uKind == 1) c = mix(uA, uB, clamp(dot(q, uWay) + 0.5, 0.0, 1.0));
    if (uKind == 2) c = mix(uA, uB, smoothstep(0.0, 1.0, length(q) / length(vec2(uAspect, 1.0)) * 2.0));
    if (uKind == 3) c = BARS[clamp(int(at.x * 7.0), 0, 6)] * 0.75; // the usual 75% bars
    if (uKind == 4) c = vec3(float(clamp(int(at.x * 11.0), 0, 10)) / 10.0);
    o = vec4(c, 1.0);
}
"""

    /** Takes out of the colors that they were multiplied with how much is there. */
    const val BARE = """#version 300 es
precision highp float;
uniform highp sampler2D uTex;
out vec4 o;
void main() { vec4 c = texelFetch(uTex, ivec2(gl_FragCoord.xy), 0); o = vec4(c.a > 0.0 ? c.rgb / c.a : vec3(0.0), c.a); }
"""

    /** Gives one picture's place to another, see [app.frame.Way]. Both come with how much of each place they cover. */
    const val PASS = """#version 300 es
precision highp float;
uniform highp sampler2D uFrom, uTo;
uniform int uWay;
uniform float uPart, uAspect, uSoft;
uniform vec2 uGo, uSize; // where it moves to, and the size in pixels
uniform vec3 uColor;
uniform bool uLone; // only one of the two is there
out vec4 o;
vec4 full(vec4 c) { return vec4(c.rgb * c.a, c.a); }
vec4 inside(highp sampler2D t, vec2 p) { vec2 e = min(p, 1.0 - p) * uSize + 0.5; return full(texture(t, clamp(p, 0.0, 1.0))) * clamp(min(e.x, e.y), 0.0, 1.0); }
vec3 light(vec3 c) { return c * c * (0.6 + 0.4 * c); }
vec3 back(vec3 l) { // undoes that, close enough within three steps
    vec3 c = sqrt(l);
    for (int i = 0; i < 4; i++) c -= (c * c * (0.6 + 0.4 * c) - l) / max(c * (1.2 + 1.2 * c), 1e-4);
    return max(c, 0.0);
}
// A soft look through the smaller copies of the picture, several places together so that no blocks show.
vec4 soft(highp sampler2D t, vec2 p, float r) {
    if (r < 0.0005) return full(texture(t, p));
    float lod = max(0.0, log2(r * uSize.y * 0.45));
    vec4 s = vec4(0.0); float n = 0.0;
    for (int i = 0; i < 24; i++) { float a = float(i) * 2.39996; float d = sqrt((float(i) + 0.5) / 24.0); float w = exp(-2.0 * d * d);
        s += full(textureLod(t, clamp(p + vec2(cos(a) / uAspect, sin(a)) * d * r, 0.0, 1.0), lod)) * w; n += w; }
    return s / n;
}
vec4 rush(highp sampler2D t, vec2 p, float zoom, float smear) {
    vec4 s = vec4(0.0);
    for (int i = 0; i < 12; i++) { float z = zoom * (1.0 + smear * (float(i) / 11.0 - 0.5)); s += full(texture(t, clamp((p - 0.5) / z + 0.5, 0.0, 1.0))); }
    return s / 12.0;
}
void main() {
    vec2 p = gl_FragCoord.xy / uSize; float t = uPart; vec4 c;
    if (uWay == 1) { vec4 a = texture(uFrom, p); vec4 b = texture(uTo, p); float wa = a.a * (1.0 - t); float wb = b.a * t; float n = wa + wb;
        c = vec4(n > 0.0 ? back((light(max(a.rgb, 0.0)) * wa + light(max(b.rgb, 0.0)) * wb) / n) * n : vec3(0.0), n); }
    else if (uWay == 2) { vec4 q = vec4(uColor, 1.0);
        c = t < 0.5 ? mix(full(texture(uFrom, p)), q, t * 2.0) : mix(q, full(texture(uTo, p)), t * 2.0 - 1.0); }
    else if (uWay == 3 || uWay == 4) {
        float at; float s = max(uSoft, 1.5 / uSize.y);
        if (uWay == 3) { vec2 g = uGo / vec2(uAspect, 1.0); at = dot((p - 0.5) * vec2(uAspect, 1.0), uGo) / (abs(uGo.x) * uAspect + abs(uGo.y)) + 0.5; }
        else at = length((p - 0.5) * vec2(uAspect, 1.0)) / length(vec2(uAspect, 1.0)) * 2.0;
        c = mix(full(texture(uFrom, p)), full(texture(uTo, p)), 1.0 - smoothstep(0.0, 1.0, (at - (t * (1.0 + s) - s)) / s)); }
    else if (uWay == 5) { vec4 a = inside(uFrom, p - uGo * t); vec4 b = inside(uTo, p + uGo * (1.0 - t)); c = a + b * (1.0 - a.a); }
    else if (uWay == 6) { vec4 b = inside(uTo, p + uGo * (1.0 - t)); vec4 a = full(texture(uFrom, p)); c = b + a * (1.0 - b.a); }
    else if (uWay == 7) { float k = smoothstep(0.35, 0.65, t); float fast = 1.0 - abs(2.0 * t - 1.0);
        c = mix(rush(uFrom, p, 1.0 + 1.6 * t * t, fast * 0.22), rush(uTo, p, 1.0 + 1.6 * (1.0 - t) * (1.0 - t), fast * 0.22), uLone ? t : k); }
    else if (uWay == 8) { float r = 0.09 * (1.0 - abs(2.0 * t - 1.0)); if (uLone) r = 0.09; float ra = uLone ? 0.09 * t : r; float rb = uLone ? 0.09 * (1.0 - t) : r;
        c = mix(soft(uFrom, p, ra), soft(uTo, p, rb), smoothstep(uLone ? 0.0 : 0.3, uLone ? 1.0 : 0.7, t)); }
    else c = full(texture(uFrom, p)) * (1.0 - t) + full(texture(uTo, p)) * t;
    o = vec4(c.a > 0.0 ? c.rgb / c.a : vec3(0.0), c.a);
}
"""

    /** Only how much of each place is there, for multiplying another picture with. */
    const val VEIL = """#version 300 es
precision highp float;
uniform highp sampler2D uTex;
out vec4 o;
void main() { o = vec4(texelFetch(uTex, ivec2(gl_FragCoord.xy), 0).a); }
"""

    /** Takes each place from where [uWarp] says, with sharp Catmull-Rom sampling. Outside of the picture nothing is drawn. */
    const val BEND = """#version 300 es
precision highp float;
uniform highp sampler2D uTex;
uniform mat3 uWarp;
uniform float uDither;
// Where the picture was put by hand: from the timeline's frame to the picture, both in shares, what is cut off at the left, top, right and bottom, and how soft those edges are.
uniform bool uPosed;
uniform mat3 uPose;
uniform vec4 uCrop;
uniform vec2 uSoft;
// Round corners and a border.
uniform bool uDecor;
uniform float uAspect, uRound, uBorder;
uniform vec3 uEdge;
// How much larger the picture is than the place it goes to, as a power of two.
uniform float uLess;
// Whether parts of it are missing. Its colors were multiplied with how much is there, so that nothing bleeds in at the edges.
uniform bool uVeil;
// Whether it goes on black right away. Otherwise the next step blends it by its alpha.
uniform bool uAlone;
out vec4 o;
$UV
float noise(vec2 p) { return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }
void main() {
    vec2 at = uv(); float seen = 1.0; float rim = 0.0;
    if (uPosed) {
        at = (uPose * vec3(at, 1.0)).xy;
        vec2 e = max(vec2(length(vec2(dFdx(at.x), dFdy(at.x))), length(vec2(dFdx(at.y), dFdy(at.y)))), 1e-9);
        vec2 lo = at - uCrop.xy; vec2 hi = 1.0 - uCrop.zw - at; vec2 edge = min(lo, hi);
        vec2 hard = clamp(edge / e + 0.5, 0.0, 1.0);
        vec2 soft = smoothstep(vec2(0.0), max(uSoft, 1e-6), edge);
        if (uDecor) {
            // How far outside of the outline it is, in heights of the picture.
            vec2 k = vec2(uAspect, 1.0); vec2 h = (1.0 - uCrop.zw - uCrop.xy) * 0.5 * k; float r = uRound * min(h.x, h.y);
            vec2 q = abs(at * k - (uCrop.xy + 1.0 - uCrop.zw) * 0.5 * k) - h + r; float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            float px = max(e.y, 1e-6); hard = vec2(clamp(0.5 - d / px, 0.0, 1.0), 1.0); rim = uBorder > 0.0 ? clamp((d + uBorder) / px + 0.5, 0.0, 1.0) : 0.0;
        }
        seen = hard.x * hard.y * (uSoft.x > 0.0 ? soft.x * soft.y : 1.0);
        at = clamp(at, 0.0, 1.0); // half a pixel beyond the edge still belongs to it
    }
    vec3 q = uWarp * vec3(at, 1.0);
    vec2 size = vec2(textureSize(uTex, 0));
    vec2 p = q.xy / q.z * size;
    vec2 d = min(p, size - p);
    float a = seen * (q.z > 0.0 ? clamp(min(d.x, d.y) + 1.0, 0.0, 1.0) : 0.0);
    // Four by four pixels, read as three by three because the chip blends the two in the middle.
    vec2 c = floor(p - 0.5) + 0.5; vec2 f = p - c;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f)); vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f); vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f)); vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w = w1 + w2;
    vec2 x0 = (c - 1.0) / size; vec2 x1 = (c + w2 / w) / size; vec2 x2 = (c + 2.0) / size;
    vec4 s = (texture(uTex, x0) * w0.x + texture(uTex, vec2(x1.x, x0.y)) * w.x + texture(uTex, vec2(x2.x, x0.y)) * w3.x) * w0.y
        + (texture(uTex, vec2(x0.x, x1.y)) * w0.x + texture(uTex, x1) * w.x + texture(uTex, vec2(x2.x, x1.y)) * w3.x) * w.y
        + (texture(uTex, vec2(x0.x, x2.y)) * w0.x + texture(uTex, vec2(x1.x, x2.y)) * w.x + texture(uTex, x2) * w3.x) * w3.y;
    if (uLess > 0.2) s = textureLod(uTex, p / size, uLess);
    if (uVeil) { float there = clamp(s.a, 0.0, 1.0); s.rgb = there > 0.0 ? s.rgb / there : vec3(0.0); a *= there; }
    s.rgb = mix(s.rgb, uEdge, rim); a = mix(a, seen, rim);
    o = vec4((clamp(s.rgb, 0.0, 1.0) + (noise(gl_FragCoord.xy) - 0.5) * uDither) * (uAlone ? a : 1.0), a);
}
"""

    /** A picture that does not fill the frame, with a soft shadow behind it. The texture has smaller copies of itself. */
    const val SHADE = """#version 300 es
precision highp float;
uniform highp sampler2D uTex;
uniform vec2 uSize, uGo;
uniform vec3 uColor;
uniform float uSoft, uStrength;
out vec4 o;
void main() {
    vec4 c = texelFetch(uTex, ivec2(gl_FragCoord.xy), 0); vec2 p = gl_FragCoord.xy - uGo; float s = 0.0, n = 0.0;
    float level = max(0.0, log2(uSoft * 0.35 + 1e-3));
    for (int i = 0; i < 32; i++) {
        float d = sqrt((float(i) + 0.5) / 32.0), a = float(i) * 2.39996323, w = exp(-2.5 * d * d);
        vec2 q = (p + vec2(cos(a), sin(a)) * d * uSoft) / uSize; vec2 in_ = step(vec2(0.0), q) * step(q, vec2(1.0));
        s += textureLod(uTex, q, level).a * in_.x * in_.y * w; n += w;
    }
    s = s / n * uStrength * (1.0 - c.a); float a = c.a + s;
    o = vec4(a > 0.0 ? (c.rgb * c.a + uColor * s) / a : vec3(0.0), a);
}
"""

    /** The modes of [app.frame.Blend]. */
    private const val MIXED = """
uniform int uMode;
vec3 mixed(vec3 b, vec3 t) {
    if (uMode == 1) return b * t;
    if (uMode == 2) return b + t - b * t;
    if (uMode == 3) return mix(2.0 * b * t, 1.0 - 2.0 * (1.0 - b) * (1.0 - t), step(0.5, b));
    if (uMode == 4) return mix(b - (1.0 - 2.0 * t) * b * (1.0 - b), b + (2.0 * t - 1.0) * (mix(((16.0 * b - 12.0) * b + 4.0) * b, sqrt(b), step(0.25, b)) - b), step(0.5, t));
    if (uMode == 5) return min(b + t, 1.0);
    if (uMode == 6) return min(b, t);
    if (uMode == 7) return max(b, t);
    if (uMode == 8) return abs(b - t);
    return t;
}
"""

    /** Lays a picture over what is under it. Blends the colours as they are shown, the way other editors do. */
    const val BLEND = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex, uUnder;
uniform float uOpacity;
// Whether it only changes what is there, and leaves empty places empty.
uniform bool uAtop;
out vec4 o;
$MIXED
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 t = texelFetch(uTex, p, 0);
    vec4 b = texelFetch(uUnder, p, 0);
    float a = t.a * uOpacity;
    vec3 c = mix(b.rgb, mixed(b.rgb, t.rgb), a);
    if (uAtop || b.a >= 1.0) { o = vec4(c, b.a); return; }
    // Where nothing is below, a picture shows as it is, whatever its way to blend.
    float all = a + b.a * (1.0 - a);
    o = vec4(all > 0.0 ? mix(t.rgb * a, c, b.a) / all : vec3(0.0), all);
}
"""

    private fun mat(from: Gamut, to: Gamut) = from.to(to).gl().joinToString(prefix = "mat3(", postfix = ")") { glsl(it.toDouble()) }
    private fun xyz(g: Gamut) = g.toXyz.gl().joinToString(prefix = "mat3(", postfix = ")") { glsl(it.toDouble()) }
    private fun glsl(d: Double) = "%.9f".format(java.util.Locale.ROOT, d)

    private const val LOG = """
vec3 toLinear(vec3 x) {
    vec3 hi = pow(vec3(10.0), (x * 1023.0 - 420.0) / 261.5) * 0.19 - 0.01;
    vec3 lo = (x * 1023.0 - 95.0) * (0.01125 / 76.2102946929);
    return mix(lo, hi, greaterThanEqual(x, vec3(171.2102946929 / 1023.0)));
}
vec3 toLog(vec3 l) {
    vec3 hi = (420.0 + log2(max(l + 0.01, 1e-6) / 0.19) * (261.5 / 3.32192809489)) / 1023.0;
    vec3 lo = (l * (76.2102946929 / 0.01125) + 95.0) / 1023.0;
    return mix(lo, hi, greaterThanEqual(l, vec3(0.01125)));
}
"""

    private const val TRANSFER = """
uniform highp sampler2D uTransfer;
float transfer(float x, float lo, float span, int row) {
    float t = clamp((x - lo) / span, 0.0, 1.0) * 4095.0;
    int i = min(int(t), 4094);
    return mix(texelFetch(uTransfer, ivec2(i, row), 0).r, texelFetch(uTransfer, ivec2(i + 1, row), 0).r, t - float(i));
}
"""

    private const val HEAD = """#version 300 es
precision highp float;
precision highp sampler2D; // without this, phones may hand back rounded values
precision highp sampler3D;
uniform sampler2D uTex;
out vec4 o;
$UV
"""

    /** S-Log3 / S-Gamut3.Cine as a picture for a Rec.709 screen. */
    private val DISPLAY = """
const mat3 TO_709 = ${mat(Gamut.S_GAMUT3_CINE, Gamut.REC709)};
const mat3 TO_CINE = ${mat(Gamut.REC709, Gamut.S_GAMUT3_CINE)};
vec3 curve(vec3 l) { return mix(1.099296826809 * pow(l, vec3(0.45)) - 0.099296826809, 4.5 * l, lessThan(l, vec3(0.018053968511))); }
vec3 display(vec3 c) {
    vec3 l = TO_709 * toLinear(min(c, 1.1)); // the camera clips below 1.0
    // Colours inside Rec.709 stay as they are. The few outside meet the edge softly.
    float peak = max(max(l.r, l.g), max(l.b, 1e-6));
    vec3 d = (peak - l) / peak;
    vec3 over = max(d - 0.95, 0.0);
    l = peak - peak * (min(d, 0.95) + over / (1.0 + over / 0.05));
    l = clamp(l, 0.0, ${glsl(Display.PEAK)});
    return curve(${glsl(Display.A)} * l / (l + ${glsl(Display.B)}));
}
/** See [Display.screen] and [Display.scene]. */
vec3 screen(vec3 c) {
    vec3 l = min(toLinear(min(c, 1.1)), ${glsl(Display.PEAK)});
    l = mix(${glsl(Display.A)} * l / (l + ${glsl(Display.B)}), l * ${glsl(Display.A / Display.B)}, lessThan(l, vec3(0.0)));
    return curve(clamp(TO_709 * l, 0.0, 1.0));
}
vec3 scene(vec3 v) {
    v = clamp(v, 0.0, 1.0);
    vec3 l = TO_CINE * mix(pow((v + 0.099296826809) / 1.099296826809, vec3(1.0 / 0.45)), v / 4.5, lessThan(v, vec3(4.5 * 0.018053968511)));
    return ${glsl(Display.B)} * l / (${glsl(Display.A)} - l);
}
"""

    /** Between scene light, where 1 is [Hdr.WHITE], light of a screen of 1000 nits, and codes. */
    private val HDR = """
const vec3 LUMA_2020 = vec3(0.2627, 0.6780, 0.0593);
vec3 shown(vec3 e) { return e * pow(max(dot(e, LUMA_2020), 1e-9), ${glsl(Hdr.GAMMA - 1)}); }
vec3 unshown(vec3 l) { return l * pow(max(dot(l, LUMA_2020), 1e-9), ${glsl(1 / Hdr.GAMMA - 1)}); }
vec3 toPq(vec3 nits) {
    vec3 p = pow(clamp(nits / 10000.0, 0.0, 1.0), vec3(${glsl(2610 / 16384.0)}));
    return pow((${glsl(3424 / 4096.0)} + ${glsl(2413 / 128.0)} * p) / (1.0 + ${glsl(2392 / 128.0)} * p), vec3(${glsl(2523 / 32.0)}));
}
vec3 fromPq(vec3 v) {
    vec3 p = pow(clamp(v, 0.0, 1.0), vec3(${glsl(32 / 2523.0)}));
    return 10000.0 * pow(max(p - ${glsl(3424 / 4096.0)}, 0.0) / (${glsl(2413 / 128.0)} - ${glsl(2392 / 128.0)} * p), vec3(${glsl(16384 / 2610.0)}));
}
vec3 toHlg(vec3 e) { return mix(0.17883277 * log(max(12.0 * e - 0.28466892, 1e-6)) + 0.55991073, sqrt(3.0 * max(e, 0.0)), lessThanEqual(e, vec3(1.0 / 12.0))); }
vec3 fromHlg(vec3 v) { return mix((exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12.0, v * v / 3.0, lessThanEqual(v, vec3(0.5))); }
"""

    /** From one color space to another: a camera's codes to the space that nodes work in, or a color space node. */
    val SPACE = """$HEAD$LOG$TRANSFER$DISPLAY$HDR
uniform highp sampler2D uInto;
uniform mat3 uLin;
uniform vec2 uCode;
uniform int uFrom, uTo;
float into(float x) {
    float t = clamp((x + 0.1) / 1.3, 0.0, 1.0) * 4095.0;
    int i = min(int(t), 4094);
    return mix(texelFetch(uInto, ivec2(i, 1), 0).r, texelFetch(uInto, ivec2(i + 1, 1), 0).r, t - float(i));
}
void main() {
    vec4 t = texture(uTex, uv());
    vec3 v = t.rgb * uCode.x + uCode.y;
    // First to S-Log3 / S-Gamut3.Cine, unless it is that or only the levels change.
    if (uFrom == 1) v = toLog(uLin * vec3(transfer(v.r, -0.1, 1.2, 0), transfer(v.g, -0.1, 1.2, 0), transfer(v.b, -0.1, 1.2, 0)));
    // HDR10 video on its way back to HDR: the screen's curve is taken out by the brightness of the whole color, as it is put in.
    if (uFrom == 4) { v = pow(max(vec3(transfer(v.r, -0.1, 1.2, 0), transfer(v.g, -0.1, 1.2, 0), transfer(v.b, -0.1, 1.2, 0)) / ${glsl(Hdr.WHITE)}, 0.0), vec3(${glsl(Hdr.GAMMA)})); v = toLog(uLin * (unshown(v) * ${glsl(Hdr.WHITE)})); }
    if (uFrom == 2) v = toLog(uLin * toLinear(v));
    if (uFrom == 3) v = toLog(uLin * scene(v));
    if (uTo == 1) v = vec3(into(v.r), into(v.g), into(v.b));
    if (uTo == 2) v = display(v);
    if (uTo == 3) v = screen(v);
    o = vec4(v, 1.0);
}
"""

    /** A picture as it is, at another size or turned. */
    const val SAME = """$HEAD
void main() { o = vec4(texture(uTex, uv()).rgb, 1.0); }
"""

    /** Brings branches together. All pictures have the size of the target. */
    const val PARALLEL = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex, uUnder, uBase;
out vec4 o;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    o = vec4(texelFetch(uUnder, p, 0).rgb + texelFetch(uTex, p, 0).rgb - texelFetch(uBase, p, 0).rgb, 1.0);
}
"""
    const val LAYER = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex, uUnder;
uniform bool uMasked;
out vec4 o;
$MIXED
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 t = texelFetch(uTex, p, 0);
    vec3 b = texelFetch(uUnder, p, 0).rgb;
    o = vec4(mix(b, mixed(b, t.rgb), uMasked ? t.a : 1.0), 1.0);
}
"""

    /** Everything that only [node] with all tools has. */
    private const val MORE = """
uniform int uTaped;
uniform highp sampler2D uBlurred, uSharp, uMist, uWide, uClean0, uClean1, uClean2, uClean3, uShapes, uWarp, uWarpLight, uSubjects;
uniform vec4 uAround, uSteps, uCleanSteps; // how much of blur, sharpening, mist and detail, and how many times smaller their pictures are
uniform bool uZonesOn, uLogOn, uMixerOn, uSatOn, uWarpOn, uWarpLightOn;
uniform vec4 uZone[7], uZoneEdge[7];
uniform vec3 uLight, uLogs[3];
uniform vec2 uLogRange, uAxis;
uniform mat3 uMixer;
uniform float uBoost;
uniform vec4 uRgbLo[4], uRgbHi[4], uColors[32];
// Reads a picture that is some times smaller than this one. Blended by hand, because 32-bit textures cannot be.
vec4 big(sampler2D t, float step) {
    if (step < 1.5) return texelFetch(t, ivec2(gl_FragCoord.xy), 0);
    vec2 q = gl_FragCoord.xy / step - 0.5;
    ivec2 i = ivec2(floor(q)), e = textureSize(t, 0) - 1;
    vec2 f = q - vec2(i);
    return mix(mix(texelFetch(t, clamp(i, ivec2(0), e), 0), texelFetch(t, clamp(i + ivec2(1, 0), ivec2(0), e), 0), f.x),
        mix(texelFetch(t, clamp(i + ivec2(0, 1), ivec2(0), e), 0), texelFetch(t, clamp(i + 1, ivec2(0), e), 0), f.x), f.y);
}
vec3 around(vec3 c) {
    const vec3 LIGHT = vec3(0.2126, 0.7152, 0.0722);
    vec3 t = c;
    if (uAround.x > 0.0) c = big(uBlurred, uSteps.x).rgb;
    if (uAround.y > 0.0) c += uAround.y * (t - big(uSharp, uSteps.y).rgb);
    if (uAround.w != 0.0) {
        float y = dot(c, LIGHT);
        c += uAround.w * (dot(t, LIGHT) - dot(big(uWide, uSteps.w).rgb, LIGHT)) * smoothstep(0.1, 0.3, y) * (1.0 - smoothstep(0.6, 0.85, y));
    }
    // Light that spreads from the bright parts, over a slightly softer picture.
    if (uAround.z > 0.0) { vec3 b = big(uMist, uSteps.z).rgb; c = mix(c, max(c, b) * 0.8 + b * 0.2, uAround.z); }
    return c;
}
vec3 zones(vec3 l) {
    float s = log2(max(dot(l, uLight), 1e-5) / 0.18), sat = 1.0;
    vec3 e = vec3(0.0);
    for (int i = 0; i < 7; i++) {
        if (uZoneEdge[i].w < 0.5) continue;
        float w = uZoneEdge[i].z == 0.0 ? 1.0 : smoothstep(-uZoneEdge[i].y, uZoneEdge[i].y, (s - uZoneEdge[i].x) * uZoneEdge[i].z);
        e += w * uZone[i].rgb; sat *= mix(1.0, uZone[i].a, w);
    }
    l *= exp2(e);
    float y = dot(l, uLight);
    return y + (l - y) * sat;
}
vec3 wheelsAndMixer(vec3 c) {
    if (uLogOn) {
        float y = dot(c, vec3(0.2126, 0.7152, 0.0722)), w = 0.08;
        float lo = 1.0 - smoothstep(uLogRange.x - w, uLogRange.x + w, y), hi = smoothstep(uLogRange.y - w, uLogRange.y + w, y);
        c += lo * uLogs[0] + max(1.0 - lo - hi, 0.0) * uLogs[1] + hi * uLogs[2];
    }
    if (uMixerOn) c = uMixer * (c - uBlack) + uBlack;
    return c;
}
"""

    /** Color tools and keys that need the ways to split a color. */
    /** Spots that a finger drew add to a subject's mask or are cut out of it. */
    private const val SPOTS = """for (int j = 0; j < uLayers; j++) {
        float w = uAdjustB[j].w;
        if (((int(abs(w) + 0.5) >> i) & 1) == 0) continue;
        bool byColor = ((uTaped >> j) & 1) == 1;
        float a = 1.0 - smoothstep(-uShapeB[j].y * 0.3, uShapeC[j].x * 0.3 + 0.0015, big(uShapes, 2.0)[j] - (byColor ? uShapeB[j].w : 0.0));
        if (byColor) { float hers = big(uSubjects, 1.0)[j]; a *= w > 0.0 ? hers : 1.0 - hers; }
        m = w > 0.0 ? 1.0 - (1.0 - m) * (1.0 - a) : m * (1.0 - a);
    }"""

    private const val KEYS = """
vec3 boosted(vec3 c) {
    if (uBoost == 0.0 && !uSatOn) return c;
    vec3 s = split(c);
    float a = length(s.yz) * 3.0, k = 1.0 + uBoost * (1.0 - smoothstep(0.0, 0.5, a));
    if (uSatOn) {
        vec2 t = clamp(vec2(s.x, a), 0.0, 1.0) * 1023.0;
        ivec2 i = min(ivec2(t), 1022);
        k *= mix(texelFetch(uCurves, ivec2(i.x, 2), 0).r, texelFetch(uCurves, ivec2(i.x + 1, 2), 0).r, t.x - float(i.x))
           * mix(texelFetch(uCurves, ivec2(i.y, 2), 0).g, texelFetch(uCurves, ivec2(i.y + 1, 2), 0).g, t.y - float(i.y));
    }
    return join(vec3(s.x, s.yz * k));
}
vec2 net(sampler2D t, vec2 q, bool wrap) {
    ivec2 n = textureSize(t, 0), i = min(ivec2(q), ivec2(wrap ? n.x - 1 : n.x - 2, n.y - 2)), j = ivec2(wrap ? (i.x + 1) % n.x : i.x + 1, i.y + 1);
    vec2 f = q - vec2(i);
    return mix(mix(texelFetch(t, i, 0).rg, texelFetch(t, ivec2(j.x, i.y), 0).rg, f.x), mix(texelFetch(t, ivec2(i.x, j.y), 0).rg, texelFetch(t, j, 0).rg, f.x), f.y);
}
vec3 warped(vec3 c) {
    if (!uWarpOn && !uWarpLightOn) return c;
    vec3 s = split(c);
    if (uWarpOn) s.yz += net(uWarp, vec2(hueOf(s.yz), min(length(s.yz) * 3.0, 1.0)) * vec2(textureSize(uWarp, 0) - ivec2(0, 1)), true) / 3.0;
    if (uWarpLightOn) {
        vec2 d = net(uWarpLight, clamp(vec2(dot(s.yz, uAxis) * 1.5 + 0.5, s.x), 0.0, 1.0) * vec2(textureSize(uWarpLight, 0) - 1), false);
        s.yz += uAxis * d.x / 1.5; s.x += d.y;
    }
    return join(s);
}
float inside(int i, vec3 c) {
    vec3 f = vec3(uKeyA[i].z * 0.2 + 0.001), m = smoothstep(uRgbLo[i].rgb - f, uRgbLo[i].rgb, c) * (1.0 - smoothstep(uRgbHi[i].rgb, uRgbHi[i].rgb + f, c));
    return m.r * m.g * m.b;
}
float tapped(int i, vec3 s) {
    float take = 0.0, leave = 0.0;
    for (int k = 0; k < int(uShapeC[i].z + 0.5); k++) {
        vec4 q = uColors[i * 8 + k];
        float d = length(vec3((s.x - q.x) * 0.7, s.yz * 3.0 - q.yz)), m = 1.0 - smoothstep(uShapeC[i].w, uShapeC[i].w + uKeyA[i].z * 0.3 + 0.01, d);
        if (q.w > 0.0) take = max(take, m); else leave = max(leave, m);
    }
    return take * (1.0 - leave);
}
float cleaned(int i) {
    if (i == 0) return big(uClean0, uCleanSteps.x).r;
    if (i == 1) return big(uClean1, uCleanSteps.y).r;
    if (i == 2) return big(uClean2, uCleanSteps.z).r;
    return big(uClean3, uCleanSteps.w).r;
}
"""

    private const val FETCH = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex;
out vec4 o;
ivec2 within(ivec2 p) { return clamp(p, ivec2(0), textureSize(uTex, 0) - 1); }
"""
    /** The same picture some times smaller, each pixel the mean of those it replaces. */
    const val SMALL = """$FETCH
uniform int uStep;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy) * uStep;
    vec4 s = vec4(0.0);
    for (int y = 0; y < uStep; y++) for (int x = 0; x < uStep; x++) s += texelFetch(uTex, within(p + ivec2(x, y)), 0);
    o = s / float(uStep * uStep);
}
"""
    /** One direction of a soft blur. */
    const val BLUR = """$FETCH
uniform ivec2 uWay;
uniform float uSigma;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 s = texelFetch(uTex, p, 0);
    float n = 1.0;
    for (int i = 1; i <= int(ceil(uSigma * 3.0)); i++) {
        float w = exp(-0.5 * float(i * i) / (uSigma * uSigma));
        s += w * (texelFetch(uTex, within(p + uWay * i), 0) + texelFetch(uTex, within(p - uWay * i), 0));
        n += 2.0 * w;
    }
    o = s / n;
}
"""
    /** Takes one key out of the picture of all keys and cleans it: specks first, then what is nearly nothing or nearly all. */
    const val CLEAN = """$FETCH
uniform int uWhich;
uniform vec3 uClean;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float m = texelFetch(uTex, p, 0)[uWhich];
    if (uClean.z > 0.0) {
        float s = 0.0;
        for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) s += texelFetch(uTex, within(p + ivec2(x, y)), 0)[uWhich];
        m = mix(m, smoothstep(0.25, 0.75, s / 25.0), uClean.z);
    }
    o = vec4(clamp((m - uClean.x * 0.9) / max(1.0 - (uClean.x + uClean.y) * 0.9, 0.02), 0.0, 1.0), 0.0, 0.0, 1.0);
}
"""
    /** One direction of growing, or with a negative size shrinking, a mask by [uSize] pixels. */
    const val GROW = """$FETCH
uniform ivec2 uWay;
uniform float uSize;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float m = texelFetch(uTex, p, 0).r, r = abs(uSize);
    int n = int(ceil(r));
    for (int i = -n; i <= n; i++) {
        // The last pixel counts in part, so that the size can change smoothly.
        float v = texelFetch(uTex, within(p + uWay * i), 0).r, w = clamp(r + 1.0 - abs(float(i)), 0.0, 1.0);
        m = uSize > 0.0 ? max(m, v * w) : min(m, 1.0 - (1.0 - v) * w);
    }
    o = vec4(m, 0.0, 0.0, 1.0);
}
"""
    /** How far each pixel is from the outlines of free shapes, one in each channel and negative inside, in picture heights. */
    const val DISTANCE = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uLines;
uniform ivec4 uCount;
uniform vec4 uCrop;
uniform vec2 uSize;
uniform float uAspect;
out vec4 o;
void main() {
    vec2 p = (uCrop.xy + gl_FragCoord.xy / uSize * uCrop.zw) * vec2(uAspect, 1.0);
    vec4 all4 = vec4(1.0);
    for (int k = 0; k < 4; k++) {
        int n = uCount[k];
        if (n < 3) continue;
        float d = 1e9, side = 1.0;
        vec2 a = texelFetch(uLines, ivec2(n - 1, k), 0).rg;
        for (int i = 0; i < n; i++) {
            vec2 b = texelFetch(uLines, ivec2(i, k), 0).rg, e = a - b, w = p - b, q = w - e * clamp(dot(w, e) / max(dot(e, e), 1e-12), 0.0, 1.0);
            d = min(d, dot(q, q));
            bvec3 c = bvec3(p.y >= b.y, p.y < a.y, e.x * w.y > e.y * w.x);
            if (all(c) || all(not(c))) side = -side;
            a = b;
        }
        all4[k] = side * sqrt(d);
    }
    o = all4;
}
"""
    /** A part of a picture at a size of its own. Each pixel is the mean of nine places, because the picture may be several times larger. */
    const val CUT = """#version 300 es
precision highp float;
uniform highp sampler2D uTex;
uniform vec4 uCrop;
uniform float uSize;
out vec4 o;
void main() {
    vec4 s = vec4(0.0);
    for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) s += texture(uTex, uCrop.xy + (gl_FragCoord.xy + vec2(x, y) / 3.0) / uSize * uCrop.zw);
    o = s / 9.0;
}
"""

    // ---- Masks that follow a subject ----

    /**
     * What the mask model found, for the part of the picture in view. Its own picture is small and may cover only an area.
     * [uSteady] takes away what flickers: the middle one of three frames. With the mask come the least and the most that
     * [EDGE] may make of it: the model has the last word wherever it is sure.
     */
    const val FOUND = """#version 300 es
precision highp float;
uniform highp sampler2D uBefore, uNow, uAfter;
uniform vec4 uAreas[3], uCrop;
uniform vec2 uSize;
uniform float uDiv, uSteady, uWide, uMore;
out vec4 o;
// The model is unsure for some way on both sides of the edge, which would leave the subject grey there.
vec3 at(sampler2D t, vec4 a, vec2 p) {
    vec2 q = (p - a.xy) / a.zw;
    if (any(lessThan(q, vec2(0.0))) || any(greaterThan(q, vec2(1.0)))) return vec3(0.0);
    float sure = (texture(t, q).r * 255.0 - 128.0) / 15.875 + uMore; // from -8 to 8, and 0 at the edge
    return vec3(1.0 / (1.0 + exp(-5.0 * sure)), smoothstep(0.5, 1.5, sure), smoothstep(-uWide - 1.0, -uWide, sure));
}
void main() {
    vec2 p = uCrop.xy + gl_FragCoord.xy * uDiv / uSize * uCrop.zw;
    vec3 m = at(uNow, uAreas[1], p);
    if (uSteady > 0.0) {
        vec3 a = at(uBefore, uAreas[0], p), b = at(uAfter, uAreas[2], p);
        m = mix(m, max(min(a, b), min(max(a, b), m)), uSteady);
    }
    o = vec4(m, 1.0);
}
"""
    /**
     * For each place, how the mask follows from the picture's color around it: a guided filter (He, Sun and Tang) with all
     * three colors. Its result is drawn with [EDGE] at full size, so that the mask ends where the picture has an edge.
     */
    const val GUIDE = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex, uMask;
uniform float uSigma;
out vec4 o;
void main() {
    ivec2 c = ivec2(gl_FragCoord.xy), e = textureSize(uTex, 0) - 1;
    int r = int(ceil(uSigma * 2.0));
    vec3 mean = vec3(0.0), with = vec3(0.0), sq = vec3(0.0), cross3 = vec3(0.0);
    float m = 0.0, n = 0.0;
    // Counted from the middle one, which keeps the small differences exact.
    vec3 base = texelFetch(uTex, c, 0).rgb;
    for (int y = -r; y <= r; y++) for (int x = -r; x <= r; x++) {
        ivec2 q = clamp(c + ivec2(x, y), ivec2(0), e);
        vec3 i = texelFetch(uTex, q, 0).rgb - base;
        float p = texelFetch(uMask, q, 0).r, w = exp(-0.5 * float(x * x + y * y) / (uSigma * uSigma));
        mean += w * i; m += w * p; with += w * p * i; sq += w * i * i; cross3 += w * i * i.gbr; n += w;
    }
    mean /= n; m /= n; with = with / n - mean * m; sq = sq / n - mean * mean + 1e-4; cross3 = cross3 / n - mean * mean.gbr;
    mat3 v = mat3(sq.r, cross3.r, cross3.b, cross3.r, sq.g, cross3.g, cross3.b, cross3.g, sq.b);
    vec3 a = inverse(v) * with;
    o = vec4(a, m - dot(a, mean + base));
}
"""
    private const val LARGER = """
vec4 larger(sampler2D t, float step) {
    if (step < 1.5) return texelFetch(t, ivec2(gl_FragCoord.xy), 0);
    vec2 q = gl_FragCoord.xy / step - 0.5;
    ivec2 i = ivec2(floor(q)), e = textureSize(t, 0) - 1;
    vec2 f = q - vec2(i);
    return mix(mix(texelFetch(t, clamp(i, ivec2(0), e), 0), texelFetch(t, clamp(i + ivec2(1, 0), ivec2(0), e), 0), f.x),
        mix(texelFetch(t, clamp(i + ivec2(0, 1), ivec2(0), e), 0), texelFetch(t, clamp(i + 1, ivec2(0), e), 0), f.x), f.y);
}
"""
    const val EDGE = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex, uMask, uGuide;
uniform float uDiv, uFirst, uRefine, uCut;
out vec4 o;
$LARGER
void main() {
    vec4 a = larger(uGuide, uDiv);
    vec3 m = larger(uMask, uFirst).rgb;
    float g = dot(a.rgb, texelFetch(uTex, ivec2(gl_FragCoord.xy), 0).rgb) + a.a;
    o = vec4(mix(m.r, clamp((g - uCut) / (1.0 - 2.0 * uCut), m.g, max(m.g, m.b)), uRefine), 0.0, 0.0, 1.0);
}
"""
    /** The masks of a node's subjects side by side in one picture. */
    const val SUBJECTS = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uMask0, uMask1, uMask2, uMask3;
uniform vec4 uSteps; // how many times smaller each is, or 0 for none
out vec4 o;
$LARGER
void main() {
    o = vec4(uSteps.x > 0.0 ? larger(uMask0, uSteps.x).r : 0.0, uSteps.y > 0.0 ? larger(uMask1, uSteps.y).r : 0.0,
        uSteps.z > 0.0 ? larger(uMask2, uSteps.z).r : 0.0, uSteps.w > 0.0 ? larger(uMask3, uSteps.w).r : 0.0);
}
"""

    /** Joins the areas of up to four nodes. */
    const val AREAS = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uArea0, uArea1, uArea2, uArea3;
uniform ivec4 uHow; // -1 for none, else the order of [app.frame.color.Join]
out vec4 o;
float joined(float m, float a, int how) { return how < 0 ? m : how == 0 ? max(m, a) : how == 1 ? min(m, 1.0 - a) : min(m, a); }
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float m = uHow.x == 0 ? 0.0 : 1.0; // taking away starts from everything
    m = joined(m, texelFetch(uArea0, p, 0).a, uHow.x);
    if (uHow.y >= 0) m = joined(m, texelFetch(uArea1, p, 0).a, uHow.y);
    if (uHow.z >= 0) m = joined(m, texelFetch(uArea2, p, 0).a, uHow.z);
    if (uHow.w >= 0) m = joined(m, texelFetch(uArea3, p, 0).a, uHow.w);
    o = vec4(m);
}
"""

    /**
     * One node of the grade. [app.frame.color.GradeParams] fills the uniforms. Alpha carries where its masks let it work.
     * With [more] it has every tool; without, only those that most nodes use, which is less work for the phone.
     */
    fun node(more: Boolean): String {
        fun String.ifMore() = if (more) this else ""
        return """$HEAD$LOG$TRANSFER
uniform highp sampler2D uCurves, uKey;
uniform mat3 uLin;
uniform vec3 uLift, uGamma, uGain, uOffset;
uniform float uContrast, uPivot, uSaturation, uShadows, uHighlights;
uniform int uLayers, uMatte, uStage;
uniform bool uBalance, uHue, uOwn, uLimit, uOutside, uAreas;
uniform float uBlack, uStrength;
uniform float uAspect;
uniform vec4 uCrop;
uniform vec4 uKeyA[4], uKeyB[4], uShapeA[4], uShapeB[4], uShapeC[4], uAdjustA[4], uAdjustB[4];
${MORE.ifMore()}
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
// Brightness and colour difference. The angle of yz is the hue as a vectorscope shows it.
vec3 split(vec3 c) { float y = dot(c, LUMA); return vec3(y, (c.b - y) / 1.8556, (c.r - y) / 1.5748); }
vec3 join(vec3 s) {
    float b = s.x + s.y * 1.8556, r = s.x + s.z * 1.5748;
    return vec3(r, (s.x - LUMA.r * r - LUMA.b * b) / LUMA.g, b);
}
float hueOf(vec2 d) { return dot(d, d) < 1e-12 ? 0.0 : fract(atan(d.y, d.x) / 6.28318530718); }
vec2 turn(vec2 d, float a) { float s = sin(a * 6.28318530718), c = cos(a * 6.28318530718); return vec2(c * d.x - s * d.y, s * d.x + c * d.y); }
vec3 hueCurves(vec3 c) {
    vec3 s = split(c);
    float t = hueOf(s.yz) * 1024.0;
    int i = int(t) % 1024;
    vec3 v = mix(texelFetch(uCurves, ivec2(i, 1), 0).rgb, texelFetch(uCurves, ivec2((i + 1) % 1024, 1), 0).rgb, fract(t));
    float w = smoothstep(0.0, 0.05, length(s.yz)); // near-greys have no reliable hue
    return join(vec3(s.x + v.z * w, turn(s.yz, v.x * w) * mix(1.0, v.y, w)));
}
float band(float x, float lo, float hi, float soft) {
    float f = soft * 0.2 + 0.001;
    return smoothstep(lo - f, lo, x) * (1.0 - smoothstep(hi, hi + f, x));
}
${KEYS.ifMore()}
float key(int i, vec3 s, vec3 c) {
    float m = 1.0;
    ${"if (uKeyA[i].w > 1.5) return uKeyA[i].w > 2.5 ? tapped(i, s) : inside(i, c);".ifMore()}
    if (uKeyA[i].w > 0.5) {
        float d = abs(fract(hueOf(s.yz) - uKeyA[i].x + 0.5) - 0.5);
        m = 1.0 - smoothstep(uKeyA[i].y, uKeyA[i].y + uKeyA[i].z * 0.12 + 0.002, d);
        m *= band(length(s.yz) * 3.0, uKeyB[i].x, uKeyB[i].y, uKeyA[i].z * 0.3) * band(s.x, uKeyB[i].z, uKeyB[i].w, uKeyA[i].z);
    }
    return m;
}
float mask(int i, vec3 s, vec3 c, vec2 pic) {
    float m = ${if (more) "uShapeC[i].y > 0.5 ? cleaned(i) : key(i, s, c)" else "key(i, s, c)"};
    int shape = int(uShapeB[i].z + 0.5);
    ${"if (shape == 6) { m *= big(uSubjects, 1.0)[i]; shape = 0; }".ifMore()}
    ${"if (shape > 3) { float d = big(uShapes, 2.0)[i]; m *= 1.0 - smoothstep(-uShapeB[i].y * 0.3, uShapeC[i].x * 0.3 + 0.0015, d); shape = 0; }".ifMore()}
    if (shape > 0) {
        vec2 q = turn((pic - uShapeA[i].xy) * vec2(uAspect, 1.0), -uShapeB[i].x) / uShapeA[i].zw;
        float d = shape == 1 ? length(q) : shape == 2 ? max(abs(q.x), abs(q.y)) : q.y + 1.0;
        vec2 f = shape == 3 ? vec2(1.0) : vec2(uShapeB[i].y, uShapeC[i].x);
        m *= 1.0 - smoothstep(1.0 - f.x, 1.0 + f.y + 0.002, d);
    }
    ${SPOTS.ifMore()}
    return uShapeB[i].w > 0.5 ? 1.0 - m : m;
}
vec3 curve(vec3 c) {
    vec3 x = clamp(c, 0.0, 1.0);
    // Read and blend by hand: built-in filtering only has 8-bit weights, which is too coarse for 10-bit video.
    vec3 t = x * 1023.0;
    ivec3 i = min(ivec3(t), 1022);
    vec3 a = vec3(texelFetch(uCurves, ivec2(i.r, 0), 0).r, texelFetch(uCurves, ivec2(i.g, 0), 0).g, texelFetch(uCurves, ivec2(i.b, 0), 0).b);
    vec3 b = vec3(texelFetch(uCurves, ivec2(i.r + 1, 0), 0).r, texelFetch(uCurves, ivec2(i.g + 1, 0), 0).g, texelFetch(uCurves, ivec2(i.b + 1, 0), 0).b);
    return mix(a, b, t - vec3(i)) + c - x;
}

void main() {
    vec4 t = texture(uTex, uv());
    vec3 c = t.rgb;
    if (uStage == 2) { o = t; return; }
    ${"c = around(c);".ifMore()}
    if (uBalance) {
        vec3 l = uLin * (uOwn ? vec3(transfer(c.r, -0.1, 1.2, 0), transfer(c.g, -0.1, 1.2, 0), transfer(c.b, -0.1, 1.2, 0)) : toLinear(c));
        ${"if (uZonesOn) l = zones(l);".ifMore()}
        c = toLog(l);
        if (uOwn) c = vec3(transfer(c.r, -0.1, 1.3, 1), transfer(c.g, -0.1, 1.3, 1), transfer(c.b, -0.1, 1.3, 1));
    }
    vec3 n = (c - uBlack) / (1.0 - uBlack) * uGain;
    n += uLift * (1.0 - clamp(n, 0.0, 1.0));
    n = mix(pow(max(n, 0.0), uGamma), n, lessThan(n, vec3(0.0)));
    c = n * (1.0 - uBlack) + uBlack + uOffset;
    c = uPivot + (c - uPivot) * uContrast;
    float y = dot(c, LUMA);
    c += uShadows * 0.15 * (1.0 - smoothstep(uBlack, 0.5, y)) + uHighlights * 0.15 * smoothstep(0.4, 0.8, y);
    ${"c = wheelsAndMixer(c);".ifMore()}
    c = curve(c);
    y = dot(c, LUMA);
    c = y + (c - y) * uSaturation;
    ${"c = boosted(c);".ifMore()}
    if (uHue) c = hueCurves(c);
    ${"if (uStage != 5) c = warped(c);".ifMore()}
    if (uStage == 1 || uStage == 5) { vec3 k = split(c); o = vec4(hueOf(k.yz), length(k.yz) * 3.0, k.x, 1.0); return; }
    ${"vec4 keys = vec4(0.0);".ifMore()}
    vec2 pic = uCrop.xy + (gl_FragCoord.xy - uView.xy) * uView.zw * uCrop.zw;
    float matte = 1.0, all = uLayers > 0 ? 0.0 : 1.0;
    for (int i = 0; i < uLayers; i++) {
        vec3 k = split(c);
        ${"if (uStage == 4) keys[i] = key(i, k, c);".ifMore()}
        ${"if (uAdjustB[i].w != 0.0) continue; // only a part of another mask".ifMore()}
        float m = mask(i, k, c, pic);
        if (i == uMatte) matte = m;
        all = max(all, m);
        vec3 a = c + uAdjustA[i].x + uAdjustB[i].rgb;
        k = split(uPivot + (a - uPivot) * uAdjustA[i].y);
        c = mix(c, join(vec3(k.x, turn(k.yz, uAdjustA[i].w) * uAdjustA[i].z)), m);
    }
    ${"if (uStage == 4) { o = keys; return; }".ifMore()}
    if (uStage == 3) { o = vec4(vec3(matte), 1.0); return; }
    float use = uLimit ? all : 1.0;
    if (uAreas) { float k = texelFetch(uKey, ivec2(gl_FragCoord.xy), 0).a; use *= k; all *= k; }
    if (uOutside) { float k = 1.0 - texelFetch(uKey, ivec2(gl_FragCoord.xy), 0).a; use *= k; all *= k; }
    o = vec4(mix(t.rgb, c, use * uStrength), all);
}
""" }

    /** Look and output: S-Log3 to Rec.709 or through a LUT, then dither. */
    val OUTPUT = """$HEAD$LOG$TRANSFER$DISPLAY
uniform sampler3D uLut;
uniform highp sampler2D uMatteTex;
uniform mat3 uToLut;
uniform vec3 uLutMin, uLutMax;
uniform float uLutMix, uDither;
uniform int uLook;
uniform bool uLutOwn, uMatte;
uniform int uMaster, uRise;
uniform float uReach, uRoom;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
vec3 lut(vec3 c) {
    float n = float(textureSize(uLut, 0).x);
    vec3 x = clamp((c - uLutMin) / (uLutMax - uLutMin), 0.0, 1.0) * (n - 1.0);
    // Tetrahedral, like Resolve: keeps greys neutral and avoids the 8-bit weights of built-in filtering.
    ivec3 i = min(ivec3(x), int(n) - 2);
    vec3 f = x - vec3(i);
    ivec3 hi = f.r >= f.g ? (f.r >= f.b ? ivec3(1, 0, 0) : ivec3(0, 0, 1)) : (f.g >= f.b ? ivec3(0, 1, 0) : ivec3(0, 0, 1));
    ivec3 lo = f.r < f.g ? (f.r < f.b ? ivec3(1, 0, 0) : ivec3(0, 0, 1)) : (f.g < f.b ? ivec3(0, 1, 0) : ivec3(0, 0, 1));
    float a = max(max(f.r, f.g), f.b);
    float b = min(min(f.r, f.g), f.b);
    float m = f.r + f.g + f.b - a - b;
    return (1.0 - a) * texelFetch(uLut, i, 0).rgb + (a - m) * texelFetch(uLut, i + hi, 0).rgb
        + (m - b) * texelFetch(uLut, i + 1 - lo, 0).rgb + b * texelFetch(uLut, i + 1, 0).rgb;
}
vec3 filmic(vec3 c) {
    vec3 l = TO_709 * toLinear(min(c, 1.1)); // the camera clips below 1.0
    // Pull colours outside Rec.709 back in softly instead of clipping them.
    float peak = max(max(l.r, l.g), max(l.b, 1e-6));
    vec3 d = (peak - l) / peak;
    vec3 over = max(d - 0.8, 0.0);
    l = peak - peak * (min(d, 0.8) + over / (1.0 + over / 0.3));
    l = ${glsl(Tone.SCALE)} * pow(max(l, 0.0) / (max(l, 0.0) + ${glsl(Tone.S)}), vec3(${glsl(Tone.POWER)}));
    return pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.4));
}
float noise(vec2 p) { return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715)))); }
$HDR
const mat3 CINE_2020 = ${mat(Gamut.S_GAMUT3_CINE, Gamut.REC2020)};
const mat3 FROM_709 = ${mat(Gamut.REC709, Gamut.REC2020)};
/** See [Hdr.roll]. */
vec3 roll(vec3 e) {
    if (uReach == 0.0) return e;
    vec3 t = max(e - ${glsl(Hdr.KNEE)}, 0.0) / (uRoom - ${glsl(Hdr.KNEE)});
    float top = max(1.0, (uReach - ${glsl(Hdr.KNEE)}) / (uRoom - ${glsl(Hdr.KNEE)}));
    return min(mix(e, ${glsl(Hdr.KNEE)} + (uRoom - ${glsl(Hdr.KNEE)}) * t * (1.0 + t / (top * top)) / (1.0 + t), greaterThan(e, vec3(${glsl(Hdr.KNEE)}))), uRoom);
}
vec3 rise(vec3 c, vec3 s) {
    if (uRise == 3) return s;
    vec3 e = uRise == 2 ? unshown(FROM_709 * pow(clamp(s, 0.0, 1.0), vec3(2.4)) * ${glsl(Hdr.PAPER / 1000)}) : roll(max(CINE_2020 * toLinear(min(c, 1.1)) / ${glsl(Hdr.WHITE)}, 0.0));
    return uMaster == 1 ? toPq(1000.0 * min(shown(e), pow(uRoom, ${glsl(Hdr.GAMMA)}))) : toHlg(min(e, 1.0));
}

void main() {
    vec4 t = texture(uTex, uv());
    vec3 c = t.rgb;
    vec3 s = c;
    if (uLook == 0) s = filmic(c);
    if (uLook == 3) s = display(c);
    if (uLook == 4) s = screen(c);
    if (uLook == 2) {
        vec3 l = c;
        if (uLutOwn) {
            l = toLog(uToLut * toLinear(c));
            l = vec3(transfer(l.r, -0.1, 1.3, 1), transfer(l.g, -0.1, 1.3, 1), transfer(l.b, -0.1, 1.3, 1));
        }
        s = mix(filmic(c), lut(l), uLutMix);
    }
    if (uRise > 0) s = rise(c, s);
    if (uMatte) s = mix(vec3(dot(clamp(s, 0.0, 1.0), LUMA) * 0.35), s, texture(uMatteTex, uv()).r);
    o = vec4(clamp(s, 0.0, 1.0) + (noise(gl_FragCoord.xy) - 0.5) * uDither, 1.0);
}
"""

    /** The finished picture as a person at work wants to see it: exposure as colors, and stripes over what is too bright. Reads its picture pixel for pixel. */
    val WATCH = """#version 300 es
precision highp float;
uniform highp sampler2D uTex;
uniform int uMaster, uBands;
uniform float uZebra;
/** Where the picture is in the view, without the black around it. */
uniform vec4 uPart;
uniform vec4 uBand[${Exposure.MOST}];
out vec4 o;
$HDR
void main() {
    vec4 t = texelFetch(uTex, ivec2(gl_FragCoord.xy), 0);
    o = t;
    if (any(lessThan(gl_FragCoord.xy, uPart.xy)) || any(greaterThan(gl_FragCoord.xy, uPart.zw))) return;
    float level = uMaster == 0 ? dot(t.rgb, vec3(0.2126, 0.7152, 0.0722)) : dot(fromPq(t.rgb), LUMA_2020);
    if (uBands > 0) {
        int i = 0;
        while (i < uBands - 1 && level > uBand[i].w) i++;
        vec3 c = uBand[i].rgb;
        if (uMaster == 0) o.rgb = c.r < 0.0 ? vec3(level) : c;
        else o.rgb = toPq(c.r < 0.0 ? vec3(level) : ${mat(Gamut.REC709, Gamut.REC2020)} * pow(c, vec3(2.2)) * ${glsl(Hdr.PAPER)});
    }
    if (uZebra > 0.0 && level >= uZebra) { float k = fract((gl_FragCoord.x + gl_FragCoord.y) / 16.0) < 0.5 ? 0.0 : 1.0; o.rgb = mix(o.rgb, vec3(uMaster == 0 ? k : k * 0.58), 0.75); }
}
"""

    /** Adds every pixel to the place that a scope gives it. See [Meters]. */
    val COUNT = """#version 310 es
precision highp float;
precision highp int;
layout(local_size_x = 8, local_size_y = 8) in;
layout(std430, binding = 0) buffer Counts { uint n[]; };
uniform highp sampler2D uTex;
uniform int uMeter, uMaster;
const ivec2 SIZE = ivec2(${Meters.W}, ${Meters.H});
$HDR
const mat3 XYZ_709 = ${xyz(Gamut.REC709)};
const mat3 XYZ_2020 = ${xyz(Gamut.REC2020)};
void add(ivec2 p, int k, uint by) {
    p = clamp(p, ivec2(0), SIZE - 1);
    atomicAdd(n[((SIZE.y - 1 - p.y) * SIZE.x + p.x) * 3 + k], by);
}
void main() {
    ivec2 at = ivec2(gl_GlobalInvocationID.xy), size = textureSize(uTex, 0);
    if (at.x >= size.x || at.y >= size.y) return;
    vec3 c = clamp(texelFetch(uTex, at, 0).rgb, 0.0, 1.0);
    vec3 w = uMaster == 0 ? vec3(0.2126, 0.7152, 0.0722) : LUMA_2020;
    float y = dot(c, w);
    ivec3 level = ivec3(c * float(SIZE.y - 1) + 0.5);
    if (uMeter == 0) for (int k = 0; k < 3; k++) add(ivec2(k * (SIZE.x / 3) + at.x * (SIZE.x / 3 - 4) / size.x, level[k]), k, 4u);
    if (uMeter == 1) for (int k = 0; k < 3; k++) add(ivec2(at.x * SIZE.x / size.x, int(y * float(SIZE.y - 1) + 0.5)), k, 4u);
    if (uMeter == 2) for (int k = 0; k < 3; k++) atomicAdd(n[k * SIZE.x + int(c[k] * float(SIZE.x - 1) + 0.5)], 1u);
    // Each point shows some of its own color.
    uvec3 tint = uvec3(1.0 + 3.0 * c / max(max(c.r, c.g), max(c.b, 0.02)));
    if (uMeter == 3) {
        vec2 v = vec2(c.b - y, c.r - y) / (2.0 * (1.0 - w.br)); // from -0.5 to 0.5
        for (int k = 0; k < 3; k++) add(SIZE / 2 + ivec2(floor(v * float(SIZE.y))), k, tint[k]);
    }
    if (uMeter == 4) {
        vec3 l = uMaster == 0 ? pow(c, vec3(2.4)) : uMaster == 1 ? fromPq(c) / 1000.0 : fromHlg(c);
        vec3 x = (uMaster == 0 ? XYZ_709 : XYZ_2020) * l;
        // The color of something almost black is only noise.
        if (x.y > 0.0004) { vec2 v = x.xy / (x.x + x.y + x.z); for (int k = 0; k < 3; k++) add(ivec2(v * float(SIZE.y) / ${glsl(CIE)}) + ivec2(SIZE.y / 2, 0), k, tint[k]); }
    }
}
"""

    /** Turns the counts into the picture of a scope, and starts them again from nothing. */
    val DEVELOP = """#version 310 es
precision highp float;
precision highp int;
layout(local_size_x = 8, local_size_y = 8) in;
layout(std430, binding = 0) buffer Counts { uint n[]; };
layout(std430, binding = 1) buffer Made { uint made[]; };
uniform int uMeter;
uniform float uShare;
void main() {
    int i = int(gl_GlobalInvocationID.y) * ${Meters.W} + int(gl_GlobalInvocationID.x);
    if (uMeter == 2) { made[i] = 0u; if (i < ${Meters.W * 3}) { made[i] = n[i]; n[i] = 0u; } return; }
    // A soft knee: faint traces stay visible while dense ones do not burn out.
    vec3 v = vec3(n[i * 3], n[i * 3 + 1], n[i * 3 + 2]) * uShare * (uMeter == 0 ? 1.4 : 0.84);
    v = v / (v + 12.0);
    v = max(v, vec3((v.g + v.b) / 6.0, (v.r + v.b) / 6.0, (v.r + v.g) / 5.0));
    made[i] = packUnorm4x8(vec4(v, 1.0));
    for (int k = 0; k < 3; k++) n[i * 3 + k] = 0u;
}
"""
    /** How much of the x and y of CIE 1931 fits in the height of its scope. */
    const val CIE = 0.9
}
