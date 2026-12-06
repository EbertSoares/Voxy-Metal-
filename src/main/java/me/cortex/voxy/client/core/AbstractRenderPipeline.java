package me.cortex.voxy.client.core;

import me.cortex.voxy.client.RenderStatistics;
import me.cortex.voxy.client.TimingStatistics;
import me.cortex.voxy.client.VoxyClient;
import me.cortex.voxy.client.core.gl.GlFramebuffer;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager;
import me.cortex.voxy.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import me.cortex.voxy.client.core.rendering.hierachical.NodeCleaner;
import me.cortex.voxy.client.core.rendering.post.FullscreenBlit;
import me.cortex.voxy.client.core.rendering.section.backend.AbstractSectionRenderer;
import me.cortex.voxy.client.core.rendering.util.DepthFramebuffer;
import me.cortex.voxy.client.core.rendering.util.DownloadStream;
import me.cortex.voxy.client.core.util.GPUTiming;
import me.cortex.voxy.common.util.TrackedObject;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.util.List;
import java.util.function.BooleanSupplier;

import static org.lwjgl.opengl.GL11C.GL_ALWAYS;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_EQUAL;
import static org.lwjgl.opengl.GL11C.GL_KEEP;
import static org.lwjgl.opengl.GL11C.GL_REPLACE;
import static org.lwjgl.opengl.GL11C.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL11C.glColorMask;
import static org.lwjgl.opengl.GL11C.glDisable;
import static org.lwjgl.opengl.GL11C.glEnable;
import static org.lwjgl.opengl.GL11C.glStencilFunc;
import static org.lwjgl.opengl.GL11C.glStencilMask;
import static org.lwjgl.opengl.GL11C.glStencilOp;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30C.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;
import static org.lwjgl.opengl.GL42.*;
import static org.lwjgl.opengl.GL42.GL_DEPTH_ATTACHMENT;
import static org.lwjgl.opengl.GL42.GL_DEPTH_STENCIL;
import static org.lwjgl.opengl.GL42.GL_NEAREST;
import static org.lwjgl.opengl.GL42.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL42.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL42.glDepthFunc;
import static org.lwjgl.opengl.GL42.glDepthMask;
import static org.lwjgl.opengl.GL42.glUniform2f;
import static org.lwjgl.opengl.GL42.nglUniformMatrix4fv;
import static org.lwjgl.opengl.GL45.glClearNamedFramebufferfi;
import static org.lwjgl.opengl.GL45C.glBindTextureUnit;

public abstract class AbstractRenderPipeline extends TrackedObject {
    public final RenderProperties properties;
    private final BooleanSupplier frexStillHasWork;

    private final AsyncNodeManager nodeManager;
    private final NodeCleaner nodeCleaner;
    private final HierarchicalOcclusionTraverser traversal;

    protected AbstractSectionRenderer<?,?> sectionRenderer;

    private final FullscreenBlit depthStencilSetup;

    public final DepthFramebuffer fb = new DepthFramebuffer(GL_DEPTH24_STENCIL8);

    private final GlFramebuffer scratchFramebuffer;

    protected final boolean deferTranslucency;

    /**
     * Whether this pipeline wants Minecraft's environmental fog applied to
     * the LOD layer. OpenGL applies it in the final blit; Metal applies the
     * same equation in the terrain fragment shader.
     */
    public boolean useEnvFog() {
        return false;
    }

    private final int depthSampler;

    protected AbstractRenderPipeline(RenderProperties properties, AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal, BooleanSupplier frexSupplier, boolean deferTranslucency) {
        this.properties = properties;
        this.frexStillHasWork = frexSupplier;
        this.nodeManager = nodeManager;
        this.nodeCleaner = nodeCleaner;
        this.traversal = traversal;
        this.deferTranslucency = deferTranslucency;

        boolean openGlBackend = me.cortex.voxy.client.core.gpu.RenderBackendFactory.get().getType()
                == me.cortex.voxy.client.core.gpu.BackendType.OPENGL;
        if (openGlBackend) {
            this.scratchFramebuffer = new GlFramebuffer();
            this.depthStencilSetup = new FullscreenBlit(properties, "voxy:post/fullscreen2.vert", "voxy:post/setup_stencil_depth.frag");
            this.depthSampler = glGenSamplers();
            glSamplerParameteri(this.depthSampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glSamplerParameteri(this.depthSampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        } else {
            // The Metal path renders directly into the IOSurface bridge and
            // never touches the GL-only depth copy/scratch-FBO helpers.
            this.scratchFramebuffer = null;
            this.depthStencilSetup = null;
            this.depthSampler = 0;
        }
    }

    //Allows pipelines to configure model baking system
    public void setupExtraModelBakeryData(ModelBakerySubsystem modelService) {}

    public final void setSectionRenderer(AbstractSectionRenderer<?,?> sectionRenderer) {//Stupid java ordering not allowing something pre super
        if (this.sectionRenderer != null) throw new IllegalStateException();
        this.sectionRenderer = sectionRenderer;
    }

    //Called before the pipeline starts running, used to update uniforms etc
    public void preSetup(Viewport<?> viewport) {

    }

    protected abstract int setup(Viewport<?> viewport, int sourceDepthTexture, int srcWidth, int srcHeight);
    protected abstract void postOpaquePreTranslucent(Viewport<?> viewport, int sourceDepthTexture);
    protected void finish(Viewport<?> viewport, int sourceDepthTexture, int outputFramebuffer, int srcWidth, int srcHeight) {
        glDisable(GL_STENCIL_TEST);
    }

    /** IOSurface bridge for the Metal render path. Lazy-allocated on first non-GL frame. */
    private me.cortex.voxy.client.core.interop.IOSurfaceBridge metalBridge;
    private int metalBridgeWidth;
    private int metalBridgeHeight;
    /**
     * Depth texture for {@code runPipelineMetal}'s render pass. Lazy-allocated
     * to match the bridge size so depth-tested LOD terrain self-occludes correctly.
     * Lives in Metal-side memory (the bridge's color is shared with GL via
     * IOSurface; the depth has no GL consumer so it stays Metal-private).
     */
    private me.cortex.voxy.client.core.gpu.IGpuTexture metalDepthTex;
    private int metalDepthWidth;
    private int metalDepthHeight;
    /** GL-shareable, RGB24-packed copy of {@link #metalDepthTex}. */
    private me.cortex.voxy.client.core.interop.IOSurfaceBridge metalDepthBridge;
    private me.cortex.voxy.client.core.interop.MetalDepthExport metalDepthExport;
    private me.cortex.voxy.client.core.gpu.IGpuBuffer metalDepthReadBuffer;
    private int metalDepthReadRowBytes;
    /** Animation counter for the placeholder Metal render — replaced by real Voxy output incrementally. */
    private int metalFrame;
    /**
     * True only when the most recently completed Metal command-generation
     * pass produced at least one draw.  The IOSurface compositor must not
     * cover Minecraft with the bridge while it contains only its clear
     * colour (notably the black login fog during the first world frames).
     */
    private boolean metalFrameHasDrawableContent;
    private long metalDiagComputeNanos;
    private long metalDiagFirstSubmitNanos;
    private long metalDiagRenderEncodeNanos;
    private long metalDiagFinalSubmitNanos;
    private int metalDiagFrameCount;

    public void runPipeline(Viewport<?> viewport, int sourceDepthTexture, int sourceColourTexture, int srcWidth, int srcHeight) {
        if (me.cortex.voxy.client.core.gpu.RenderBackendFactory.get().getType()
                != me.cortex.voxy.client.core.gpu.BackendType.OPENGL) {
            // Metal path — M12 chunk 6 step 1 runs the migrated compute side
            // of the pipeline (DownloadStream + AsyncNodeManager.tick +
            // NodeCleaner.tick + HOT.doTraversal + MDIC.buildDrawCalls) but
            // still clears the bridge for visual feedback instead of issuing
            // real LOD draws. Subsequent steps migrate renderTerrain /
            // renderTranslucent and replace the clear with encoder draws so
            // Voxy's actual LOD content reaches the IOSurface bridge.
            this.runPipelineMetal(viewport);
            return;
        }
        int depthTexture = this.setup(viewport, sourceDepthTexture, srcWidth, srcHeight);

        var rs = ((AbstractSectionRenderer)this.sectionRenderer);
        GPUTiming.INSTANCE.marker("RO");
        rs.renderOpaque(viewport);
        var occlusionDebug = VoxyClient.getOcclusionDebugState();
        if (occlusionDebug==0) {
            GPUTiming.INSTANCE.marker("I");
            this.innerPrimaryWork(viewport, depthTexture);
            GPUTiming.INSTANCE.marker();
        }

        if (occlusionDebug<=1) {
            TimingStatistics.G.start();
            rs.buildDrawCalls(viewport);
            TimingStatistics.G.stop();
        }

        GPUTiming.INSTANCE.marker("TP");
        rs.renderTemporal(viewport);

        rs.postOpaquePreperation(viewport);

        this.postOpaquePreTranslucent(viewport, sourceDepthTexture);
        GPUTiming.INSTANCE.marker("RT");

        if (!this.deferTranslucency) {
            rs.renderTranslucent(viewport);
        }
        GPUTiming.INSTANCE.marker();

        //TODO:FIXME PERF, dont reattach every frame
        this.scratchFramebuffer.bind(GL_DEPTH_ATTACHMENT, sourceDepthTexture)
                .bind(GL_COLOR_ATTACHMENT0, sourceColourTexture);
        this.finish(viewport, sourceDepthTexture, this.scratchFramebuffer.id, srcWidth, srcHeight);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }

    protected void initDepthStencil(int sourceDepthTexture, int targetFb, int srcWidth, int srcHeight, int width, int height) {
        glClearNamedFramebufferfi(targetFb, GL_DEPTH_STENCIL, 0, this.properties.clearDepth(), 1);
        // using blit to copy depth from mismatched depth formats is not portable so instead a full screen pass is performed for a depth copy
        // the mismatched formats in this case is the d32 to d24s8
        glBindFramebuffer(GL30.GL_FRAMEBUFFER, targetFb);

        //If pixel passes, update stencil to 0 and set depth to 0
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_ALWAYS);

        glEnable(GL_STENCIL_TEST);
        glStencilOp(GL_KEEP, GL_KEEP, GL_REPLACE);
        glStencilFunc(GL_ALWAYS, 0, 0xFF);
        glStencilMask(0xFF);


        this.depthStencilSetup.bind();
        glBindTextureUnit(0, sourceDepthTexture);
        glBindSampler(0, this.depthSampler);
        glUniform2f(1,((float)width)/srcWidth, ((float)height)/srcHeight);
        glDepthMask(true);
        glColorMask(false,false,false,false);
        this.depthStencilSetup.blit();


        glDepthFunc(this.properties.closerEqualDepthCompare());
        glColorMask(true,true,true,true);

        //Make voxy terrain render only where there isnt mc terrain
        glStencilOp(GL_KEEP, GL_KEEP, GL_KEEP);
        glStencilFunc(GL_EQUAL, 1, 0xFF);
    }

    private static final long SCRATCH = MemoryUtil.nmemAlloc(4*4*4);
    protected static void transformBlitDepth(FullscreenBlit blitShader, int srcDepthTex, int dstFB, Viewport<?> viewport, Matrix4f targetTransform) {
        // at this point the dst frame buffer doesn't have a stencil attachment so we don't need to keep the stencil test on for the blit
        // in the worst case the dstFB does have a stencil attachment causing this pass to become 'corrupted'
        glDisable(GL_STENCIL_TEST);
        glBindFramebuffer(GL30.GL_FRAMEBUFFER, dstFB);

        blitShader.bind();
        glBindTextureUnit(0, srcDepthTex);
        new Matrix4f(viewport.MVP).invert().getToAddress(SCRATCH);
        nglUniformMatrix4fv(1, 1, false, SCRATCH);//inverse fromProjection
        targetTransform.getToAddress(SCRATCH);//new Matrix4f(tooProjection).mul(vp.modelView).get(data);
        nglUniformMatrix4fv(2, 1, false, SCRATCH);//tooProjection

        glEnable(GL_DEPTH_TEST);
        blitShader.blit();
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_DEPTH_TEST);
    }

    protected void innerPrimaryWork(Viewport<?> viewport, int depthBuffer) {

        //Compute the mip chain
        viewport.hiZBuffer.buildMipChain(depthBuffer, viewport.width, viewport.height);

        do {
            TimingStatistics.main.stop();
            TimingStatistics.dynamic.start();

            TimingStatistics.D.start();
            //Tick download stream
            DownloadStream.INSTANCE.tick();
            TimingStatistics.D.stop();

            this.nodeManager.tick(this.traversal.getNodeBuffer(), this.nodeCleaner);
            //glFlush();

            this.nodeCleaner.tick(this.traversal.getNodeBuffer());//Probably do this here??

            TimingStatistics.dynamic.stop();
            TimingStatistics.main.start();

            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_PIXEL_BUFFER_BARRIER_BIT);

            TimingStatistics.F.start();
            this.traversal.doTraversal(viewport);
            TimingStatistics.F.stop();
        } while (this.frexStillHasWork.getAsBoolean());
    }

    @Override
    protected void free0() {
        if (this.scratchFramebuffer != null) {
            this.scratchFramebuffer.free();
        }
        this.fb.free();
        this.sectionRenderer.free();
        if (this.depthStencilSetup != null) {
            this.depthStencilSetup.delete();
        }
        if (this.depthSampler != 0) {
            glDeleteSamplers(this.depthSampler);
        }
        if (this.metalBridge != null) {
            this.metalBridge.close();
            this.metalBridge = null;
        }
        if (this.metalDepthTex != null) {
            this.metalDepthTex.free();
            this.metalDepthTex = null;
        }
        if (this.metalDepthBridge != null) {
            this.metalDepthBridge.close();
            this.metalDepthBridge = null;
        }
        if (this.metalDepthExport != null) {
            this.metalDepthExport.close();
            this.metalDepthExport = null;
        }
        if (this.metalDepthReadBuffer != null) {
            this.metalDepthReadBuffer.free();
            this.metalDepthReadBuffer = null;
        }
        super.free0();
    }

    /**
     * Metal-path runPipeline (M12 chunk 6, evolving). Today runs the migrated
     * compute side end-to-end on Metal — every stage in this method is either
     * already encoder-backed or skipped with a Metal-aware substitute — and
     * still clears the IOSurface bridge as visual confirmation that the
     * pipeline executed. Real LOD draws land in subsequent chunk 6 steps when
     * renderTerrain / renderTranslucent migrate to RenderEncoder.
     * <p>
     * Compared to the GL {@link #runPipeline}, the Metal path currently
     * skips: {@link #setup} (depth-stencil FBO copy uses raw GL),
     * {@link me.cortex.voxy.client.core.rendering.util.HiZBuffer#buildMipChain}
     * (partial GL — see chunk 6 step 2), the FrEx work loop wrapper, the
     * raw {@code glMemoryBarrier} inside {@link #innerPrimaryWork}, the
     * post-opaque SSAO compute, and {@link #finish}. The compute pipeline
     * (HOT traversal + buildDrawCalls' 5 prepasses) runs in full.
     */
    private void runPipelineMetal(Viewport<?> viewport) {
        // Fail closed for every new frame.  A return from any setup stage must
        // leave vanilla rendering visible instead of reusing an old/empty
        // IOSurface frame.
        this.metalFrameHasDrawableContent = false;
        int fbw = viewport.width;
        int fbh = viewport.height;
        if (fbw <= 0 || fbh <= 0) return;
        var backend = me.cortex.voxy.client.core.gpu.RenderBackendFactory.get();
        if (!(backend instanceof me.cortex.voxy.client.core.metal.MetalRenderBackend mrb)) return;
        long diagPhaseStart = DIAG_METAL ? System.nanoTime() : 0L;

        // 1) Allocate the IOSurface bridge sized to MC's framebuffer. The
        //    bridge is the cross-context handle: Metal renders into the
        //    backing MTLTexture, IOSurfaceBridgeCompositor blits it into MC's
        //    main RT via a CGL-bound GL_TEXTURE_RECTANGLE source FBO.
        if (this.metalBridge == null || this.metalBridgeWidth != fbw || this.metalBridgeHeight != fbh) {
            if (this.metalBridge != null) this.metalBridge.close();
            this.metalBridge = me.cortex.voxy.client.core.interop.IOSurfaceBridge.create(
                    mrb.device(), fbw, fbh,
                    me.cortex.voxy.client.core.interop.IOSurfaceBridge.IOSurfaceFormat.BGRA8);
            this.metalBridgeWidth  = fbw;
            this.metalBridgeHeight = fbh;
        }

        // 2) Ensure the HiZ texture is allocated so HOT can bind it. We skip
        //    the per-mip blit pass on Metal (its source-depth handoff is GL-only
        //    until cross-context depth surfacing lands in chunk 6 step 2); the
        //    zero-initialized texture trivially passes HiZ's "is occluded?"
        //    test for every section — slower than real occlusion but
        //    functionally correct.
        viewport.hiZBuffer.ensureAllocated(viewport.width, viewport.height);

        // 2b) Lazy-allocate the Metal-side depth texture for our render pass.
        //     Depth32Float matches the format the Metal graphics pipelines
        //     declare (MTLPixelFormatDepth32Float); the previous D24S8 mapped
        //     to Depth32Float_Stencil8 and mismatched the pipeline, which
        //     makes Metal discard depth-tested draws. Stencil is unused on
        //     the Metal path, so nothing is lost.
        if (this.metalDepthTex == null || this.metalDepthWidth != fbw || this.metalDepthHeight != fbh) {
            if (this.metalDepthTex != null) this.metalDepthTex.free();
            if (this.metalDepthBridge != null) this.metalDepthBridge.close();
            if (this.metalDepthReadBuffer != null) this.metalDepthReadBuffer.free();
            this.metalDepthTex = backend.createTexture()
                    .store(org.lwjgl.opengl.GL30C.GL_DEPTH_COMPONENT32F, 1, fbw, fbh)
                    .name("VoxyMetalDepth");
            this.metalDepthBridge = me.cortex.voxy.client.core.interop.IOSurfaceBridge.create(
                    mrb.device(), fbw, fbh,
                    me.cortex.voxy.client.core.interop.IOSurfaceBridge.IOSurfaceFormat.BGRA8);
            this.metalDepthReadRowBytes = ((Math.multiplyExact(fbw, Float.BYTES) + 255) / 256) * 256;
            this.metalDepthReadBuffer = backend.createBuffer((long) this.metalDepthReadRowBytes * fbh)
                    .name("VoxyMetalDepthReadback");
            if (this.metalDepthExport == null) {
                this.metalDepthExport = new me.cortex.voxy.client.core.interop.MetalDepthExport();
            }
            this.metalDepthWidth = fbw;
            this.metalDepthHeight = fbh;
        }

        // 3) Compute side — copy of innerPrimaryWork's body minus the GL bits
        //    (HiZBuffer.buildMipChain, raw glMemoryBarrier, FrEx loop). Each
        //    sub-stage is already encoder-backed (commits ebf4eb70, 739a14db,
        //    05b5b740, 8d37619f for HOT's last raw-GL gaps).
        me.cortex.voxy.client.core.rendering.util.DownloadStream.INSTANCE.tick();
        this.nodeManager.tick(this.traversal.getNodeBuffer(), this.nodeCleaner);
        this.nodeCleaner.tick(this.traversal.getNodeBuffer());
        this.traversal.doTraversal(viewport);

        // 4) Per-frame draw-command generation — all 5 MDIC compute prepasses
        //    (prep / cull-stub / commandGen / prefixSum / translucentGen) now
        //    flow through ComputeEncoder (chunks 1–5). Raw cast matches the
        //    GL path (line 119) — the renderer's viewport generic is set at
        //    construction by RenderPipelineFactory and we trust the pairing.
        @SuppressWarnings({"rawtypes", "unchecked"})
        AbstractSectionRenderer rs = (AbstractSectionRenderer) this.sectionRenderer;
        rs.buildDrawCalls(viewport);

        long diagComputeEnd = DIAG_METAL ? System.nanoTime() : 0L;

        // The Metal indexed-indirect workaround reads baseInstance from the
        // shared command buffer on the CPU. Finish the compute command buffer
        // first so it never observes stale draw commands from the prior frame.
        backend.submit();
        long diagFirstSubmitEnd = DIAG_METAL ? System.nanoTime() : 0L;

        // drawCountCallBuffer is shared on Apple Silicon and submit() waits
        // for command-buffer completion.  Reading it here therefore tells the
        // GL compositor whether this exact IOSurface frame has real Voxy
        // geometry.  Delaying the very first CGLTexImageIOSurface2D bind until
        // this becomes true also avoids pinning Apple's GL texture cache to
        // the bridge's pre-render zero contents.
        this.metalFrameHasDrawableContent = hasMetalDrawCommands(viewport);

        // 5) Render pass against bridge color + Voxy-owned depth. Clears both
        //    each frame (no MC-depth import on Metal yet, so we render every
        //    LOD chunk against a fresh depth buffer — they self-occlude but
        //    don't z-test against MC's foreground terrain). Inside the pass
        //    we call MDIC's Metal-aware renderOpaque equivalent to issue
        //    the actual LOD draws via the RenderEncoder API. The bridge clear
        //    color is kept dark (near-black) so any rendered LOD geometry is
        //    visible against it; if no geometry shows, the strip stays dark.
        // The bridge is an overlay, not a replacement for Minecraft's colour
        // target. Pixels without Voxy geometry must therefore stay transparent.
        // Clearing to the environment-fog colour with alpha=1 made every hole
        // in the LOD image an opaque pale patch; as Sodium chunks appeared the
        // patches moved across the terrain as the very visible "white wave".
        // Environmental fog is applied during the final depth-aware composite
        // on the GL path; until that stage is shared with Metal, transparent
        // black is the only correct neutral clear value.
        float clearR = 0.0f;
        float clearG = 0.0f;
        float clearB = 0.0f;
        var passBuilder = me.cortex.voxy.client.core.gpu.RenderPassDesc.builder(fbw, fbh)
                .clearColor(this.metalBridge.asGpuTexture(), clearR, clearG, clearB, 0.0f);
        if (METAL_DEPTH_MRT) {
            passBuilder.clearColor(this.metalDepthBridge.asGpuTexture(), 0.0f, 0.0f, 0.0f, 0.0f);
        }
        var pass = passBuilder
                // Match RenderProperties (reverse-Z clears to 0.0, classic to
                // 1.0) so the baked depth compare in the Metal pipelines has
                // the correct far value. Hardcoding 1.0 inverts occlusion
                // under reverse-Z.
                .clearDepth(this.metalDepthTex, this.properties.clearDepth())
                .build();
        try (var enc = backend.beginRenderPass(pass)) {
            enc.setViewport(0, 0, fbw, fbh, 0.0f, 1.0f);
            // M12 close — invoke MDIC's Metal-aware draws in the same order
            // GL runPipeline uses (opaque → temporal → translucent). Iris is
            // GL-gated upstream so on non-GL the section renderer is always
            // an MDICSectionRenderer (and its viewport an MDICViewport —
            // typing follows from the RenderPipelineFactory pairing).
            // postOpaquePreTranslucent (SSAO) is skipped on Metal — SSAO
            // is M13 polish; the LOD result is intelligible without it.
            if (this.sectionRenderer instanceof me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICSectionRenderer mdic
                    && viewport instanceof me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport mv) {
                mdic.renderOpaqueMetal(enc, mv);
                mdic.renderTemporalMetal(enc, mv);
                if (!this.deferTranslucency) {
                    mdic.renderTranslucentMetal(enc, mv);
                }
            }
        }

        // Preserve terrain depth for the GL compositor.  Read D32 directly in
        // Metal so Retina frames do not copy tens of megabytes into a buffer
        // every frame.  Keep the proven buffered route as a compatibility
        // fallback if a future Metal runtime rejects depth2d reads.
        if (!METAL_DEPTH_MRT) {
            if (!this.metalDepthExport.renderDirect(backend, this.metalDepthTex,
                    this.metalDepthBridge.asGpuTexture(), fbw, fbh)) {
                mrb.copyTextureToBuffer(this.metalDepthTex, this.metalDepthReadBuffer,
                        fbw, fbh, this.metalDepthReadRowBytes);
                this.metalDepthExport.renderBuffered(backend, this.metalDepthReadBuffer,
                        this.metalDepthBridge.asGpuTexture(), fbw, fbh, this.metalDepthReadRowBytes);
            }
        }
        long diagRenderEncodeEnd = DIAG_METAL ? System.nanoTime() : 0L;
        backend.submit();
        long diagFinalSubmitEnd = DIAG_METAL ? System.nanoTime() : 0L;
        this.metalFrame++;
        if (DIAG_METAL) {
            this.metalDiagComputeNanos += diagComputeEnd - diagPhaseStart;
            this.metalDiagFirstSubmitNanos += diagFirstSubmitEnd - diagComputeEnd;
            this.metalDiagRenderEncodeNanos += diagRenderEncodeEnd - diagFirstSubmitEnd;
            this.metalDiagFinalSubmitNanos += diagFinalSubmitEnd - diagRenderEncodeEnd;
            this.metalDiagFrameCount++;
            if (this.metalDiagFrameCount >= 120) {
                double scale = 1.0 / (this.metalDiagFrameCount * 1_000_000.0);
                me.cortex.voxy.common.Logger.info(String.format(java.util.Locale.ROOT,
                        "Voxy Metal CPU phases avg ms: compute+encode=%.3f submit1=%.3f render+exportEncode=%.3f submit2=%.3f frames=%d",
                        this.metalDiagComputeNanos * scale,
                        this.metalDiagFirstSubmitNanos * scale,
                        this.metalDiagRenderEncodeNanos * scale,
                        this.metalDiagFinalSubmitNanos * scale,
                        this.metalDiagFrameCount));
                this.metalDiagComputeNanos = 0L;
                this.metalDiagFirstSubmitNanos = 0L;
                this.metalDiagRenderEncodeNanos = 0L;
                this.metalDiagFinalSubmitNanos = 0L;
                this.metalDiagFrameCount = 0;
            }
        }
        if (DIAG_METAL && (this.metalFrame % 600) == 1) {
            this.logMetalDiag(viewport, rs, fbw, fbh, clearR, clearG, clearB);
        }
    }

    private static boolean hasMetalDrawCommands(Viewport<?> viewport) {
        if (!(viewport instanceof me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport mv)
                || !(mv.drawCountCallBuffer instanceof me.cortex.voxy.client.core.metal.MetalBuffer buffer)) {
            return false;
        }
        long address = buffer.getContentsPtr();
        if (address == 0) return false;

        int opaque = org.lwjgl.system.MemoryUtil.memGetInt(address + 12L);
        int translucent = org.lwjgl.system.MemoryUtil.memGetInt(address + 16L);
        int temporal = org.lwjgl.system.MemoryUtil.memGetInt(address + 20L);
        return opaque > 0 || translucent > 0 || temporal > 0;
    }

    /** Temporary Metal-path diagnostics, gated by -Dvoxy.metal.diag=true. */
    private static final boolean DIAG_METAL =
            Boolean.parseBoolean(System.getProperty("voxy.metal.diag", "false"))
                    || "1".equals(System.getenv("VOXY_METAL_DIAG"));
    private static final boolean METAL_DEPTH_MRT =
            !"0".equals(System.getenv("VOXY_METAL_DEPTH_MRT"));

    private void logMetalDiag(Viewport<?> viewport,
                              AbstractSectionRenderer<?, ?> rs,
                              int fbw, int fbh,
                              float clearR, float clearG, float clearB) {
        try {
            var backend = me.cortex.voxy.client.core.gpu.RenderBackendFactory.get();
            int sections = -1;
            try {
                sections = rs.getGeometryManager().getSectionCount();
            } catch (Throwable ignored) {
            }
            String counts = "n/a";
            if (viewport instanceof me.cortex.voxy.client.core.rendering.section.backend.mdic.MDICViewport mv
                    && mv.drawCountCallBuffer instanceof me.cortex.voxy.client.core.metal.MetalBuffer mb
                    && mb.getContentsPtr() != 0) {
                long base = mb.getContentsPtr();
                counts = "opaque=" + org.lwjgl.system.MemoryUtil.memGetInt(base + 12)
                        + " translucent=" + org.lwjgl.system.MemoryUtil.memGetInt(base + 16)
                        + " temporal=" + org.lwjgl.system.MemoryUtil.memGetInt(base + 20);
            }
            String pixel = "n/a";
            if (backend instanceof me.cortex.voxy.client.core.metal.MetalRenderBackend mrb
                    && this.metalBridge != null) {
                try {
                    byte[] px = mrb.readPixelsRGBA8(this.metalBridge.asGpuTexture(),
                            Math.max(fbw / 2, 0), Math.max(fbh / 2, 0), 1, 1);
                    pixel = "rgba=(" + (px[0] & 0xFF) + "," + (px[1] & 0xFF)
                            + "," + (px[2] & 0xFF) + "," + (px[3] & 0xFF) + ")"
                            + " clear~=(" + Math.round(clearR * 255) + ","
                            + Math.round(clearG * 255) + "," + Math.round(clearB * 255) + ")";
                } catch (Throwable t) {
                    pixel = "readback-failed: " + t.getMessage();
                }
            }
            me.cortex.voxy.common.Logger.info("Voxy Metal diag frame=" + this.metalFrame
                    + " viewport=" + fbw + "x" + fbh
                    + " bridge=" + (this.metalBridge == null ? "null"
                            : this.metalBridge.width() + "x" + this.metalBridge.height())
                    + " sections=" + sections + " counts[" + counts + "]"
                    + " centerPixel " + pixel
                    + " renderer=" + (rs == null ? "null" : rs.getClass().getSimpleName()));
        } catch (Throwable t) {
            me.cortex.voxy.common.Logger.warn("Voxy Metal diag failed", t);
        }
    }

    /** Accessor for the compositing mixin so it can grab the bridge's GL texture name. */
    public me.cortex.voxy.client.core.interop.IOSurfaceBridge metalBridge() {
        return this.metalBridge;
    }

    /** RGB24-packed Metal terrain depth, shared with the GL compositor. */
    public me.cortex.voxy.client.core.interop.IOSurfaceBridge metalDepthBridge() {
        return this.metalDepthBridge;
    }

    /** Whether the bridge contains drawable output from the latest Metal frame. */
    public boolean metalFrameHasDrawableContent() {
        return this.metalFrameHasDrawableContent;
    }

    public void addDebug(List<String> debug) {
        this.sectionRenderer.addDebug(debug);
        this.traversal.addDebug(debug);
        RenderStatistics.addDebug(debug);
    }

    //Binds the framebuffer and any other bindings needed for rendering
    public abstract void setupAndBindOpaque(Viewport<?> viewport);
    public abstract void setupAndBindTranslucent(Viewport<?> viewport);


    public void bindUniforms() {
        this.bindUniforms(-1);
    }

    public void bindUniforms(int index) {
    }

    public boolean hasTAA() {
        return false;
    }

    //null means no function, otherwise return the taa injection function
    public String taaFunction(String functionName) {
        return this.taaFunction(-1, functionName);
    }

    public String taaFunction(int uboBindingPoint, String functionName) {
        return null;
    }

    //null means dont transform the shader
    public String patchOpaqueShader(AbstractSectionRenderer<?,?> renderer, String input) {
        return null;
    }

    //Returning null means apply the same patch as the opaque
    public String patchTranslucentShader(AbstractSectionRenderer<?,?> renderer, String input) {
        return null;
    }

    //Null means no scaling factor
    public float[] getRenderScalingFactor() {return null;}

}
