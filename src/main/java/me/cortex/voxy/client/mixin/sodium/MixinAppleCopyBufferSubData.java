package me.cortex.voxy.client.mixin.sodium;

import me.cortex.voxy.client.core.gpu.BackendType;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.common.Logger;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBuffer;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBufferMapFlags;
import net.caffeinemc.mods.sodium.client.gl.buffer.GlBufferMapping;
import net.caffeinemc.mods.sodium.client.gl.device.CommandList;
import net.caffeinemc.mods.sodium.client.gl.util.EnumBitField;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

/**
 * Apple GL workaround: {@code glCopyBufferSubData} is declared UNSUPPORTED
 * ({@code NEEDS IMPLEMENTATION}) by Apple's OpenGL 4.1 driver — a silent
 * no-op. Sodium's {@code GlBufferArena.transferSegments} (arena resize during
 * world load) relies on it, so migrated chunk segments can end up pointing
 * at scrambled memory: stretched pillars and arches with zero errors in
 * the log. (Boot-black is owned by the parallel Metal-resource track;
 * this patch covers only defrag/artifact corruption.)
 *
 * <p>On the Metal backend (Apple Silicon only) this mixin emulates the copy
 * through {@code mapBuffer(READ) + mapBuffer(WRITE) + memcpy}. Mapped buffer
 * access is the same primitive Sodium's own working per-frame uploads use
 * ({@code MappedStagingBuffer}), so it is proven functional on this driver —
 * unlike {@code glGetBufferSubData}, which is equally suspect here. All other
 * backends keep the stock driver path untouched.
 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.device.GLRenderDevice$ImmediateCommandList", remap = false)
public class MixinAppleCopyBufferSubData {
    private static boolean logged;
    private static boolean mapFailedLogged;

    @Inject(method = "copyBufferSubData", at = @At("HEAD"), cancellable = true, remap = false)
    private void voxy$emulateCopy(GlBuffer src, GlBuffer dst,
                                  long srcOffset, long dstOffset, long size,
                                  CallbackInfo ci) {
        if (!shouldEmulate()) {
            return;
        }
        if (size <= 0) {
            ci.cancel();
            return;
        }
        if (size > Integer.MAX_VALUE) {
            Logger.error("Voxy Apple GL copy emulation: size too large (" + size + "), skipping");
            ci.cancel();
            return;
        }
        CommandList self = (CommandList) (Object) this;
        GlBufferMapping read = null;
        GlBufferMapping write = null;
        ByteBuffer tmp = null;
        try {
            // glCopyBufferSubData has memmove semantics for overlapping ranges
            // of the SAME buffer. Sodium's DefragmentingBufferArena compacts
            // in place (defragmentRightwards/defragmentLeftwards call
            // copyBufferSubData(arenaBuffer, arenaBuffer, ...) with overlapping
            // ranges). Moreover, GLRenderDevice.mapBuffer refuses a second
            // mapping while GlBuffer.activeMapping != null, so a same-buffer
            // copy must be fully sequential: map READ, spill the range into a
            // temporary, unmap READ immediately (clearing the active mapping
            // and nulling the reference so the finally below skips it), and
            // only then map WRITE. Mapping both ends up front would throw
            // "Buffer is already mapped" and cancel the copy with scrambled
            // bookkeeping (stretched pillars/arches from recycled chunk data).
            boolean sameBuffer = src == dst;
            if (sameBuffer) {
                tmp = MemoryUtil.memAlloc((int) size);
                read = self.mapBuffer(src, srcOffset, size,
                        EnumBitField.of(new GlBufferMapFlags[]{GlBufferMapFlags.READ}));
                if (read == null) {
                    throw new IllegalStateException("mapBuffer(READ) returned null");
                }
                MemoryUtil.memCopy(MemoryUtil.memAddress(read.getMemoryBuffer()), MemoryUtil.memAddress(tmp), size);
                try {
                    self.unmap(read);
                } finally {
                    read = null;
                }
                write = self.mapBuffer(dst, dstOffset, size,
                        EnumBitField.of(new GlBufferMapFlags[]{
                                GlBufferMapFlags.WRITE, GlBufferMapFlags.INVALIDATE_RANGE}));
                if (write == null) {
                    throw new IllegalStateException("mapBuffer(WRITE) returned null");
                }
                MemoryUtil.memCopy(MemoryUtil.memAddress(tmp), MemoryUtil.memAddress(write.getMemoryBuffer()), size);
            } else {
                read = self.mapBuffer(src, srcOffset, size,
                        EnumBitField.of(new GlBufferMapFlags[]{GlBufferMapFlags.READ}));
                if (read == null) {
                    throw new IllegalStateException("mapBuffer(READ) returned null");
                }
                write = self.mapBuffer(dst, dstOffset, size,
                        EnumBitField.of(new GlBufferMapFlags[]{
                                GlBufferMapFlags.WRITE, GlBufferMapFlags.INVALIDATE_RANGE}));
                if (write == null) {
                    throw new IllegalStateException("mapBuffer(WRITE) returned null");
                }
                ByteBuffer r = read.getMemoryBuffer();
                ByteBuffer w = write.getMemoryBuffer();
                MemoryUtil.memCopy(MemoryUtil.memAddress(r), MemoryUtil.memAddress(w), size);
            }
        } catch (Throwable t) {
            if (!mapFailedLogged) {
                mapFailedLogged = true;
                Logger.error("Voxy Apple GL copy emulation failed, chunk data may be corrupt", t);
            }
        } finally {
            // Tear down only mappings that are still active: in the
            // same-buffer branch read was already unmapped (and nulled)
            // before WRITE was mapped, so it is skipped here.
            if (read != null) {
                try {
                    self.unmap(read);
                } catch (Throwable ignored) {
                }
            }
            if (write != null) {
                try {
                    self.unmap(write);
                } catch (Throwable ignored) {
                }
            }
            if (tmp != null) {
                MemoryUtil.memFree(tmp);
            }
        }
        if (!logged) {
            logged = true;
            Logger.info("Voxy Apple GL copy emulation active (glCopyBufferSubData is unimplemented on this driver)");
        }
        ci.cancel();
    }

    private static boolean shouldEmulate() {
        if (!Boolean.parseBoolean(System.getProperty("voxy.metal.appleCopyEmulation", "true"))
                && !"1".equals(System.getenv("VOXY_APPLE_COPY_EMULATION"))) {
            return false;
        }
        try {
            return RenderBackendFactory.get().getType() == BackendType.METAL;
        } catch (Throwable t) {
            return false;
        }
    }
}
