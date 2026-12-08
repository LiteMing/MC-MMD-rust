package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceWeatherMaskApi;
import static org.lwjgl.opengl.GL33C.*;

/** Rest-space precipitation stroke uniforms shared by the two material backends. */
final class SurfaceWeatherMaskUniforms {
    private final int strokeCount;
    private final int[] starts = new int[SurfaceWeatherMaskApi.LIMIT];
    private final int[] ends = new int[SurfaceWeatherMaskApi.LIMIT];
    private final int[] channels = new int[SurfaceWeatherMaskApi.LIMIT];
    private SurfaceWeatherMaskApi.Surface weather;
    private int previousStrokes = -1;

    SurfaceWeatherMaskUniforms(int program) {
        strokeCount = glGetUniformLocation(program, "mmdStrokeCount");
        for (int i = 0; i < starts.length; i++) {
            starts[i] = glGetUniformLocation(program, "mmdStrokeStart[" + i + "]");
            ends[i] = glGetUniformLocation(program, "mmdStrokeEnd[" + i + "]");
            channels[i] = glGetUniformLocation(program, "mmdStrokeChannels[" + i + "]");
        }
    }

    void select(SurfaceWeatherMaskApi.Surface weather) { this.weather = weather; }

    void bind(int material) {
        int n = 0;
        if (weather != null) for (var stroke : weather.segments()) {
            if (stroke.material != material) continue;
            float rain = weather.rainStrength(stroke), snow = weather.snowStrength(stroke);
            if (rain <= 0 && snow <= 0) continue;
            var end = stroke.end();
            glUniform4f(starts[n], (float) stroke.a.x, (float) stroke.a.y, (float) stroke.a.z, stroke.radius);
            glUniform3f(ends[n], (float) end.x, (float) end.y, (float) end.z);
            glUniform4f(channels[n], stroke.detail * rain, stroke.film * rain,
                    stroke.snow * snow, stroke.tipRidge() * rain);
            n++;
        }
        if (n != previousStrokes) { glUniform1i(strokeCount, n); previousStrokes = n; }
    }
}
