#version 460

// The D32F attachment is copied to this plain buffer before the pass.  This
// avoids Metal's depth2d-vs-texture2d sampling mismatch in the runtime shader
// translation path.
layout(std430, binding = 0) readonly buffer DepthData {
    float depths[];
};

layout(location = 0) out vec4 outDepth;

void main() {
    float d = depths[int(gl_FragCoord.y) * ROW_STRIDE_FLOATS + int(gl_FragCoord.x)];
    d = clamp(d, 0.0, 1.0 - 1.0e-7);

    // EncodeFloatRGB.  The GL compositor decodes with
    // dot(rgb, vec3(1, 1/255, 1/65025)).
    vec3 encoded = fract(vec3(1.0, 255.0, 65025.0) * d);
    encoded -= encoded.yzz * vec3(1.0 / 255.0, 1.0 / 255.0, 0.0);
    outDepth = vec4(encoded, 1.0);
}
