package app.frame.gl

import app.frame.color.EffectType
import app.frame.color.Knob

/** Turns the parts of an effect into shaders. Whatever they read is there under its name, as `name(place)` with places from 0 to 1. */
internal object Fx {
    private const val BASE = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
uniform vec2 uSize, uWhole;
uniform float aspect, time, seed;
uniform bool known;
out vec4 uOut;
#define pixel (1.0/uWhole)
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 split(vec3 c) { float y = luma(c); return vec3(y, (c.b - y)/1.8556, (c.r - y)/1.5748); }
vec3 join(vec3 s) { float b = s.x + s.y*1.8556, r = s.x + s.z*1.5748; return vec3(r, (s.x - 0.2126*r - 0.0722*b)/0.7152, b); }
// S-Log3, the space that effects work in, from and to light. Grey is 0.18.
float light(float v) { return v >= 171.2102946929/1023.0 ? pow(10.0, (v*1023.0 - 420.0)/261.5)*0.19 - 0.01 : (v*1023.0 - 95.0)*0.01125/(171.2102946929 - 95.0); }
float code(float v) { return v >= 0.01125 ? (420.0 + log2((v + 0.01)/0.19)*78.7193440498)/1023.0 : (v*(171.2102946929 - 95.0)/0.01125 + 95.0)/1023.0; }
vec3 light(vec3 c) { return vec3(light(c.r), light(c.g), light(c.b)); }
vec3 code(vec3 c) { return vec3(code(c.r), code(c.g), code(c.b)); }
vec2 turn(vec2 d, float a) { float s = sin(a*6.28318530718), c = cos(a*6.28318530718); return vec2(c*d.x - s*d.y, s*d.x + c*d.y); }
uint mess(uint x) { x ^= x >> 16; x *= 0x7feb352dU; x ^= x >> 15; x *= 0x846ca68bU; return x ^ (x >> 16); }
float hash(vec2 p) { return float(mess(floatBitsToUint(p.x) ^ mess(floatBitsToUint(p.y) + 0x9e3779b9U)) >> 8)/16777216.0; }
// Smooth random numbers from 0 to 1, a new one at each whole number.
float noise(vec2 p, float n) {
    vec2 i = floor(p), f = p - i; f = f*f*(3.0 - 2.0*f); i += vec2(floatBitsToUint(n) % 8191U, (floatBitsToUint(n) >> 13) % 8191U);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + 1.0), f.x), f.y);
}
"""
    private fun reads(n: String) = """
uniform sampler2D t_$n;
uniform float d_$n;
vec3 ${n}_at(ivec2 p) { return texelFetch(t_$n, clamp(p, ivec2(0), textureSize(t_$n, 0) - 1), 0).rgb; }
vec3 ${n}_near(vec2 p) { return ${n}_at(ivec2(floor(p*uWhole/d_$n))); }
vec3 $n(vec2 p) {
    vec2 q = p*uWhole/d_$n - 0.5; ivec2 i = ivec2(floor(q)); vec2 f = q - vec2(i);
    if (f.x < 0.001 && f.y < 0.001) return ${n}_at(i);
    return mix(mix(${n}_at(i), ${n}_at(i + ivec2(1, 0)), f.x), mix(${n}_at(i + ivec2(0, 1)), ${n}_at(i + ivec2(1, 1)), f.x), f.y);
}
"""

    /** The pictures that a part reads, by their names. */
    fun inputs(t: EffectType, p: EffectType.Pass): List<String> {
        val before = listOf("image") + t.parts.takeWhile { it !== p }.map { it.name } + listOfNotNull("last".takeIf { t.remember != null })
        return before.filter { Regex("\\b$it(_near)?\\s*\\(").containsMatchIn(p.code) || Regex("\\b$it(_near)?\\s*\\(").containsMatchIn(t.code) }
    }

    fun shader(t: EffectType, p: EffectType.Pass): String = BASE + t.knobs.joinToString("\n") { k -> "uniform ${when (k.kind) { Knob.Kind.COLOR -> "vec3"; Knob.Kind.POINT -> "vec2"; else -> "float" }} ${k.name};" } + "\n" + inputs(t, p).joinToString("", transform = ::reads) +
        t.code + "\nvec3 run(vec2 uv) {\n" + p.code + "\n}\nvoid main() { vec3 c = run(gl_FragCoord.xy/uSize); uOut = vec4(any(isnan(c)) || any(isinf(c)) ? vec3(0.0) : clamp(c, -100.0, 1000.0), 1.0); }\n"

    /** Lays the picture of an effect over the one it came from, where a mask lets it. The mask is in its alpha for what comes after. */
    const val PUT = """#version 300 es
precision highp float;
precision highp sampler2D;
uniform sampler2D uTex, uUnder, uArea;
uniform float uStrength;
uniform bool uMasked;
out vec4 o;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float a = uMasked ? texelFetch(uArea, p, 0).a : 1.0;
    o = vec4(mix(texelFetch(uUnder, p, 0).rgb, texelFetch(uTex, p, 0).rgb, a * uStrength), a);
}
"""
}
