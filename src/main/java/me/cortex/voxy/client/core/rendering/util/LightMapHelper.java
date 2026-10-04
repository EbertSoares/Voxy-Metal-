package me.cortex.voxy.client.core.rendering.util;

import me.cortex.voxy.client.core.gpu.BackendType;
import me.cortex.voxy.client.core.gpu.IGpuSampler;
import me.cortex.voxy.client.core.gpu.IGpuTexture;
import me.cortex.voxy.client.core.gpu.RenderBackend;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.client.core.gpu.RenderEncoder;
import me.cortex.voxy.client.core.gpu.SamplerDesc;
import me.cortex.voxy.common.Logger;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryUtil;

import static me.cortex.voxy.client.core.gl.GLCompat.bindTextureUnit;
import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL12.GL_PACK_IMAGE_HEIGHT;
import static org.lwjgl.opengl.GL12.GL_PACK_SKIP_IMAGES;
import static org.lwjgl.opengl.GL12.GL_TEXTURE_WRAP_R;
import static org.lwjgl.opengl.GL13C.GL_ACTIVE_TEXTURE;
import static org.lwjgl.opengl.GL13C.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13C.glActiveTexture;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33.glSamplerParameteri;

/** Binds Minecraft's 16x16 lightmap to both the GL and Metal terrain paths. */
public final class LightMapHelper {
    private static final int WIDTH = 16;
    private static final int HEIGHT = 16;
    private static final int BYTE_COUNT = WIDTH * HEIGHT * 4;

    private static final int LM_SAMPLER;
    private static IGpuTexture metalLightmap;
    private static IGpuSampler metalSampler;
    private static long stagingAddress;
    private static int lastSyncedFrame = -1;
    private static boolean sizeWarningLogged;

    static {
        // glGenSamplers is OpenGL 3.3 and remains available in Apple's 4.1 context.
        LM_SAMPLER = glGenSamplers();
        glSamplerParameteri(LM_SAMPLER, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glSamplerParameteri(LM_SAMPLER, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glSamplerParameteri(LM_SAMPLER, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(LM_SAMPLER, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(LM_SAMPLER, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
    }

    private LightMapHelper() {}

    public static void bind(int lightingIndex) {
        glBindSampler(lightingIndex, LM_SAMPLER);
        bindTextureUnit(lightingIndex, getLightmapTextureId());
    }

    public static void bindMetal(RenderEncoder encoder, int slot, int frameId) {
        ensureMetalResources();
        syncFromMinecraft(frameId);
        encoder.setTexture(slot, metalLightmap);
        encoder.setSampler(slot, metalSampler);
    }

    private static void ensureMetalResources() {
        RenderBackend backend = RenderBackendFactory.get();
        if (backend.getType() != BackendType.METAL) {
            throw new IllegalStateException("Metal lightmap requested from " + backend.getType());
        }
        if (metalLightmap == null) {
            metalLightmap = backend.createTexture(GL_TEXTURE_2D)
                    .storeUploadable(GL_RGBA8, 1, WIDTH, HEIGHT)
                    .name("Voxy.MCLightmapMirror");
        }
        if (metalSampler == null) {
            metalSampler = backend.createSampler(SamplerDesc.builder()
                    .filter(SamplerDesc.Filter.LINEAR, SamplerDesc.Filter.LINEAR)
                    .mipFilter(SamplerDesc.MipFilter.NOT_MIPMAPPED)
                    .wrap(SamplerDesc.Wrap.CLAMP_TO_EDGE, SamplerDesc.Wrap.CLAMP_TO_EDGE)
                    .label("Voxy.MCLightmapSampler")
                    .build());
        }
        if (stagingAddress == 0L) {
            stagingAddress = MemoryUtil.nmemAllocChecked(BYTE_COUNT);
        }
    }

    private static void syncFromMinecraft(int frameId) {
        if (frameId == lastSyncedFrame) return;

        int glId = getLightmapTextureId();
        int previousActiveTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int previousBinding = glGetInteger(GL_TEXTURE_BINDING_2D);
        int previousRowLength = glGetInteger(GL_PACK_ROW_LENGTH);
        int previousSkipPixels = glGetInteger(GL_PACK_SKIP_PIXELS);
        int previousSkipRows = glGetInteger(GL_PACK_SKIP_ROWS);
        int previousSkipImages = glGetInteger(GL_PACK_SKIP_IMAGES);
        int previousImageHeight = glGetInteger(GL_PACK_IMAGE_HEIGHT);
        int previousAlignment = glGetInteger(GL_PACK_ALIGNMENT);

        try {
            glBindTexture(GL_TEXTURE_2D, glId);
            glPixelStorei(GL_PACK_ROW_LENGTH, 0);
            glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
            glPixelStorei(GL_PACK_SKIP_ROWS, 0);
            glPixelStorei(GL_PACK_SKIP_IMAGES, 0);
            glPixelStorei(GL_PACK_IMAGE_HEIGHT, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 4);

            int width = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH);
            int height = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT);
            if (width == WIDTH && height == HEIGHT) {
                org.lwjgl.opengl.GL11C.nglGetTexImage(
                        GL_TEXTURE_2D, 0, GL_RGBA, GL_UNSIGNED_BYTE, stagingAddress);
                metalLightmap.uploadSubImage2D(0, 0, 0, WIDTH, HEIGHT,
                        GL_RGBA, GL_UNSIGNED_BYTE, stagingAddress);
                lastSyncedFrame = frameId;
            } else if (!sizeWarningLogged) {
                sizeWarningLogged = true;
                Logger.warn("[Metal] Minecraft lightmap is " + width + "x" + height
                        + "; expected 16x16, preserving the previous mirror");
            }
        } finally {
            glPixelStorei(GL_PACK_ROW_LENGTH, previousRowLength);
            glPixelStorei(GL_PACK_SKIP_PIXELS, previousSkipPixels);
            glPixelStorei(GL_PACK_SKIP_ROWS, previousSkipRows);
            glPixelStorei(GL_PACK_SKIP_IMAGES, previousSkipImages);
            glPixelStorei(GL_PACK_IMAGE_HEIGHT, previousImageHeight);
            glPixelStorei(GL_PACK_ALIGNMENT, previousAlignment);
            glBindTexture(GL_TEXTURE_2D, previousBinding);
            glActiveTexture(previousActiveTexture);
        }
    }

    public static int getLightmapTextureId() {
        return ((com.mojang.blaze3d.opengl.GlTexture)
                Minecraft.getInstance().gameRenderer.levelLightmap().texture()).glId();
    }

    public static void freeMetalResources() {
        if (metalLightmap != null) {
            metalLightmap.free();
            metalLightmap = null;
        }
        if (metalSampler != null) {
            metalSampler.close();
            metalSampler = null;
        }
        if (stagingAddress != 0L) {
            MemoryUtil.nmemFree(stagingAddress);
            stagingAddress = 0L;
        }
        lastSyncedFrame = -1;
        sizeWarningLogged = false;
    }
}
