package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.entity.Entity;
import static org.lwjgl.opengl.GL33C.*;

/** Binds rest anchors and cutouts to the shader pack's entity shadow pass. */
public final class IrisShadowCutouts {
    private static final Map<ShaderInstance, IrisShadowCutouts> PROGRAMS = new WeakHashMap<>();
    private final SurfaceCutoutUniforms cutouts;
    private final int anchor;

    private IrisShadowCutouts(ShaderInstance shader) {
        anchor = glGetAttribLocation(shader.getId(), "mmdShadowReference");
        cutouts = anchor < 0 ? null : new SurfaceCutoutUniforms(shader.getId());
    }

    public static IrisShadowCutouts begin(ShaderInstance shader, Entity entity, String model, int reference) {
        if (reference == 0 || shader == null || !IrisCompat.isRenderingShadows()) return null;
        var patches = SurfaceCutoutApi.forDraw(entity);
        if (patches.stream().noneMatch(patch -> patch.model().equals(model))) return null;
        var binding = PROGRAMS.computeIfAbsent(shader, IrisShadowCutouts::new);
        if (binding.cutouts == null) return null;
        int previous = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        glBindBuffer(GL_ARRAY_BUFFER, reference);
        glVertexAttribPointer(binding.anchor, 3, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(binding.anchor);
        glBindBuffer(GL_ARRAY_BUFFER, previous);
        binding.cutouts.select(patches, model);
        return binding;
    }

    public void bind(String material) {
        cutouts.bind(material);
    }

    public void end() {
        cutouts.clear();
        glDisableVertexAttribArray(anchor);
    }

    static void clearPrograms() {
        PROGRAMS.clear();
    }
}
