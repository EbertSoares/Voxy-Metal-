package me.cortex.voxy.client.core.rendering.bounding;

import me.cortex.voxy.client.core.gpu.IGpuBuffer;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.util.UploadStream;
import me.cortex.voxy.common.util.UnsafeUtil;

import java.util.Arrays;

//This is a render subsystem, its very simple in what it does
// it renders an AABB around loaded chunks, thats it
public final class StreamedBoundStore implements IBoundStore {
    private static final int INIT_MAX_CHUNK_COUNT = 1<<12;
    private IGpuBuffer chunkPosBuffer = RenderBackendFactory.get().createBuffer(INIT_MAX_CHUNK_COUNT*8L);//Stored as ivec2
    private int count;//NOTE: count here is in INTS, not LONGS (i.e. 1 pos is 2 ints)
    private boolean didChange = false;
    private int[] visibleSections = new int[INIT_MAX_CHUNK_COUNT*2];
    public StreamedBoundStore() {
    }

    //Bind and render, changing as little gl state as possible so that the caller may configure how it wants to render
    @Override
    public void preRender(Viewport<?> viewport) {
        if (this.count == 0 || !this.didChange) return;
        if (this.count*4L>this.chunkPosBuffer.size()) {
            this.chunkPosBuffer.free();
            this.chunkPosBuffer = RenderBackendFactory.get().createBuffer(((long) Math.ceil(this.count*1.25))*4);
        }
        long addr = UploadStream.INSTANCE.upload(this.chunkPosBuffer, 0, this.count*4);
        UnsafeUtil.memcpy(this.visibleSections, this.count, addr);
        UploadStream.INSTANCE.commit();
        this.didChange = false;
    }

    public void reset() {
        this.count = 0;
        this.didChange = true;
    }

    public void put(long pos) {
        pos = IBoundStore.transformBeforeStore(pos);
        this.visibleSections[this.count++] = (int)(pos&0xFFFFFFFFL);
        this.visibleSections[this.count++] = (int)((pos>>>32)&0xFFFFFFFFL);
        if (this.count >= this.visibleSections.length-2) {
            this.visibleSections = Arrays.copyOf(this.visibleSections, (int) (this.visibleSections.length*1.25));
        }
    }

    /**
     * Returns a stable CPU snapshot of the Sodium sections collected for the
     * current frame.  The Metal renderer cannot consume the OpenGL-only depth
     * bounds texture, so the cross-API compositor uses this same list to
     * rasterize the chunk-volume mask in Minecraft's GL context.
     */
    public long[] snapshotPositions() {
        int sectionCount = this.count >> 1;
        long[] result = new long[sectionCount];
        for (int i = 0; i < sectionCount; i++) {
            long low = Integer.toUnsignedLong(this.visibleSections[i * 2]);
            long high = Integer.toUnsignedLong(this.visibleSections[i * 2 + 1]);
            result[i] = low | (high << 32);
        }
        return result;
    }

    public void free() {
        this.chunkPosBuffer.free();
    }

    @Override
    public IGpuBuffer getBuffer() {
        return this.chunkPosBuffer;
    }

    @Override
    public int getCount() {
        return this.count>>1;
    }
}
