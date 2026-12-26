package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCanvasApi;
import com.shiroha.mmdskin.surface.SurfaceChannels;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshSpan;
import com.shiroha.mmdskin.util.AssetsUtil;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL33C;

/** OpenGL 3.3 rest-space rasterizer for material canvases. */
public final class SurfaceCanvasStamper {
    public static final int WIDTH = 512, HEIGHT = 512;
    /** Edge of each canvas texture by GL name; canvases holding only whole-body dirt are smaller than WIDTH. */
    private static final java.util.Map<Integer, Integer> SIZES = new java.util.concurrent.ConcurrentHashMap<>();
    /** Canvases whose material keeps one layer per group because no UV region is shared by both body halves. */
    private static final java.util.Set<Integer> SINGLE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The last group is optional so ordinary fluid and paint keep their previous memory footprint. */
    public static final int MASK = 0, PAINT = 1, WET = 2, GEL = 3, GROUPS = 4;
    public static void registerSize(int texture, int size) { registerLayout(texture, size, true); }
    /** Records a canvas texture's edge and whether each group holds a layer per body half (rest x below / above 0). */
    public static void registerLayout(int texture, int size, boolean split) {
        if (texture == 0) return;
        SIZES.put(texture, size);
        if (split) SINGLE.remove(texture); else SINGLE.add(texture);
    }
    public static void forgetSize(int texture) { SIZES.remove(texture); SINGLE.remove(texture); }
    static int size(int texture) { return SIZES.getOrDefault(texture, WIDTH); }
    /** Unregistered textures keep the split layout, as before. */
    public static boolean split(int texture) { return !SINGLE.contains(texture); }
    public static int sides(int texture) { return split(texture) ? 2 : 1; }
    public static int layer(int texture, int group, int side) { return split(texture) ? group * 2 + side : group; }
    /** Layers a canvas allocates for the groups it uses. */
    public static int layers(int groups, boolean split) { return groups * (split ? 2 : 1); }
    public static final String VERTEX_SHADER = "surface_canvas_stamp.vert.glsl";
    public static final String GEOMETRY_SHADER = "surface_canvas_stamp.geom.glsl";
    public static final String FRAGMENT_SHADER = "surface_canvas_stamp.frag.glsl";
    private static final org.apache.logging.log4j.Logger LOGGER = org.apache.logging.log4j.LogManager.getLogger();
    private static int program, decayProgram, framebuffer, depthBuffer, vao;
    private static boolean unavailable;
    private static Function<String, TextureAtlasSprite> liquidSprite = fluid -> null;

    private SurfaceCanvasStamper() {}
    public static void setLiquidSpriteLookup(Function<String, TextureAtlasSprite> lookup) { liquidSprite = lookup; }
    public static int glVersion() { return GL33C.glGetInteger(GL33C.GL_MAJOR_VERSION) * 100 + GL33C.glGetInteger(GL33C.GL_MINOR_VERSION); }
    public static boolean includesMaterial(String requested, ModelMaterial material, boolean heightBand) {
        return (requested.equals("*") || material.name.equals(requested)) && !(heightBand && requested.equals("*") && (material.faceShading() == 2 || material.isAlphaHair()));
    }

    public static void clearLayers(int texId, int firstLayer, int count) {
        withState(() -> {
            if (!ensureObjects()) return; GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
            GL33C.glViewport(0, 0, size(texId), size(texId));
            GL33C.glColorMask(true, true, true, true);
            FloatBuffer zero = BufferUtils.createFloatBuffer(4).put(new float[]{0,0,0,0}).flip();
            for (int layer = firstLayer; layer < firstLayer + count; layer++) {
                GL33C.glFramebufferTextureLayer(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, texId, 0, layer);
                GL33C.glClearBufferfv(GL33C.GL_COLOR, 0, zero);
            }
        });
    }

    public static void clearGroup(int texId, int group) {
        clearLayers(texId, layer(texId, group, 0), sides(texId));
    }

    public static void clearChannels(int texId, int channelMask) {
        // Mask channels clear their RGBA component; any paint channel clears the paint group (see SurfaceChannels).
        boolean[] components = SurfaceChannels.components(channelMask);
        for (int component = 0; component < 4; component++) if (components[component]) {
            for (int side = 0; side < sides(texId); side++) clearChannel(texId, layer(texId, MASK, side), component);
        }
        if ((channelMask & SurfaceChannels.bits(SurfaceChannels.Group.PAINT)) != 0) clearGroup(texId, PAINT);
        // 32 (decals) has no layers: decals are drawn by the material shaders from the snapshot.
    }

    private static void clearChannel(int texId, int layer, int channel) {
        withState(() -> {
            if (!ensureObjects()) return; GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
            GL33C.glFramebufferTextureLayer(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, texId, 0, layer);
            GL33C.glColorMask(channel == 0, channel == 1, channel == 2, channel == 3);
            GL33C.glClearBufferfv(GL33C.GL_COLOR, 0, BufferUtils.createFloatBuffer(4).put(new float[]{0,0,0,0}).flip());
        });
    }

    public static void stampBands(int tex, String material, ModelMaterial[] mats, List<SubMeshSpan> spans,
            int rest, int uv, int indices, int indexType, int indexSize, CompoundTag snapshot) {
        ListTag bands = snapshot.getList("bands", 5);
        float[] edges = {0,3,6,9,12,15,19};
        for (int band=0; band<Math.min(6,bands.size()); band++) if (bands.getFloat(band)>0) {
            CompoundTag stroke = new CompoundTag(); stroke.putInt("c",1); stroke.putInt("op",1);
            stroke.putFloat("strength", bands.getFloat(band)); stroke.putFloat("y0", edges[band]); stroke.putFloat("y1",edges[band+1]);
            stamp(tex, material,mats,spans,rest,uv,indices,indexType,indexSize,stroke,true);
        }
    }

    public static void stamp(int tex, String material, ModelMaterial[] mats, List<SubMeshSpan> spans,
            int rest, int uv, int indices, int indexType, int indexSize, CompoundTag stroke, boolean bands) {
        int channel = stroke.getInt("c"), op = bands ? 1 : stroke.getInt("op");
        // Wound and bandage decals are no longer baked; the material shaders evaluate them per fragment.
        if (stroke.getInt("style") != 0) return;
        int maskBits = SurfaceChannels.bits(SurfaceChannels.Group.MASK), paintBits = SurfaceChannels.bits(SurfaceChannels.Group.PAINT);
        if (op == 3 || op == 4) {
            if ((channel & maskBits) != 0) {
                runPass(tex, material, mats, spans, rest, uv, indices, indexType, indexSize, stroke, false, MASK, 4, channel & maskBits, 0);
            }
            if ((channel & paintBits) != 0) {
                runPass(tex, material, mats, spans, rest, uv, indices, indexType, indexSize, stroke, false, PAINT, 3, channel & paintBits, 0);
            }
            return;
        }
        int group = op == 5 ? filmGroup(stroke) : SurfaceChannels.groupOf(channel) == SurfaceChannels.Group.PAINT ? PAINT : MASK;
        runPass(tex, material, mats, spans, rest, uv, indices, indexType, indexSize, stroke, bands, group, op, channel, 0);
    }

    static int filmGroup(CompoundTag stroke) {
        return stroke.getInt("b") == SurfaceCanvasApi.BRUSH_GEL ? GEL : WET;
    }

    private static void runPass(int tex, String material, ModelMaterial[] mats, List<SubMeshSpan> spans,
            int rest, int uv, int indices, int indexType, int indexSize, CompoundTag stroke, boolean bands,
            int group, int stampOperation, int channel, int decal) {
        boolean[] write = SurfaceChannels.components(channel);
        boolean maskR = write[0], maskG = write[1], maskB = write[2], maskA = write[3];
        TextureAtlasSprite sprite = group == WET ? liquidSprite.apply(stroke.getString("fluid")) : null;
        withState(() -> {
            if (!ensureObjects()) return; GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
            GL33C.glViewport(0,0,size(tex),size(tex)); GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
            GL33C.glDisable(GL33C.GL_BLEND); GL33C.glDisable(GL33C.GL_CULL_FACE); GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glEnable(GL33C.GL_DEPTH_TEST);
            FloatBuffer clearDepth = BufferUtils.createFloatBuffer(1).put(1f).flip();
            GL33C.glUseProgram(program); GL33C.glBindVertexArray(vao);
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER,rest); GL33C.glEnableVertexAttribArray(0); GL33C.glVertexAttribPointer(0,3,GL33C.GL_FLOAT,false,0,0L);
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER,uv); GL33C.glEnableVertexAttribArray(1); GL33C.glVertexAttribPointer(1,2,GL33C.GL_FLOAT,false,0,0L);
            GL33C.glBindBuffer(GL33C.GL_ELEMENT_ARRAY_BUFFER,indices);
            set1i("uSide",0); set1i("uOperation",stampOperation); set1i("uDecalStyle",decal);
            set1i("uHasLiquid", sprite == null ? 0 : 1);
            if (sprite != null) {
                GL33C.glBindTexture(GL33C.GL_TEXTURE_2D,
                        Minecraft.getInstance().getTextureManager().getTexture(sprite.atlasLocation()).getId());
                set1i("uLiquid", GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE) - GL33C.GL_TEXTURE0);
                set4f("uLiquidUv", sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1());
            }
            set1i("strokeBrush",stroke.getInt("b")); set1i("strokeSeed",stroke.getInt("seed")); set1i("strokeChannel",group != MASK ? 16 : channel); // 16 tells the stamp shader to write premultiplied colour
            set1f("strokeRadius",(float)stroke.getDouble("r")); set1f("strokeStrength",stroke.contains("strength")?stroke.getFloat("strength"):(float)stroke.getDouble("s"));
            float ax=(float)stroke.getDouble("ax"), ay=(float)stroke.getDouble("ay"), az=(float)stroke.getDouble("az");
            if(decal!=0){ax=(float)stroke.getDouble("x");ay=(float)stroke.getDouble("y");az=(float)stroke.getDouble("z");}
            set3f("strokeA",ax,ay,az); set3f("strokeB",(float)stroke.getDouble("bx"),(float)stroke.getDouble("by"),(float)stroke.getDouble("bz"));
            set3f("uDecalRadii",(float)stroke.getDouble("rx"),(float)stroke.getDouble("ry"),(float)stroke.getDouble("rz"));
            set1f("uDecalJagged",(float)stroke.getDouble("jagged"));
            set2f("uBandRange",stroke.getFloat("y0"),stroke.getFloat("y1"));
            int rgb=stroke.getInt("rgb"); float alpha=stroke.contains("opacity")?(float)stroke.getDouble("opacity"):1f;
            set4f("uStampColor",((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f,alpha);
            GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
            if(stampOperation==3){GL33C.glBlendFunc(GL33C.GL_ZERO,GL33C.GL_ONE_MINUS_SRC_ALPHA);GL33C.glColorMask(true,true,true,true);}
            else if(stampOperation==4){GL33C.glBlendEquation(GL33C.GL_FUNC_REVERSE_SUBTRACT);GL33C.glBlendFunc(GL33C.GL_ONE,GL33C.GL_ONE);GL33C.glColorMask(maskR,maskG,maskB,maskA);}
            else if(group != MASK || decal!=0){GL33C.glBlendFunc(GL33C.GL_ONE,GL33C.GL_ONE_MINUS_SRC_ALPHA);GL33C.glColorMask(true,true,true,true);}
            else {GL33C.glBlendFunc(GL33C.GL_ONE_MINUS_DST_COLOR,GL33C.GL_ONE);GL33C.glColorMask(maskR,maskG,maskB,maskA);}
            GL33C.glEnable(GL33C.GL_BLEND);
            // A split canvas stamps each body half into its own layer; a single-layer one (no shared UVs) stamps all.
            boolean split = split(tex);
            for (int side=0;side<(split ? 2 : 1);side++) {
                GL33C.glFramebufferTextureLayer(GL33C.GL_FRAMEBUFFER,GL33C.GL_COLOR_ATTACHMENT0,tex,0,layer(tex,group,side));
                GL33C.glDepthMask(true);
                GL33C.glClearBufferfv(GL33C.GL_DEPTH,0,clearDepth);
                set1i("uSide",split ? side : 2);
                for(SubMeshSpan span:spans) {
                    if(span.materialIndex()<0||span.materialIndex()>=mats.length) continue;
                    ModelMaterial mat=mats[span.materialIndex()];
                    if(!includesMaterial(material,mat,bands)) continue;
                    GL33C.glDepthFunc(GL33C.GL_ALWAYS); GL33C.glDepthMask(true); set1i("uGutterPass",0);
                    GL33C.glDrawElements(GL33C.GL_TRIANGLES,span.indexCount(),indexType,(long)span.beginIndex()*indexSize);
                    GL33C.glDepthFunc(GL33C.GL_LESS); GL33C.glDepthMask(false); set1i("uGutterPass",1);
                    GL33C.glDrawElements(GL33C.GL_TRIANGLES,span.indexCount(),indexType,(long)span.beginIndex()*indexSize);
                }
            }
            GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER,0); GL33C.glBindBuffer(GL33C.GL_ELEMENT_ARRAY_BUFFER,0);
        });
    }

    public static void decayHeat(int texture) {
        withState(() -> {
            if (!ensureObjects()) return; ensureDecayProgram();
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer); GL33C.glViewport(0,0,size(texture),size(texture));
            GL33C.glDisable(GL33C.GL_DEPTH_TEST); GL33C.glDisable(GL33C.GL_BLEND);
            GL33C.glColorMask(false,false,true,false); GL33C.glUseProgram(decayProgram); GL33C.glBindVertexArray(vao);
            GL33C.glUniform4f(GL33C.glGetUniformLocation(decayProgram, "fadeColor"), 0, 0, 2f / 255f, 0);
            GL33C.glBlendEquation(GL33C.GL_FUNC_REVERSE_SUBTRACT); GL33C.glBlendFunc(GL33C.GL_ONE,GL33C.GL_ONE); GL33C.glEnable(GL33C.GL_BLEND);
            for (int side=0;side<sides(texture);side++) {
                GL33C.glFramebufferTextureLayer(GL33C.GL_FRAMEBUFFER,GL33C.GL_COLOR_ATTACHMENT0,texture,0,layer(texture,MASK,side));
                GL33C.glDrawArrays(GL33C.GL_TRIANGLES,0,3);
            }
        });
    }

    /** Keep the previous transient liquid when the canvas grows to include the gel group. */
    static void copyWet(int source, int target) {
        withState(() -> {
            if (!ensureObjects()) return;
            GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER, framebuffer);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, target);
            for (int side = 0; side < sides(source); side++) {
                int layer = layer(source, WET, side);
                GL33C.glFramebufferTextureLayer(GL33C.GL_READ_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, source, 0, layer);
                GL33C.glCopyTexSubImage3D(GL33C.GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, 0, 0, size(source), size(source));
            }
        });
    }

    public static void decayWet(int texture, float remaining) {
        decayFilm(texture, WET, remaining);
    }

    static void decayFilm(int texture, int group, float remaining) {
        withState(() -> {
            if (!ensureObjects()) return;
            ensureDecayProgram();
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
            GL33C.glViewport(0, 0, size(texture), size(texture));
            GL33C.glDisable(GL33C.GL_DEPTH_TEST);
            GL33C.glDisable(GL33C.GL_SCISSOR_TEST);
            GL33C.glDisable(GL33C.GL_STENCIL_TEST);
            GL33C.glDisable(GL33C.GL_CULL_FACE);
            GL33C.glColorMask(true, true, true, true);
            GL33C.glUseProgram(decayProgram);
            GL33C.glBindVertexArray(vao);
            GL33C.glBlendEquation(GL33C.GL_FUNC_ADD);
            GL33C.glUniform4f(GL33C.glGetUniformLocation(decayProgram, "fadeColor"), remaining, remaining, remaining, remaining);
            GL33C.glBlendFunc(GL33C.GL_ZERO, GL33C.GL_SRC_COLOR);
            GL33C.glEnable(GL33C.GL_BLEND);
            for (int side = 0; side < sides(texture); side++) {
                GL33C.glFramebufferTextureLayer(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, texture, 0, layer(texture, group, side));
                GL33C.glDrawArrays(GL33C.GL_TRIANGLES, 0, 3);
            }
        });
    }

    public static void dispose() { unavailable = false; disposeResources(); }
    private static void disposeResources() { if(framebuffer!=0)GL33C.glDeleteFramebuffers(framebuffer);if(depthBuffer!=0)GL33C.glDeleteRenderbuffers(depthBuffer);if(vao!=0)GL33C.glDeleteVertexArrays(vao);if(program!=0)GL33C.glDeleteProgram(program);if(decayProgram!=0)GL33C.glDeleteProgram(decayProgram);framebuffer=depthBuffer=vao=program=decayProgram=0; }
    private static boolean ensureObjects() {
        if (unavailable) return false;
        if (program != 0) return true;
        try {
            program = link();
            framebuffer = GL33C.glGenFramebuffers();
            depthBuffer = GL33C.glGenRenderbuffers();
            GL33C.glBindRenderbuffer(GL33C.GL_RENDERBUFFER, depthBuffer);
            GL33C.glRenderbufferStorage(GL33C.GL_RENDERBUFFER, GL33C.GL_DEPTH_COMPONENT24, WIDTH, HEIGHT);
            GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, framebuffer);
            GL33C.glFramebufferRenderbuffer(GL33C.GL_FRAMEBUFFER, GL33C.GL_DEPTH_ATTACHMENT, GL33C.GL_RENDERBUFFER, depthBuffer);
            vao = GL33C.glGenVertexArrays();
            return true;
        } catch (RuntimeException error) {
            unavailable = true;
            LOGGER.error("SurfaceCanvasStamper disabled after initialization failure", error);
            disposeResources();
            return false;
        }
    }
    private static int link(){int v=compile(GL33C.GL_VERTEX_SHADER,VERTEX_SHADER),g=compile(GL33C.GL_GEOMETRY_SHADER,GEOMETRY_SHADER),f=compile(GL33C.GL_FRAGMENT_SHADER,FRAGMENT_SHADER);int p=GL33C.glCreateProgram();GL33C.glAttachShader(p,v);GL33C.glAttachShader(p,g);GL33C.glAttachShader(p,f);GL33C.glLinkProgram(p);GL33C.glDeleteShader(v);GL33C.glDeleteShader(g);GL33C.glDeleteShader(f);if(GL33C.glGetProgrami(p,GL33C.GL_LINK_STATUS)==0)throw new IllegalStateException(GL33C.glGetProgramInfoLog(p));return p;}
    private static int compile(int type,String path){String source=SurfaceShaderSource.load(path);int shader=GL33C.glCreateShader(type);GL33C.glShaderSource(shader,source);GL33C.glCompileShader(shader);if(GL33C.glGetShaderi(shader,GL33C.GL_COMPILE_STATUS)==0)throw new IllegalStateException(path+": "+GL33C.glGetShaderInfoLog(shader));return shader;}
    private static void ensureDecayProgram(){if(decayProgram!=0)return;int v=compileSource(GL33C.GL_VERTEX_SHADER,"#version 330 core\nvoid main(){ vec2 p=gl_VertexID==0?vec2(-1,-1):gl_VertexID==1?vec2(3,-1):vec2(-1,3); gl_Position=vec4(p,0,1); }");int f=compileSource(GL33C.GL_FRAGMENT_SHADER,"#version 330 core\nuniform vec4 fadeColor; out vec4 color; void main(){ color=fadeColor; }");decayProgram=GL33C.glCreateProgram();GL33C.glAttachShader(decayProgram,v);GL33C.glAttachShader(decayProgram,f);GL33C.glLinkProgram(decayProgram);GL33C.glDeleteShader(v);GL33C.glDeleteShader(f);if(GL33C.glGetProgrami(decayProgram,GL33C.GL_LINK_STATUS)==0)throw new IllegalStateException(GL33C.glGetProgramInfoLog(decayProgram));}
    private static int compileSource(int type,String source){int shader=GL33C.glCreateShader(type);GL33C.glShaderSource(shader,source);GL33C.glCompileShader(shader);if(GL33C.glGetShaderi(shader,GL33C.GL_COMPILE_STATUS)==0)throw new IllegalStateException(GL33C.glGetShaderInfoLog(shader));return shader;}
    private static int loc(String n){return GL33C.glGetUniformLocation(program,n);} private static void set1i(String n,int v){int l=loc(n);if(l>=0)GL33C.glUniform1i(l,v);} private static void set1f(String n,float v){int l=loc(n);if(l>=0)GL33C.glUniform1f(l,v);} private static void set2f(String n,float a,float b){int l=loc(n);if(l>=0)GL33C.glUniform2f(l,a,b);} private static void set3f(String n,float a,float b,float c){int l=loc(n);if(l>=0)GL33C.glUniform3f(l,a,b,c);} private static void set4f(String n,float a,float b,float c,float d){int l=loc(n);if(l>=0)GL33C.glUniform4f(l,a,b,c,d);}

    private static void withState(Runnable work) {
        State state = new State();
        int texture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
        try { work.run(); }
        finally { state.restore(); GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, texture); }
    }
    private static final class State {
        final int draw=GL33C.glGetInteger(GL33C.GL_DRAW_FRAMEBUFFER_BINDING),read=GL33C.glGetInteger(GL33C.GL_READ_FRAMEBUFFER_BINDING),program=GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM),vao=GL33C.glGetInteger(GL33C.GL_VERTEX_ARRAY_BINDING),array=GL33C.glGetInteger(GL33C.GL_ARRAY_BUFFER_BINDING),active=GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE),tex;
        final int[] viewport=new int[4],scissor=new int[4],blend=new int[6],mask=new int[4]; final boolean scissorOn=GL33C.glIsEnabled(GL33C.GL_SCISSOR_TEST),blendOn=GL33C.glIsEnabled(GL33C.GL_BLEND),depth=GL33C.glIsEnabled(GL33C.GL_DEPTH_TEST),cull=GL33C.glIsEnabled(GL33C.GL_CULL_FACE),stencil=GL33C.glIsEnabled(GL33C.GL_STENCIL_TEST);final int depthFunc=GL33C.glGetInteger(GL33C.GL_DEPTH_FUNC);final boolean depthMask=GL33C.glGetBoolean(GL33C.GL_DEPTH_WRITEMASK);final int ebo;
        State(){GL33C.glGetIntegerv(GL33C.GL_VIEWPORT,viewport);GL33C.glGetIntegerv(GL33C.GL_SCISSOR_BOX,scissor);GL33C.glGetIntegerv(GL33C.GL_COLOR_WRITEMASK,mask);blend[0]=GL33C.glGetInteger(GL33C.GL_BLEND_EQUATION_RGB);blend[1]=GL33C.glGetInteger(GL33C.GL_BLEND_EQUATION_ALPHA);blend[2]=GL33C.glGetInteger(GL33C.GL_BLEND_SRC_RGB);blend[3]=GL33C.glGetInteger(GL33C.GL_BLEND_DST_RGB);blend[4]=GL33C.glGetInteger(GL33C.GL_BLEND_SRC_ALPHA);blend[5]=GL33C.glGetInteger(GL33C.GL_BLEND_DST_ALPHA);ebo=GL33C.glGetInteger(GL33C.GL_ELEMENT_ARRAY_BUFFER_BINDING);GL33C.glActiveTexture(active);tex=GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D_ARRAY);}
        void restore(){GL33C.glBindFramebuffer(GL33C.GL_DRAW_FRAMEBUFFER,draw);GL33C.glBindFramebuffer(GL33C.GL_READ_FRAMEBUFFER,read);GL33C.glViewport(viewport[0],viewport[1],viewport[2],viewport[3]);GL33C.glScissor(scissor[0],scissor[1],scissor[2],scissor[3]);toggle(GL33C.GL_SCISSOR_TEST,scissorOn);toggle(GL33C.GL_BLEND,blendOn);GL33C.glBlendEquationSeparate(blend[0],blend[1]);GL33C.glBlendFuncSeparate(blend[2],blend[3],blend[4],blend[5]);GL33C.glColorMask(mask[0]!=0,mask[1]!=0,mask[2]!=0,mask[3]!=0);toggle(GL33C.GL_DEPTH_TEST,depth);GL33C.glDepthFunc(depthFunc);GL33C.glDepthMask(depthMask);toggle(GL33C.GL_CULL_FACE,cull);toggle(GL33C.GL_STENCIL_TEST,stencil);GL33C.glUseProgram(program);GL33C.glBindVertexArray(vao);GL33C.glBindBuffer(GL33C.GL_ARRAY_BUFFER,array);GL33C.glBindBuffer(GL33C.GL_ELEMENT_ARRAY_BUFFER,ebo);GL33C.glActiveTexture(active);GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY,tex);}
    }
    private static void toggle(int cap,boolean on){if(on)GL33C.glEnable(cap);else GL33C.glDisable(cap);}
}
