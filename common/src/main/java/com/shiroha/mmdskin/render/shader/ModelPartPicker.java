package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper.AlphaResolver;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.system.MemoryStack;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import net.minecraft.world.phys.Vec3;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.function.Consumer;

import static org.lwjgl.opengl.GL33C.*;

/** A click requests one pixel from the target's next visible world draw. */
public final class ModelPartPicker {
    /** {@code normal} is the visible triangle's world normal, facing the camera, or null without a position. */
    public record Hit(int material, int firstIndex, Vec3 position, MorphSurface surface, Vec3 restPosition, Vec3 normal) {
        public Hit(int material, int firstIndex, Vec3 position, MorphSurface surface, Vec3 restPosition) {
            this(material,firstIndex,position,surface,restPosition,null);
        }
        public Hit(int material, int firstIndex, Vec3 position, MorphSurface surface) {
            this(material,firstIndex,position,surface,null,null);
        }
    }
    private record Request(Screen owner, long model, double x, double y, boolean withPosition,
                           boolean morph, boolean passive, Consumer<Hit> callback) {}
    private static Request pending;
    private static Hit closestMorph;
    // An independent per-frame surface pick for other mods (Item Drag). It never displaces the screen's own request.
    private static Request external;
    private static Hit closestExternal;
    private static int program;
    private static Screen selectionOwner;
    private static long selectedModel;
    private static int selectedMaterial = -1, selectedMorph = -1;
    private static final PickBuffer PIXEL = new PickBuffer();
    private static final PickBuffer OUTLINE = new PickBuffer();
    private static int vao;
    private static int maskTexture, maskBuffer, outlineProgram;
    private static boolean captured;
    private static boolean emptyMorphMask;
    private static int[] pendingMask;

    public static void select(Screen owner, long model, int material, int morph) {
        if (material < 0 && morph < 0) {
            if (owner == selectionOwner) cancel(owner);
            return;
        }
        if (model != selectedModel || morph != selectedMorph || owner != selectionOwner) {
            pendingMask = morph < 0 ? null : com.shiroha.mmdskin.NativeFunc.GetInst().GetMorphTriangleMask(model, morph);
            emptyMorphMask = pendingMask == null || java.util.Arrays.stream(pendingMask).noneMatch(value -> value != 0);
            captured = false;
        }
        selectionOwner = owner;
        selectedModel = model;
        selectedMaterial = material;
        selectedMorph = morph;
    }
    private static boolean unavailable;

    public static void request(Screen owner, long model, double x, double y, Consumer<Hit> callback) {
        pending = new Request(owner, model, x / owner.width, y / owner.height, false, false, false, callback);
    }

    public static void requestFocus(Screen owner, long model, double x, double y, Consumer<Vec3> focus) {
        pending = new Request(owner, model, x / owner.width, y / owner.height, true, false, false, hit -> {
            if (hit != null && hit.position() != null) focus.accept(hit.position());
        });
    }

    /** Model zero picks the frontmost visible eligible actor under the cursor. */
    public static void requestMorph(Screen owner, long model, double x, double y, Consumer<Hit> callback) {
        closestMorph = null;
        pending = new Request(owner, model, x / owner.width, y / owner.height, false, true, false, callback);
    }

    public static boolean requestMorphHover(Screen owner, long model, double x, double y, Consumer<Hit> callback) {
        if (pending != null) return false;
        requestMorph(owner, model, x, y, callback);
        return true;
    }

    /** The visible triangle and its world position must come from the same pixel. */
    public static boolean requestSurface(Screen owner, double x, double y, Consumer<Hit> callback) {
        if (pending != null && !pending.passive) return false;
        requestSurfaceClick(owner, x, y, callback);
        return true;
    }

    public static void requestSurfaceClick(Screen owner, double x, double y, Consumer<Hit> callback) {
        requestSurface(owner, x, y, false, callback);
    }

    public static boolean requestPullHover(Screen owner, double x, double y, Consumer<Hit> callback) {
        if (pending != null) return false;
        requestSurface(owner, x, y, true, callback);
        return true;
    }

    /** Latest request wins. Delivered from {@link #finishFrame} with the frontmost visible eligible surface. */
    public static void requestExternalSurface(Screen owner, double x, double y, Consumer<Hit> callback) {
        closestExternal = null;
        external = new Request(owner, 0, x / owner.width, y / owner.height, true, true, true, callback);
    }

    private static void requestSurface(Screen owner, double x, double y, boolean passive, Consumer<Hit> callback) {
        closestMorph = null;
        pending = new Request(owner, 0, x / owner.width, y / owner.height, true, true, passive, callback);
    }

    /** Called by the GUI after world rendering, also handles a culled/unloaded target. */
    public static void finishFrame(Screen owner) {
        if (external != null && external.owner == owner) {
            var request = external;
            external = null;
            var hit = closestExternal;
            closestExternal = null;
            request.callback.accept(hit);
        }
        if (pending != null && pending.owner == owner) {
            var request = pending;
            pending = null;
            var hit = request.morph ? closestMorph : null;
            closestMorph = null;
            request.callback.accept(hit);
        }
    }

    public static void cancel(Screen owner) {
        if (pending != null && pending.owner == owner) { pending = null; closestMorph = null; }
        if (external != null && external.owner == owner) { external = null; closestExternal = null; }
        clearSelection(owner);
    }

    /** Stop drawing the highlight while keeping an in-flight surface pick. */
    public static void clearSelection(Screen owner) {
        if (selectionOwner == owner) {
            selectionOwner = null;
            selectedMaterial = selectedMorph = -1;
            pendingMask = null;
            captured = false;
            OUTLINE.release();
            glDeleteTextures(maskTexture);
            glDeleteBuffers(maskBuffer);
            maskTexture = maskBuffer = 0;
        }
    }

    public static boolean requested(long model, RenderScene scene) {
        if (scene == null || !scene.isWorldScene() || IrisCompat.isRenderingShadows()) return false;
        Screen screen = Minecraft.getInstance().screen;
        boolean sample = false;
        if (screen instanceof com.shiroha.mmdskin.ui.selector.BodyInteractionScreen body) {
            if (!body.canPick(model)) return false;
            sample = body.observeDraw(model) || body.requestsPullGuides(model);
        }
        return sample || (pending != null && (pending.model == model || pending.model == 0) && pending.owner == screen)
                || (external != null && external.owner == screen)
                || (selectionOwner != null && selectedModel == model && selectionOwner == screen);
    }

    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec3 Position;
            layout(location=1) in vec2 UV;
            uniform mat4 ModelView, Projection;
            out vec2 uv;
            void main() {
                gl_Position = Projection * ModelView * vec4(Position, 1.0);
                uv = UV;
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            in vec2 uv;
            uniform sampler2D Diffuse;
            uniform float Opacity;
            uniform bool Textured;
            uniform int Material, FirstIndex;
            layout(location=0) out ivec2 hit;
            void main() {
                if (Textured && texture(Diffuse, uv).a * Opacity < 0.02) discard;
                hit = ivec2(Material, FirstIndex + 3 * gl_PrimitiveID);
            }
            """;

    public static void draw(long model, int positions, int reference, int uv, int indices, int indexSize, int indexType,
                            ModelMaterial[] materials, ByteBuffer meshes, int meshCount, AlphaResolver alpha,
                            FloatBuffer view, FloatBuffer projection) {
        Screen screen = Minecraft.getInstance().screen;
        var request = pending != null && pending.owner == screen && (pending.model == model || pending.model == 0)
                ? pending : null;
        if (screen instanceof com.shiroha.mmdskin.ui.selector.BodyInteractionScreen body) {
            body.sampleDraw(model, positions, indexSize);
            body.capturePullGuides(model, positions, indexSize, meshes, meshCount, alpha, view, projection);
        }
        boolean full = selectionOwner != null && selectionOwner == screen && selectedModel == model;
        var outside = external != null && external.owner == screen ? external : null;
        if (request == null && !full && outside == null) return;
        if (request != null && !request.morph) pending = null;
        Hit hit = null;
        if (program == 0 && !unavailable) {
            program = ShaderCompiler.compileRenderProgram(VERTEX, FRAGMENT, "Model part picker");
            unavailable = program == 0;
        }
        if (program != 0 && (request != null || full)) {
            hit = sample(request, full, model, positions, reference, uv, indices, indexSize, indexType,
                    materials, meshes, meshCount, alpha, view, projection);
        }
        if (program != 0 && outside != null) {
            closestExternal = frontmost(closestExternal, sample(outside, false, model, positions, reference, uv, indices,
                    indexSize, indexType, materials, meshes, meshCount, alpha, view, projection));
        }
        if (request != null && request.morph) {
            closestMorph = frontmost(closestMorph, hit);
        } else if (request != null) request.callback.accept(hit);
    }

    static Hit frontmost(Hit current, Hit hit) {
        if (hit == null || hit.surface == null) return current;
        return current == null || hit.surface.depth() < current.surface.depth() ? hit : current;
    }

    private static Hit sample(Request request, boolean full, long model, int positions, int reference, int uv, int indices, int indexSize, int indexType,
                              ModelMaterial[] materials, ByteBuffer meshes, int meshCount, AlphaResolver alpha,
                              FloatBuffer view, FloatBuffer projection) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            int width = viewport.get(2), height = viewport.get(3);
            PickBuffer buffer = full ? OUTLINE : PIXEL;
            int px = request == null ? 0 : (int) Math.floor(request.x * width);
            int py = request == null ? 0 : height - 1 - (int) Math.floor(request.y * height);
            if (px < 0 || py < 0 || px >= width || py >= height) return null;
            int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING), array = glGetInteger(GL_ARRAY_BUFFER_BINDING);
            int renderbuffer = glGetInteger(GL_RENDERBUFFER_BINDING), oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0);
            int texture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
            int depthFunc = glGetInteger(GL_DEPTH_FUNC), cullMode = glGetInteger(GL_CULL_FACE_MODE);
            boolean reverse = depthFunc == GL_GREATER || depthFunc == GL_GEQUAL;
            boolean depthTest = glIsEnabled(GL_DEPTH_TEST), depthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
            boolean cull = glIsEnabled(GL_CULL_FACE), scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
            boolean stencil = glIsEnabled(GL_STENCIL_TEST), offset = glIsEnabled(GL_POLYGON_OFFSET_FILL);
            var mask = stack.malloc(4);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
            int pack = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
            int[] packParams = {GL_PACK_SKIP_PIXELS, GL_PACK_SKIP_ROWS, GL_PACK_ROW_LENGTH, GL_PACK_SWAP_BYTES};
            int[] packValues = new int[packParams.length];
            for (int i = 0; i < packParams.length; i++) {
                packValues[i] = glGetInteger(packParams[i]);
                glPixelStorei(packParams[i], 0);
            }
            if (vao == 0) vao = glGenVertexArrays();
            try {
                glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
                glBindFramebuffer(GL_READ_FRAMEBUFFER, draw);
                float background = reverse ? 0f : 1f;
                if (!full && glGetInteger(GL_SAMPLES) == 0 && (draw == 0 ||
                        glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE)) {
                    var z = stack.floats(background);
                    glReadPixels(viewport.get(0) + px, viewport.get(1) + py, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, z);
                    background = z.get(0);
                }
                int sourceFormat = full && draw != 0 ? sourceDepthFormat() : 0;
                buffer.bind(full ? width : 1, full ? height : 1, sourceFormat == 0 ? GL_DEPTH_COMPONENT32F : sourceFormat);
                if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return null;

                // Keep the original pixel footprint and derivatives, including for cutout textures.
                glViewport(full ? 0 : -px, full ? 0 : -py, width, height);
                glDisablei(GL_SCISSOR_TEST, 0);
                glDisable(GL_STENCIL_TEST);
                glDisable(GL_POLYGON_OFFSET_FILL);
                glEnable(GL_DEPTH_TEST);
                glDepthFunc(reverse ? GL_GEQUAL : GL_LEQUAL);
                glDepthMask(true);
                glColorMaski(0, true, true, true, true);
                glClearBufferfv(GL_DEPTH, 0, stack.floats(background));
                glClearBufferiv(GL_COLOR, 0, stack.ints(-1, -1, 0, 0));
                if (sourceFormat != 0) {
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, draw);
                    int x0 = viewport.get(0), y0 = viewport.get(1);
                    glBlitFramebuffer(x0, y0, x0 + width, y0 + height, 0, 0, width, height,
                            GL_DEPTH_BUFFER_BIT, GL_NEAREST);
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, buffer.framebuffer);
                }
                glUseProgram(program);
                glUniformMatrix4fv(glGetUniformLocation(program, "ModelView"), false, view);
                glUniformMatrix4fv(glGetUniformLocation(program, "Projection"), false, projection);
                glBindVertexArray(vao);
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
                attribute(0, positions, 3);
                attribute(1, uv, 2);
                glBindSampler(0, 0);
                glCullFace(GL_BACK);
                int matLoc = glGetUniformLocation(program, "Material"), indexLoc = glGetUniformLocation(program, "FirstIndex");
                int opacityLoc = glGetUniformLocation(program, "Opacity"), textureLoc = glGetUniformLocation(program, "Textured");
                for (int i = 0; i < meshCount; i++) {
                    int base = i * 20, mat = meshes.getInt(base);
                    if (meshes.get(base + 16) == 0) continue;
                    float opacity = alpha.resolve(mat, meshes.getFloat(base + 12));
                    if (opacity < 0.02f) continue;
                    set(GL_CULL_FACE, meshes.get(base + 17) == 0);
                    int tex = uv != 0 ? materials[mat].tex : 0;
                    glBindTexture(GL_TEXTURE_2D, tex);
                    glUniform1i(textureLoc, tex != 0 ? 1 : 0);
                    glUniform1f(opacityLoc, opacity);
                    glUniform1i(matLoc, mat);
                    int first = meshes.getInt(base + 4);
                    glUniform1i(indexLoc, first);
                    glDrawElements(GL_TRIANGLES, meshes.getInt(base + 8), indexType, (long) first * indexSize);
                }
                if (full) captured = true;
                if (request == null) return null;
                var id = stack.mallocInt(2);
                glReadPixels(full ? px : 0, full ? py : 0, 1, 1, GL_RG_INTEGER, GL_INT, id);
                if (id.get(0) < 0) return null;
                Vec3 position = null;
                if (request.withPosition) {
                    var depth = stack.mallocFloat(1);
                    glReadPixels(full ? px : 0, full ? py : 0, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
                    var eye = new Vector4f((px + 0.5f) * 2f / width - 1f, (py + 0.5f) * 2f / height - 1f,
                            depth.get(0) * 2f - 1f, 1f);
                    new Matrix4f().set(0, projection).invert().transform(eye);
                    if (Float.isFinite(eye.w) && Math.abs(eye.w) > 1e-6f) {
                        eye.div(eye.w);
                        var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
                        position = camera.getPosition().subtract(new Vec3(camera.getLeftVector()).scale(eye.x))
                                .add(new Vec3(camera.getUpVector()).scale(eye.y))
                                .subtract(new Vec3(camera.getLookVector()).scale(eye.z));
                    }
                }
                MorphSurface surface = null;
                if (request.morph) {
                    surface = MorphSurface.read(model, id.get(1), indexSize, positions, projection, view,
                            (px + 0.5f) * 2 / width - 1, (py + 0.5f) * 2 / height - 1, stack);
                }
                Vec3 rest = null;
                if (request.withPosition && surface != null && reference != 0) {
                    var p = surface.samplePosition(id.get(1), indexSize, reference);
                    if (p.isFinite()) rest = new Vec3(p);
                }
                Vec3 normal = null;
                if (position != null && surface != null && surface.normal() != null) {
                    var n = new Matrix4f().set(0, view).normal(new org.joml.Matrix3f()).transform(new org.joml.Vector3f(surface.normal()));
                    if (n.lengthSquared() > 1e-12f && n.isFinite()) {
                        n.normalize();
                        var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
                        // Same eye-to-world axes as the position above.
                        var world = new Vec3(camera.getLeftVector()).scale(-n.x).add(new Vec3(camera.getUpVector()).scale(n.y))
                                .subtract(new Vec3(camera.getLookVector()).scale(n.z));
                        normal = world.dot(camera.getPosition().subtract(position)) < 0 ? world.reverse() : world;
                    }
                }
                return new Hit(id.get(0), id.get(1), position, surface, rest, normal);
            } finally {
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
                glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
                glBindRenderbuffer(GL_RENDERBUFFER, renderbuffer);
                glBindVertexArray(oldVao);
                glBindBuffer(GL_ARRAY_BUFFER, array);
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pack);
                for (int i = 0; i < packParams.length; i++) glPixelStorei(packParams[i], packValues[i]);
                glViewport(viewport.get(0), viewport.get(1), width, height);
                glBindTexture(GL_TEXTURE_2D, texture);
                glBindSampler(0, sampler);
                glActiveTexture(active);
                glUseProgram(oldProgram);
                glColorMaski(0, mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
                glDepthMask(depthMask);
                glDepthFunc(depthFunc);
                set(GL_DEPTH_TEST, depthTest);
                glCullFace(cullMode);
                set(GL_CULL_FACE, cull);
                set(GL_STENCIL_TEST, stencil);
                set(GL_POLYGON_OFFSET_FILL, offset);
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);

            }
        }
    }

    private static void attribute(int location, int buffer, int components) {
        if (buffer == 0) return;
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glVertexAttribPointer(location, components, GL_FLOAT, false, 0, 0L);
        glEnableVertexAttribArray(location);
    }

    private static int sourceDepthFormat() {
        if (glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL_NONE) return 0;
        int depth = glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE);
        int type = glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE);
        boolean stencil = glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, GL_STENCIL_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE;
        int bits = stencil ? glGetFramebufferAttachmentParameteri(GL_READ_FRAMEBUFFER, GL_STENCIL_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE) : 0;
        return ToonMultisampleTarget.depthFormat(depth, type, stencil, bits);
    }

    private static final class PickBuffer {
        int framebuffer, ids, depthBuffer, width, height, depthFormat;

        void bind(int w, int h, int format) {
            if (framebuffer == 0) framebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            if (w == width && h == height && depthFormat == format) return;
            if (ids == 0) ids = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, ids);
            int unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RG32I, w, h, 0, GL_RG_INTEGER, GL_INT, 0L);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, ids, 0);
            if (depthBuffer == 0) depthBuffer = glGenRenderbuffers();
            glBindRenderbuffer(GL_RENDERBUFFER, depthBuffer);
            glRenderbufferStorage(GL_RENDERBUFFER, format, w, h);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depthBuffer);
            depthFormat = format;
            width = w;
            height = h;
        }

        void release() {
            glDeleteTextures(ids);
            glDeleteFramebuffers(framebuffer);
            glDeleteRenderbuffers(depthBuffer);
            framebuffer = ids = depthBuffer = width = height = depthFormat = 0;
        }
    }

    // Draw in the GUI, after any shader pack's post-processing. The ID image includes
    // all visible layers of the model, so covered triangles cannot outline through it.
    public static void drawOutline(Screen owner) {
        drawOutline(owner, 1.0f, 1.0f);
    }

    public static void drawOutline(Screen owner, float opacity, float radius) {
        if (!captured || owner != selectionOwner) return;
        captured = false;
        if (outlineProgram == 0) outlineProgram = ShaderCompiler.compileRenderProgram("""
                #version 330 core
                out vec2 coord;
                void main() {
                    coord = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    gl_Position = vec4(coord * 2.0 - 1.0, 0.0, 1.0);
                }
                """, """
                #version 330 core
                in vec2 coord;
                out vec4 color;
                uniform isampler2D Ids;
                uniform isamplerBuffer Mask;
                uniform int Material, Morph, Radius;
                uniform float Opacity;
                bool selected(ivec2 p) {
                    if (any(lessThan(p,ivec2(0))) || any(greaterThanEqual(p,textureSize(Ids,0)))) return false;
                    ivec2 hit = texelFetch(Ids,p,0).rg;
                    if (hit.x < 0) return false;
                    if (Morph < 0) return hit.x == Material;
                    int tri = hit.y / 3;
                    return tri >= 0 && tri < textureSize(Mask) && texelFetch(Mask,tri).r != 0;
                }
                void main() {
                    ivec2 p = ivec2(coord * textureSize(Ids,0));
                    if (!selected(p)) discard;
                    ivec2 d = ivec2(Radius,0);
                    if (selected(p+d) && selected(p-d) && selected(p+d.yx) && selected(p-d.yx)) discard;
                    color = vec4(0.18,0.62,1.0,Opacity);
                }
                """, "Model selection outline");
        if (outlineProgram == 0) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE), oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        boolean depth = glIsEnabled(GL_DEPTH_TEST), cull = glIsEnabled(GL_CULL_FACE);
        boolean blend = glIsEnabled(GL_BLEND);
        int srcRgb = glGetInteger(GL_BLEND_SRC_RGB), dstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA), dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
        int equationRgb = glGetInteger(GL_BLEND_EQUATION_RGB), equationAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        glActiveTexture(GL_TEXTURE0);
        int oldIds = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
        glActiveTexture(GL_TEXTURE1);
        int oldMask = glGetInteger(GL_TEXTURE_BINDING_BUFFER);
        try {
            if (pendingMask != null) {
                if (maskBuffer == 0) maskBuffer = glGenBuffers();
                if (maskTexture == 0) maskTexture = glGenTextures();
                int previous = glGetInteger(GL_TEXTURE_BUFFER);
                glBindBuffer(GL_TEXTURE_BUFFER, maskBuffer);
                glBufferData(GL_TEXTURE_BUFFER, pendingMask.length == 0 ? new int[1] : pendingMask, GL_STATIC_DRAW);
                glBindTexture(GL_TEXTURE_BUFFER, maskTexture);
                glTexBuffer(GL_TEXTURE_BUFFER, GL_R32I, maskBuffer);
                glBindBuffer(GL_TEXTURE_BUFFER, previous);
                pendingMask = null;
            }
            glBindTexture(GL_TEXTURE_BUFFER, maskTexture);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, OUTLINE.ids);
            glBindSampler(0,0);
            glUseProgram(outlineProgram);
            glUniform1i(glGetUniformLocation(outlineProgram,"Ids"),0);
            glUniform1i(glGetUniformLocation(outlineProgram,"Mask"),1);
            glUniform1i(glGetUniformLocation(outlineProgram,"Morph"),emptyMorphMask && selectedMaterial >= 0 ? -1 : selectedMorph);
            glUniform1i(glGetUniformLocation(outlineProgram,"Material"),selectedMaterial);
            glUniform1i(glGetUniformLocation(outlineProgram,"Radius"),Math.max(1, Math.round(radius * OUTLINE.width / owner.width)));
            glUniform1f(glGetUniformLocation(outlineProgram,"Opacity"),opacity);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            glEnable(GL_BLEND);
            glBlendEquation(GL_FUNC_ADD);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glBindVertexArray(vao);
            glDrawArrays(GL_TRIANGLES,0,3);
        } finally {
            glBindVertexArray(oldVao);
            set(GL_DEPTH_TEST,depth);
            set(GL_CULL_FACE,cull);
            glBlendEquationSeparate(equationRgb, equationAlpha);
            glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            set(GL_BLEND, blend);
            glUseProgram(oldProgram);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_BUFFER,oldMask);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D,oldIds);
            glBindSampler(0,sampler);
            glActiveTexture(active);
        }
    }

    private static void releaseImages() {
        PIXEL.release();
        OUTLINE.release();
        glDeleteTextures(maskTexture);
        glDeleteBuffers(maskBuffer);
        glDeleteVertexArrays(vao);
        maskTexture = maskBuffer = vao = 0;
    }

    private static void set(int cap, boolean enabled) {
        if (enabled) glEnable(cap);
        else glDisable(cap);
    }

    public static void clear() {
        if (program != 0) glDeleteProgram(program);
        if (outlineProgram != 0) glDeleteProgram(outlineProgram);
        outlineProgram = 0;
        releaseImages();
        selectionOwner = null;
        pendingMask = null;
        captured = false;
        program = 0;
        pending = null;
        closestMorph = null;
        external = null;
        closestExternal = null;
        unavailable = false;
    }

    private ModelPartPicker() {}
}
