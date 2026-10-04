package me.cortex.voxy.client.core.gl;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL45C;

/**
 * Compatibility helpers for GPU code that also runs in Apple's OpenGL 4.1
 * context. The regular Voxy OpenGL backend uses DSA; the Metal compositor can
 * fall back to bind-to-edit operations when DSA is unavailable.
 */
public final class GLCompat {
    private GLCompat() {}

    private static boolean hasDsa() {
        var capabilities = GL.getCapabilities();
        return capabilities.GL_ARB_direct_state_access || capabilities.OpenGL45;
    }

    public static int createTexture(int target) {
        return hasDsa() ? GL45C.glCreateTextures(target) : GL11C.glGenTextures();
    }

    public static void deleteTexture(int id) {
        GL11C.glDeleteTextures(id);
    }

    public static void textureStorage2D(int texture, int target, int levels, int format, int width, int height) {
        if (hasDsa()) {
            GL45C.glTextureStorage2D(texture, levels, format, width, height);
            return;
        }
        int previous = GL11C.glGetInteger(bindingEnum(target));
        GL11C.glBindTexture(target, texture);
        GL42C.glTexStorage2D(target, levels, format, width, height);
        GL11C.glBindTexture(target, previous);
    }

    public static void textureSubImage2D(int texture, int target, int level, int x, int y, int width, int height, int format, int type, long address) {
        if (hasDsa()) {
            GL45C.nglTextureSubImage2D(texture, level, x, y, width, height, format, type, address);
            return;
        }
        int previous = GL11C.glGetInteger(bindingEnum(target));
        GL11C.glBindTexture(target, texture);
        GL11C.nglTexSubImage2D(target, level, x, y, width, height, format, type, address);
        GL11C.glBindTexture(target, previous);
    }

    public static void textureParameteri(int texture, int target, int name, int value) {
        if (hasDsa()) {
            GL45C.glTextureParameteri(texture, name, value);
            return;
        }
        int previous = GL11C.glGetInteger(bindingEnum(target));
        GL11C.glBindTexture(target, texture);
        GL11C.glTexParameteri(target, name, value);
        GL11C.glBindTexture(target, previous);
    }

    public static void textureParameteri(int texture, int name, int value) {
        textureParameteri(texture, GL11C.GL_TEXTURE_2D, name, value);
    }

    public static void textureParameterf(int texture, int target, int name, float value) {
        if (hasDsa()) {
            GL45C.glTextureParameterf(texture, name, value);
            return;
        }
        int previous = GL11C.glGetInteger(bindingEnum(target));
        GL11C.glBindTexture(target, texture);
        GL11C.glTexParameterf(target, name, value);
        GL11C.glBindTexture(target, previous);
    }

    public static void textureParameterf(int texture, int name, float value) {
        textureParameterf(texture, GL11C.GL_TEXTURE_2D, name, value);
    }

    public static void bindTextureUnit(int unit, int target, int texture) {
        if (hasDsa()) {
            GL45C.glBindTextureUnit(unit, texture);
            return;
        }
        int previousActive = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        int previousTexture = GL11C.glGetInteger(bindingEnum(target));
        GL11C.glBindTexture(target, texture);
        GL13C.glActiveTexture(previousActive);
        GL11C.glBindTexture(target, previousTexture);
    }

    public static void bindTextureUnit(int unit, int texture) {
        bindTextureUnit(unit, GL11C.GL_TEXTURE_2D, texture);
    }

    public static int createFramebuffer() {
        return hasDsa() ? GL45C.glCreateFramebuffers() : GL30C.glGenFramebuffers();
    }

    public static void deleteFramebuffer(int id) {
        GL30C.glDeleteFramebuffers(id);
    }

    public static void framebufferTexture(int framebuffer, int attachment, int texture, int level, int target) {
        if (hasDsa()) {
            GL45C.glNamedFramebufferTexture(framebuffer, attachment, texture, level);
            return;
        }
        int previous = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, attachment, target, texture, level);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previous);
    }

    public static void framebufferRenderbuffer(int framebuffer, int attachment, int renderbuffer) {
        if (hasDsa()) {
            GL45C.glNamedFramebufferRenderbuffer(framebuffer, attachment, GL30C.GL_RENDERBUFFER, renderbuffer);
            return;
        }
        int previous = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL30C.glFramebufferRenderbuffer(GL30C.GL_FRAMEBUFFER, attachment, GL30C.GL_RENDERBUFFER, renderbuffer);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previous);
    }

    public static void framebufferDrawBuffers(int framebuffer, int... buffers) {
        if (hasDsa()) {
            GL45C.glNamedFramebufferDrawBuffers(framebuffer, buffers);
            return;
        }
        int previous = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL20C.glDrawBuffers(buffers);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previous);
    }

    public static int checkFramebufferStatus(int framebuffer) {
        if (hasDsa()) {
            return GL45C.glCheckNamedFramebufferStatus(framebuffer, GL30C.GL_FRAMEBUFFER);
        }
        int previous = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        int status = GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previous);
        return status;
    }

    public static void clearDepthFramebuffer(int framebuffer, float depth) {
        if (hasDsa()) {
            org.lwjgl.opengl.ARBDirectStateAccess.nglClearNamedFramebufferfv(
                    framebuffer, GL11C.GL_DEPTH, 0, org.lwjgl.system.MemoryStack.stackGet().nfloat(depth));
            return;
        }
        int previous = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, new float[]{depth});
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previous);
    }

    public static void clearDepthStencilFramebuffer(int framebuffer, float depth, int stencil) {
        if (hasDsa()) {
            GL45C.glClearNamedFramebufferfi(framebuffer, GL30C.GL_DEPTH_STENCIL, 0, depth, stencil);
            return;
        }
        int previous = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, framebuffer);
        GL30C.glClearBufferfi(GL30C.GL_DEPTH_STENCIL, 0, depth, stencil);
        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previous);
    }

    public static void blitFramebuffer(int readFramebuffer, int drawFramebuffer,
                                       int srcX0, int srcY0, int srcX1, int srcY1,
                                       int dstX0, int dstY0, int dstX1, int dstY1,
                                       int mask, int filter) {
        if (hasDsa()) {
            GL45C.glBlitNamedFramebuffer(readFramebuffer, drawFramebuffer,
                    srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
            return;
        }
        int previousRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int previousDraw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFramebuffer);
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        GL30C.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, previousRead);
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, previousDraw);
    }

    public static int createRenderbuffer() {
        return hasDsa() ? GL45C.glCreateRenderbuffers() : GL30C.glGenRenderbuffers();
    }

    public static void renderbufferStorage(int renderbuffer, int format, int width, int height) {
        if (hasDsa()) {
            GL45C.glNamedRenderbufferStorage(renderbuffer, format, width, height);
            return;
        }
        int previous = GL11C.glGetInteger(GL30C.GL_RENDERBUFFER_BINDING);
        GL30C.glBindRenderbuffer(GL30C.GL_RENDERBUFFER, renderbuffer);
        GL30C.glRenderbufferStorage(GL30C.GL_RENDERBUFFER, format, width, height);
        GL30C.glBindRenderbuffer(GL30C.GL_RENDERBUFFER, previous);
    }

    private static int bindingEnum(int target) {
        return switch (target) {
            case GL11C.GL_TEXTURE_2D -> GL11C.GL_TEXTURE_BINDING_2D;
            case GL30C.GL_TEXTURE_2D_ARRAY -> GL30C.GL_TEXTURE_BINDING_2D_ARRAY;
            case GL32C.GL_TEXTURE_2D_MULTISAMPLE -> GL32C.GL_TEXTURE_BINDING_2D_MULTISAMPLE;
            case GL32C.GL_TEXTURE_2D_MULTISAMPLE_ARRAY -> GL32C.GL_TEXTURE_BINDING_2D_MULTISAMPLE_ARRAY;
            case GL13C.GL_TEXTURE_CUBE_MAP -> GL13C.GL_TEXTURE_BINDING_CUBE_MAP;
            default -> throw new IllegalArgumentException("Unsupported texture target: " + target);
        };
    }
}
