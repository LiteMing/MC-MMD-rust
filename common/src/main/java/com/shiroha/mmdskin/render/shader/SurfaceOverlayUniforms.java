package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceOverlayApi;
import com.shiroha.mmdskin.api.SurfaceWeatherMaskApi;
import java.util.List;
import static org.lwjgl.opengl.GL33C.*;

/** One binding per shader program. The shared Iris program must also see count zero on an unmarked draw. */
final class SurfaceOverlayUniforms {
    private final int count;
    private final int[] center = new int[SurfaceOverlayApi.LIMIT], shape = new int[SurfaceOverlayApi.LIMIT],
            paint = new int[SurfaceOverlayApi.LIMIT], detail = new int[SurfaceOverlayApi.LIMIT];
    private List<SurfaceOverlayApi.Patch> patches = List.of();
    private final int strokeCount;
    private final int[] starts = new int[SurfaceWeatherMaskApi.LIMIT];
    private final int[] ends = new int[SurfaceWeatherMaskApi.LIMIT];
    private final int[] channels = new int[SurfaceWeatherMaskApi.LIMIT];
    private SurfaceWeatherMaskApi.Surface weather;
    private int previousStrokes = -1;
    private String model;
    private long tick;
    private int previousCount = -1;

    SurfaceOverlayUniforms(int program) {
        strokeCount = glGetUniformLocation(program, "mmdStrokeCount");
        for (int i = 0; i < starts.length; i++) {
            starts[i] = glGetUniformLocation(program,"mmdStrokeStart["+i+"]");
            ends[i] = glGetUniformLocation(program,"mmdStrokeEnd["+i+"]");
            channels[i] = glGetUniformLocation(program,"mmdStrokeChannels["+i+"]");
        }
        count = glGetUniformLocation(program,"mmdPatchCount");
        for (int i=0; i<center.length; i++) {
            center[i] = glGetUniformLocation(program,"mmdPatchCenter["+i+"]");
            shape[i] = glGetUniformLocation(program,"mmdPatchShape["+i+"]");
            paint[i] = glGetUniformLocation(program,"mmdPatchPaint["+i+"]");
            detail[i] = glGetUniformLocation(program,"mmdPatchDetail["+i+"]");
        }
    }

    void select(List<SurfaceOverlayApi.Patch> patches, SurfaceWeatherMaskApi.Surface weather, String model, long tick) {
        this.weather = weather;
        this.patches = patches;
        this.model = model;
        this.tick = tick;
    }

    void bind(String material, int materialIndex) {
        int n = 0;
        for (var p : patches) {
            if (!p.model().equals(model) || !p.material().equals(material)) continue;
            float opacity = p.strength(tick);
            if (opacity <= 0) continue;
            glUniform4f(center[n],p.x(),p.y(),p.z(),opacity);
            glUniform4f(shape[n],1/p.rx(),1/p.ry(),1/p.rz(),p.grain());
            glUniform4f(paint[n],((p.rgb() >> 16) & 255)/255f,((p.rgb() >> 8) & 255)/255f,
                    (p.rgb() & 255)/255f,(p.seed() & 1023));
            glUniform4f(detail[n],p.normalStrength(),p.solidColor() ? 1f : 0f,p.style(),p.jagged());
            n++;
        }
        bindWeather(materialIndex);
        if (n != previousCount) {
            glUniform1i(count,n);
            previousCount = n;
        }
    }

    private void bindWeather(int material) {
        int n = 0;
        if (weather != null) for (var s : weather.segments()) {
            if (s.material != material) continue;
            float rain = weather.rainStrength(s);
            float snow = weather.snowStrength(s);
            if (rain <= 0 && snow <= 0) continue;
            var b = s.end();
            glUniform4f(starts[n], (float)s.a.x, (float)s.a.y, (float)s.a.z, s.radius);
            glUniform3f(ends[n], (float)b.x, (float)b.y, (float)b.z);
            glUniform4f(channels[n], s.detail*rain, s.film*rain, s.snow*snow, s.tipRidge()*rain);
            n++;
        }
        if (n != previousStrokes) {
            glUniform1i(strokeCount, n);
            previousStrokes = n;
        }
    }
}
