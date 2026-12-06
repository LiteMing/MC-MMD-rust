package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceOverlayApi;
import java.util.List;
import static org.lwjgl.opengl.GL33C.*;

/** One binding per shader program. The shared Iris program must also see count zero on an unmarked draw. */
final class SurfaceOverlayUniforms {
    private final int count;
    private final int[] center = new int[SurfaceOverlayApi.LIMIT], shape = new int[SurfaceOverlayApi.LIMIT],
            paint = new int[SurfaceOverlayApi.LIMIT];
    private List<SurfaceOverlayApi.Patch> patches = List.of();
    private String model;
    private long tick;
    private int previousCount = -1;

    SurfaceOverlayUniforms(int program) {
        count = glGetUniformLocation(program,"mmdPatchCount");
        for (int i=0; i<center.length; i++) {
            center[i] = glGetUniformLocation(program,"mmdPatchCenter["+i+"]");
            shape[i] = glGetUniformLocation(program,"mmdPatchShape["+i+"]");
            paint[i] = glGetUniformLocation(program,"mmdPatchPaint["+i+"]");
        }
    }

    void select(List<SurfaceOverlayApi.Patch> patches, String model, long tick) {
        this.patches = patches;
        this.model = model;
        this.tick = tick;
    }

    void bind(String material) {
        int n = 0;
        for (var p : patches) {
            if (!p.model().equals(model) || !p.material().equals(material)) continue;
            float opacity = p.strength(tick);
            if (opacity <= 0) continue;
            glUniform4f(center[n],p.x(),p.y(),p.z(),opacity);
            glUniform4f(shape[n],1/p.rx(),1/p.ry(),1/p.rz(),p.grain());
            glUniform4f(paint[n],((p.rgb() >> 16) & 255)/255f,((p.rgb() >> 8) & 255)/255f,
                    (p.rgb() & 255)/255f,(p.seed() & 1023));
            n++;
        }
        if (n != previousCount) {
            glUniform1i(count,n);
            previousCount = n;
        }
    }
}
