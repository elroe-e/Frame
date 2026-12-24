package app.frame.gl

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
vec4 code(vec3 yuv) { return vec4(uYuv * (yuv - uYuvOffset) + uYuvAdd, 1.0); }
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
out vec4 o;
$YUV
vec2 chroma(ivec2 p) {
    p = clamp(p, ivec2(0), textureSize(uU, 0) - 1);
    return vec2(float(texelFetch(uU, p, 0).r), float(texelFetch(uV, p, 0).r));
}
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec2 c = vec2(p) / vec2(uSub);
    if (uSub.y == 2) c.y -= 0.25;
    vec2 f = fract(c);
    ivec2 i = ivec2(floor(c));
    vec2 uv = mix(mix(chroma(i), chroma(i + ivec2(1, 0)), f.x),
                  mix(chroma(i + ivec2(0, 1)), chroma(i + ivec2(1, 1)), f.x), f.y);
    o = code(vec3(float(texelFetch(uY, p, 0).r), uv) * uScale);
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
$UV
void main() { o = vec4(texture(uTex, uv()).rgb, 1.0); }
"""

    private fun mat(from: Gamut, to: Gamut) = from.to(to).gl().joinToString(prefix = "mat3(", postfix = ")") { glsl(it.toDouble()) }
    private fun glsl(d: Double) = "%.9f".format(java.util.Locale.ROOT, d)

    /** The grade. Works in S-Log3 / S-Gamut3.Cine; [app.frame.color.GradeParams] fills the uniforms. */
    val GRADE = """#version 300 es
precision highp float;
precision highp sampler3D;
uniform sampler2D uTex;
uniform highp sampler2D uCurves;
uniform sampler3D uLut;
uniform mat3 uLin;
uniform vec3 uLift, uGamma, uGain, uOffset, uLutMin, uLutMax;
uniform vec2 uCode;
uniform float uContrast, uPivot, uSaturation, uShadows, uHighlights, uLutMix, uDither;
uniform int uLook;
out vec4 o;
$UV

const float BLACK = 95.0 / 1023.0;
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
const mat3 TO_709 = ${mat(Gamut.S_GAMUT3_CINE, Gamut.REC709)};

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
vec3 curve(vec3 c) {
    vec3 x = clamp(c, 0.0, 1.0);
    // Read and blend by hand: built-in filtering only has 8-bit weights, which is too coarse for 10-bit video.
    vec3 t = x * 1023.0;
    ivec3 i = min(ivec3(t), 1022);
    vec3 a = vec3(texelFetch(uCurves, ivec2(i.r, 0), 0).r, texelFetch(uCurves, ivec2(i.g, 0), 0).g, texelFetch(uCurves, ivec2(i.b, 0), 0).b);
    vec3 b = vec3(texelFetch(uCurves, ivec2(i.r + 1, 0), 0).r, texelFetch(uCurves, ivec2(i.g + 1, 0), 0).g, texelFetch(uCurves, ivec2(i.b + 1, 0), 0).b);
    return mix(a, b, t - vec3(i)) + c - x;
}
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
vec3 rec709(vec3 c) {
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
    vec3 c = toLog(uLin * toLinear(texture(uTex, uv()).rgb * uCode.x + uCode.y));
    vec3 n = (c - BLACK) / (1.0 - BLACK) * uGain;
    n += uLift * (1.0 - clamp(n, 0.0, 1.0));
    n = mix(pow(max(n, 0.0), uGamma), n, lessThan(n, vec3(0.0)));
    c = n * (1.0 - BLACK) + BLACK + uOffset;
    c = uPivot + (c - uPivot) * uContrast;
    float y = dot(c, LUMA);
    c += uShadows * 0.15 * (1.0 - smoothstep(BLACK, 0.5, y)) + uHighlights * 0.15 * smoothstep(0.4, 0.8, y);
    c = curve(c);
    y = dot(c, LUMA);
    c = y + (c - y) * uSaturation;
    vec3 s = uLook == 0 ? rec709(c) : uLook == 2 ? mix(rec709(c), lut(c), uLutMix) : c;
    o = vec4(clamp(s, 0.0, 1.0) + (noise(gl_FragCoord.xy) - 0.5) * uDither, 1.0);
}
"""
}
