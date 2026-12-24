package app.frame.gl

import app.frame.color.Display
import app.frame.color.Gamut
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
out vec4 o;
$MIXED
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 t = texelFetch(uTex, p, 0);
    vec3 b = texelFetch(uUnder, p, 0).rgb;
    o = vec4(mix(b, mixed(b, t.rgb), t.a * uOpacity), 1.0);
}
"""

    private fun mat(from: Gamut, to: Gamut) = from.to(to).gl().joinToString(prefix = "mat3(", postfix = ")") { glsl(it.toDouble()) }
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
vec3 display(vec3 c) {
    vec3 l = TO_709 * toLinear(min(c, 1.1)); // the camera clips below 1.0
    // Colours inside Rec.709 stay as they are. The few outside meet the edge softly.
    float peak = max(max(l.r, l.g), max(l.b, 1e-6));
    vec3 d = (peak - l) / peak;
    vec3 over = max(d - 0.95, 0.0);
    l = peak - peak * (min(d, 0.95) + over / (1.0 + over / 0.05));
    l = clamp(l, 0.0, ${glsl(Display.PEAK)});
    l = ${glsl(Display.A)} * l / (l + ${glsl(Display.B)});
    return mix(1.099296826809 * pow(l, vec3(0.45)) - 0.099296826809, 4.5 * l, lessThan(l, vec3(0.018053968511)));
}
"""

    /** From one color space to another: a camera's codes to the space that nodes work in, or a color space node. */
    val SPACE = """$HEAD$LOG$TRANSFER$DISPLAY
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
    if (uFrom == 2) v = toLog(uLin * toLinear(v));
    if (uTo == 1) v = vec3(into(v.r), into(v.g), into(v.b));
    if (uTo == 2) v = display(v);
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

    /** One node of the grade. [app.frame.color.GradeParams] fills the uniforms. Alpha carries where its masks let it work. */
    const val NODE = """$HEAD$LOG$TRANSFER
uniform highp sampler2D uCurves, uKey;
uniform mat3 uLin;
uniform vec3 uLift, uGamma, uGain, uOffset;
uniform float uContrast, uPivot, uSaturation, uShadows, uHighlights;
uniform int uLayers, uMatte, uStage;
uniform bool uBalance, uHue, uOwn, uLimit, uOutside;
uniform float uBlack, uStrength;
uniform float uAspect;
uniform vec4 uCrop;
uniform vec4 uKeyA[4], uKeyB[4], uShapeA[4], uShapeB[4], uAdjustA[4], uAdjustB[4];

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
float mask(int i, vec3 s, vec2 pic) {
    float m = 1.0;
    if (uKeyA[i].w > 0.5) {
        float d = abs(fract(hueOf(s.yz) - uKeyA[i].x + 0.5) - 0.5);
        m = 1.0 - smoothstep(uKeyA[i].y, uKeyA[i].y + uKeyA[i].z * 0.12 + 0.002, d);
        m *= band(length(s.yz) * 3.0, uKeyB[i].x, uKeyB[i].y, uKeyA[i].z * 0.3) * band(s.x, uKeyB[i].z, uKeyB[i].w, uKeyA[i].z);
    }
    int shape = int(uShapeB[i].z + 0.5);
    if (shape > 0) {
        vec2 q = turn((pic - uShapeA[i].xy) * vec2(uAspect, 1.0), -uShapeB[i].x) / uShapeA[i].zw;
        float d = shape == 1 ? length(q) : shape == 2 ? max(abs(q.x), abs(q.y)) : q.y + 1.0;
        float f = shape == 3 ? 1.0 : uShapeB[i].y;
        m *= 1.0 - smoothstep(1.0 - f, 1.0 + f + 0.002, d);
    }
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
    if (uBalance) {
        c = toLog(uLin * (uOwn ? vec3(transfer(c.r, -0.1, 1.2, 0), transfer(c.g, -0.1, 1.2, 0), transfer(c.b, -0.1, 1.2, 0)) : toLinear(c)));
        if (uOwn) c = vec3(transfer(c.r, -0.1, 1.3, 1), transfer(c.g, -0.1, 1.3, 1), transfer(c.b, -0.1, 1.3, 1));
    }
    vec3 n = (c - uBlack) / (1.0 - uBlack) * uGain;
    n += uLift * (1.0 - clamp(n, 0.0, 1.0));
    n = mix(pow(max(n, 0.0), uGamma), n, lessThan(n, vec3(0.0)));
    c = n * (1.0 - uBlack) + uBlack + uOffset;
    c = uPivot + (c - uPivot) * uContrast;
    float y = dot(c, LUMA);
    c += uShadows * 0.15 * (1.0 - smoothstep(uBlack, 0.5, y)) + uHighlights * 0.15 * smoothstep(0.4, 0.8, y);
    c = curve(c);
    y = dot(c, LUMA);
    c = y + (c - y) * uSaturation;
    if (uHue) c = hueCurves(c);
    if (uStage == 1) { vec3 k = split(c); o = vec4(hueOf(k.yz), length(k.yz) * 3.0, k.x, 1.0); return; }
    vec2 pic = uCrop.xy + (gl_FragCoord.xy - uView.xy) * uView.zw * uCrop.zw;
    float matte = 1.0, all = uLayers > 0 ? 0.0 : 1.0;
    for (int i = 0; i < uLayers; i++) {
        vec3 k = split(c);
        float m = mask(i, k, pic);
        if (i == uMatte) matte = m;
        all = max(all, m);
        vec3 a = c + uAdjustA[i].x + uAdjustB[i].rgb;
        k = split(uPivot + (a - uPivot) * uAdjustA[i].y);
        c = mix(c, join(vec3(k.x, turn(k.yz, uAdjustA[i].w) * uAdjustA[i].z)), m);
    }
    if (uStage == 3) { o = vec4(vec3(matte), 1.0); return; }
    float use = uLimit ? all : 1.0;
    if (uOutside) { float k = 1.0 - texelFetch(uKey, ivec2(gl_FragCoord.xy), 0).a; use *= k; all *= k; }
    o = vec4(mix(t.rgb, c, use * uStrength), all);
}
"""

    /** Look and output: S-Log3 to Rec.709 or through a LUT, then dither. */
    val OUTPUT = """$HEAD$LOG$TRANSFER$DISPLAY
uniform sampler3D uLut;
uniform highp sampler2D uMatteTex;
uniform mat3 uToLut;
uniform vec3 uLutMin, uLutMax;
uniform float uLutMix, uDither;
uniform int uLook;
uniform bool uLutOwn, uMatte;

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

void main() {
    vec4 t = texture(uTex, uv());
    vec3 c = t.rgb;
    vec3 s = c;
    if (uLook == 0) s = filmic(c);
    if (uLook == 3) s = display(c);
    if (uLook == 2) {
        vec3 l = c;
        if (uLutOwn) {
            l = toLog(uToLut * toLinear(c));
            l = vec3(transfer(l.r, -0.1, 1.3, 1), transfer(l.g, -0.1, 1.3, 1), transfer(l.b, -0.1, 1.3, 1));
        }
        s = mix(filmic(c), lut(l), uLutMix);
    }
    if (uMatte) s = mix(vec3(dot(clamp(s, 0.0, 1.0), LUMA) * 0.35), s, texture(uMatteTex, uv()).r);
    o = vec4(clamp(s, 0.0, 1.0) + (noise(gl_FragCoord.xy) - 0.5) * uDither, 1.0);
}
"""
}
