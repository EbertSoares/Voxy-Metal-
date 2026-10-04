package me.cortex.voxy.tools;

import me.cortex.voxy.client.core.gpu.IGpuTexture;
import me.cortex.voxy.client.core.metal.MetalNative;
import me.cortex.voxy.client.core.metal.MetalRenderBackend;
import org.lwjgl.system.MemoryUtil;

/** Verifies the Shared-storage texture upload path used by the model atlas/lightmap. */
public final class MetalTextureUploadSmokeTest {
    private MetalTextureUploadSmokeTest() {}

    public static void main(String[] args) {
        if (!MetalNative.load()) {
            throw new IllegalStateException("Metal native library failed to load");
        }

        final int width = 4;
        final int height = 3;
        final int byteCount = width * height * 4;
        long pixels = MemoryUtil.nmemAllocChecked(byteCount);
        IGpuTexture texture = null;
        MetalRenderBackend backend = new MetalRenderBackend();
        try {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    long p = pixels + (long) (y * width + x) * 4L;
                    MemoryUtil.memPutByte(p, (byte) (20 + x));
                    MemoryUtil.memPutByte(p + 1, (byte) (40 + y));
                    MemoryUtil.memPutByte(p + 2, (byte) (80 + x + y));
                    MemoryUtil.memPutByte(p + 3, (byte) 255);
                }
            }

            texture = backend.createTexture(0x0DE1)
                    .storeUploadable(0x8058, 3, 8, 8)
                    .name("Voxy.TextureUploadSmoke");
            texture.uploadSubImage2D(0, 2, 1, width, height,
                    0x1908, 0x1401, pixels);

            byte[] result = backend.readPixelsRGBA8(texture, 2, 1, width, height);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int p = (y * width + x) * 4;
                    expect(result[p], 20 + x, x, y, "r");
                    expect(result[p + 1], 40 + y, x, y, "g");
                    expect(result[p + 2], 80 + x + y, x, y, "b");
                    expect(result[p + 3], 255, x, y, "a");
                }
            }
            System.out.println("METAL TEXTURE UPLOAD SMOKE OK — 4x3 subregion round-tripped through Shared RGBA8");
        } finally {
            if (texture != null) texture.free();
            MemoryUtil.nmemFree(pixels);
            backend.shutdown();
        }
    }

    private static void expect(byte actual, int expected, int x, int y, String channel) {
        int unsigned = Byte.toUnsignedInt(actual);
        if (unsigned != expected) {
            throw new AssertionError("Pixel " + x + "," + y + " " + channel
                    + ": expected " + expected + ", got " + unsigned);
        }
    }
}
