package me.cortex.voxy.client.core.interop;

import me.cortex.voxy.client.core.gl.shader.ShaderLoader;
import me.cortex.voxy.client.core.gpu.GraphicsPipelineDesc;
import me.cortex.voxy.client.core.gpu.IGpuBuffer;
import me.cortex.voxy.client.core.gpu.IGpuPipeline;
import me.cortex.voxy.client.core.gpu.IGpuTexture;
import me.cortex.voxy.client.core.gpu.PipelineState;
import me.cortex.voxy.client.core.gpu.RenderBackend;
import me.cortex.voxy.client.core.gpu.RenderEncoder;
import me.cortex.voxy.client.core.gpu.RenderPassDesc;
import me.cortex.voxy.client.core.gpu.VertexLayout;
import me.cortex.voxy.common.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * Exports the private Metal D32F terrain depth into a GL-shareable BGRA8
 * IOSurface.  Apple OpenGL binds R32F IOSurfaces successfully but samples
 * them as zero, so depth is transported as a proven 24-bit RGB encoding.
 *
 * The fragment shader reads a plain buffer rather than sampling D32F: the
 * runtime SPIR-V/MSL path declares an ordinary texture2d for sampler2D, while
 * Metal requires a depth2d declaration for depth textures.  A Metal blit
 * copies D32F to the buffer immediately before this pass.
 */
public final class MetalDepthExport implements AutoCloseable {
    private static final int GL_BGRA8_BRIDGE = 0x80E1;
    private final Map<Long, IGpuPipeline> pipelinesByLayout = new HashMap<>();
    private IGpuPipeline directPipeline;
    private boolean directPathUnavailable;

    private static final String DIRECT_VERTEX_MSL = """
            #include <metal_stdlib>
            using namespace metal;

            struct VoxyDepthExportVertex {
                float4 position [[position]];
            };

            vertex VoxyDepthExportVertex main0(uint vertexId [[vertex_id]]) {
                const float2 positions[4] = {
                    float2(-1.0, -1.0), float2(1.0, -1.0),
                    float2(-1.0,  1.0), float2(1.0,  1.0)
                };
                VoxyDepthExportVertex out;
                out.position = float4(positions[vertexId], 0.0, 1.0);
                return out;
            }
            """;

    private static final String DIRECT_FRAGMENT_MSL = """
            #include <metal_stdlib>
            using namespace metal;

            struct VoxyDepthExportVertex {
                float4 position [[position]];
            };

            fragment float4 main0(VoxyDepthExportVertex in [[stage_in]],
                                  depth2d<float> sourceDepth [[texture(0)]]) {
                float d = sourceDepth.read(uint2(in.position.xy));
                d = clamp(d, 0.0f, 1.0f - 1.0e-7f);
                float3 encoded = fract(float3(1.0f, 255.0f, 65025.0f) * d);
                encoded -= encoded.yzz * float3(1.0f / 255.0f,
                                                 1.0f / 255.0f, 0.0f);
                return float4(encoded, 1.0f);
            }
            """;

    private IGpuPipeline directPipeline(RenderBackend backend) {
        if (this.directPipeline == null) {
            this.directPipeline = backend.createGraphicsPipeline(new GraphicsPipelineDesc(
                    DIRECT_VERTEX_MSL, DIRECT_FRAGMENT_MSL,
                    null, null,
                    GL_BGRA8_BRIDGE,
                    VertexLayout.EMPTY,
                    PipelineState.DEFAULT,
                    "MetalDepthExportDirect"));
        }
        return this.directPipeline;
    }

    private IGpuPipeline pipeline(RenderBackend backend, int width, int rowStrideFloats) {
        long key = ((long) width << 32) | (rowStrideFloats & 0xffffffffL);
        return this.pipelinesByLayout.computeIfAbsent(key, ignored ->
                backend.createGraphicsPipeline(new GraphicsPipelineDesc(
                        ShaderLoader.parse("voxy:post/fullscreen2.vert"),
                        ShaderLoader.parse("voxy:post/metal_depth_export.frag"),
                        Map.of("ROW_STRIDE_FLOATS", Integer.toString(rowStrideFloats)),
                        null, null, null, null,
                        GL_BGRA8_BRIDGE,
                        VertexLayout.EMPTY,
                        PipelineState.DEFAULT,
                        "MetalDepthExport@" + width + "/" + rowStrideFloats)));
    }

    /**
     * Fast path: read the private D32F texture directly as a Metal depth2d.
     * This removes the full-resolution D32 texture-to-buffer copy (about
     * 36.9 MiB every frame at 3840x2400).  If Apple's runtime rejects the
     * hand-written MSL on a future system, the caller can use the buffered
     * compatibility path below.
     */
    public boolean renderDirect(RenderBackend backend, IGpuTexture depthTexture,
                                IGpuTexture target, int width, int height) {
        if (this.directPathUnavailable) return false;
        try {
            var pass = RenderPassDesc.builder(width, height)
                    .clearColor(target, 0.0f, 0.0f, 0.0f, 0.0f)
                    .build();
            try (RenderEncoder encoder = backend.beginRenderPass(pass)) {
                encoder.setPipeline(this.directPipeline(backend));
                encoder.setTexture(0, depthTexture);
                encoder.setViewport(0, 0, width, height, 0.0f, 1.0f);
                encoder.draw(RenderEncoder.PRIMITIVE_TRIANGLE_STRIP, 0, 4, 1, 0);
            }
            return true;
        } catch (RuntimeException error) {
            this.directPathUnavailable = true;
            Logger.warn("Voxy Metal: direct depth2d export unavailable; using buffered fallback", error);
            return false;
        }
    }

    public void renderBuffered(RenderBackend backend, IGpuBuffer depthBuffer,
                               IGpuTexture target, int width, int height, int rowStrideBytes) {
        var pass = RenderPassDesc.builder(width, height)
                .clearColor(target, 0.0f, 0.0f, 0.0f, 0.0f)
                .build();
        try (RenderEncoder encoder = backend.beginRenderPass(pass)) {
            encoder.setPipeline(this.pipeline(backend, width, rowStrideBytes / Float.BYTES));
            encoder.setBuffer(0, depthBuffer, 0);
            encoder.setViewport(0, 0, width, height, 0.0f, 1.0f);
            encoder.draw(RenderEncoder.PRIMITIVE_TRIANGLE_STRIP, 0, 4, 1, 0);
        }
    }

    @Override
    public void close() {
        if (this.directPipeline != null) {
            this.directPipeline.close();
            this.directPipeline = null;
        }
        this.pipelinesByLayout.values().forEach(IGpuPipeline::close);
        this.pipelinesByLayout.clear();
    }
}
