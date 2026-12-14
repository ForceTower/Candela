package dev.forcetower.candela.player.dovi.gl

/**
 * GLSL for Dolby Vision profile 5 reconstruction. Mirrors [dev.forcetower.candela.dovi.DoviReshaper]
 * (itself following libplacebo): pivot-clamped polynomial / MMR reshaping per component,
 * IPT -> LMS' (nonlinear matrix + offsets), PQ -> linear, LMS -> BT.2020 RGB, back to PQ.
 *
 * The base layer is sampled with GL_EXT_YUV_target so the driver hands over the raw
 * (non colour converted) YCbCr values.
 */
internal object DoviShaders {
    const val VERTEX = """#version 300 es
in vec4 aPosition;
in vec4 aTexCoord;
uniform mat4 uTexTransform;
out vec2 vTexCoord;
void main() {
    gl_Position = aPosition;
    vTexCoord = (uTexTransform * aTexCoord).xy;
}
"""

    /** Uniform block layout shared with [DoviGlRenderer.uploadParams] (std140, vec4 slots). */
    const val SLOT_PIVOT_LO = 0
    const val SLOT_PIVOT_HI = 1
    const val SLOT_PIVOTS = 2 // 3 components x 2 vec4 (7 interior pivots, padded)
    const val SLOT_COEFFS = 8 // 3 components x 8 pieces
    const val SLOT_MMR = 32 // 3 components x 48 (8 pieces x 3 orders x 2)
    const val SLOT_NONLINEAR = 176 // 3 rows
    const val SLOT_OFFSET = 179
    const val SLOT_LMS = 180 // 3 rows
    const val SLOT_MISC = 183 // x: code scale, y: SDR output, z: SDR white (nits), w: source peak (nits)
    const val SLOTS = 184

    const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
#extension GL_EXT_YUV_target : require
precision highp float;

uniform __samplerExternal2DY2YEXT uTexture;
in vec2 vTexCoord;
layout(location = 0) out vec4 fragColor;

layout(std140) uniform DoviParams {
    vec4 slots[184];
};

const float M1 = 2610.0 / 16384.0;
const float M2 = 2523.0 / 4096.0 * 128.0;
const float C1 = 3424.0 / 4096.0;
const float C2 = 2413.0 / 4096.0 * 32.0;
const float C3 = 2392.0 / 4096.0 * 32.0;

vec3 pqToLinear(vec3 x) {
    vec3 e = pow(clamp(x, 0.0, 1.0), vec3(1.0 / M2));
    return pow(max(e - C1, 0.0) / (C2 - C3 * e), vec3(1.0 / M1));
}

vec3 linearToPq(vec3 y) {
    vec3 p = pow(clamp(y, 0.0, 1.0), vec3(M1));
    return pow((C1 + C2 * p) / (1.0 + C3 * p), vec3(M2));
}

float reshape(int c, vec3 sig) {
    float s = sig[c];
    int piece = 0;
    for (int i = 0; i < 7; i++) {
        if (s >= slots[2 + c * 2 + i / 4][i % 4]) piece = i + 1;
    }
    vec4 k = slots[8 + c * 8 + piece];
    if (k.w == 0.0) {
        return (k.z * s + k.y) * s + k.x;
    }
    int idx = 32 + c * 48 + int(k.y);
    int order = int(k.w);
    vec4 sigX = vec4(sig.xxy * sig.yzz, sig.x * sig.y * sig.z);
    float r = k.x + dot(slots[idx].xyz, sig) + dot(slots[idx + 1], sigX);
    if (order >= 2) {
        vec3 sig2 = sig * sig;
        vec4 sigX2 = sigX * sigX;
        r += dot(slots[idx + 2].xyz, sig2) + dot(slots[idx + 3], sigX2);
        if (order >= 3) {
            r += dot(slots[idx + 4].xyz, sig2 * sig) + dot(slots[idx + 5], sigX2 * sigX);
        }
    }
    return r;
}

// SDR fallback for displays without a PQ output: simple highlight roll-off to BT.709 / sRGB.
vec3 toSdr(vec3 linear2020) {
    vec3 nits = linear2020 * 10000.0;
    mat3 bt2020to709 = mat3(1.6605, -0.1246, -0.0182, -0.5876, 1.1329, -0.1006, -0.0728, -0.0083, 1.1187);
    vec3 rel = max(bt2020to709 * nits, 0.0) / slots[183].z;
    float peak = max(slots[183].w / slots[183].z, 1.0);
    vec3 mapped = rel * (1.0 + rel / (peak * peak)) / (1.0 + rel);
    return pow(clamp(mapped, 0.0, 1.0), vec3(1.0 / 2.2));
}

void main() {
    vec3 yuv = texture(uTexture, vTexCoord).xyz * slots[183].x;
    vec3 sig = clamp(yuv, slots[0].xyz, slots[1].xyz);
    vec3 composed = clamp(vec3(reshape(0, sig), reshape(1, sig), reshape(2, sig)), 0.0, 1.0);
    vec3 d = composed - slots[179].xyz;
    vec3 lmsPq = vec3(dot(slots[176].xyz, d), dot(slots[177].xyz, d), dot(slots[178].xyz, d));
    vec3 lms = pqToLinear(lmsPq);
    vec3 rgb = max(vec3(dot(slots[180].xyz, lms), dot(slots[181].xyz, lms), dot(slots[182].xyz, lms)), 0.0);
    if (slots[183].y > 0.5) {
        fragColor = vec4(toSdr(rgb), 1.0);
    } else {
        fragColor = vec4(linearToPq(rgb), 1.0);
    }
}
"""
}
