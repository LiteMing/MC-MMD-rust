package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

public final class ThirdPersonCamera {
    public record Settings(float distance, float yaw, float pitch) {
        public Settings {
            distance = finite(distance, 1f, 12f, 4f);
            yaw = finite(yaw, -180f, 180f, 0f);
            pitch = finite(pitch, -45f, 45f, 0f);
        }

        private static float finite(float value, float min, float max, float fallback) {
            return Float.isFinite(value) ? Mth.clamp(value, min, max) : fallback;
        }
    }

    private static final Settings VANILLA = new Settings(4f, 0f, 0f);
    private static Settings preview;

    private ThirdPersonCamera() {}

    public static void setPreview(Settings settings) {
        preview = settings;
    }

    public static Settings resolve(Entity entity) {
        Settings settings = preview != null ? preview : ConfigManager.getThirdPersonCameraSettings();
        if (settings.equals(VANILLA)) return null;

        Minecraft client = Minecraft.getInstance();
        if (client.player == null || entity != client.player || client.player.isSleeping()
                || FirstPersonManager.vrRuntime().isLocalPlayerInVr() || MMDCameraController.getInstance().isActive()
                || !MmdSkinRendererPlayerHelper.isUsingMmdModel(client.player)) return null;
        return settings;
    }
}
