package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import java.util.List;
import java.util.function.ObjIntConsumer;
import static org.lwjgl.opengl.GL33C.*;

/** Binds per-material cutouts for one program. Both packed integers are exactly representable as floats. */
final class SurfaceCutoutUniforms {
    private final int count;
    private final int[] centers = new int[SurfaceCutoutApi.LIMIT];
    private final int[] shapes = new int[SurfaceCutoutApi.LIMIT];
    private final int[] edges = new int[SurfaceCutoutApi.LIMIT];
    private List<SurfaceCutoutApi.Patch> patches = List.of();
    private String model;
    private int previousCount = -1;

    SurfaceCutoutUniforms(int program) {
        count = glGetUniformLocation(program, "mmdCutoutCount");
        for (int i = 0; i < centers.length; i++) {
            centers[i] = glGetUniformLocation(program, "mmdCutoutCenter[" + i + "]");
            shapes[i] = glGetUniformLocation(program, "mmdCutoutShape[" + i + "]");
            edges[i] = glGetUniformLocation(program, "mmdCutoutEdge[" + i + "]");
        }
    }

    void select(List<SurfaceCutoutApi.Patch> patches, String model) {
        this.patches = patches;
        this.model = model;
    }

    void bind(String material) {
        bind(material, null);
    }

    void bind(String material, ObjIntConsumer<SurfaceCutoutApi.Patch> onBind) {
        if (count < 0) return;
        int n = 0;
        for (var patch : patches) {
            if (!patch.matches(model, material)) continue;
            glUniform4f(centers[n], patch.x(), patch.y(), patch.z(), patch.strength());
            int seed = (patch.seed() ^ patch.seed() >>> 12 ^ patch.seed() >>> 24) & 4095;
            int jagged = Math.round(patch.jagged() * 4095);
            glUniform4f(shapes[n], 1f / patch.rx(), 1f / patch.ry(), 1f / patch.rz(), seed * 4096 + jagged);
            glUniform2f(edges[n], patch.edgeRgb(), patch.edgeWidth());
            if (onBind != null) onBind.accept(patch, n);
            n++;
        }
        setCount(n);
    }

    void clear() {
        setCount(0);
        patches = List.of();
        model = null;
    }

    private void setCount(int value) {
        if (count >= 0 && value != previousCount) {
            glUniform1i(count, value);
            previousCount = value;
        }
    }
}
