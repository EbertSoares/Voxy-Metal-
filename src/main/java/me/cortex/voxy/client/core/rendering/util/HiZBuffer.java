package me.cortex.voxy.client.core.rendering.util;

import me.cortex.voxy.client.core.RenderProperties;
import me.cortex.voxy.client.core.gl.GLCompat;
import me.cortex.voxy.client.core.gl.shader.Shader;
import me.cortex.voxy.client.core.gl.shader.ShaderType;
import me.cortex.voxy.client.core.gpu.IGpuFramebuffer;
import me.cortex.voxy.client.core.gpu.IGpuTexture;
import me.cortex.voxy.client.core.gpu.RenderBackend;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.client.core.gpu.RenderEncoder;
import me.cortex.voxy.client.core.gpu.RenderPassDesc;
import org.lwjgl.opengl.GL11;

import static org.lwjgl.opengl.ARBDirectStateAccess.*;
import static org.lwjgl.opengl.ARBShaderImageLoadStore.GL_TEXTURE_FETCH_BARRIER_BIT;
import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL30C.*;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33C.glDeleteSamplers;
import static org.lwjgl.opengl.GL33C.glSamplerParameteri;
import static org.lwjgl.opengl.GL42C.GL_FRAMEBUFFER_BARRIER_BIT;
import static org.lwjgl.opengl.GL42C.glMemoryBarrier;
import static org.lwjgl.opengl.GL45C.glTextureBarrier;
import static me.cortex.voxy.client.core.gl.GLCompat.textureParameteri;
import static me.cortex.voxy.client.core.gl.GLCompat.bindTextureUnit;

public class HiZBuffer {
    private final RenderBackend backend = RenderBackendFactory.get();
    private final Shader hiz;
    private final IGpuFramebuffer fb = RenderBackendFactory.get().createFramebuffer().name("HiZ");
    private final int sampler = glGenSamplers();
    private final int type;
    private IGpuTexture texture;
    private int levels;
    private int width;
    private int height;
    private final RenderProperties properties;

    public HiZBuffer(RenderProperties properties) {
        this(properties, GL_DEPTH24_STENCIL8);
    }
    public HiZBuffer(RenderProperties properties, int type) {
        GLCompat.framebufferDrawBuffers(this.fb.id(), GL_NONE);
        this.type = type;
        this.hiz = Shader.make()
                .apply(properties::apply)
                .add(ShaderType.VERTEX, "voxy:hiz/blit.vsh")
                .add(ShaderType.FRAGMENT, "voxy:hiz/blit.fsh")
                .compile()
                .name("HiZ Builder");
        this.properties = properties;
    }

    private void alloc(int width, int height) {
        this.levels = (int)Math.ceil(Math.log(Math.max(width, height))/Math.log(2));
        //We dont care about e.g. 1x1 size texture since you dont get meshlets that big to cover such a large area
        //this.levels -= 1;//Arbitrary size, shinks the max level by alot and saves a significant amount of processing time
        // (could probably increase it to be defined by a max meshlet coverage computation thing)

        //GL_DEPTH_COMPONENT32F //Cant use this as it does not match the depth format of the provided depth buffer
        this.texture = RenderBackendFactory.get().createTexture().store(this.type, this.levels, width, height).name("HiZ");
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        glSamplerParameteri(this.sampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glSamplerParameteri(this.sampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(this.sampler, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        glSamplerParameteri(this.sampler, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(this.sampler, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        this.width  = width;
        this.height = height;

        this.fb.bind(GL_DEPTH_ATTACHMENT, this.texture, 0).verify();
    }

    /**
     * Ensure the HiZ texture is allocated for the given viewport size, but
     * do not populate it. Lets callers that can't (yet) build the mip chain
     * still bind the HiZ slot in HOT without dereferencing a null texture.
     * Used by the Metal path until cross-context depth-source binding lands;
     * a zero-initialized HiZ texture trivially passes the traversal's
     * "is occluded?" test for every section (no early reject — slower than
     * real occlusion, but functionally correct).
     */
    public void ensureAllocated(int width, int height) {
        int targetW = Integer.highestOneBit(width);
        int targetH = Integer.highestOneBit(height);
        if (this.texture == null || this.width != targetW || this.height != targetH) {
            if (this.texture != null) {
                this.texture.free();
                this.texture = null;
            }
            this.alloc(targetW, targetH);
            if (this.backend.getType() != me.cortex.voxy.client.core.gpu.BackendType.OPENGL) {
                this.zeroFillPyramid();
            }
        }
    }

    /** Metal texture contents start undefined; HOT requires a real zero pyramid. */
    private void zeroFillPyramid() {
        int currentWidth = this.width;
        int currentHeight = this.height;
        // Clear to the far plane (reverse-Z aware) so every section trivially
        // passes the HiZ occlusion test until the real mip chain lands.
        float farDepth = this.properties.clearDepth();
        for (int level = 0; level < this.levels; level++) {
            try (RenderEncoder ignored = this.backend.beginRenderPass(
                    RenderPassDesc.builder(currentWidth, currentHeight)
                            .depthAttachment(this.texture, level,
                                    RenderPassDesc.LoadAction.CLEAR,
                                    RenderPassDesc.StoreAction.STORE, farDepth)
                            .build())) {
                // The attachment load action performs the clear.
            }
            currentWidth = Math.max(currentWidth / 2, 1);
            currentHeight = Math.max(currentHeight / 2, 1);
        }
    }

    public void buildMipChain(int srcDepthTex, int width, int height) {
        this.ensureAllocated(width, height);
        glBindVertexArray(RenderBackendFactory.get().getStaticVAO());
        int boundFB = GL11.glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        this.hiz.bind();
        glBindFramebuffer(GL_FRAMEBUFFER, this.fb.id());

        glDepthFunc(GL_ALWAYS);
        glDepthMask(true);
        glEnable(GL_DEPTH_TEST);


        glBindTextureUnit(0, srcDepthTex);
        glBindSampler(0, this.sampler);
        glUniform1i(0, 0);
        int cw = this.width;
        int ch = this.height;
        for (int i = 0; i < this.levels; i++) {
            this.fb.bind(GL_DEPTH_ATTACHMENT, this.texture, i);
            glViewport(0, 0, cw, ch); cw = Math.max(cw/2, 1); ch = Math.max(ch/2, 1);
            glDrawArrays(GL_TRIANGLE_FAN, 0, 4);
            glTextureBarrier();
            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT|GL_TEXTURE_FETCH_BARRIER_BIT);
            textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, i);
            textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, i);
            if (i==0) {
                bindTextureUnit(0, GL_TEXTURE_2D, this.texture.id());
            }
        }
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
        textureParameteri(this.texture.id(), GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1000);//TODO: CHECK IF ITS -1 or -0

        glDepthFunc(this.properties.closerEqualDepthCompare());
        glDisable(GL_DEPTH_TEST);
        glBindFramebuffer(GL_FRAMEBUFFER, boundFB);
        glViewport(0, 0, width, height);
        glBindVertexArray(0);
    }

    public void free() {
        this.fb.free();
        if (this.texture != null) {
            this.texture.free();
            this.texture = null;
        }
        glDeleteSamplers(this.sampler);
        this.hiz.free();
    }

    public int getHizTextureId() {
        return this.texture.id();
    }

    /** Backend-agnostic accessor used by callers migrated onto the encoder API. */
    public IGpuTexture getHizTexture() {
        return this.texture;
    }

    public int getPackedLevels() {
        return (this.width<<16)|this.height;//+1
    }
}
