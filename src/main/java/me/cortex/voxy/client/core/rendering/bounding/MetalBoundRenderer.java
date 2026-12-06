package me.cortex.voxy.client.core.rendering.bounding;

import me.cortex.voxy.client.core.RenderProperties;
import me.cortex.voxy.client.core.gpu.GraphicsPipelineDesc;
import me.cortex.voxy.client.core.gpu.IGpuBuffer;
import me.cortex.voxy.client.core.gpu.IGpuPipeline;
import me.cortex.voxy.client.core.gpu.PipelineState;
import me.cortex.voxy.client.core.gpu.RenderBackend;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.client.core.gpu.RenderEncoder;
import me.cortex.voxy.client.core.gpu.RenderPassDesc;
import me.cortex.voxy.client.core.gpu.VertexLayout;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.util.UploadStream;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.util.Locale;
import java.util.Map;

import static org.lwjgl.opengl.GL30C.GL_R32F;

/**
 * Metal equivalent of Voxy's chunk-bound pass.
 *
 * <p>The OpenGL renderer writes the far face of every visible Sodium section
 * into a depth texture, then the LOD fragment shader rejects fragments inside
 * that near-chunk volume.  Sampling a Metal depth texture through the generic
 * GLSL sampler path is unreliable on Apple, so this pass writes the selected
 * far depth into a regular R32F colour texture while using a private D32
 * attachment only for farthest-fragment selection.</p>
 */
public final class MetalBoundRenderer implements AutoCloseable {
    private static final int SCENE_BINDING = 0;
    private static final int POSITIONS_BINDING = 1;

    private final RenderBackend backend = RenderBackendFactory.get();
    private final IGpuBuffer uniform = this.backend.createBuffer(128).name("VoxyMetalBoundUniform");
    private final IGpuPipeline pipeline;
    private final RenderProperties properties;

    public MetalBoundRenderer(RenderProperties properties) {
        this.properties = properties;
        PipelineState.CompareOp further = properties.isReverseZ()
                ? PipelineState.CompareOp.LESS
                : PipelineState.CompareOp.GREATER;
        PipelineState state = new PipelineState(
                new PipelineState.DepthState(true, true, further),
                PipelineState.BlendState.OPAQUE,
                PipelineState.RasterState.NO_CULL);

        String depthBias = String.format(Locale.ROOT, "%.8f",
                properties.isReverseZ() ? 0.0005f : -0.0005f);
        this.pipeline = this.backend.createGraphicsPipeline(new GraphicsPipelineDesc(
                vertexShader(depthBias), fragmentShader(), Map.of(),
                null, null, null, null,
                GL_R32F, VertexLayout.EMPTY, state, "VoxyMetalChunkBounds"));
    }

    public void render(Viewport<?> viewport, StreamedBoundStore store, boolean enabled) {
        viewport.ensureMetalBoundMask();
        store.preRender(viewport);

        int count = enabled ? store.getCount() : 0;
        float clear = this.properties.inverseClearDepth();
        RenderPassDesc pass = RenderPassDesc.builder(viewport.width, viewport.height)
                .clearColor(viewport.metalBoundMask(), clear, clear, clear, clear)
                .clearDepth(viewport.depthBoundingBuffer.getDepthTex(), clear)
                .build();

        if (count == 0) {
            try (RenderEncoder ignored = this.backend.beginRenderPass(pass)) {
                // The clear actions intentionally produce the no-bound mask.
            }
            return;
        }

        uploadUniform(viewport);
        try (RenderEncoder encoder = this.backend.beginRenderPass(pass)) {
            encoder.setPipeline(this.pipeline);
            encoder.setViewport(0, 0, viewport.width, viewport.height, 0, 1);
            encoder.setBuffer(SCENE_BINDING, this.uniform, 0);
            encoder.setBuffer(POSITIONS_BINDING, store.getBuffer(), 0);
            encoder.draw(RenderEncoder.PRIMITIVE_TRIANGLES, 0, 36, count, 0);
        }
    }

    private void uploadUniform(Viewport<?> viewport) {
        long address = UploadStream.INSTANCE.upload(this.uniform, 0, 128);
        MemoryUtil.memSet(address, 0, 128);
        new Matrix4f(viewport.MVP)
                .translate(-viewport.innerTranslation.x,
                        -viewport.innerTranslation.y,
                        -viewport.innerTranslation.z)
                .getToAddress(address);
        MemoryUtil.memPutInt(address + 64, viewport.section.x);
        MemoryUtil.memPutInt(address + 68, viewport.section.y);
        MemoryUtil.memPutInt(address + 72, viewport.section.z);
        UploadStream.INSTANCE.commit();
    }

    private static String vertexShader(String depthBias) {
        return "#version 460 core\n"
                + "layout(binding=0,std140) readonly buffer Scene { mat4 mvp; ivec4 baseSection; };\n"
                + "layout(binding=1,std430) readonly buffer Positions { ivec2 sectionPos[]; };\n"
                + "const ivec3 C[36]=ivec3[36](\n"
                + "ivec3(0,0,0),ivec3(0,1,0),ivec3(1,1,0),ivec3(0,0,0),ivec3(1,1,0),ivec3(1,0,0),\n"
                + "ivec3(0,0,1),ivec3(1,0,1),ivec3(1,1,1),ivec3(0,0,1),ivec3(1,1,1),ivec3(0,1,1),\n"
                + "ivec3(0,0,0),ivec3(0,0,1),ivec3(0,1,1),ivec3(0,0,0),ivec3(0,1,1),ivec3(0,1,0),\n"
                + "ivec3(1,0,0),ivec3(1,1,0),ivec3(1,1,1),ivec3(1,0,0),ivec3(1,1,1),ivec3(1,0,1),\n"
                + "ivec3(0,0,0),ivec3(1,0,0),ivec3(1,0,1),ivec3(0,0,0),ivec3(1,0,1),ivec3(0,0,1),\n"
                + "ivec3(0,1,0),ivec3(0,1,1),ivec3(1,1,1),ivec3(0,1,0),ivec3(1,1,1),ivec3(1,1,0));\n"
                + "ivec3 unpackPos(ivec2 p){return ivec3(p.y>>10,(p.x<<12)>>12,"
                + "((p.y<<22)|int(uint(p.x)>>10))>>10);}\n"
                + "void main(){ivec3 sec=unpackPos(sectionPos[gl_InstanceID]);\n"
                + "vec3 origin=vec3(sec*16-baseSection.xyz*32);\n"
                + "gl_Position=mvp*vec4(origin+vec3(C[gl_VertexID]*16),1.0);\n"
                // Match chunkoutline/outline.vsh exactly: this is a fixed
                // clip-space offset, not a constant NDC offset. Multiplying
                // by w made the hidden overlap band grow with distance and
                // showed up as a moving bright/shadow strip at the handoff.
                + "gl_Position.z+=(" + depthBias + ");}\n";
    }

    private static String fragmentShader() {
        return "#version 460 core\n"
                + "layout(location=0) out float boundDepth;\n"
                + "void main(){boundDepth=gl_FragCoord.z;}\n";
    }

    @Override
    public void close() {
        this.pipeline.close();
        this.uniform.free();
    }
}
