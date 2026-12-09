package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper.AlphaResolver;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.world.entity.Entity;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;

import static org.lwjgl.opengl.GL33C.*;

/** Captures the current skinned silhouette when vanilla selects the entity for outlining. */
public final class EntityOutlineMask {
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec3 position;
            layout(location=1) in vec2 uv;
            layout(location=2) in vec3 rest;
            uniform mat4 view, projection;
            out vec2 texCoord;
            out vec3 restAnchor;
            void main() {
                gl_Position = projection * view * vec4(position, 1.0);
                texCoord = uv;
                restAnchor = rest;
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            #define MMD_CUTOUT_GRID
            in vec2 texCoord;
            in vec3 restAnchor;
            uniform sampler2D diffuse;
            uniform bool textured;
            uniform float opacity;
            uniform vec3 teamColor;
            out vec4 color;
            /* MMD_SURFACE_NOISE */
            /* MMD_SURFACE_CUTOUT */
            void main() {
                if (textured && texture(diffuse, texCoord).a * opacity < 0.001) discard;
                vec3 tint = teamColor;
                if (mmdSurfaceCutout(restAnchor, tint)) discard;
                color = vec4(teamColor, 1.0);
            }
            """;

    private static int program, vao;
    private static Entity outlinedEntity;
    private static SurfaceCutoutUniforms cutouts;
    private static int viewLocation, projectionLocation, colorLocation, texturedLocation, opacityLocation;

    private EntityOutlineMask() {}

    public static Entity enterEntity(Entity entity, MultiBufferSource buffers) {
        Entity previous = outlinedEntity;
        outlinedEntity = buffers instanceof OutlineBufferSource ? entity : null;
        return previous;
    }

    public static void leaveEntity(Entity previous) {
        outlinedEntity = previous;
    }

    public static boolean available(Entity entity, RenderScene scene) {
        return entity != null && entity == outlinedEntity && scene != null && scene.isWorldScene()
                && !scene.isFirstPerson() && !IrisCompat.isRenderingShadows();
    }

    public static void draw(Entity entity, String model, int positions, int reference, int uv, int indices, int indexSize, int indexType,
                            ModelMaterial[] materials, ByteBuffer meshes, int count, AlphaResolver alpha,
                            FloatBuffer view, FloatBuffer projection) {
        RenderTarget target = Minecraft.getInstance().levelRenderer.entityTarget();
        if (target == null) return;
        boolean smooth = EntityOutlineComposite.prepare(target.viewWidth, target.viewHeight);
        drawMask(smooth ? EntityOutlineComposite.framebuffer() : target.frameBufferId,
                smooth ? EntityOutlineComposite.width() : target.viewWidth,
                smooth ? EntityOutlineComposite.height() : target.viewHeight, entity.getTeamColor(),
                positions, reference, uv, indices, indexSize, indexType, materials, meshes, count, alpha, view, projection,
                reference == 0 ? List.of() : SurfaceCutoutApi.forDraw(entity), model, reference == 0 ? null : entity);
    }

    private static void drawMask(int framebuffer, int width, int height, int rgb, int positions, int reference, int uv,
                         int indices, int indexSize, int indexType, ModelMaterial[] materials, ByteBuffer meshes,
                         int count, AlphaResolver alpha, FloatBuffer view, FloatBuffer projection,
                         List<SurfaceCutoutApi.Patch> patches, String model, Entity entity) {
        if (program == 0) {
            program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "PMX entity outline");
            if (program == 0) {
                program = -1;
                return;
            }
            vao = glGenVertexArrays();
            cutouts = new SurfaceCutoutUniforms(program, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
            viewLocation = glGetUniformLocation(program, "view");
            projectionLocation = glGetUniformLocation(program, "projection");
            colorLocation = glGetUniformLocation(program, "teamColor");
            texturedLocation = glGetUniformLocation(program, "textured");
            opacityLocation = glGetUniformLocation(program, "opacity");
        }
        if (program < 0) return;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            var mask = stack.malloc(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
            int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
            int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int array = glGetInteger(GL_ARRAY_BUFFER_BINDING);
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            int cullMode = glGetInteger(GL_CULL_FACE_MODE);
            boolean depth = glIsEnabled(GL_DEPTH_TEST), cull = glIsEnabled(GL_CULL_FACE);
            boolean stencil = glIsEnabled(GL_STENCIL_TEST);
            boolean blend = glIsEnabledi(GL_BLEND, 0), scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
            glActiveTexture(GL_TEXTURE0);
            int texture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
            try {
                // Vanilla clears this target once per world frame. All highlighted entities share it.
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                glDisable(GL_DEPTH_TEST);
                glDisable(GL_STENCIL_TEST);
                glDisablei(GL_BLEND, 0);
                glDisablei(GL_SCISSOR_TEST, 0);
                glColorMaski(0, true, true, true, true);
                glCullFace(GL_BACK);
                glUseProgram(program);
                glUniformMatrix4fv(viewLocation, false, view);
                glUniformMatrix4fv(projectionLocation, false, projection);
                glUniform3f(colorLocation, (rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f);
                glBindVertexArray(vao);
                attribute(0, positions, 3);
                attribute(1, uv, 2);
                attribute(2, reference, 3);
                cutouts.select(entity, patches, model);
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
                glBindSampler(0, 0);
                for (int i = 0; i < count; i++) {
                    int base = i * 20;
                    if (meshes.get(base + 16) == 0) continue;
                    int material = meshes.getInt(base);
                    float opacity = alpha.resolve(material, meshes.getFloat(base + 12));
                    if (opacity < 0.001f) continue;
                    setEnabled(GL_CULL_FACE, meshes.get(base + 17) == 0);
                    int diffuse = uv != 0 ? materials[material].tex : 0;
                    glBindTexture(GL_TEXTURE_2D, diffuse);
                    glUniform1i(texturedLocation, diffuse != 0 ? 1 : 0);
                    glUniform1f(opacityLocation, opacity);
                    cutouts.bind(materials[material].name);
                    glDrawElements(GL_TRIANGLES, meshes.getInt(base + 8), indexType,
                            (long) meshes.getInt(base + 4) * indexSize);
                }
            } finally {
                cutouts.clear();
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glUseProgram(previousProgram);
                glBindVertexArray(previousVao);
                glBindBuffer(GL_ARRAY_BUFFER, array);
                glBindTexture(GL_TEXTURE_2D, texture);
                glBindSampler(0, sampler);
                glActiveTexture(active);
                glColorMaski(0, mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
                if (blend) glEnablei(GL_BLEND, 0);
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
                setEnabled(GL_STENCIL_TEST, stencil);
                setEnabled(GL_DEPTH_TEST, depth);
                glCullFace(cullMode);
                setEnabled(GL_CULL_FACE, cull);
            }
        }
    }

    private static void attribute(int location, int buffer, int size) {
        if (buffer == 0) {
            glDisableVertexAttribArray(location);
            return;
        }
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glVertexAttribPointer(location, size, GL_FLOAT, false, 0, 0L);
        glEnableVertexAttribArray(location);
    }

    private static void setEnabled(int capability, boolean enabled) {
        if (enabled) glEnable(capability);
        else glDisable(capability);
    }

    public static void clear() {
        EntityOutlineComposite.clear();
        if (program > 0) glDeleteProgram(program);
        if (vao != 0) glDeleteVertexArrays(vao);
        program = vao = 0;
        cutouts = null;
    }
}
