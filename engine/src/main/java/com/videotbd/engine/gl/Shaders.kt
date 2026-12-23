package com.videotbd.engine.gl

/**
 * GLSL ES 3.00 sources for the compositor.
 *
 * Conventions:
 * - Layer quads use image space: a_pos (0,0) is the layer's top-left, (1,1) its bottom-right. u_mvp maps
 *   it to clip space (with the y flip), and u_texMat maps it to the source texture (crop, flip, rotation,
 *   and for decoder output the SurfaceTexture matrix).
 * - Full-screen passes use FBO textures in GL convention: v_uv (0,0) is the canvas bottom-left.
 * - Colour stays premultiplied between passes.
 */
object Shaders {
    const val FULLSCREEN_VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
out vec2 v_uv;
void main() { v_uv = a_pos; gl_Position = vec4(a_pos * 2.0 - 1.0, 0.0, 1.0); }
"""

    const val LAYER_VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
uniform mat4 u_mvp;
uniform mat4 u_texMat;
uniform mat4 u_alphaMat;
out vec2 v_uv;
out vec2 v_local;
out vec2 v_alphaUv;
void main() {
    v_local = a_pos;
    v_alphaUv = (u_alphaMat * vec4(a_pos, 0.0, 1.0)).xy;
    v_uv = (u_texMat * vec4(a_pos, 0.0, 1.0)).xy;
    gl_Position = u_mvp * vec4(a_pos, 0.0, 1.0);
}
"""

    /** Shared colour code for the layer pass (after the sampler is declared). */
    private const val LAYER_BODY = """
in vec2 v_uv;
in vec2 v_local;
in vec2 v_alphaUv;
uniform float u_opacity;
uniform vec4 u_adj1;   // brightness, contrast, saturation, exposure (-1..1, exposure in stops)
uniform vec4 u_adj2;   // temperature, tint, highlights, shadows (-1..1)
uniform vec4 u_adj3;   // vibrance, vignette, grain, fade (0..1 / -1..1)
uniform mediump sampler3D u_lut;
uniform float u_lutMix;
uniform int u_hdr;     // source: 0 SDR, 1 HLG, 2 PQ, 3 already in the working space
uniform int u_outHdr;  // 1: the working space is BT.2020 HLG signal (10-bit HDR export); 0: SDR
uniform vec4 u_key;    // key colour rgb, enabled
uniform vec4 u_keyP;   // tolerance, softness, spill, view matte
uniform int u_maskShape; // 0 none, 1 linear, 2 mirror, 3 circle, 4 rectangle, 5 heart, 6 star
uniform vec4 u_mask;   // centre x, y, width, height (layer fractions)
uniform vec4 u_maskP;  // rotation (radians), feather, invert, layer aspect (w/h)
uniform sampler2D u_alpha;
uniform int u_useAlpha;
uniform float u_time;
out vec4 o;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

float hlgToLinear(float v) { return v <= 0.5 ? v * v / 3.0 : (exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12.0; }
float pqToRel(float v) {
    float p = pow(clamp(v, 0.0, 1.0), 1.0 / 78.84375);
    return 10000.0 * pow(max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p), 1.0 / 0.1593017578125) / 203.0;
}
float rollOff(float x, float peak) {
    if (x <= 0.75) return x;
    float e = (x - 0.75) / 0.25;
    float w = max(1.0, (peak - 0.75) / 0.25);
    return 0.75 + 0.25 * min(e * (1.0 + e / (w * w)) / (1.0 + e), 1.0);
}
// The desktop HdrToSdr.cpp conversion: HLG/PQ BT.2020 to BT.709 with a soft highlight roll-off.
vec3 hdrToSdr(vec3 c, int kind) {
    vec3 l;
    float peak;
    if (kind == 1) {
        l = vec3(hlgToLinear(c.r), hlgToLinear(c.g), hlgToLinear(c.b));
        float ys = clamp(dot(l, vec3(0.2627, 0.6780, 0.0593)), 0.0, 1.0);
        l *= pow(max(ys, 1e-6), 0.2) * 1000.0 / 203.0;
        peak = 1000.0 / 203.0;
    } else {
        l = vec3(pqToRel(c.r), pqToRel(c.g), pqToRel(c.b));
        peak = 1000.0 / 203.0;
    }
    mat3 m = mat3(1.6605, -0.1246, -0.0182, -0.5876, 1.1329, -0.1006, -0.0728, -0.0083, 1.1187);
    vec3 d = 0.9 * max(m * l, 0.0);
    float b = max(d.r, max(d.g, d.b));
    if (b > 0.75) d *= rollOff(b, peak * 0.9) / b;
    return pow(clamp(d, 0.0, 1.0), vec3(1.0 / 2.4));
}

// The desktop keyer (Keyer.cpp): how much a colour looks like the screen, along the key's chroma direction.
float hlgOetf(float e) { return e <= 1.0 / 12.0 ? sqrt(3.0 * e) : 0.17883277 * log(12.0 * e - 0.28466892) + 0.55991073; }
// SDR (BT.709) into the HLG working space at the BT.2408 level: SDR white -> 75 % HLG signal.
vec3 sdrToHlg(vec3 c) {
    vec3 lin = pow(clamp(c, 0.0, 1.0), vec3(2.4));
    mat3 m709to2020 = mat3(0.6274, 0.0691, 0.0164, 0.3293, 0.9195, 0.0880, 0.0433, 0.0114, 0.8956);
    vec3 scene = max(m709to2020 * lin, 0.0) * 0.2647;
    return vec3(hlgOetf(scene.r), hlgOetf(scene.g), hlgOetf(scene.b));
}
// PQ into HLG (BT.2100 transcoding, 1000 nit HLG display): display light -> inverse OOTF -> HLG OETF.
vec3 pqToHlg(vec3 c) {
    vec3 rel = vec3(pqToRel(c.r), pqToRel(c.g), pqToRel(c.b)) * 203.0 / 1000.0;
    vec3 scene = pow(clamp(rel, 0.0, 1.0), vec3(1.0 / 1.2));
    return vec3(hlgOetf(scene.r), hlgOetf(scene.g), hlgOetf(scene.b));
}
vec3 toWorking(vec3 c, int kind) {
    if (u_outHdr == 1) {
        if (kind == 0) return sdrToHlg(c);
        if (kind == 2) return pqToHlg(c);
        return c; // HLG, or already HLG
    }
    if (kind == 1 || kind == 2) return hdrToSdr(c, kind);
    return c;
}

vec2 chromaOf(vec3 c) { float y = dot(c, LUMA); return vec2((c.b - y) / 1.8556, (c.r - y) / 1.5748); }
vec4 chromaKey(vec4 c) {
    vec2 kc = chromaOf(u_key.rgb);
    float strength = length(kc);
    if (strength < 1e-4) return c;
    vec2 k = kc / strength;
    float kl = max(0.02, dot(u_key.rgb, LUMA));
    float luma = dot(c.rgb, LUMA);
    vec2 ch = chromaOf(c.rgb);
    float scale = kl / max(luma, 0.35 * kl);
    float along = dot(ch, k) * scale;
    float across = abs(-ch.x * k.y + ch.y * k.x) * scale;
    float screenness = (along - across) / strength;
    float full = 1.0 - u_keyP.x;
    float none = full - max(0.001, u_keyP.y);
    float alpha = (1.0 - smoothstep(none, full, screenness)) * c.a;
    if (u_keyP.w > 0.5) return vec4(vec3(alpha), 1.0);
    // Spill: take the key's colour out, keeping the brightness.
    float a2 = dot(ch, k);
    if (u_keyP.z > 0.0 && a2 > 0.0) {
        ch -= u_keyP.z * a2 * k;
        float r = luma + 1.5748 * ch.y;
        float b = luma + 1.8556 * ch.x;
        float g = (luma - 0.2126 * r - 0.0722 * b) / 0.7152;
        c.rgb = clamp(vec3(r, g, b), 0.0, 1.0);
    }
    return vec4(c.rgb, alpha);
}

float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }

vec3 adjust(vec3 c) {
    c *= exp2(u_adj1.w);
    float lum = dot(c, LUMA);
    c += (1.0 - smoothstep(0.0, 0.55, lum)) * u_adj2.w * 0.35;
    c += smoothstep(0.45, 1.0, lum) * u_adj2.z * 0.35;
    c += u_adj1.x * 0.3;
    c = (c - 0.5) * (1.0 + u_adj1.y) + 0.5;
    c.r += u_adj2.x * 0.1;
    c.b -= u_adj2.x * 0.1;
    c.g -= u_adj2.y * 0.1;
    float g = dot(c, LUMA);
    c = mix(vec3(g), c, 1.0 + u_adj1.z);
    float sat = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    c = mix(vec3(g), c, 1.0 + u_adj3.x * (1.0 - clamp(sat, 0.0, 1.0)));
    c = mix(c, vec3(0.5) + (c - 0.5) * 0.85 + 0.06, u_adj3.w); // fade (lifted blacks)
    float d = distance(v_local, vec2(0.5)) * 1.414;
    c *= 1.0 - u_adj3.y * smoothstep(0.35, 1.0, d);
    c += (hash(v_local * 1000.0 + fract(u_time)) - 0.5) * u_adj3.z * 0.15;
    return clamp(c, 0.0, 1.0);
}

vec3 applyLut(vec3 c) {
    if (u_lutMix <= 0.0) return c;
    vec3 l = texture(u_lut, c * (32.0 / 33.0) + 0.5 / 33.0).rgb;
    return mix(c, l, u_lutMix);
}

float sdStar(vec2 p, float r) {
    // Five-pointed star (Inigo Quilez).
    const vec2 k1 = vec2(0.809016994375, -0.587785252292);
    const vec2 k2 = vec2(-k1.x, k1.y);
    p.x = abs(p.x);
    p -= 2.0 * max(dot(k1, p), 0.0) * k1;
    p -= 2.0 * max(dot(k2, p), 0.0) * k2;
    p.x = abs(p.x);
    p.y -= r;
    vec2 ba = 0.4 * vec2(-k1.y, k1.x) - vec2(0, 1);
    float h = clamp(dot(p, ba) / dot(ba, ba), 0.0, r);
    return length(p - ba * h) * sign(p.y * ba.x - p.x * ba.y);
}
float sdHeart(vec2 p) {
    p.x = abs(p.x);
    p.y = -p.y + 0.5;
    if (p.y + p.x > 1.0) return sqrt(dot(p - vec2(0.25, 0.75), p - vec2(0.25, 0.75))) - sqrt(2.0) / 4.0;
    return sqrt(min(dot(p - vec2(0.0, 1.0), p - vec2(0.0, 1.0)), dot(p - 0.5 * max(p.x + p.y, 0.0), p - 0.5 * max(p.x + p.y, 0.0)))) * sign(p.x - p.y);
}
float maskAlpha() {
    if (u_maskShape == 0) return 1.0;
    vec2 p = v_local - u_mask.xy;
    p.x *= u_maskP.w;
    float cs = cos(-u_maskP.x), sn = sin(-u_maskP.x);
    p = vec2(cs * p.x - sn * p.y, sn * p.x + cs * p.y);
    float f = max(u_maskP.y, 0.001);
    float d;
    vec2 s = vec2(u_mask.z * u_maskP.w, u_mask.w) * 0.5;
    if (u_maskShape == 1) d = p.y;
    else if (u_maskShape == 2) d = abs(p.y) - s.y;
    else if (u_maskShape == 3) d = (length(p / max(s, vec2(1e-4))) - 1.0) * min(s.x, s.y);
    else if (u_maskShape == 4) { vec2 q = abs(p) - s; d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0); }
    else if (u_maskShape == 5) d = sdHeart(p / max(s.x, 1e-4) * 0.6 + vec2(0.0, 0.0)) * s.x / 0.6;
    else d = sdStar(p / max(s.x, 1e-4), 0.9) * s.x;
    float a = 1.0 - smoothstep(-f * 0.5, f * 0.5, d);
    return u_maskP.z > 0.5 ? 1.0 - a : a;
}

void main() {
    vec4 c = sampleSrc(v_uv);
    if (c.a > 0.0) c.rgb /= c.a;
    c.rgb = toWorking(c.rgb, u_hdr);
    if (u_key.a > 0.5) {
        c = chromaKey(c);
        if (u_keyP.w > 0.5) { o = c; return; }
    }
    c.rgb = applyLut(adjust(c.rgb));
    float a = c.a * maskAlpha() * u_opacity;
    if (u_useAlpha == 1) a *= texture(u_alpha, clamp(v_alphaUv, 0.0, 1.0)).r;
    o = vec4(c.rgb * a, a);
}
"""

    const val LAYER_FS_OES = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES u_tex;
vec4 sampleSrc(vec2 uv) { return vec4(texture(u_tex, uv).rgb, 1.0); }
$LAYER_BODY"""

    /** HDR video read as raw 10-bit YUV (GL_EXT_YUV_target), so no driver tone-mapping: BT.2020 limited range to RGB signal. */
    const val LAYER_FS_Y2Y = """#version 300 es
#extension GL_EXT_YUV_target : require
precision highp float;
uniform __samplerExternal2DY2YEXT u_tex;
vec4 sampleSrc(vec2 uv) {
    vec3 yuv = texture(u_tex, uv).xyz;
    const mat3 m = mat3(1.1689, 1.1689, 1.1689, 0.0, -0.1881, 2.1502, 1.6853, -0.6530, 0.0);
    return vec4(clamp(m * (yuv - vec3(0.0625, 0.5, 0.5)), 0.0, 1.0), 1.0);
}
$LAYER_BODY"""

    const val LAYER_FS_2D = """#version 300 es
precision highp float;
uniform sampler2D u_tex;
vec4 sampleSrc(vec2 uv) { return texture(u_tex, uv); }
$LAYER_BODY"""

    /** Effects in canvas space on a layer FBO. Ids match EffectCatalog. */
    const val EFFECT_FS = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_tex;
uniform int u_fx;
uniform vec4 u_p;      // intensity, speed, a, b
uniform float u_time;  // seconds since the clip started
uniform vec2 u_texel;  // 1 / size
out vec4 o;
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
vec4 t(vec2 uv) { return texture(u_tex, uv); }
vec4 blur(vec2 uv, float r) {
    vec4 s = vec4(0.0);
    float w = 0.0;
    for (int x = -3; x <= 3; x++) for (int y = -3; y <= 3; y++) {
        float k = exp(-float(x * x + y * y) / 8.0);
        s += t(uv + vec2(x, y) * u_texel * r) * k;
        w += k;
    }
    return s / w;
}
vec3 hue(vec3 c, float h) {
    const vec3 k = vec3(0.57735);
    float cs = cos(h);
    return c * cs + cross(k, c) * sin(h) + k * dot(k, c) * (1.0 - cs);
}
void main() {
    vec2 uv = v_uv;
    float k = u_p.x;
    float tm = u_time * max(u_p.y, 0.01);
    vec4 c;
    if (u_fx == 1) { c = blur(uv, 1.0 + k * 6.0); }                                         // blur
    else if (u_fx == 2) {                                                                  // glitch
        float band = floor(uv.y * 24.0);
        float n = hash(vec2(band, floor(tm * 12.0)));
        float shift = (n > 0.8 ? (n - 0.8) * 5.0 : 0.0) * 0.08 * k;
        c = vec4(t(uv + vec2(shift + 0.01 * k, 0)).r, t(uv + vec2(shift, 0)).g, t(uv + vec2(shift - 0.01 * k, 0)).b, t(uv + vec2(shift, 0)).a);
    }
    else if (u_fx == 3) { float d = 0.012 * k; c = vec4(t(uv + vec2(d, 0)).r, t(uv).g, t(uv - vec2(d, 0)).b, t(uv).a); } // rgb split
    else if (u_fx == 4) { float px = mix(1.0, 48.0, k); vec2 s = u_texel * px; c = t((floor(uv / s) + 0.5) * s); } // pixelate
    else if (u_fx == 5) {                                                                  // vhs
        float wob = sin(uv.y * 200.0 + tm * 10.0) * 0.0015 * k + (hash(vec2(floor(uv.y * 240.0), floor(tm * 30.0))) - 0.5) * 0.004 * k;
        c = vec4(t(uv + vec2(wob + 0.004 * k, 0)).r, t(uv + vec2(wob, 0)).g, t(uv + vec2(wob - 0.004 * k, 0)).b, t(uv).a);
        c.rgb *= 0.92 + 0.08 * sin(uv.y * 800.0);
        c.rgb += (hash(uv * 500.0 + tm) - 0.5) * 0.08 * k;
    }
    else if (u_fx == 6) { vec2 off = vec2(hash(vec2(floor(tm * 20.0), 1.0)), hash(vec2(floor(tm * 20.0), 2.0))) - 0.5; c = t(uv + off * 0.04 * k); } // shake
    else if (u_fx == 7) { float z = 1.0 + 0.08 * k * (0.5 + 0.5 * sin(tm * 6.2831)); c = t((uv - 0.5) / z + 0.5); } // zoom pulse
    else if (u_fx == 8) { c = t(uv); c.rgb = mix(c.rgb, c.a - c.rgb, k); }                  // invert
    else if (u_fx == 9) { c = t(uv); c.rgb = mix(c.rgb, vec3(dot(c.rgb, LUMA)), k); }       // black & white
    else if (u_fx == 10) { c = t(uv); float g = dot(c.rgb, LUMA); c.rgb = mix(c.rgb, vec3(g * 1.07, g * 0.74, g * 0.43) * c.a, k); } // sepia
    else if (u_fx == 11) { c = t(vec2(uv.x > 0.5 ? 1.0 - uv.x : uv.x, uv.y)); }            // mirror horizontal
    else if (u_fx == 12) { c = t(vec2(uv.x, uv.y > 0.5 ? 1.0 - uv.y : uv.y)); }            // mirror vertical
    else if (u_fx == 13) { vec2 p = abs(uv - 0.5); float a = atan(p.y, p.x); float r = length(p); a = abs(mod(a + tm * 0.2, 1.0472) - 0.5236); c = t(0.5 + r * vec2(cos(a), sin(a))); } // kaleidoscope
    else if (u_fx == 14) { vec2 p = uv - 0.5; float r = length(p); c = t(0.5 + p * (1.0 - k * 0.5 * (1.0 - r * r * 2.0))); } // fisheye
    else if (u_fx == 15) { vec2 p = uv - 0.5; float r = length(p); float a = k * 4.0 * max(0.0, 0.5 - r); float cs = cos(a), sn = sin(a); c = t(0.5 + vec2(cs * p.x - sn * p.y, sn * p.x + cs * p.y)); } // swirl
    else if (u_fx == 16) { c = t(uv); float n = mix(16.0, 3.0, k); c.rgb = floor(c.rgb * n + 0.5) / n; } // posterize
    else if (u_fx == 17 || u_fx == 18) {                                                  // edges, neon
        float gx = 0.0, gy = 0.0;
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
            float l = dot(t(uv + vec2(i, j) * u_texel * 1.5).rgb, LUMA);
            gx += l * float(i) * (j == 0 ? 2.0 : 1.0);
            gy += l * float(j) * (i == 0 ? 2.0 : 1.0);
        }
        float e = clamp(length(vec2(gx, gy)) * 2.0, 0.0, 1.0);
        c = t(uv);
        if (u_fx == 17) c.rgb = mix(c.rgb, vec3(e) * c.a, k);
        else c.rgb = mix(c.rgb, hue(vec3(0.1, 0.9, 1.0), tm) * e * 1.5 * c.a + c.rgb * 0.2, k);
    }
    else if (u_fx == 19) { vec2 s = u_texel * mix(6.0, 18.0, k); vec2 cell = (floor(uv / s) + 0.5) * s; c = t(cell); float r = (1.0 - dot(c.rgb, LUMA)) * 0.7; float d = length((uv - cell) / s); c.rgb = vec3(d < r ? 0.0 : 1.0) * c.a; } // halftone
    else if (u_fx == 20) {                                                                 // old film
        c = t(uv + vec2(0.0, (hash(vec2(floor(tm * 24.0), 3.0)) - 0.5) * 0.004 * k));
        float g = dot(c.rgb, LUMA);
        c.rgb = mix(c.rgb, vec3(g * 1.05, g, g * 0.85) * c.a, k);
        if (hash(vec2(floor(uv.x * 300.0), floor(tm * 24.0))) > 0.997) c.rgb *= 0.6;
        c.rgb *= 1.0 - 0.5 * k * smoothstep(0.4, 0.9, distance(uv, vec2(0.5)) * 1.4);
        c.rgb += (hash(uv * 900.0 + tm) - 0.5) * 0.12 * k;
    }
    else if (u_fx == 21) { c = t(uv); float f = pow(max(0.0, sin(tm * 6.2831)), 8.0) * k; c.rgb = mix(c.rgb, vec3(c.a), f); } // flash
    else if (u_fx == 22) { c = t(uv); c.rgb *= step(0.5, fract(tm * 4.0)) * k + (1.0 - k); } // strobe
    else if (u_fx == 23) { c = t(uv); c.rgb = mix(c.rgb, hue(c.rgb, tm * 3.0), k); }         // rainbow
    else if (u_fx == 24) { c = t(uv); float g = dot(c.rgb, LUMA); c.rgb = mix(c.rgb, mix(vec3(0.1, 0.0, 0.35), vec3(1.0, 0.55, 0.3), g) * c.a, k); } // duotone
    else if (u_fx == 25) { vec2 d = (uv - 0.5) * 0.02 * k; c = vec4(t(uv + d).r, t(uv).g, t(uv - d).b, t(uv).a); } // chromatic aberration
    else if (u_fx == 26) { c = t(uv); float l = smoothstep(0.9, 0.0, distance(uv, vec2(0.15 + 0.1 * sin(tm), 0.85))); c.rgb += vec3(1.0, 0.45, 0.15) * l * 0.6 * k * c.a; } // light leak
    else if (u_fx == 27) { vec4 b = blur(uv, 1.5); c = t(uv); c.rgb += (c.rgb - b.rgb) * k * 2.0; } // sharpen
    else if (u_fx == 28) { c = t(uv); vec4 b = blur(uv, 4.0); c.rgb = mix(c.rgb, max(c.rgb, b.rgb) * 1.1, k * 0.7); } // dreamy glow
    else if (u_fx == 29) { c = t(uv); float bar = 0.5 * (1.0 - 1.0 / mix(1.0, 2.39 / 1.78, k)); if (uv.y < bar || uv.y > 1.0 - bar) c = vec4(0.0, 0.0, 0.0, 1.0); } // cinematic bars
    else if (u_fx == 30) { c = t(uv); c.rgb *= 1.0 - k * 0.35 * (0.5 + 0.5 * sin(uv.y / u_texel.y * 3.14159)); } // scanlines
    else if (u_fx == 31) { c = t(uv); float g = dot(c.rgb, LUMA); c.rgb = mix(c.rgb, vec3(step(0.5 + 0.1 * sin(tm), g)) * c.a, k); } // threshold
    else { c = t(uv); }
    o = c;
}
"""

    /** Blend a premultiplied layer onto the base. Modes match core BlendMode ordinal. */
    const val BLEND_FS = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_base;
uniform sampler2D u_layer;
uniform int u_mode;
uniform float u_opacity;
out vec4 o;
vec3 softLight(vec3 b, vec3 s) { return mix(2.0 * b * s + b * b * (1.0 - 2.0 * s), sqrt(b) * (2.0 * s - 1.0) + 2.0 * b * (1.0 - s), step(0.5, s)); }
void main() {
    vec4 b = texture(u_base, v_uv);
    vec4 l = texture(u_layer, v_uv) * u_opacity;
    if (l.a <= 0.0) { o = b; return; }
    vec3 bc = b.a > 0.0 ? b.rgb / b.a : vec3(0.0);
    vec3 lc = l.rgb / l.a;
    vec3 m;
    if (u_mode == 1) m = bc * lc;
    else if (u_mode == 2) m = 1.0 - (1.0 - bc) * (1.0 - lc);
    else if (u_mode == 3) m = mix(2.0 * bc * lc, 1.0 - 2.0 * (1.0 - bc) * (1.0 - lc), step(0.5, bc));
    else if (u_mode == 4) m = min(bc + lc, 1.0);
    else if (u_mode == 5) m = min(bc, lc);
    else if (u_mode == 6) m = max(bc, lc);
    else if (u_mode == 7) m = softLight(bc, lc);
    else if (u_mode == 8) m = abs(bc - lc);
    else m = lc;
    // Where the base is transparent the layer shows as is.
    vec3 mixed = mix(lc, m, b.a);
    o = vec4(mixed * l.a + b.rgb * (1.0 - l.a), l.a + b.a * (1.0 - l.a));
}
"""

    /** Transitions between two premultiplied canvas images. Ids match TransitionCatalog. */
    const val TRANSITION_FS = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_a;
uniform sampler2D u_b;
uniform int u_type;
uniform float u_p;     // progress 0..1
uniform vec2 u_aspect; // (w/h, 1)
out vec4 o;
float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
vec4 a(vec2 uv) { return texture(u_a, uv); }
vec4 b(vec2 uv) { return texture(u_b, uv); }
vec4 inside(vec4 c, vec2 uv) { return (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) ? vec4(0.0) : c; }
vec4 blur(sampler2D s, vec2 uv, float r) {
    vec4 acc = vec4(0.0); float w = 0.0;
    for (int x = -3; x <= 3; x++) for (int y = -3; y <= 3; y++) { float k = exp(-float(x * x + y * y) / 8.0); acc += texture(s, uv + vec2(x, y) * r) * k; w += k; }
    return acc / w;
}
void main() {
    vec2 uv = v_uv;
    float p = u_p;
    float e = p * p * (3.0 - 2.0 * p);
    vec4 c;
    if (u_type == 0) c = mix(a(uv), b(uv), e);                                                     // dissolve
    else if (u_type == 1) c = p < 0.5 ? mix(a(uv), vec4(0, 0, 0, 1), p * 2.0) : mix(vec4(0, 0, 0, 1), b(uv), p * 2.0 - 1.0); // dip to black
    else if (u_type == 2) c = p < 0.5 ? mix(a(uv), vec4(1), p * 2.0) : mix(vec4(1), b(uv), p * 2.0 - 1.0); // dip to white
    else if (u_type == 3) c = uv.x < e ? b(uv) : a(uv);                                             // wipe left
    else if (u_type == 4) c = uv.x > 1.0 - e ? b(uv) : a(uv);                                       // wipe right
    else if (u_type == 5) c = uv.y > 1.0 - e ? b(uv) : a(uv);                                       // wipe down
    else if (u_type == 6) c = uv.y < e ? b(uv) : a(uv);                                             // wipe up
    else if (u_type == 7) { vec2 o2 = vec2(e, 0); c = uv.x < e ? b(uv + vec2(1.0 - e, 0)) : a(uv); } // slide left (B slides in from the left)
    else if (u_type == 8) { c = uv.x > 1.0 - e ? b(uv - vec2(1.0 - e, 0)) : a(uv); }                 // slide right
    else if (u_type == 9) { c = uv.x < 1.0 - e ? a(uv + vec2(e, 0)) : b(uv - vec2(1.0 - e, 0)); }   // push left
    else if (u_type == 10) { c = uv.x > e ? a(uv - vec2(e, 0)) : b(uv + vec2(1.0 - e, 0)); }        // push right
    else if (u_type == 11) { c = uv.y > e ? a(uv - vec2(0, e)) : b(uv + vec2(0, 1.0 - e)); }        // push up
    else if (u_type == 12) { c = uv.y < 1.0 - e ? a(uv + vec2(0, e)) : b(uv - vec2(0, 1.0 - e)); }  // push down
    else if (u_type == 13) { float z = 1.0 + e * 1.5; vec4 ca = a((uv - 0.5) / z + 0.5); c = mix(ca, b(uv), smoothstep(0.4, 1.0, p)); } // zoom in
    else if (u_type == 14) { float z = 2.5 - e * 1.5; vec4 cb = b((uv - 0.5) / z + 0.5); c = mix(a(uv), cb, smoothstep(0.0, 0.6, p)); } // zoom out
    else if (u_type == 15) {                                                                         // spin
        vec2 q = (uv - 0.5) * u_aspect;
        float ang = (p < 0.5 ? p : p - 1.0) * 6.2831 * 0.5;
        float cs = cos(ang), sn = sin(ang);
        q = vec2(cs * q.x - sn * q.y, sn * q.x + cs * q.y) / u_aspect + 0.5;
        float z = 1.0 + sin(p * 3.14159) * 0.6;
        q = (q - 0.5) / z + 0.5;
        c = p < 0.5 ? inside(a(q), q) : inside(b(q), q);
    }
    else if (u_type == 16) { float r = length((uv - 0.5) * u_aspect) / length(0.5 * u_aspect); c = r < e ? b(uv) : a(uv); } // circle open
    else if (u_type == 17) { float r = length((uv - 0.5) * u_aspect) / length(0.5 * u_aspect); c = r > 1.0 - e ? b(uv) : a(uv); } // circle close
    else if (u_type == 18) { float s = sin(p * 3.14159) * 0.02; vec4 ca = blur(u_a, uv, s); vec4 cb = blur(u_b, uv, s); c = mix(ca, cb, e); } // blur
    else if (u_type == 19) {                                                                         // glitch
        float band = floor(uv.y * 20.0);
        float n = hash(vec2(band, floor(p * 30.0)));
        float sh = (n - 0.5) * 0.2 * sin(p * 3.14159);
        vec2 q = uv + vec2(sh, 0);
        vec4 ca = vec4(a(q + vec2(0.01, 0)).r, a(q).g, a(q - vec2(0.01, 0)).b, a(q).a);
        vec4 cb = vec4(b(q + vec2(0.01, 0)).r, b(q).g, b(q - vec2(0.01, 0)).b, b(q).a);
        c = p < 0.5 ? ca : cb;
    }
    else if (u_type == 20) { float px = max(1.0, sin(p * 3.14159) * 60.0); vec2 s = vec2(px / 1080.0) * vec2(1.0, u_aspect.x); vec2 q = (floor(uv / s) + 0.5) * s; c = mix(a(q), b(q), step(0.5, p)); } // pixelize
    else if (u_type == 21) { float f = 1.0 - abs(p * 2.0 - 1.0); c = mix(mix(a(uv), b(uv), step(0.5, p)), vec4(1), f * f); } // flash
    else if (u_type == 22) { float ang = atan(uv.x - 0.5, uv.y - 0.5) / 6.2831 + 0.5; c = ang < e ? b(uv) : a(uv); } // clock
    else if (u_type == 23) { c = fract(uv.x * 8.0) < e ? b(uv) : a(uv); }                             // blinds
    else if (u_type == 24) { vec2 cell = floor(uv * vec2(8.0 * u_aspect.x, 8.0)); c = hash(cell) < e ? b(uv) : a(uv); } // random blocks
    else if (u_type == 25) { vec2 q = uv; q.y += sin(uv.x * 12.0 + p * 10.0) * 0.03 * sin(p * 3.14159); c = mix(a(q), b(q), e); } // wave
    else c = mix(a(uv), b(uv), e);
    o = c;
}
"""

    const val COPY_FS = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_tex;
out vec4 o;
void main() { o = texture(u_tex, v_uv); }
"""

    /** Final output: un-premultiply onto black (encoder and screen are opaque). */
    const val OUTPUT_FS = """#version 300 es
precision highp float;
in vec2 v_uv;
uniform sampler2D u_tex;
out vec4 o;
void main() { vec4 c = texture(u_tex, v_uv); o = vec4(c.rgb + (1.0 - c.a) * 0.0, 1.0); }
"""
}
