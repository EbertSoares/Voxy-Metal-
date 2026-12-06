package me.cortex.voxy.client.core.interop;

import me.cortex.voxy.client.core.metal.MetalNative;
import me.cortex.voxy.common.Logger;
import net.minecraft.client.Minecraft;

import static org.lwjgl.opengl.GL11C.GL_BLEND;
import static org.lwjgl.opengl.GL11C.GL_CULL_FACE;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_FALSE;
import static org.lwjgl.opengl.GL11C.GL_LINEAR;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_ONE;
import static org.lwjgl.opengl.GL11C.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_SCISSOR_TEST;
import static org.lwjgl.opengl.GL11C.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_WRAP_S;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_WRAP_T;
import static org.lwjgl.opengl.GL11C.GL_TRIANGLES;
import static org.lwjgl.opengl.GL11C.GL_TRUE;
import static org.lwjgl.opengl.GL11C.glBlendFunc;
import static org.lwjgl.opengl.GL11C.glGetInteger;
import static org.lwjgl.opengl.GL11C.glBindTexture;
import static org.lwjgl.opengl.GL11C.glDisable;
import static org.lwjgl.opengl.GL11C.glDrawArrays;
import static org.lwjgl.opengl.GL11C.glEnable;
import static org.lwjgl.opengl.GL11C.glIsEnabled;
import static org.lwjgl.opengl.GL11C.glTexParameteri;
import static org.lwjgl.opengl.GL11C.glDeleteTextures;
import static org.lwjgl.opengl.GL11C.glGenTextures;
import static org.lwjgl.opengl.GL11C.glViewport;
import static org.lwjgl.opengl.GL12C.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL13C.GL_ACTIVE_TEXTURE;
import static org.lwjgl.opengl.GL13C.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13C.glActiveTexture;
import static org.lwjgl.opengl.GL14C.GL_BLEND_DST_ALPHA;
import static org.lwjgl.opengl.GL14C.GL_BLEND_DST_RGB;
import static org.lwjgl.opengl.GL14C.GL_BLEND_SRC_ALPHA;
import static org.lwjgl.opengl.GL14C.GL_BLEND_SRC_RGB;
import static org.lwjgl.opengl.GL14C.glBlendFuncSeparate;
import static org.lwjgl.opengl.GL20C.GL_COMPILE_STATUS;
import static org.lwjgl.opengl.GL20C.GL_CURRENT_PROGRAM;
import static org.lwjgl.opengl.GL20C.GL_FRAGMENT_SHADER;
import static org.lwjgl.opengl.GL20C.GL_LINK_STATUS;
import static org.lwjgl.opengl.GL20C.GL_VERTEX_SHADER;
import static org.lwjgl.opengl.GL20C.glAttachShader;
import static org.lwjgl.opengl.GL20C.glCompileShader;
import static org.lwjgl.opengl.GL20C.glCreateProgram;
import static org.lwjgl.opengl.GL20C.glCreateShader;
import static org.lwjgl.opengl.GL20C.glDeleteProgram;
import static org.lwjgl.opengl.GL20C.glDeleteShader;
import static org.lwjgl.opengl.GL20C.glGetProgramInfoLog;
import static org.lwjgl.opengl.GL20C.glGetProgrami;
import static org.lwjgl.opengl.GL20C.glGetShaderInfoLog;
import static org.lwjgl.opengl.GL20C.glGetShaderi;
import static org.lwjgl.opengl.GL20C.glGetUniformLocation;
import static org.lwjgl.opengl.GL20C.glLinkProgram;
import static org.lwjgl.opengl.GL20C.glShaderSource;
import static org.lwjgl.opengl.GL20C.glUniform1i;
import static org.lwjgl.opengl.GL20C.glUseProgram;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30C.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_READ_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_COMPLETE;
import static org.lwjgl.opengl.GL30C.GL_VERTEX_ARRAY_BINDING;
import static org.lwjgl.opengl.GL30C.glBindVertexArray;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;
import static org.lwjgl.opengl.GL30C.glCheckFramebufferStatus;
import static org.lwjgl.opengl.GL30C.glDeleteFramebuffers;
import static org.lwjgl.opengl.GL30C.glDeleteVertexArrays;
import static org.lwjgl.opengl.GL30C.glFramebufferTexture2D;
import static org.lwjgl.opengl.GL30C.glGenFramebuffers;
import static org.lwjgl.opengl.GL30C.glGenVertexArrays;
import static org.lwjgl.opengl.GL33C.GL_SAMPLER_BINDING;
import static org.lwjgl.opengl.GL33C.glBindSampler;

/**
 * Composites a Voxy IOSurfaceBridge's contents into the currently bound
 * GL_DRAW_FRAMEBUFFER. Lazy-binds the IOSurface to a GL_TEXTURE_RECTANGLE
 * once (via {@code CGLTexImageIOSurface2D}) and reuses a transient source
 * FBO with that texture as COLOR_ATTACHMENT0.
 *
 * Caller responsibility: must invoke from a code path where MC's main
 * render target FBO is the active GL_DRAW_FRAMEBUFFER. Verified call
 * sites are inside Sodium's chunk render (mixin into
 * {@code DefaultChunkRenderer.render} BEFORE its end() call) — there MC
 * has bound the main RT for chunk drawing. Calling from
 * {@code LevelRenderer.renderLevel}'s RETURN doesn't work because by
 * then MC has already unbound to FBO 0, so a blit there ends up in the
 * window backbuffer (which MC then overwrites with its own RT→window
 * blit, hiding our output).
 */
public final class IOSurfaceBridgeCompositor {

    private static final int GL_TEXTURE_RECTANGLE = 0x84F5;
    private static final int GL_TEXTURE_BINDING_RECTANGLE = 0x84F6;

    private static int compositeFbo;
    private static int compositeGlTex;
    private static int compositeProgram;
    private static int compositeVao;
    private static int depthCompositeProgram;
    private static int depthUniformColor;
    private static int depthUniformDepth;
    private static int depthUniformSize;
    private static int depthUniformInvVoxyMvp;
    private static int depthUniformMcMvp;
    private static int depthUniformTerrainMask;
    private static int depthUniformVanillaClear;
    private static int depthCompositeGlTex;
    private static int terrainDepthSnapshotFbo;
    private static int terrainDepthSnapshotTex;
    private static int terrainDepthSnapshotProgram;
    private static int terrainDepthSnapshotWidth;
    private static int terrainDepthSnapshotHeight;
    private static int chunkVolumeFbo;
    private static int chunkVolumeDepthTex;
    private static int chunkVolumeProgram;
    private static int chunkVolumePositionBuffer;
    private static int chunkVolumePositionTex;
    private static int chunkVolumeWidth;
    private static int chunkVolumeHeight;
    private static int chunkVolumeUniformMvp;
    private static int chunkVolumeUniformBaseSection;
    private static int chunkVolumeUniformPositions;
    private static int chunkVolumeUniformDepthBias;
    private static int depthUniformChunkVolume;
    private static int depthUniformChunkVolumeClear;
    private static long boundDepthIoSurface;
    private static IOSurfaceBridge boundDepthBridge;
    private static long boundIoSurface;
    private static IOSurfaceBridge boundBridge;
    private static int consecutiveBindFailures;
    private static int blitFrameCounter;
    private static boolean disabled;
    private static boolean loggedMainAttachments;
    private static long diagBridgeSyncNanos;
    private static long diagTerrainSnapshotNanos;
    private static long diagChunkVolumeNanos;
    private static long diagCompositeNanos;
    private static int diagCompositeFrames;

    private IOSurfaceBridgeCompositor() {}

    /**
     * Composite colour and the matching Metal depth into Minecraft's main
     * render target.  The depth is unprojected through the exact Voxy matrix
     * and reprojected through Minecraft's matrix before being written to
     * gl_FragDepth, so already-rendered near chunks win the normal depth test.
     * This is the cross-API equivalent of NormalRenderPipeline.finish().
     */
    public static boolean compositeDepthAware(IOSurfaceBridge colorBridge,
                                              IOSurfaceBridge depthBridge,
                                              me.cortex.voxy.client.core.rendering.Viewport<?> viewport,
                                              int vanillaDepthTexture,
                                              long[] visibleSections) {
        if ("1".equals(System.getenv("VOXY_SKIP_COMPOSITE"))) return false;
        if (disabled || colorBridge == null || depthBridge == null || viewport == null) return false;
        if (vanillaDepthTexture <= 0) return false;
        if (colorBridge.ioSurfaceHandle() == 0 || depthBridge.ioSurfaceHandle() == 0) return false;
        if (colorBridge.width() != depthBridge.width() || colorBridge.height() != depthBridge.height()) return false;

        if (compositeGlTex == 0 || boundBridge != colorBridge
                || boundIoSurface != colorBridge.ioSurfaceHandle()) {
            if (!rebind(colorBridge)) return false;
        }
        if (depthCompositeGlTex == 0 || boundDepthBridge != depthBridge
                || boundDepthIoSurface != depthBridge.ioSurfaceHandle()) {
            if (!rebindDepth(depthBridge)) return false;
        }
        if (!ensureDepthCompositeProgram()) return false;

        long diagPhaseStart = DIAG_GL ? System.nanoTime() : 0L;
        // Respecifying both IOSurfaces is required for Apple's GL texture
        // cache to observe the most recent external Metal writes.
        int savedActiveForSync = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int savedRectForSync = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
        boolean colorOk = colorBridge.bindToGlTexture(compositeGlTex);
        boolean depthOk = depthBridge.bindToGlTexture(depthCompositeGlTex);
        glBindTexture(GL_TEXTURE_RECTANGLE, savedRectForSync);
        glActiveTexture(savedActiveForSync);
        if (!colorOk || !depthOk) return false;
        long diagBridgeSyncEnd = DIAG_GL ? System.nanoTime() : 0L;

        var mainTarget = Minecraft.getInstance().getMainRenderTarget();
        int width = mainTarget.width;
        int height = mainTarget.height;
        if (width <= 0 || height <= 0
                || width != colorBridge.width() || height != colorBridge.height()) return false;
        int mainFbo = resolveMainRenderTargetFbo(mainTarget);
        if (mainFbo <= 0) return false;

        // The original OpenGL pipeline first converts the already-rendered
        // Minecraft terrain depth into a stencil coverage mask, then permits
        // Voxy only where that stencil says "no vanilla terrain". The main
        // 26.1.2 framebuffer on macOS has no stencil attachment, so preserve
        // the same per-pixel rule in a small R32F snapshot. Sampling the live
        // depth attachment while writing it would be a feedback loop; the
        // detached snapshot keeps the operation defined on GL 4.1.
        if (!snapshotTerrainDepth(vanillaDepthTexture, width, height)) return false;
        long diagTerrainSnapshotEnd = DIAG_GL ? System.nanoTime() : 0L;
        if (!rasterizeChunkVolumes(viewport, visibleSections, width, height)) return false;
        long diagChunkVolumeEnd = DIAG_GL ? System.nanoTime() : 0L;

        int previousReadFbo = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int previousDrawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousActiveTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        boolean blend = glIsEnabled(GL_BLEND);
        boolean depth = glIsEnabled(GL_DEPTH_TEST);
        boolean stencil = glIsEnabled(GL_STENCIL_TEST);
        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
        int previousDepthFunc = glGetInteger(org.lwjgl.opengl.GL11C.GL_DEPTH_FUNC);
        boolean previousDepthMask = org.lwjgl.opengl.GL11C.glGetBoolean(org.lwjgl.opengl.GL11C.GL_DEPTH_WRITEMASK);
        int blendSrcRgb = glGetInteger(GL_BLEND_SRC_RGB);
        int blendDstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int blendSrcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA);
        int blendDstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);

        glActiveTexture(GL_TEXTURE0);
        int previousRect0 = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
        int previousSampler0 = glGetInteger(GL_SAMPLER_BINDING);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE1);
        int previousRect1 = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
        int previousSampler1 = glGetInteger(GL_SAMPLER_BINDING);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE2);
        int previousTexture2d2 = glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        int previousSampler2 = glGetInteger(GL_SAMPLER_BINDING);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE3);
        int previousTexture2d3 = glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        int previousSampler3 = glGetInteger(GL_SAMPLER_BINDING);

        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var oldViewport = stack.mallocInt(4);
            org.lwjgl.opengl.GL11C.glGetIntegerv(org.lwjgl.opengl.GL11C.GL_VIEWPORT, oldViewport);
            var matrix = stack.mallocFloat(16);

            glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, mainFbo);
            if (!loggedMainAttachments) {
                loggedMainAttachments = true;
                int depthName = org.lwjgl.opengl.GL30C.glGetFramebufferAttachmentParameteri(
                        org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER,
                        org.lwjgl.opengl.GL30C.GL_DEPTH_ATTACHMENT,
                        org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
                int stencilName = org.lwjgl.opengl.GL30C.glGetFramebufferAttachmentParameteri(
                        org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER,
                        org.lwjgl.opengl.GL30C.GL_STENCIL_ATTACHMENT,
                        org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
                Logger.info("IOSurfaceBridgeCompositor: main FBO " + mainFbo
                        + " depthAttachment=" + depthName + " stencilAttachment=" + stencilName);
            }
            glViewport(0, 0, width, height);
            glEnable(GL_DEPTH_TEST);
            // The Metal LOD and the vanilla chunk often describe the exact
            // same top surface in the overlap ring. LEQUAL lets the later LOD
            // replace that already-rendered vanilla pixel, exposing Voxy's
            // different lighting as a bright moving sheet. A strict compare
            // keeps equal vanilla geometry and only fills genuinely nearer or
            // previously empty pixels.
            org.lwjgl.opengl.GL11C.glDepthFunc(org.lwjgl.opengl.GL11C.GL_LESS);
            org.lwjgl.opengl.GL11C.glDepthMask(true);
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_SCISSOR_TEST);
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA,
                    GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

            glUseProgram(depthCompositeProgram);
            glBindVertexArray(compositeVao);
            glActiveTexture(GL_TEXTURE0);
            glBindSampler(0, 0);
            glBindTexture(GL_TEXTURE_RECTANGLE, compositeGlTex);
            glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE1);
            glBindSampler(1, 0);
            glBindTexture(GL_TEXTURE_RECTANGLE, depthCompositeGlTex);
            glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE2);
            glBindSampler(2, 0);
            org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                    terrainDepthSnapshotTex);
            glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE3);
            glBindSampler(3, 0);
            org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                    chunkVolumeDepthTex);

            glUniform1i(depthUniformColor, 0);
            glUniform1i(depthUniformDepth, 1);
            glUniform1i(depthUniformTerrainMask, 2);
            glUniform1i(depthUniformChunkVolume, 3);
            org.lwjgl.opengl.GL20C.glUniform1f(depthUniformVanillaClear, viewport.clearDepth());
            org.lwjgl.opengl.GL20C.glUniform1f(depthUniformChunkVolumeClear,
                    1.0f - viewport.clearDepth());
            org.lwjgl.opengl.GL20C.glUniform2f(depthUniformSize, width, height);
            new org.joml.Matrix4f(viewport.MVP)
                    .translate(-viewport.innerTranslation.x, -viewport.innerTranslation.y, -viewport.innerTranslation.z)
                    .invert()
                    .get(matrix);
            org.lwjgl.opengl.GL20C.glUniformMatrix4fv(depthUniformInvVoxyMvp, false, matrix);
            // The point recovered by invVoxyMvp is expressed in the same
            // section-relative space used by MDIC before its camera-subsection
            // translation. Apply that identical translation to the vanilla
            // projection as well; omitting it shifts depth by up to 32 blocks
            // and makes the LOD sheet incorrectly win over nearby chunks.
            new org.joml.Matrix4f(viewport.vanillaProjection)
                    .mul(viewport.modelView)
                    .translate(-viewport.innerTranslation.x,
                            -viewport.innerTranslation.y,
                            -viewport.innerTranslation.z)
                    .get(matrix);
            org.lwjgl.opengl.GL20C.glUniformMatrix4fv(depthUniformMcMvp, false, matrix);
            glDrawArrays(org.lwjgl.opengl.GL11C.GL_TRIANGLE_STRIP, 0, 4);

            glViewport(oldViewport.get(0), oldViewport.get(1), oldViewport.get(2), oldViewport.get(3));
        } finally {
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_RECTANGLE, previousRect0);
            glBindSampler(0, previousSampler0);
            glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_RECTANGLE, previousRect1);
            glBindSampler(1, previousSampler1);
            glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE2);
            org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                    previousTexture2d2);
            glBindSampler(2, previousSampler2);
            glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE3);
            org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                    previousTexture2d3);
            glBindSampler(3, previousSampler3);
            glActiveTexture(previousActiveTexture);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            org.lwjgl.opengl.GL11C.glDepthFunc(previousDepthFunc);
            org.lwjgl.opengl.GL11C.glDepthMask(previousDepthMask);
            glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
            restoreCapability(GL_BLEND, blend);
            restoreCapability(GL_DEPTH_TEST, depth);
            restoreCapability(GL_STENCIL_TEST, stencil);
            restoreCapability(GL_CULL_FACE, cull);
            restoreCapability(GL_SCISSOR_TEST, scissor);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previousReadFbo);
            glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, previousDrawFbo);
        }

        blitFrameCounter++;
        if (DIAG_GL) {
            long diagCompositeEnd = System.nanoTime();
            diagBridgeSyncNanos += diagBridgeSyncEnd - diagPhaseStart;
            diagTerrainSnapshotNanos += diagTerrainSnapshotEnd - diagBridgeSyncEnd;
            diagChunkVolumeNanos += diagChunkVolumeEnd - diagTerrainSnapshotEnd;
            diagCompositeNanos += diagCompositeEnd - diagChunkVolumeEnd;
            diagCompositeFrames++;
            if (diagCompositeFrames >= 120) {
                double scale = 1.0 / (diagCompositeFrames * 1_000_000.0);
                Logger.info(String.format(java.util.Locale.ROOT,
                        "Voxy GL composite CPU phases avg ms: IOSurfaceBind=%.3f terrainSnapshot=%.3f chunkVolume=%.3f finalComposite=%.3f frames=%d",
                        diagBridgeSyncNanos * scale,
                        diagTerrainSnapshotNanos * scale,
                        diagChunkVolumeNanos * scale,
                        diagCompositeNanos * scale,
                        diagCompositeFrames));
                diagBridgeSyncNanos = 0L;
                diagTerrainSnapshotNanos = 0L;
                diagChunkVolumeNanos = 0L;
                diagCompositeNanos = 0L;
                diagCompositeFrames = 0;
            }
        }
        if ((blitFrameCounter % 600) == 1) {
            Logger.info("IOSurfaceBridgeCompositor: depth-aware Metal composite size "
                    + width + "x" + height + " frame=" + blitFrameCounter);
        }
        return true;
    }

    /** Composite the bridge's contents into the currently bound DRAW framebuffer. */
    public static void composite(IOSurfaceBridge bridge) {
        if ("1".equals(System.getenv("VOXY_SKIP_COMPOSITE"))) return;
        if (disabled || bridge == null || bridge.ioSurfaceHandle() == 0) return;

        // (Re)bind on first use, when the bridge object was re-allocated
        // (resize), or when the IOSurface handle changed. The bridge identity
        // check matters: a re-allocated bridge can reuse the same numeric
        // IOSurface address, which would otherwise skip the rebind and leave
        // the GL texture dangling on a released surface.
        if (compositeGlTex == 0 || boundBridge != bridge || boundIoSurface != bridge.ioSurfaceHandle()) {
            if (!rebind(bridge)) {
                disabled = true;
                return;
            }
        }

        // Apple's GL texture cache does not consistently observe external
        // Metal writes to an IOSurface after the initial bind. Re-specifying
        // the IOSurface each frame invalidates that stale cache and prevents
        // alternating old/new LOD frames. The result is checked: repeated
        // failures mean the share is broken, so stop blitting instead of
        // covering the frame with stale content.
        int previousActiveTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int previousRectangleTexture = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
        if (!bridge.bindToGlTexture(compositeGlTex)) {
            glBindTexture(GL_TEXTURE_RECTANGLE, previousRectangleTexture);
            glActiveTexture(previousActiveTexture);
            if (++consecutiveBindFailures >= 3 && !rebind(bridge)) {
                Logger.error("IOSurfaceBridgeCompositor: per-frame bind keeps failing, composite disabled");
                disabled = true;
            }
            return;
        }
        consecutiveBindFailures = 0;
        glBindTexture(GL_TEXTURE_RECTANGLE, previousRectangleTexture);
        glActiveTexture(previousActiveTexture);

        var mc = Minecraft.getInstance();
        var mainRenderTarget = mc.getMainRenderTarget();
        int fbw = mainRenderTarget.width;
        int fbh = mainRenderTarget.height;
        // During boot/resize the main RT can be 0-sized; blitting that would
        // clobber GL state for no pixels. Skip the frame instead.
        if (fbw <= 0 || fbh <= 0) return;
        // The bridge is sized to the Voxy viewport; if it drifted from the
        // main RT (boot, window resize), skip rather than stretch garbage.
        if (bridge.width() != fbw || bridge.height() != fbh) return;

        int prevReadFb = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int prevDrawFb = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);

        // Sodium enters this hook with DRAW_FRAMEBUFFER=0 on current
        // Minecraft. The level, however, is rendered into Minecraft's main
        // RenderTarget. Writing the IOSurface to FBO 0 makes the bridge cover
        // the window backbuffer and then get combined out of order, producing
        // the black frame/horizon strips seen on macOS. Resolve and bind the
        // actual FBO which backs the main color texture instead.
        int mainDrawFbo = resolveMainRenderTargetFbo(mainRenderTarget);
        if (mainDrawFbo <= 0) {
            Logger.warn("IOSurfaceBridgeCompositor: main RenderTarget FBO unresolved; skipping frame instead of corrupting FBO 0");
            return;
        }

        glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, mainDrawFbo);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, compositeFbo);
        if (DIAG_GL && (blitFrameCounter % 600) == 0) {
            logGlReadback(bridge, fbw, fbh, mainDrawFbo, prevReadFb, prevDrawFb);
        }

        // A framebuffer blit is always an opaque copy: it ignores blending.
        // That used to replace Minecraft's sky/terrain with the bridge clear
        // colour anywhere Voxy had no fragment, producing the moving white
        // loading wave. Draw the IOSurface as a premultiplied-alpha overlay
        // instead. Empty bridge pixels are transparent; Sodium's following
        // passes still draw near chunks on top. The shader also performs the
        // Metal(top-left) -> GL(bottom-left) Y flip.
        compositeTransparentOverlay(fbw, fbh);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, prevReadFb);
        glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, prevDrawFb);

        blitFrameCounter++;
        if ((blitFrameCounter % 600) == 1) {
            Logger.info("IOSurfaceBridgeCompositor: blit to MC main RenderTarget (fbo="
                    + mainDrawFbo + ", previous=" + prevDrawFb + ") size "
                    + fbw + "x" + fbh + " frame=" + blitFrameCounter);
        }
    }

    private static void compositeTransparentOverlay(int width, int height) {
        if (compositeProgram == 0 || compositeVao == 0) return;

        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousActiveTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int previousRectangleTexture = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
        int previousSampler = glGetInteger(GL_SAMPLER_BINDING);

        boolean blend = glIsEnabled(GL_BLEND);
        boolean depth = glIsEnabled(GL_DEPTH_TEST);
        boolean stencil = glIsEnabled(GL_STENCIL_TEST);
        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
        int blendSrcRgb = glGetInteger(GL_BLEND_SRC_RGB);
        int blendDstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int blendSrcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA);
        int blendDstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);

        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var oldViewport = stack.mallocInt(4);
            org.lwjgl.opengl.GL11C.glGetIntegerv(org.lwjgl.opengl.GL11C.GL_VIEWPORT, oldViewport);

            glViewport(0, 0, width, height);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_SCISSOR_TEST);
            glEnable(GL_BLEND);
            // The Metal bridge contains premultiplied translucent output and
            // regular opaque output (alpha=1), so this equation handles both.
            glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA,
                    GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

            glUseProgram(compositeProgram);
            glBindVertexArray(compositeVao);
            // Sodium leaves its terrain sampler on unit 0. Rectangle textures
            // cannot use mipmap filters, so that sampler makes the IOSurface
            // incomplete on Apple's driver ("texture unloadable"). Use the
            // texture's own non-mip filter for this draw, then restore it.
            glBindSampler(0, 0);
            glBindTexture(GL_TEXTURE_RECTANGLE, compositeGlTex);
            glDrawArrays(GL_TRIANGLES, 0, 3);

            glViewport(oldViewport.get(0), oldViewport.get(1),
                    oldViewport.get(2), oldViewport.get(3));
        } finally {
            glBindTexture(GL_TEXTURE_RECTANGLE, previousRectangleTexture);
            glBindSampler(0, previousSampler);
            glActiveTexture(previousActiveTexture);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
            restoreCapability(GL_BLEND, blend);
            restoreCapability(GL_DEPTH_TEST, depth);
            restoreCapability(GL_STENCIL_TEST, stencil);
            restoreCapability(GL_CULL_FACE, cull);
            restoreCapability(GL_SCISSOR_TEST, scissor);
        }
    }

    private static void restoreCapability(int capability, boolean enabled) {
        if (enabled) glEnable(capability); else glDisable(capability);
    }

    private static int cachedMainFbo = -1;
    private static Object cachedMainColorTexture;
    private static java.lang.reflect.Field firstFboIdField;

    /** Temporary diagnostic, gated by VOXY_METAL_DIAG=1. */
    private static final boolean DIAG_GL =
            Boolean.parseBoolean(System.getProperty("voxy.metal.diag", "false"))
                    || "1".equals(System.getenv("VOXY_METAL_DIAG"));

    /**
     * Reads one pixel back through the GL side of the bridge (proves what the
     * compositor actually sees, as opposed to the Metal-side readback which
     * only proves the render pass painted). Called with READ=compositeFbo
     * already bound; leaves bindings untouched.
     */
    private static void logGlReadback(IOSurfaceBridge bridge, int fbw, int fbh,
                                      int mainDrawFbo, int prevReadFb, int prevDrawFb) {
        java.nio.ByteBuffer px = org.lwjgl.system.MemoryUtil.memAlloc(4);
        try {
            org.lwjgl.opengl.GL11C.nglReadPixels(fbw / 2, fbh / 2, 1, 1,
                    org.lwjgl.opengl.GL11C.GL_RGBA,
                    org.lwjgl.opengl.GL11C.GL_UNSIGNED_BYTE,
                    org.lwjgl.system.MemoryUtil.memAddress(px));
            Logger.info("Voxy composite GL readback center rgba=("
                    + (px.get(0) & 0xFF) + "," + (px.get(1) & 0xFF) + ","
                    + (px.get(2) & 0xFF) + "," + (px.get(3) & 0xFF) + ")"
                    + " bridge=" + bridge.width() + "x" + bridge.height()
                    + " mainRT=" + fbw + "x" + fbh
                    + " mainFbo=" + mainDrawFbo
                    + " prevRead/Draw=" + prevReadFb + "/" + prevDrawFb
                    + " ioSurface=0x" + Long.toHexString(bridge.ioSurfaceHandle())
                    + " glTex=" + compositeGlTex + " srcFbo=" + compositeFbo);
        } catch (Throwable t) {
            Logger.warn("Voxy composite GL readback failed", t);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(px);
        }
    }

    /**
     * Minecraft 26.1.2 does not expose the GL FBO id of a RenderTarget.
     * Its OpenGL color texture stores the id in GlTexture.firstFboId.
     */
    private static int resolveMainRenderTargetFbo(com.mojang.blaze3d.pipeline.RenderTarget renderTarget) {
        try {
            Object colorTexture = renderTarget.getColorTexture();
            if (colorTexture == null) return -1;
            if (colorTexture == cachedMainColorTexture && cachedMainFbo > 0) {
                return cachedMainFbo;
            }

            cachedMainColorTexture = colorTexture;
            if (firstFboIdField == null
                    || !firstFboIdField.getDeclaringClass().isInstance(colorTexture)) {
                firstFboIdField = null;
                Class<?> type = colorTexture.getClass();
                while (type != null && type != Object.class) {
                    try {
                        firstFboIdField = type.getDeclaredField("firstFboId");
                        firstFboIdField.setAccessible(true);
                        break;
                    } catch (NoSuchFieldException ignored) {
                        type = type.getSuperclass();
                    }
                }
            }

            if (firstFboIdField == null) {
                Logger.warn("IOSurfaceBridgeCompositor: firstFboId not found on "
                        + colorTexture.getClass().getName());
                return -1;
            }

            int fbo = firstFboIdField.getInt(colorTexture);
            if (fbo > 0) cachedMainFbo = fbo;
            return fbo;
        } catch (Throwable error) {
            Logger.warn("IOSurfaceBridgeCompositor: failed to resolve main RenderTarget FBO", error);
            return -1;
        }
    }

    private static boolean rebind(IOSurfaceBridge bridge) {
        if (!ensureCompositeProgram()) return false;
        if (compositeGlTex != 0) {
            glDeleteTextures(compositeGlTex);
            compositeGlTex = 0;
        }
        if (compositeFbo != 0) {
            glDeleteFramebuffers(compositeFbo);
            compositeFbo = 0;
        }
        if (MetalNative.cglGetCurrentContext() == 0) {
            Logger.warn("IOSurfaceBridgeCompositor: no current CGL context — composite disabled");
            return false;
        }
        compositeGlTex = glGenTextures();
        if (compositeGlTex == 0) {
            Logger.error("IOSurfaceBridgeCompositor: glGenTextures returned 0");
            return false;
        }
        int rectTarget = GL_TEXTURE_RECTANGLE;
        glBindTexture(rectTarget, compositeGlTex);
        // The depth-aware compositor's FXAA uses fractional rectangle-texture
        // coordinates.  NEAREST collapses those taps back onto integer texels
        // and leaves distant LOD silhouettes visibly stair-stepped.  Keep the
        // separate depth bridge nearest-filtered, but expose bilinear colour
        // samples for the isolated LOD layer.
        glTexParameteri(rectTarget, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(rectTarget, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(rectTarget, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(rectTarget, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        if (!bridge.bindToGlTexture(compositeGlTex)) {
            Logger.error("IOSurfaceBridgeCompositor: bindToGlTexture failed");
            glDeleteTextures(compositeGlTex);
            compositeGlTex = 0;
            return false;
        }
        boundIoSurface = bridge.ioSurfaceHandle();
        boundBridge = bridge;

        compositeFbo = glGenFramebuffers();
        int prevReadFb = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, compositeFbo);
        glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                rectTarget, compositeGlTex, 0);
        int status = glCheckFramebufferStatus(GL_READ_FRAMEBUFFER);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, prevReadFb);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            Logger.error("IOSurfaceBridgeCompositor: source FBO incomplete (status=0x"
                    + Integer.toHexString(status) + ")");
            glDeleteFramebuffers(compositeFbo);
            compositeFbo = 0;
            glDeleteTextures(compositeGlTex);
            compositeGlTex = 0;
            return false;
        }

        Logger.info("IOSurfaceBridgeCompositor: bridge bound to GL tex " + compositeGlTex
                + ", composite FBO " + compositeFbo + " (status=COMPLETE), ready");
        return true;
    }

    private static boolean rebindDepth(IOSurfaceBridge bridge) {
        if (depthCompositeGlTex != 0) {
            glDeleteTextures(depthCompositeGlTex);
            depthCompositeGlTex = 0;
        }
        int previousActive = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE1);
        int previousRect = glGetInteger(GL_TEXTURE_BINDING_RECTANGLE);
        depthCompositeGlTex = glGenTextures();
        glBindTexture(GL_TEXTURE_RECTANGLE, depthCompositeGlTex);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        boolean ok = bridge.bindToGlTexture(depthCompositeGlTex);
        glBindTexture(GL_TEXTURE_RECTANGLE, previousRect);
        glActiveTexture(previousActive);
        if (!ok) {
            glDeleteTextures(depthCompositeGlTex);
            depthCompositeGlTex = 0;
            return false;
        }
        boundDepthBridge = bridge;
        boundDepthIoSurface = bridge.ioSurfaceHandle();
        return true;
    }

    private static boolean ensureDepthCompositeProgram() {
        if (depthCompositeProgram != 0 && compositeVao != 0) return true;
        if (!ensureCompositeProgram()) return false;

        final String vertexSource = "#version 410 core\n"
                + "out vec2 screenUv;\n"
                + "void main(){\n"
                + "  vec2 p;\n"
                + "  if(gl_VertexID==0) p=vec2(-1,-1); else if(gl_VertexID==1) p=vec2(1,-1);\n"
                + "  else if(gl_VertexID==2) p=vec2(-1,1); else p=vec2(1,1);\n"
                + "  screenUv=p*0.5+0.5; gl_Position=vec4(p,0,1);\n"
                + "}\n";
        final String debugDepthDefine = "1".equals(System.getenv("VOXY_DEBUG_DEPTH"))
                ? "#define VOXY_DEBUG_DEPTH 1\n" : "";
        final String lodAaDefine = "0".equals(System.getenv("VOXY_LOD_FXAA"))
                ? "" : "#define VOXY_LOD_FXAA 1\n";
        final String boundDebugDefine = "1".equals(System.getenv("VOXY_BOUND_DEBUG"))
                ? "#define VOXY_BOUND_DEBUG 1\n" : "";
        final String fragmentSource = "#version 410 core\n" + debugDepthDefine + lodAaDefine
                + boundDebugDefine
                + "uniform sampler2DRect colorBridge;\n"
                + "uniform sampler2DRect depthBridge;\n"
                + "uniform sampler2D terrainDepthMask;\n"
                + "uniform sampler2D chunkVolumeDepth;\n"
                + "uniform float vanillaClearDepth;\n"
                + "uniform float chunkVolumeClearDepth;\n"
                + "uniform vec2 bridgeSize;\n"
                + "uniform mat4 invVoxyMvp;\n"
                + "uniform mat4 mcMvp;\n"
                + "in vec2 screenUv; layout(location=0) out vec4 outColour;\n"
                + "const float MAX_DEPTH=1.0-2.0/16777215.0;\n"
                + "float voxyLuma(vec3 rgb){ return dot(rgb,vec3(0.299,0.587,0.114)); }\n"
                + "vec4 antialiasLod(vec2 texel,vec4 center){\n"
                + "#ifndef VOXY_LOD_FXAA\n"
                + "  return center;\n"
                + "#else\n"
                // Directional FXAA on the isolated Metal LOD layer. The
                // bridge stores premultiplied alpha, so filtering vec4 keeps
                // correct edge coverage without dark halos; Sodium terrain
                // and the HUD are never sampled or softened.
                + "  vec4 nw=texture(colorBridge,texel+vec2(-1.0,-1.0));\n"
                + "  vec4 ne=texture(colorBridge,texel+vec2( 1.0,-1.0));\n"
                + "  vec4 sw=texture(colorBridge,texel+vec2(-1.0, 1.0));\n"
                + "  vec4 se=texture(colorBridge,texel+vec2( 1.0, 1.0));\n"
                + "  float lm=voxyLuma(center.rgb);\n"
                + "  float lnw=voxyLuma(nw.rgb),lne=voxyLuma(ne.rgb);\n"
                + "  float lsw=voxyLuma(sw.rgb),lse=voxyLuma(se.rgb);\n"
                + "  float lo=min(lm,min(min(lnw,lne),min(lsw,lse)));\n"
                + "  float hi=max(lm,max(max(lnw,lne),max(lsw,lse)));\n"
                + "  float contrast=hi-lo;\n"
                + "  if(contrast<max(0.0312,hi*0.125)) return center;\n"
                + "  vec2 dir=vec2(-((lnw+lne)-(lsw+lse)),\n"
                + "                 ((lnw+lsw)-(lne+lse)));\n"
                + "  float reduce=max((lnw+lne+lsw+lse)*0.0078125,0.0009766);\n"
                + "  float inv=1.0/(min(abs(dir.x),abs(dir.y))+reduce);\n"
                + "  dir=clamp(dir*inv,vec2(-8.0),vec2(8.0));\n"
                + "  vec4 a=0.5*(texture(colorBridge,texel+dir*(-1.0/6.0))\n"
                + "             +texture(colorBridge,texel+dir*( 1.0/6.0)));\n"
                + "  vec4 b=a*0.5+0.25*(texture(colorBridge,texel+dir*(-0.5))\n"
                + "                    +texture(colorBridge,texel+dir*( 0.5)));\n"
                + "  float lb=voxyLuma(b.rgb);\n"
                + "  return (lb<lo||lb>hi)?a:b;\n"
                + "#endif\n"
                + "}\n"
                + "void main(){\n"
                + "  vec2 texel=vec2(screenUv.x*bridgeSize.x,(1.0-screenUv.y)*bridgeSize.y);\n"
                + "  vec4 c=texture(colorBridge,texel);\n"
                + "  vec3 packed=texture(depthBridge,texel).rgb;\n"
                + "  float d=dot(packed,vec3(1.0,1.0/255.0,1.0/65025.0));\n"
                + "#ifdef VOXY_DEBUG_DEPTH\n"
                + "  outColour=vec4(packed,1.0); gl_FragDepth=0.0; return;\n"
                + "#endif\n"
                + "  if(c.a<=0.001 || d<=0.0 || d>=1.0) discard;\n"
                // Match AbstractRenderPipeline.initDepthStencil(): if Sodium
                // already produced terrain at this exact pixel, keep it and
                // reject the simplified LOD regardless of tiny geometric
                // depth differences between the two meshes.
                + "  float vanillaDepth=texture(terrainDepthMask,screenUv).r;\n"
                + "#ifndef VOXY_BOUND_DEBUG\n"
                + "  if(abs(vanillaDepth-vanillaClearDepth)>1e-7) discard;\n"
                + "#endif\n"
                + "  vec4 p=invVoxyMvp*vec4(screenUv*2.0-1.0,d,1.0);\n"
                + "  p/=p.w; vec4 q=mcMvp*vec4(p.xyz,1.0);\n"
                + "  float z=q.z/q.w;\n"
                // The current Metal path preserves Voxy's raw GL-convention
                // NDC Z in the depth attachment (no VOXY_LOD_METAL_NDC remap).
                // Reproject it because Voxy uses a 16..48000 frustum whereas
                // Minecraft's near/far planes differ substantially.
                + "  float projectedDepth=0.5*min(z,MAX_DEPTH)+0.5;\n"
                // Reproduce Voxy's chunk-volume depth bound on the GL side.
                // The mask stores the far/back face of every visible Sodium
                // section.  Suppress a LOD fragment in front of that face;
                // fragments beyond the vanilla ring remain visible.
                + "  float chunkDepth=texture(chunkVolumeDepth,screenUv).r;\n"
                + "#ifndef VOXY_BOUND_DEBUG\n"
                + "  if(abs(chunkDepth-chunkVolumeClearDepth)>1e-7){\n"
                + "    bool reverseDepth=vanillaClearDepth<0.5;\n"
                + "    if((reverseDepth && projectedDepth>chunkDepth) || "
                + "       (!reverseDepth && projectedDepth<chunkDepth)) discard;\n"
                + "  }\n"
                + "#endif\n"
                + "  gl_FragDepth=projectedDepth;\n"
                + "  outColour=antialiasLod(texel,c);\n"
                + "}\n";

        int vertex = compileShader(GL_VERTEX_SHADER, vertexSource);
        int fragment = vertex == 0 ? 0 : compileShader(GL_FRAGMENT_SHADER, fragmentSource);
        if (vertex == 0 || fragment == 0) {
            if (vertex != 0) glDeleteShader(vertex);
            if (fragment != 0) glDeleteShader(fragment);
            return false;
        }
        int program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
            Logger.error("IOSurfaceBridgeCompositor: depth composite link failed: "
                    + glGetProgramInfoLog(program));
            glDeleteProgram(program);
            return false;
        }
        depthCompositeProgram = program;
        depthUniformColor = glGetUniformLocation(program, "colorBridge");
        depthUniformDepth = glGetUniformLocation(program, "depthBridge");
        depthUniformSize = glGetUniformLocation(program, "bridgeSize");
        depthUniformInvVoxyMvp = glGetUniformLocation(program, "invVoxyMvp");
        depthUniformMcMvp = glGetUniformLocation(program, "mcMvp");
        depthUniformTerrainMask = glGetUniformLocation(program, "terrainDepthMask");
        depthUniformVanillaClear = glGetUniformLocation(program, "vanillaClearDepth");
        depthUniformChunkVolume = glGetUniformLocation(program, "chunkVolumeDepth");
        depthUniformChunkVolumeClear = glGetUniformLocation(program, "chunkVolumeClearDepth");
        return true;
    }

    /**
     * Rasterizes the far faces of all visible Sodium section AABBs into a
     * depth-only GL texture.  This mirrors {@code BoundRenderer} without
     * trying to share its GL buffer with Metal or copying a full-screen Metal
     * texture back to a buffer every frame.
     */
    private static boolean rasterizeChunkVolumes(
            me.cortex.voxy.client.core.rendering.Viewport<?> viewport,
            long[] visibleSections, int width, int height) {
        if (!ensureChunkVolumeResources(width, height)) return false;

        int sectionCount = visibleSections == null ? 0 : visibleSections.length;
        int[] positions = new int[Math.max(1, sectionCount) * 4];
        for (int i = 0; i < sectionCount; i++) {
            long pos = visibleSections[i];
            positions[i * 4] = net.minecraft.core.SectionPos.x(pos);
            positions[i * 4 + 1] = net.minecraft.core.SectionPos.y(pos);
            positions[i * 4 + 2] = net.minecraft.core.SectionPos.z(pos);
        }

        int previousDrawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousActiveTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE3);
        int previousTextureBuffer = glGetInteger(org.lwjgl.opengl.GL31C.GL_TEXTURE_BINDING_BUFFER);
        int previousSampler3 = glGetInteger(GL_SAMPLER_BINDING);
        int previousTextureBufferObject = glGetInteger(
                org.lwjgl.opengl.GL44C.GL_TEXTURE_BUFFER_BINDING);
        int previousDepthFunc = glGetInteger(org.lwjgl.opengl.GL11C.GL_DEPTH_FUNC);
        boolean previousDepthMask = org.lwjgl.opengl.GL11C.glGetBoolean(
                org.lwjgl.opengl.GL11C.GL_DEPTH_WRITEMASK);
        int previousCullFaceMode = glGetInteger(org.lwjgl.opengl.GL11C.GL_CULL_FACE_MODE);
        int previousFrontFace = glGetInteger(org.lwjgl.opengl.GL11C.GL_FRONT_FACE);
        double previousClearDepth = org.lwjgl.opengl.GL11C.glGetDouble(
                org.lwjgl.opengl.GL11C.GL_DEPTH_CLEAR_VALUE);
        boolean blend = glIsEnabled(GL_BLEND);
        boolean depth = glIsEnabled(GL_DEPTH_TEST);
        boolean stencil = glIsEnabled(GL_STENCIL_TEST);
        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);

        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var oldViewport = stack.mallocInt(4);
            org.lwjgl.opengl.GL11C.glGetIntegerv(org.lwjgl.opengl.GL11C.GL_VIEWPORT, oldViewport);
            var matrix = stack.mallocFloat(16);

            org.lwjgl.opengl.GL15C.glBindBuffer(org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER,
                    chunkVolumePositionBuffer);
            org.lwjgl.opengl.GL15C.glBufferData(org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER,
                    positions, org.lwjgl.opengl.GL15C.GL_STREAM_DRAW);
            glBindTexture(org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER, chunkVolumePositionTex);
            org.lwjgl.opengl.GL31C.glTexBuffer(org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER,
                    org.lwjgl.opengl.GL30C.GL_RGBA32I, chunkVolumePositionBuffer);

            glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, chunkVolumeFbo);
            glViewport(0, 0, width, height);
            glDisable(GL_BLEND);
            glEnable(GL_DEPTH_TEST);
            glDisable(GL_STENCIL_TEST);
            glEnable(GL_CULL_FACE);
            glDisable(GL_SCISSOR_TEST);
            org.lwjgl.opengl.GL11C.glCullFace(org.lwjgl.opengl.GL11C.GL_FRONT);
            org.lwjgl.opengl.GL11C.glDepthMask(true);
            boolean reverseDepth = viewport.clearDepth() < 0.5f;
            org.lwjgl.opengl.GL11C.glDepthFunc(reverseDepth
                    ? org.lwjgl.opengl.GL11C.GL_LESS
                    : org.lwjgl.opengl.GL11C.GL_GREATER);
            org.lwjgl.opengl.GL11C.glClearDepth(1.0f - viewport.clearDepth());
            org.lwjgl.opengl.GL11C.glClear(org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT);

            if (sectionCount > 0) {
                glUseProgram(chunkVolumeProgram);
                glBindVertexArray(compositeVao);
                glBindSampler(3, 0);
                glUniform1i(chunkVolumeUniformPositions, 3);
                new org.joml.Matrix4f(viewport.vanillaProjection)
                        .mul(viewport.modelView)
                        .translate(-viewport.innerTranslation.x,
                                -viewport.innerTranslation.y,
                                -viewport.innerTranslation.z)
                        .get(matrix);
                org.lwjgl.opengl.GL20C.glUniformMatrix4fv(chunkVolumeUniformMvp, false, matrix);
                org.lwjgl.opengl.GL20C.glUniform3i(chunkVolumeUniformBaseSection,
                        viewport.section.x, viewport.section.y, viewport.section.z);
                org.lwjgl.opengl.GL20C.glUniform1f(chunkVolumeUniformDepthBias,
                        reverseDepth ? 0.0005f : -0.0005f);
                org.lwjgl.opengl.GL31C.glDrawArraysInstanced(GL_TRIANGLES, 0, 36, sectionCount);
            }

            glViewport(oldViewport.get(0), oldViewport.get(1),
                    oldViewport.get(2), oldViewport.get(3));
        } finally {
            org.lwjgl.opengl.GL11C.glClearDepth(previousClearDepth);
            org.lwjgl.opengl.GL11C.glFrontFace(previousFrontFace);
            org.lwjgl.opengl.GL11C.glCullFace(previousCullFaceMode);
            org.lwjgl.opengl.GL11C.glDepthFunc(previousDepthFunc);
            org.lwjgl.opengl.GL11C.glDepthMask(previousDepthMask);
            restoreCapability(GL_BLEND, blend);
            restoreCapability(GL_DEPTH_TEST, depth);
            restoreCapability(GL_STENCIL_TEST, stencil);
            restoreCapability(GL_CULL_FACE, cull);
            restoreCapability(GL_SCISSOR_TEST, scissor);
            org.lwjgl.opengl.GL15C.glBindBuffer(org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER,
                    previousTextureBufferObject);
            glBindTexture(org.lwjgl.opengl.GL31C.GL_TEXTURE_BUFFER, previousTextureBuffer);
            glBindSampler(3, previousSampler3);
            glActiveTexture(previousActiveTexture);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, previousDrawFbo);
        }
        return true;
    }

    private static boolean ensureChunkVolumeResources(int width, int height) {
        if (chunkVolumeProgram == 0) {
            final String vertexSource = "#version 410 core\n"
                    + "uniform isamplerBuffer chunkPositions;\n"
                    + "uniform mat4 mcMvp; uniform ivec3 baseSectionPos; uniform float depthBias;\n"
                    + "const ivec3 C[36]=ivec3[36](\n"
                    + "ivec3(0,0,0),ivec3(0,1,0),ivec3(1,1,0),ivec3(0,0,0),ivec3(1,1,0),ivec3(1,0,0),\n"
                    + "ivec3(0,0,1),ivec3(1,0,1),ivec3(1,1,1),ivec3(0,0,1),ivec3(1,1,1),ivec3(0,1,1),\n"
                    + "ivec3(0,0,0),ivec3(0,0,1),ivec3(0,1,1),ivec3(0,0,0),ivec3(0,1,1),ivec3(0,1,0),\n"
                    + "ivec3(1,0,0),ivec3(1,1,0),ivec3(1,1,1),ivec3(1,0,0),ivec3(1,1,1),ivec3(1,0,1),\n"
                    + "ivec3(0,0,0),ivec3(1,0,0),ivec3(1,0,1),ivec3(0,0,0),ivec3(1,0,1),ivec3(0,0,1),\n"
                    + "ivec3(0,1,0),ivec3(0,1,1),ivec3(1,1,1),ivec3(0,1,0),ivec3(1,1,1),ivec3(1,1,0));\n"
                    + "void main(){ivec3 sec=texelFetch(chunkPositions,gl_InstanceID).xyz;\n"
                    + "vec3 origin=vec3(sec*16-baseSectionPos*32);\n"
                    + "gl_Position=mcMvp*vec4(origin+vec3(C[gl_VertexID]*16),1.0);\n"
                    + "gl_Position.z+=depthBias; }\n";
            final String fragmentSource = "#version 410 core\nvoid main(){}\n";
            int vertex = compileShader(GL_VERTEX_SHADER, vertexSource);
            int fragment = vertex == 0 ? 0 : compileShader(GL_FRAGMENT_SHADER, fragmentSource);
            if (vertex == 0 || fragment == 0) {
                if (vertex != 0) glDeleteShader(vertex);
                if (fragment != 0) glDeleteShader(fragment);
                return false;
            }
            chunkVolumeProgram = glCreateProgram();
            glAttachShader(chunkVolumeProgram, vertex);
            glAttachShader(chunkVolumeProgram, fragment);
            glLinkProgram(chunkVolumeProgram);
            glDeleteShader(vertex);
            glDeleteShader(fragment);
            if (glGetProgrami(chunkVolumeProgram, GL_LINK_STATUS) == GL_FALSE) {
                Logger.error("IOSurfaceBridgeCompositor: chunk-volume link failed: "
                        + glGetProgramInfoLog(chunkVolumeProgram));
                glDeleteProgram(chunkVolumeProgram);
                chunkVolumeProgram = 0;
                return false;
            }
            chunkVolumeUniformMvp = glGetUniformLocation(chunkVolumeProgram, "mcMvp");
            chunkVolumeUniformBaseSection = glGetUniformLocation(chunkVolumeProgram, "baseSectionPos");
            chunkVolumeUniformPositions = glGetUniformLocation(chunkVolumeProgram, "chunkPositions");
            chunkVolumeUniformDepthBias = glGetUniformLocation(chunkVolumeProgram, "depthBias");
            chunkVolumePositionBuffer = org.lwjgl.opengl.GL15C.glGenBuffers();
            chunkVolumePositionTex = glGenTextures();
        }

        if (chunkVolumeDepthTex != 0
                && chunkVolumeWidth == width && chunkVolumeHeight == height) return true;
        if (chunkVolumeFbo != 0) glDeleteFramebuffers(chunkVolumeFbo);
        if (chunkVolumeDepthTex != 0) glDeleteTextures(chunkVolumeDepthTex);
        chunkVolumeFbo = glGenFramebuffers();
        chunkVolumeDepthTex = glGenTextures();
        chunkVolumeWidth = width;
        chunkVolumeHeight = height;

        int previousTexture = glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        int previousDrawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, chunkVolumeDepthTex);
        org.lwjgl.opengl.GL11C.glTexParameteri(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        org.lwjgl.opengl.GL11C.glTexParameteri(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        org.lwjgl.opengl.GL11C.glTexImage2D(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, 0,
                org.lwjgl.opengl.GL30C.GL_DEPTH_COMPONENT32F, width, height, 0,
                org.lwjgl.opengl.GL11C.GL_DEPTH_COMPONENT,
                org.lwjgl.opengl.GL11C.GL_FLOAT, 0L);
        glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, chunkVolumeFbo);
        glFramebufferTexture2D(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER,
                org.lwjgl.opengl.GL30C.GL_DEPTH_ATTACHMENT,
                org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, chunkVolumeDepthTex, 0);
        org.lwjgl.opengl.GL11C.glDrawBuffer(org.lwjgl.opengl.GL11C.GL_NONE);
        org.lwjgl.opengl.GL11C.glReadBuffer(org.lwjgl.opengl.GL11C.GL_NONE);
        int status = glCheckFramebufferStatus(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER);
        glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, previousDrawFbo);
        glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, previousTexture);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            Logger.error("IOSurfaceBridgeCompositor: chunk-volume FBO incomplete (status=0x"
                    + Integer.toHexString(status) + ")");
            glDeleteFramebuffers(chunkVolumeFbo);
            glDeleteTextures(chunkVolumeDepthTex);
            chunkVolumeFbo = 0;
            chunkVolumeDepthTex = 0;
            return false;
        }
        Logger.info("IOSurfaceBridgeCompositor: allocated chunk-volume depth mask "
                + width + "x" + height);
        return true;
    }

    private static boolean snapshotTerrainDepth(int vanillaDepthTexture, int width, int height) {
        if (!ensureTerrainDepthSnapshot(width, height)) return false;

        var stateStack = org.lwjgl.system.MemoryStack.stackPush();
        var previousColorMask = stateStack.malloc(4);
        org.lwjgl.opengl.GL11C.glGetBooleanv(
                org.lwjgl.opengl.GL11C.GL_COLOR_WRITEMASK, previousColorMask);
        int previousDrawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousActiveTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE2);
        int previousTexture = glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        int previousSampler = glGetInteger(GL_SAMPLER_BINDING);
        boolean blend = glIsEnabled(GL_BLEND);
        boolean depth = glIsEnabled(GL_DEPTH_TEST);
        boolean stencil = glIsEnabled(GL_STENCIL_TEST);
        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);

        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var oldViewport = stack.mallocInt(4);
            org.lwjgl.opengl.GL11C.glGetIntegerv(org.lwjgl.opengl.GL11C.GL_VIEWPORT, oldViewport);

            glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, terrainDepthSnapshotFbo);
            glViewport(0, 0, width, height);
            glDisable(GL_BLEND);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_SCISSOR_TEST);
            org.lwjgl.opengl.GL11C.glColorMask(true, true, true, true);
            glUseProgram(terrainDepthSnapshotProgram);
            glBindVertexArray(compositeVao);
            glBindSampler(2, 0);
            org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                    vanillaDepthTexture);
            int location = glGetUniformLocation(terrainDepthSnapshotProgram, "sourceDepth");
            if (location >= 0) glUniform1i(location, 2);
            glDrawArrays(GL_TRIANGLES, 0, 3);

            glViewport(oldViewport.get(0), oldViewport.get(1), oldViewport.get(2), oldViewport.get(3));
        } finally {
            org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                    previousTexture);
            glBindSampler(2, previousSampler);
            glActiveTexture(previousActiveTexture);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            restoreCapability(GL_BLEND, blend);
            restoreCapability(GL_DEPTH_TEST, depth);
            restoreCapability(GL_STENCIL_TEST, stencil);
            restoreCapability(GL_CULL_FACE, cull);
            restoreCapability(GL_SCISSOR_TEST, scissor);
            org.lwjgl.opengl.GL11C.glColorMask(
                    previousColorMask.get(0) != 0,
                    previousColorMask.get(1) != 0,
                    previousColorMask.get(2) != 0,
                    previousColorMask.get(3) != 0);
            glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, previousDrawFbo);
            stateStack.close();
        }
        return true;
    }

    private static boolean ensureTerrainDepthSnapshot(int width, int height) {
        if (terrainDepthSnapshotProgram == 0) {
            final String vertexSource = "#version 410 core\n"
                    + "out vec2 uv;\n"
                    + "const vec2 p[3]=vec2[3](vec2(-1,-1),vec2(3,-1),vec2(-1,3));\n"
                    + "void main(){vec2 q=p[gl_VertexID];uv=q*0.5+0.5;gl_Position=vec4(q,0,1);}\n";
            final String fragmentSource = "#version 410 core\n"
                    + "uniform sampler2D sourceDepth;in vec2 uv;layout(location=0) out float copiedDepth;\n"
                    + "void main(){copiedDepth=texture(sourceDepth,uv).r;}\n";
            int vertex = compileShader(GL_VERTEX_SHADER, vertexSource);
            int fragment = vertex == 0 ? 0 : compileShader(GL_FRAGMENT_SHADER, fragmentSource);
            if (vertex == 0 || fragment == 0) {
                if (vertex != 0) glDeleteShader(vertex);
                if (fragment != 0) glDeleteShader(fragment);
                return false;
            }
            terrainDepthSnapshotProgram = glCreateProgram();
            glAttachShader(terrainDepthSnapshotProgram, vertex);
            glAttachShader(terrainDepthSnapshotProgram, fragment);
            glLinkProgram(terrainDepthSnapshotProgram);
            glDeleteShader(vertex);
            glDeleteShader(fragment);
            if (glGetProgrami(terrainDepthSnapshotProgram, GL_LINK_STATUS) == GL_FALSE) {
                Logger.error("IOSurfaceBridgeCompositor: terrain-depth snapshot link failed: "
                        + glGetProgramInfoLog(terrainDepthSnapshotProgram));
                glDeleteProgram(terrainDepthSnapshotProgram);
                terrainDepthSnapshotProgram = 0;
                return false;
            }
        }

        if (terrainDepthSnapshotTex != 0
                && terrainDepthSnapshotWidth == width
                && terrainDepthSnapshotHeight == height) return true;

        if (terrainDepthSnapshotFbo != 0) glDeleteFramebuffers(terrainDepthSnapshotFbo);
        if (terrainDepthSnapshotTex != 0) glDeleteTextures(terrainDepthSnapshotTex);
        terrainDepthSnapshotFbo = glGenFramebuffers();
        terrainDepthSnapshotTex = glGenTextures();
        terrainDepthSnapshotWidth = width;
        terrainDepthSnapshotHeight = height;

        int previousActive = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(org.lwjgl.opengl.GL13C.GL_TEXTURE2);
        int previousTexture = glGetInteger(org.lwjgl.opengl.GL11C.GL_TEXTURE_BINDING_2D);
        int previousDrawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                terrainDepthSnapshotTex);
        org.lwjgl.opengl.GL11C.glTexParameteri(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        org.lwjgl.opengl.GL11C.glTexParameteri(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D,
                GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        org.lwjgl.opengl.GL11C.glTexImage2D(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, 0,
                org.lwjgl.opengl.GL30C.GL_R32F, width, height, 0,
                org.lwjgl.opengl.GL11C.GL_RED, org.lwjgl.opengl.GL11C.GL_FLOAT, 0L);
        glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, terrainDepthSnapshotFbo);
        glFramebufferTexture2D(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, terrainDepthSnapshotTex, 0);
        org.lwjgl.opengl.GL20C.glDrawBuffers(GL_COLOR_ATTACHMENT0);
        int status = glCheckFramebufferStatus(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER);
        glBindFramebuffer(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, previousDrawFbo);
        org.lwjgl.opengl.GL11C.glBindTexture(org.lwjgl.opengl.GL11C.GL_TEXTURE_2D, previousTexture);
        glActiveTexture(previousActive);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            Logger.error("IOSurfaceBridgeCompositor: terrain-depth snapshot FBO incomplete (status=0x"
                    + Integer.toHexString(status) + ")");
            glDeleteFramebuffers(terrainDepthSnapshotFbo);
            glDeleteTextures(terrainDepthSnapshotTex);
            terrainDepthSnapshotFbo = 0;
            terrainDepthSnapshotTex = 0;
            return false;
        }
        Logger.info("IOSurfaceBridgeCompositor: allocated terrain-depth coverage snapshot "
                + width + "x" + height);
        return true;
    }

    private static boolean ensureCompositeProgram() {
        if (compositeProgram != 0 && compositeVao != 0) return true;

        final String vertexSource = "#version 410 core\n"
                + "const vec2 p[3] = vec2[3](vec2(-1.0,-1.0), vec2(3.0,-1.0), vec2(-1.0,3.0));\n"
                + "void main(){ gl_Position = vec4(p[gl_VertexID], 0.0, 1.0); }\n";
        final String fragmentSource = "#version 410 core\n"
                + "uniform sampler2DRect bridgeTexture;\n"
                + "layout(location=0) out vec4 outColour;\n"
                + "void main(){\n"
                + "  ivec2 size = textureSize(bridgeTexture);\n"
                + "  vec2 uv = vec2(gl_FragCoord.x, float(size.y) - gl_FragCoord.y);\n"
                + "  vec4 c = texture(bridgeTexture, uv);\n"
                + "  if (c.a <= (0.5 / 255.0)) discard;\n"
                + "  outColour = c;\n"
                + "}\n";

        int vertex = compileShader(GL_VERTEX_SHADER, vertexSource);
        if (vertex == 0) return false;
        int fragment = compileShader(GL_FRAGMENT_SHADER, fragmentSource);
        if (fragment == 0) {
            glDeleteShader(vertex);
            return false;
        }

        int program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
            Logger.error("IOSurfaceBridgeCompositor: overlay program link failed: "
                    + glGetProgramInfoLog(program));
            glDeleteProgram(program);
            return false;
        }

        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        glUseProgram(program);
        int location = glGetUniformLocation(program, "bridgeTexture");
        if (location >= 0) glUniform1i(location, 0);
        glUseProgram(previousProgram);

        compositeProgram = program;
        compositeVao = glGenVertexArrays();
        if (compositeVao == 0) {
            glDeleteProgram(compositeProgram);
            compositeProgram = 0;
            return false;
        }
        return true;
    }

    private static int compileShader(int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            Logger.error("IOSurfaceBridgeCompositor: overlay shader compile failed: "
                    + glGetShaderInfoLog(shader));
            glDeleteShader(shader);
            return 0;
        }
        return shader;
    }
}
