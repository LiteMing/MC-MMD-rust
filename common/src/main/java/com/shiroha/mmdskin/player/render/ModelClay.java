package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigData.ArrangementAnchor;
import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import java.io.IOException;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;

public final class ModelClay {
    private ModelClay() {}

    public static boolean save(String modelId, List<ClayStroke> strokes) {
        try {
            ModelConfigManager.saveClayStrokes(modelId, strokes);
        } catch (IOException error) {
            LogManager.getLogger().warn("Could not save model arrangements for {}", modelId, error);
            Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("gui.mmdskin.clay.save_failed"), false);
            return false;
        }
        for (var loaded : ClientRenderRuntime.get().modelDiagnostics().loadedModels()) {
            if (modelId.equals(loaded.modelName())) apply(loaded.modelInstance().getModelHandle(), strokes);
        }
        return true;
    }

    public static ArrangementAnchor capture(long handle, String bone) {
        float[] pose = new float[7];
        if (handle == 0 || !NativeFunc.GetInst().GetModelArrangementAnchor(handle, bone, pose)) return null;
        return new ArrangementAnchor(pose[0], pose[1], pose[2], pose[3], pose[4], pose[5], pose[6]);
    }

    public static void apply(long handle, List<ClayStroke> strokes) {
        if (handle == 0) return;
        var active = strokes.stream().filter(stroke -> stroke.strength() > 0).toList();
        String[] names = new String[active.size()];
        int[] flags = new int[active.size()];
        float[] values = new float[active.size() * 15];
        for (int i = 0; i < active.size(); i++) {
            ClayStroke stroke = active.get(i);
            names[i] = stroke.bone();
            flags[i] = stroke.flags();
            int at = i * 15;
            values[at] = stroke.x() * stroke.strength();
            values[at + 1] = stroke.y() * stroke.strength();
            values[at + 2] = stroke.z() * stroke.strength();
            var brush = stroke.brush();
            if (brush != null) {
                values[at + 10] = brush.patchRadius();
                values[at + 11] = brush.sphereRadius();
                values[at + 12] = brush.hitX();
                values[at + 13] = brush.hitY();
                values[at + 14] = brush.hitZ();
            }
            ArrangementAnchor anchor = stroke.anchor();
            if (anchor != null) {
                values[at + 3] = anchor.px();
                values[at + 4] = anchor.py();
                values[at + 5] = anchor.pz();
                values[at + 6] = anchor.qx();
                values[at + 7] = anchor.qy();
                values[at + 8] = anchor.qz();
                values[at + 9] = anchor.qw();
            }
        }
        NativeFunc.GetInst().SetModelArrangements(handle, names, values, flags);
    }
}
