package com.shiroha.mmdskin.render.pipeline;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LightLayer;

/** 光照计算工具类。 */
public final class LightingHelper {

    private static final int LIGHT_SCALE = 16;

    private LightingHelper() {}

    public record LightData(int blockLight, int skyLight, float skyDarken, float intensity, float statusLight, boolean glowing) {
        public int fallbackBlockLight() {
            return Math.max(blockLight, Math.round(15.0f * statusLight));
        }
    }

    private static final LightData DEFAULT_LIGHT = new LightData(0, 15, 0, 1.0f, 0.0f, false);

    public static LightData sampleLight(Entity entity, Minecraft mc, int packedLight, boolean worldScene) {
        if (mc.level == null) return DEFAULT_LIGHT;
        mc.level.updateSkyBrightness();
        int blockLight, skyLight;
        if (entity == null) {
            blockLight = net.minecraft.client.renderer.LightTexture.block(packedLight);
            skyLight = net.minecraft.client.renderer.LightTexture.sky(packedLight);
        } else {
            int eyeHeight = (int) (entity.getEyeY() - entity.getBlockY());
            var position = entity.blockPosition().above(eyeHeight);
            blockLight = entity.level().getBrightness(LightLayer.BLOCK, position);
            skyLight = entity.level().getBrightness(LightLayer.SKY, position);
        }
        float skyDarken = mc.level.getSkyDarken();

        float blockLightFactor = blockLight / 15.0f;
        float skyLightFactor = (skyLight / 15.0f) * ((15.0f - skyDarken) / 15.0f);
        float lightIntensity = Math.max(blockLightFactor, skyLightFactor);

        float nightVision = worldScene && mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION)
                ? GameRenderer.getNightVisionScale(mc.player, mc.getFrameTime()) : 0.0f;
        boolean glowing = worldScene && entity != null && mc.shouldEntityAppearGlowing(entity);
        float statusLight = glowing ? 1.0f : nightVision * (1.0f - lightIntensity);
        float intensity = glowing ? 1.0f : Mth.lerp(nightVision, 0.1f + lightIntensity * 0.9f, 1.0f);
        return new LightData(blockLight, skyLight, skyDarken, intensity, statusLight, glowing);
    }

    public static int computeBlockBrightness(int blockLight) {
        return LIGHT_SCALE * blockLight;
    }

    /** Ambient floor and response used for ordinary cloth in the MMD Toon body shader. */
    public static float toonBodyLight(float intensity) {
        return (float) (0.22 + 0.78 * Math.pow(Mth.clamp(intensity, 0, 1), 0.72));
    }

    public static int packedLightAt(net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.phys.Vec3 position) {
        var block = net.minecraft.core.BlockPos.containing(position);
        return net.minecraft.client.renderer.LightTexture.pack(level.getBrightness(LightLayer.BLOCK, block),
                level.getBrightness(LightLayer.SKY, block));
    }

    public static int computeSkyBrightness(int skyLight, float skyDarken, boolean irisActive) {
        if (irisActive) {
            return LIGHT_SCALE * skyLight;
        }
        return Math.round((15.0f - skyDarken) * (skyLight / 15.0f) * LIGHT_SCALE);
    }
}
