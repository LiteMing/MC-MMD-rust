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
    private final int waterCount;
    private final int[] waterStarts = new int[SurfaceWeatherMaskApi.WATER_LIMIT];
    private final int[] waterEnds = new int[SurfaceWeatherMaskApi.WATER_LIMIT];
    private SurfaceWeatherMaskApi.Water water;
    private int previousWater = -1;

    SurfaceWeatherMaskUniforms(int program) {
        strokeCount = glGetUniformLocation(program, "mmdStrokeCount");
        for (int i = 0; i < starts.length; i++) {
            starts[i] = glGetUniformLocation(program, "mmdStrokeStart[" + i + "]");
            ends[i] = glGetUniformLocation(program, "mmdStrokeEnd[" + i + "]");
            channels[i] = glGetUniformLocation(program, "mmdStrokeChannels[" + i + "]");
        }
        waterCount = glGetUniformLocation(program, "mmdWaterCount");
        for (int i = 0; i < waterStarts.length; i++) {
            waterStarts[i] = glGetUniformLocation(program, "mmdWaterStart[" + i + "]");
            waterEnds[i] = glGetUniformLocation(program, "mmdWaterEnd[" + i + "]");
        }
    }

    void select(SurfaceWeatherMaskApi.Surface weather) { this.weather = weather; }

    /** Doused water of the drawn model; null when dry. */
    void selectWater(SurfaceWeatherMaskApi.Water water) { this.water = water; }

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
        int w = 0;
        if (water != null && waterCount >= 0) for (var puddle : water.puddles()) {
            if (puddle.material != material || w >= waterStarts.length) continue;
            float amount = water.amount(puddle);
            if (amount <= 0) continue;
            var end = puddle.end();
            glUniform4f(waterStarts[w], (float) puddle.a.x, (float) puddle.a.y, (float) puddle.a.z, puddle.radius);
            glUniform4f(waterEnds[w], (float) end.x, (float) end.y, (float) end.z, amount);
            w++;
        }
        if (waterCount >= 0 && w != previousWater) { glUniform1i(waterCount, w); previousWater = w; }
    }
}
