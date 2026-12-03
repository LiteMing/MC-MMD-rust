package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.joml.Vector3f;

public final class ModelClay {
    private ModelClay() {}

    public static void apply(long handle, List<ClayStroke> strokes) {
        if (handle == 0) return;
        Map<String, Vector3f> offsets = new LinkedHashMap<>();
        for (ClayStroke stroke : strokes) {
            offsets.computeIfAbsent(stroke.bone(), ignored -> new Vector3f())
                    .add(stroke.x() * stroke.strength(), stroke.y() * stroke.strength(), stroke.z() * stroke.strength());
        }
        String[] names = offsets.keySet().toArray(String[]::new);
        float[] values = new float[names.length * 3];
        for (int i = 0; i < names.length; i++) {
            Vector3f offset = offsets.get(names[i]);
            values[i * 3] = offset.x;
            values[i * 3 + 1] = offset.y;
            values[i * 3 + 2] = offset.z;
        }
        NativeFunc.GetInst().SetModelClay(handle, names, values);
    }
}
