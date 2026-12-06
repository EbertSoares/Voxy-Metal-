#version 460 core
//Use quad shuffling to compute fragment mip
//#extension GL_KHR_shader_subgroup_quad: enable
// M9 Phase 2 patch: bumped to #version 460 so gl_HelperInvocation is a
// core built-in. shaderc/glslang's Vulkan profile doesn't accept
// GL_ARB_shader_helper_invocation as an extension; 4.50+ has it built-in.
#ifdef USE_SINGLE_TRI
#define USE_NV_BARRY
#endif

#ifdef USE_NV_BARRY
#extension GL_NV_fragment_shader_barycentric: require
#endif

layout(binding = 0) uniform sampler2D blockModelAtlas;
layout(binding = 2) uniform sampler2D depthTex;

//#define DEBUG_RENDER

//TODO: need to fix when merged quads have discardAlpha set to false but they span multiple tiles
// however they are not a full block

layout(location = 0) in flat uvec4 interData;
#ifndef USE_NV_BARRY
layout(location = 1) in vec2 uv;
#endif
#if defined(VOXY_LOD_DIST_MIP) || defined(USE_ENV_FOG)
layout(location = 2) in float voxyLodDistance;
#endif

#ifdef DEBUG_RENDER
layout(location = 7) in flat uint quadDebug;
#endif


#ifndef PATCHED_SHADER
layout(location = 0) out vec4 outColour;
#ifdef VOXY_METAL_DEPTH_MRT
layout(location = 1) out vec4 voxyPackedDepth;
#endif
#else

//Bind the model buffer and import the model system as we need it
#define MODEL_BUFFER_BINDING 3
#import <voxy:lod/block_model.glsl>

#endif

#import <voxy:lod/gl46/bindings.glsl>
#import <voxy:lod/lighting.glsl>


#import <voxy:util/depthutils.glsl>


vec4 uint2vec4RGBA(uint colour) {
    return vec4((uvec4(colour)>>uvec4(24,16,8,0))&uvec4(0xFF))/255.0;
}

//bool useMipmaps() {
//    return (interData.x&2u)==0u;
//}

uint tintingState() {
    return (interData.x>>2)&3u;
}

bool useDiscard() {
    return (interData.x&1u)==1u;
}

uint getFace() {
    return (interData.x>>4)&7u;
}


uint getModelId() {
    return interData.x>>16;
}

#ifdef VOXY_LOD_DIST_MIP
float getAnalyticAtlasLod() {
    if (voxyLodParams.x <= 0.0) return 0.0;
    float texelWorld = float(1u << ((interData.w >> 16) & 7u)) * (1.0/16.0);
    float pixelWorld = voxyLodDistance * voxyLodParams.x;
    return clamp(log2(max(pixelWorld, 1e-6) / texelWorld)
            + VOXY_LOD_DIST_MIP_BIAS, 0.0, VOXY_ATLAS_MAX_LOD);
}

#ifdef VOXY_LOD_SLOPE_MIP
float getSlopeAwareAtlasLod(vec2 localUv) {
    float analytic = getAnalyticAtlasLod();
    // Measure the atlas footprint in source texels, as the original GL
    // textureGrad path did. Distance alone underestimates minification for
    // terrain viewed at a grazing angle. Derivatives on tiny Metal quads can
    // be noisy, so they may only increase the stable analytic result by one
    // mip level; this prevents the old collapse to the smallest atlas mip.
    vec2 atlasUv = localUv * vec2(textureSize(blockModelAtlas, 0));
    float footprint = max(length(dFdx(atlasUv)), length(dFdy(atlasUv)));
    float derivativeLod = log2(max(footprint, 1e-6));
    return clamp(max(analytic, min(derivativeLod, analytic + 1.0)),
            0.0, VOXY_ATLAS_MAX_LOD);
}
#endif
#endif

vec2 getBaseUV() {
    uint face = getFace();
    uint modelId = interData.x>>16;
    vec2 modelUV = vec2(modelId&0xFFu, (modelId>>8)&0xFFu)*(1.0/(256.0));
    return modelUV + (vec2(face>>1, face&1u) * (1.0/(vec2(3.0, 2.0)*256.0)));
}


#ifdef PATCHED_SHADER
struct VoxyFragmentParameters {
    //TODO: pass in derivative data
    vec4 sampledColour;
    vec2 tile;
    vec2 uv;
    uint face;
    uint modelId;
    vec2 lightMap;
    vec4 tinting;
    uint customId;//Same as iris's modelId
};

void voxy_emitFragment(VoxyFragmentParameters parameters);
#else

vec4 computeColour(vec2 texturePos, vec4 colour) {
    //Conditional tinting, TODO: FIXME: this is better but still not great, try encode data into the top bit of alpha so its per pixel

    uint tintingFunction = tintingState();
    float tintAmount = tintingFunction==2 ? 1.0 : 0.0;//Always tint if function == 2
    if (tintingFunction == 1) {//partial tint
        vec4 tintTest = textureLod(blockModelAtlas, texturePos, 0);
        if (abs(tintTest.r-tintTest.g) < 0.02f && abs(tintTest.g-tintTest.b) < 0.02f) {
            tintAmount = 1.0;
        }
        #ifdef VOXY_LOD_DIST_MIP
        // A minified atlas texel averages tinted grass/foliage pixels with
        // untinted dirt/branches, while the legacy decision above examines
        // one arbitrary mip-0 texel. That makes distant hills alternate
        // between white and green bands. Preserve exact per-texel behaviour
        // at mip 0, then smoothly converge to a stable face tint as several
        // source texels contribute to each screen pixel.
        tintAmount = max(tintAmount, smoothstep(0.25, 1.25, getAnalyticAtlasLod()));
        #endif
    }
    if (tintAmount > 0.0) {
        colour *= mix(vec4(1.0), uint2vec4RGBA(interData.z).yzwx, tintAmount);
    }
    return (colour * uint2vec4RGBA(interData.y)) + vec4(0,0,0,float(interData.w&0xFFu)/255);
}

#endif


void main() {
    //vec2 uv = vec2(0);
    //Tile is the tile we are in
    vec2 tile;
    #ifdef USE_NV_BARRY
    #ifdef USE_SINGLE_TRI
    if (gl_BaryCoordNV.x>=0.5||gl_BaryCoordNV.y>=0.5) discard;
    vec2 uv = gl_BaryCoordNV.yx*(vec2((interData.x>>8)&0xFu, (interData.x>>12)&0xFu)+1)*2;
    #else
    vec2 uv = mix(gl_BaryCoordNV.yx, 1-gl_BaryCoordNV.xz, gl_PrimitiveID&1)*(vec2((interData.x>>8)&0xFu, (interData.x>>12)&0xFu)+1);
    #endif
    #endif

    vec2 uv2 = modf(uv, tile)*(1.0/(vec2(3.0,2.0)*256.0));
    vec4 colour;
    vec2 texPos = uv2 + getBaseUV();

#ifdef VOXY_NO_ATLAS
    // M12 Metal path: ModelTextureBakery is still GL-only, so the
    // blockModelAtlas + depthBoundingBuffer textures aren't populated /
    // bound. Skip atlas sampling and emit a deterministic per-quad
    // debug color hashed from `interData.x` (a flat varying carrying the
    // model id + face + flags — varies per quad / section). Then modulate
    // by a fake Lambertian-style shade computed from the face normal so
    // the cube structure of each LOD chunk is visible (top faces bright,
    // bottom faces dark) without needing MC's lightmap. Drops the
    // depth-bounding and alpha-discard checks that depend on the unbound
    // textures. `gl_InstanceID` lives only in the vertex stage so we
    // can't use it here; interData.x gives sufficient variation.
    {
        uint hash = interData.x * 2654435761u;
        hash ^= hash >> 13;
        hash *= 1274126177u;
        hash ^= hash >> 16;
        // Map the hash channels into [0.55, 1.0] so every block reads as
        // a saturated bright colour. The plain `(hash & 0xFF) / 255` from
        // earlier let random channels collapse near zero — when combined
        // with the Lambertian shade below the result averaged ~0.32,
        // which read as "almost as dark as the background" for many
        // blocks. Bias the range so the visual contrast is always strong.
        colour = vec4(
            float((hash >>  0) & 0xFFu) / 255.0 * 0.45 + 0.55,
            float((hash >>  8) & 0xFFu) / 255.0 * 0.45 + 0.55,
            float((hash >> 16) & 0xFFu) / 255.0 * 0.45 + 0.55,
            1.0
        );
        // Face indices 0..5 = DOWN, UP, NORTH, SOUTH, WEST, EAST (mirrors
        // ModelTextureBakery.VIEWS order). Sky-direction Lambertian factor:
        // top faces approach 1.0, bottom faces approach 0.55 (floor raised
        // from 0.30 so the down-faces still read clearly).
        const vec3 FACE_NORMALS[6] = vec3[6](
            vec3( 0, -1,  0),
            vec3( 0,  1,  0),
            vec3( 0,  0, -1),
            vec3( 0,  0,  1),
            vec3(-1,  0,  0),
            vec3( 1,  0,  0)
        );
        uint face = getFace();
        // Clamp face index for safety — getFace masks 3 bits so it's <8;
        // out-of-range face indices fall back to the UP entry.
        vec3 n = FACE_NORMALS[face < 6u ? face : 1u];
        float ndotl = dot(n, normalize(vec3(0.3, 1.0, 0.5)));
        float shade = clamp(ndotl * 0.35 + 0.65, 0.55, 1.0);
        colour.rgb *= shade;
    }
#else
//This is deprecated, TODO: remove the non mip code path
    //if (useMipmaps())
    {
#ifdef VOXY_LOD_DIST_MIP
        // Derivatives are noisy for one/two-pixel LOD faces, while forcing
        // mip 0 produces high-frequency moire. Estimate the projected texel
        // footprint analytically. One source texel spans lodScale/16 blocks;
        // one screen pixel spans distance*projectionScale blocks.
        #ifdef VOXY_LOD_SLOPE_MIP
        float atlasLod = getSlopeAwareAtlasLod(
                uv * (1.0/(vec2(3.0,2.0)*256.0)));
        #else
        float atlasLod = getAnalyticAtlasLod();
        #endif
        colour = textureLod(blockModelAtlas, texPos, atlasLod);
#elif defined(VOXY_LOD_FIXED_MIP)
        // Derivatives on one/two-pixel LOD faces are not a reliable mip
        // signal on Metal.  Sampling mip 0 preserves the block texture instead
        // of collapsing the face to the average colour of the smallest mip.
        colour = textureLod(blockModelAtlas, texPos, 0.0);
#else
        vec2 uvSmol = uv*(1.0/(vec2(3.0,2.0)*256.0));
        vec2 dx = dFdx(uvSmol);//vec2(lDx, dDx);
        vec2 dy = dFdy(uvSmol);//vec2(lDy, dDy);
        colour = textureGrad(blockModelAtlas, texPos, dx, dy);
#endif
    }// else {
    //    colour = textureLod(blockModelAtlas, texPos, 0);
    //}
#endif

    //If we are in shaders and are a helper invocation, just exit, as it enables extra performance gains for small sized
    // fragments, we do this here after derivative computation
    //Trying it with all shaders
    //#ifdef PATCHED_SHADER
    #ifndef PATCHED_SHADER_ALLOW_DERIVATIVES
    if (gl_HelperInvocation) {
        return;
    }
    #endif
    //#endif

    if (any(notEqual(clamp(tile, vec2(0), vec2((interData.x>>8)&0xFu, (interData.x>>12)&0xFu)), tile))) {
        discard;
        return;
    }

#ifndef VOXY_NO_DEPTH_BOUND
    //Check the minimum bounding texture and ensure we are greater than it
    if (DEPTH_SCALAR_COMPARE(gl_FragCoord.z, texelFetch(depthTex, ivec2(gl_FragCoord.xy), 0).r)) {
        #ifdef VOXY_BOUND_DEBUG
        // Diagnostic only: make the Metal chunk-volume mask visible without
        // changing its comparison. Normal builds do not define this symbol.
        outColour = vec4(1.0, 0.0, 0.0, 1.0);
        return;
        #else
        discard;
        return;
        #endif
    }
#endif

#ifndef VOXY_NO_ATLAS
    //Also, small quad is really fking over the mipping level somehow
    #ifndef TRANSLUCENT
    colour.a = 1.0f;
    if (useDiscard() && (textureLod(blockModelAtlas, texPos, 0).a <= 0.1f)) {
    //if (useDiscard() && (colour.a <= 0.1f)) {
    #else
    if (textureLod(blockModelAtlas, texPos, 0).a == 0.0f) {
    #endif
        //This is stupidly stupidly bad for divergence
        //TODO: FIXME, basicly what this do is sample the exact pixel (no lod) for discarding, this stops mipmapping fucking it over
        #ifndef DEBUG_RENDER
        discard;
        return;
        #endif
    }
#endif

    #ifndef PATCHED_SHADER_ALLOW_DERIVATIVES
    if (gl_HelperInvocation) {
        return;
    }
    #endif

    #ifndef PATCHED_SHADER
#ifdef VOXY_DEBUG_TINT
    // Diagnostic: black means this face carries no conditional biome tint;
    // tinted grass/foliage should show the exact RGB payload transported in
    // ModelColourBuffer -> interData.z, independently of atlas and lighting.
    outColour = vec4(uint2vec4RGBA(interData.z).yzw, 1.0);
#elif defined(VOXY_DEBUG_ATLAS)
    outColour = vec4(colour.rgb, 1.0);
#elif defined(VOXY_DEBUG_MIP)
    float debugMip = getAnalyticAtlasLod() / max(VOXY_ATLAS_MAX_LOD, 1.0);
    outColour = vec4(debugMip, debugMip, debugMip, 1.0);
#elif defined(VOXY_DEBUG_TINTED_ATLAS)
    uint debugTintedState = tintingState();
    float debugTintAmount = debugTintedState == 2u ? 1.0 : 0.0;
    if (debugTintedState == 1u) {
        vec4 debugTintTest = textureLod(blockModelAtlas, texPos, 0.0);
        if (abs(debugTintTest.r-debugTintTest.g) < 0.02
                && abs(debugTintTest.g-debugTintTest.b) < 0.02) {
            debugTintAmount = 1.0;
        }
        #ifdef VOXY_LOD_DIST_MIP
        debugTintAmount = max(debugTintAmount,
                smoothstep(0.25, 1.25, getAnalyticAtlasLod()));
        #endif
    }
    vec4 debugTintMultiplier = mix(vec4(1.0),
            uint2vec4RGBA(interData.z).yzwx, debugTintAmount);
    outColour = vec4((colour * debugTintMultiplier).rgb, 1.0);
#elif defined(VOXY_DEBUG_LIGHTING)
    outColour = vec4(uint2vec4RGBA(interData.y).rgb, 1.0);
#elif defined(VOXY_DEBUG_TINT_DECISION)
    uint debugTintState = tintingState();
    vec4 debugTintSample = textureLod(blockModelAtlas, texPos, 0.0);
    bool debugTintApplied = debugTintState == 2u
            || (debugTintState == 1u
                && abs(debugTintSample.r-debugTintSample.g) < 0.02
                && abs(debugTintSample.g-debugTintSample.b) < 0.02);
    // Green: tint accepted. Red: a partial-tint face rejected by the
    // grayscale test. Blue: the model declares no tint for this face.
    outColour = debugTintApplied ? vec4(0,1,0,1)
            : (debugTintState == 1u ? vec4(1,0,0,1) : vec4(0,0,1,1));
#elif defined(VOXY_NO_ATLAS)
    // Already computed a debug colour up top; skip computeColour (which
    // re-samples blockModelAtlas via textureLod). Emit straight to outColour.
    outColour = colour;
#else
    colour = computeColour(texPos, colour);
    outColour = colour;
    #ifdef VOXY_FORCE_OPAQUE_ALPHA
    // The Metal bridge is composited with premultiplied-alpha blending.
    // Opaque Voxy fragments normally carry face/LOD metadata in alpha for
    // the legacy GL post path, so expose real opacity at this boundary.
    outColour.a = 1.0;
    #endif
#endif

    // Metal currently skips Voxy's SSAO compute pass. Match the perceived
    // brightness of Sodium's near terrain until that pass is ported. The
    // define is injected only into the opaque Metal program.
    #ifdef VOXY_LOD_BRIGHTNESS
    outColour.rgb *= VOXY_LOD_BRIGHTNESS;
    #endif

    #ifdef USE_ENV_FOG
    // Same distance-domain formula as NormalRenderPipeline's OpenGL final
    // blit. The uniform colour is zeroed when fog is disabled or degenerate.
    if (voxyFogColour.a > 0.0) {
        float fogLerp = clamp(fma(voxyLodDistance,
                voxyFogEndParams.x, voxyFogEndParams.y),
                0.0, voxyFogEndParams.z);
        outColour.rgb = mix(outColour.rgb, voxyFogColour.rgb,
                fogLerp * voxyFogColour.a);
    }
    #endif

    #ifdef VOXY_METAL_DEPTH_MRT
    // Export the exact depth produced by this opaque fragment into the
    // GL-shareable BGRA8 IOSurface in the same raster pass.  This replaces a
    // second full-screen Metal pass at Retina resolution.  The packing is
    // identical to MetalDepthExport and the GL compositor's decoder.
    float voxyDepthValue = clamp(gl_FragCoord.z, 0.0, 1.0-1.0e-7);
    vec3 voxyDepthEncoded = fract(vec3(1.0,255.0,65025.0)*voxyDepthValue);
    voxyDepthEncoded -= voxyDepthEncoded.yzz*vec3(1.0/255.0,1.0/255.0,0.0);
    voxyPackedDepth = vec4(voxyDepthEncoded,1.0);
    #endif

    #ifdef DEBUG_RENDER
    uint hash = quadDebug*1231421+123141;
    hash ^= hash>>16;
    hash = hash*1231421+123141;
    hash ^= hash>>16;
    hash = hash * 1827364925 + 123325621;
    outColour = vec4(float(hash&15u)/15, float((hash>>4)&15u)/15, float((hash>>8)&15u)/15, 0);
    #endif

    #else
    uint modelId = getModelId();
    BlockModel model = modelData[modelId];
    uint tintingFunction = tintingState();
    bool doTint = tintingFunction==2;//Always tint if function == 2
    if (tintingFunction==1) {//Partial tint
        vec4 tintTest = texture(blockModelAtlas, texPos, -2);
        if (abs(tintTest.r-tintTest.g) < 0.02f && abs(tintTest.g-tintTest.b) < 0.02f) {
            doTint = true;
        }
    }
    vec4 tint = vec4(1);
    if (doTint) {
        tint = uint2vec4RGBA(interData.z).yzwx;
    }

    uint face = getFace();
    face ^= uint((face&1u)!=uint(gl_FrontFacing!=((face>>1)!=0u)));
    voxy_emitFragment(VoxyFragmentParameters(colour, tile, texPos, face, modelId, getLightmapUv(interData.y), tint, model.customId));

    #endif
}



//#ifdef GL_KHR_shader_subgroup_quad
/*
uint hash = (uint(tile.x)*(1<<16))^uint(tile.y);
uint horiz = subgroupQuadSwapHorizontal(hash);
bool sameTile = horiz==hash;
uint sv = mix(uint(-1), hash, sameTile);
uint vert = subgroupQuadSwapVertical(sv);
sameTile = sameTile&&vert==hash;
mipBias = sameTile?0:-5.0;
*/
/*
vec2 uvSmol = uv*(1.0/(vec2(3.0,2.0)*256.0));
float lDx = subgroupQuadSwapHorizontal(uvSmol.x)-uvSmol.x;
float lDy = subgroupQuadSwapVertical(uvSmol.y)-uvSmol.y;
float dDx = subgroupQuadSwapDiagonal(lDx);
float dDy = subgroupQuadSwapDiagonal(lDy);
vec2 dx = vec2(lDx, dDx);
vec2 dy = vec2(lDy, dDy);
colour = textureGrad(blockModelAtlas, texPos, dx, dy);
*/
//#else
//colour = texture(blockModelAtlas, texPos);
//#endif

//Undefine the depth stuff
#import <voxy:util/depthutils.glsl>
