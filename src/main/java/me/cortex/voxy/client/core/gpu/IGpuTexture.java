package me.cortex.voxy.client.core.gpu;

/**
 * Abstraction over a GPU texture resource.
 */
public interface IGpuTexture extends IGpuResource {
    int id();
    int getWidth();
    int getHeight();
    int getLevels();
    int getFormat();
    int getType();

    IGpuTexture store(int format, int levels, int width, int height);

    default IGpuTexture storeUploadable(int format, int levels, int width, int height) {
        return this.store(format, levels, width, height);
    }

    default void uploadSubImage2D(int level, int x, int y, int width, int height,
                                  int format, int type, long dataAddress) {
        throw new UnsupportedOperationException(
                "CPU texture uploads are not supported by " + this.getClass().getName());
    }

    IGpuTexture createView();
    IGpuTexture name(String name);
    void assertAllocated();
}
