package me.cortex.voxy.client.mixin.sodium;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.opengl.GlRenderPass;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuSampler;
import me.cortex.voxy.client.VoxyClient;
import me.cortex.voxy.client.core.IVoxyRenderSystemHolder;
import me.cortex.voxy.client.core.gpu.BackendType;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.util.IrisUtil;
import me.cortex.voxy.common.Logger;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBufferUsage;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlTexelBuffer;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.caffeinemc.mods.sodium.client.util.NativeBuffer;
import net.caffeinemc.mods.sodium.mixin.core.CommandEncoderAccessor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalDouble;

@Mixin(value = DefaultChunkRenderer.class, remap = false)
public abstract class MixinDefaultChunkRenderer extends ShaderChunkRenderer {
    @Unique
    private static final int VOXY_MAX_REASONABLE_SHARED_INDEX_ELEMENTS = 16_000_000;

    @Shadow @Final private SharedQuadIndexBuffer sharedIndexBuffer;

    public MixinDefaultChunkRenderer(RenderDevice device, ChunkVertexType vertexType) {
        super(device, vertexType);
    }

    @Invoker("fillCommandBuffer")
    private static void voxy$fillCommandBuffer(MultiDrawBatch batch, RenderRegion region,
                                                SectionRenderDataStorage storage, ChunkRenderList renderList,
                                                CameraTransform camera, TerrainRenderPass renderPass,
                                                boolean useBlockFaceCulling, boolean indexedRendering) {
        throw new AssertionError();
    }

    @Inject(method = "render", at = @At(value = "HEAD"), cancellable = true)
    private void voxy$cancelThingie(ChunkRenderMatrices matrices, CommandList commandList, ChunkRenderListIterable renderLists, TerrainRenderPass renderPass, CameraTransform camera, FogParameters parameters, boolean indexedRenderingEnabled, GpuSampler terrainSampler, GpuBufferSlice uniformBuffer, GlTexelBuffer sectionTimeInfoTexture, CallbackInfo ci) {
        if (VoxyClient.disableSodiumChunkRender()) {
            super.begin(renderPass, parameters, terrainSampler, uniformBuffer, sectionTimeInfoTexture);
            this.doRender(matrices, renderPass, camera, parameters);
            super.end(renderPass);
            ci.cancel();
        }
    }

    // Run the Apple shared-index preflight before Sodium can grow/use the
    // buffer.  This remains at HEAD independently of Voxy's actual draw hook.
    @Inject(method = "render", at = @At(value = "HEAD"))
    private void voxy$preflightSharedIndex(ChunkRenderMatrices matrices, CommandList commandList, ChunkRenderListIterable renderLists, TerrainRenderPass renderPass, CameraTransform camera, FogParameters parameters, boolean indexedRenderingEnabled, GpuSampler terrainSampler, GpuBufferSlice uniformBuffer, GlTexelBuffer sectionTimeInfoTexture, CallbackInfo ci) {
        this.voxy$preflightSodiumSharedIndexBuffer(commandList, renderLists, renderPass,
                camera, indexedRenderingEnabled);
    }

    // Match upstream Voxy's ordering: near SOLID and CUTOUT terrain has
    // already populated Minecraft's depth buffer.  The Metal bridge is then
    // composed with a real depth test immediately before Sodium closes the
    // CUTOUT pass, making the chunk/LOD boundary geometric instead of relying
    // on draw order.
    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/ShaderChunkRenderer;end(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;)V",
            shift = At.Shift.BEFORE))
    private void voxy$injectRender(ChunkRenderMatrices matrices, CommandList commandList, ChunkRenderListIterable renderLists, TerrainRenderPass renderPass, CameraTransform camera, FogParameters parameters, boolean indexedRenderingEnabled, GpuSampler terrainSampler, GpuBufferSlice uniformBuffer, GlTexelBuffer sectionTimeInfoTexture, CallbackInfo ci) {
        if (!VoxyClient.disableSodiumChunkRender()) {
            this.doRender(matrices, renderPass, camera, parameters);
        }
    }

    @Unique
    private void doRender(ChunkRenderMatrices matrices, TerrainRenderPass renderPass,
                          CameraTransform camera, FogParameters fogParameters) {
        if ("1".equals(System.getenv("VOXY_SKIP_RENDER"))) return;
        if (renderPass == DefaultTerrainRenderPasses.CUTOUT) {
            var renderer = IVoxyRenderSystemHolder.getNullable();
            if (renderer != null) {
                Viewport<?> viewport = null;
                var target = renderPass.getTarget();
                if (target == null) return;
                if (IrisUtil.irisShaderPackEnabled()) {
                    viewport = renderer.getViewport();
                } else {
                    var depthView = target.getDepthTextureView();
                    var colorView = target.getColorTextureView();
                    // During boot the pass target may not have its views yet;
                    // bailing out here lets Sodium draw vanilla alone instead
                    // of aborting its whole chunk render with an NPE.
                    if (depthView == null || colorView == null) return;
                    if (target.width <= 0 || target.height <= 0) return;
                    viewport = renderer.setupViewport(matrices.projection(), matrices.modelView(), fogParameters, target.width, target.height, camera.x, camera.y, camera.z);
                }
                if (viewport == null) return;
                int depthId, colorId;
                try {
                    depthId = ((GlTextureView) target.getDepthTextureView()).texture().glId();
                    colorId = ((GlTextureView) target.getColorTextureView()).texture().glId();
                } catch (NullPointerException | ClassCastException e) {
                    return;
                }
                renderer.renderOpaque(viewport, depthId, colorId);

                // Cross-API finish pass: reproject the Metal depth into MC's
                // depth convention, test against near terrain, and write the
                // winning LOD depth. If the depth bridge cannot bind, skip the
                // LOD layer for this frame: the old alpha-only fallback draws
                // through nearby chunks and recreates the visible transition
                // wave we are specifically avoiding.
                var pipeline = renderer.getPipeline();
                if (pipeline != null
                        && pipeline.metalBridge() != null
                        && pipeline.metalFrameHasDrawableContent()) {
                    if (pipeline.metalDepthBridge() != null) {
                        me.cortex.voxy.client.core.interop.IOSurfaceBridgeCompositor
                                .compositeDepthAware(pipeline.metalBridge(), pipeline.metalDepthBridge(),
                                        viewport, depthId,
                                        renderer.visbleSectionStream.snapshotPositions());
                    }
                }
            }
        }
    }

    /**
     * Apple's OpenGL 4.1 driver does not implement the buffer-copy path used
     * by Sodium when its shared quad index buffer grows. Pre-build each batch
     * and grow the same buffer with uploadData before Sodium reaches
     * ensureCapacity(), avoiding gldCopyBufferSubData entirely.
     */
    @Unique
    private void voxy$preflightSodiumSharedIndexBuffer(CommandList commandList,
                                                        ChunkRenderListIterable renderLists,
                                                        TerrainRenderPass renderPass,
                                                        CameraTransform camera,
                                                        boolean indexedRenderingEnabled) {
        if (VoxyClient.disableSodiumChunkRender()) return;
        if (RenderBackendFactory.get().getType() != BackendType.METAL) return;
        // Escape hatch for isolation: -Dvoxy.metal.preflightIndex=false
        // restores Sodium's stock index-buffer path (may hit the Apple
        // gldCopyBufferSubData driver bug, but shows unmodified vanilla).
        if (!Boolean.parseBoolean(System.getProperty("voxy.metal.preflightIndex", "true"))
                || "0".equals(System.getenv("VOXY_METAL_PREFLIGHT"))) return;

        boolean useBlockFaceCulling = SodiumClientMod.options().performance.useBlockFaceCulling;
        boolean indexedRendering = renderPass.isTranslucent() && indexedRenderingEnabled;
        if (indexedRendering) return;

        var iterator = renderLists.iterator(renderPass.isTranslucent());
        while (iterator.hasNext()) {
            ChunkRenderList renderList = iterator.next();
            RenderRegion region = renderList.getRegion();
            SectionRenderDataStorage storage = region.getStorage(renderPass);
            if (storage == null) continue;

            MultiDrawBatch batch = region.getCachedBatch(renderPass);
            // Retry batches poisoned by an earlier failed growth: a filled
            // but empty batch with pending content deserves one more chance
            // once memory pressure eases. Truly empty batches
            // (maxElementCount==0) stay cached to avoid refill churn.
            if (batch.isFilled && batch.size == 0 && batch.maxElementCount > 0) {
                batch.isFilled = false;
            }
            if (!batch.isFilled) {
                voxy$fillCommandBuffer(batch, region, storage, renderList, camera, renderPass,
                        useBlockFaceCulling, false);
            }
            if (!batch.isEmpty()
                    && !this.voxy$ensureSharedIndexBufferCapacityWithoutMapping(
                            commandList, batch.maxElementCount > Integer.MAX_VALUE
                                    ? Integer.MAX_VALUE
                                    : (int) batch.maxElementCount)) {
                batch.size = 0;
                batch.isFilled = true;
            }
        }
    }

    @Unique
    private boolean voxy$ensureSharedIndexBufferCapacityWithoutMapping(CommandList commandList,
                                                                        int elementCount) {
        if (elementCount <= 0 || elementCount > VOXY_MAX_REASONABLE_SHARED_INDEX_ELEMENTS) {
            Logger.warn("Voxy Metal: skipping suspicious Sodium shared index batch with",
                    elementCount, "elements");
            return false;
        }

        AccessorSharedQuadIndexBuffer accessor =
                (AccessorSharedQuadIndexBuffer) this.sharedIndexBuffer;
        SharedQuadIndexBuffer.IndexType indexType = accessor.voxy$getIndexType();
        if (elementCount > indexType.getMaxElementCount()) {
            throw new IllegalArgumentException(
                    "Tried to reserve storage for more vertices in this buffer than it can hold");
        }

        int primitiveCount = elementCount / 6;
        if (primitiveCount <= accessor.voxy$getMaxPrimitives()) return true;

        int nextSize = Math.min(
                Math.max(accessor.voxy$getMaxPrimitives() * 2, primitiveCount + 16_384),
                indexType.getMaxPrimitiveCount());

        NativeBuffer indexBuffer = null;
        try {
            indexBuffer = SharedQuadIndexBuffer.createIndexBuffer(indexType, nextSize);
            commandList.uploadData(accessor.voxy$getBuffer(), indexBuffer.getDirectBuffer(),
                    GlBufferUsage.STATIC_DRAW);
            accessor.voxy$setMaxPrimitives(nextSize);
            Logger.info("Voxy Metal: grew Sodium shared quad index buffer via uploadData to "
                    + nextSize + " primitives");
            return true;
        } catch (RuntimeException | OutOfMemoryError error) {
            Logger.warn("Voxy Metal: failed to grow Sodium shared quad index buffer without mapping; skipping batch",
                    error);
            return false;
        } finally {
            if (indexBuffer != null) indexBuffer.free();
        }
    }
}
