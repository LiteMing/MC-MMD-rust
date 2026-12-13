/** 负责 Fabric 侧模块配置界面。 */
package com.shiroha.mmdskin.fabric.config;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.config.BreastPhysicsMode;
import com.shiroha.mmdskin.config.IToonConfig;
import com.shiroha.mmdskin.config.FirstPersonCameraMode;
import com.shiroha.mmdskin.config.ToonStyle;
import com.shiroha.mmdskin.config.WorldClothCollisionMode;
import com.shiroha.mmdskin.config.PhysicsConfigSnapshot;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.entity.MobReplacementTargets;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Fabric 模组设置界面。 */
public class ModConfigScreen {

    public static Screen create(Screen parent) {
        return createSettingsScreen(parent);
    }

    static Screen createSettingsScreen(Screen parent) {
        ConfigData data = MmdSkinConfig.getData();

        ConfigBuilder builder = ConfigBuilder.create()
            .setParentScreen(parent)
            .setTitle(Component.translatable("gui.mmdskin.mod_settings.title"));

        ConfigEntryBuilder entryBuilder = builder.entryBuilder();

        ConfigCategory renderCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.render"));

        renderCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.render_own_player_mmd"),
                data.renderOwnPlayerMmdEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.render_own_player_mmd.tooltip"))
            .setSaveConsumer(value -> data.renderOwnPlayerMmdEnabled = value)
            .build());

        renderCategory.addEntry(entryBuilder
            .startBooleanToggle(Component.translatable("gui.mmdskin.mod_settings.hide_own_model_when_touching_others"),
                data.hideOwnModelWhenTouchingOthers)
            .setDefaultValue(true)
            .setSaveConsumer(value -> data.hideOwnModelWhenTouchingOthers = value)
            .build());

        renderCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.render_other_players_mmd"),
                data.renderOtherPlayersMmdEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.render_other_players_mmd.tooltip"))
            .setSaveConsumer(value -> data.renderOtherPlayersMmdEnabled = value)
            .build());

        renderCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.first_person_model"),
                data.firstPersonModelEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.first_person_model.tooltip"))
            .setSaveConsumer(value -> data.firstPersonModelEnabled = value)
            .build());

        renderCategory.addEntry(entryBuilder
            .startEnumSelector(
                Component.translatable("gui.mmdskin.mod_settings.first_person_camera_mode"),
                FirstPersonCameraMode.class,
                FirstPersonCameraMode.fromName(data.firstPersonCameraMode))
            .setDefaultValue(FirstPersonCameraMode.MODEL_CAMERA)
            .setEnumNameProvider(value -> Component.translatable(((FirstPersonCameraMode) value).translationKey()))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.first_person_camera_mode.tooltip"))
            .setSaveConsumer(value -> data.firstPersonCameraMode = value.name())
            .build());

        renderCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.first_person_camera_forward_offset"),
                Math.round(data.firstPersonCameraForwardOffset * 1000.0F),
                -100, 500)
            .setDefaultValue(0)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.first_person_camera_forward_offset.tooltip"))
            .setTextGetter(value -> Component.literal(String.format("%.3f", value.intValue() / 1000.0F)))
            .setSaveConsumer(value -> data.firstPersonCameraForwardOffset = value.intValue() / 1000.0F)
            .build());

        renderCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.first_person_camera_vertical_offset"),
                Math.round(data.firstPersonCameraVerticalOffset * 1000.0F),
                -500, 500)
            .setDefaultValue(0)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.first_person_camera_vertical_offset.tooltip"))
            .setTextGetter(value -> Component.literal(String.format("%.3f", value.intValue() / 1000.0F)))
            .setSaveConsumer(value -> data.firstPersonCameraVerticalOffset = value.intValue() / 1000.0F)
            .build());

        ConfigCategory performanceCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.performance"));

        performanceCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.model_pool_max"),
                data.modelPoolMaxCount, 5, 100)
            .setDefaultValue(20)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.model_pool_max.tooltip"))
            .setSaveConsumer(value -> data.modelPoolMaxCount = value)
            .build());

        performanceCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.gpu_skinning"),
                data.gpuSkinningEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.gpu_skinning.tooltip"))
            .setSaveConsumer(value -> data.gpuSkinningEnabled = value)
            .build());

        performanceCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.texture_cache_budget"),
                data.textureCacheBudgetMB, 64, 1024)
            .setDefaultValue(256)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.texture_cache_budget.tooltip"))
            .setTextGetter(value -> Component.literal(value + " MB"))
            .setSaveConsumer(value -> data.textureCacheBudgetMB = value)
            .build());

        performanceCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.max_texture_size"),
                data.maxTextureSize <= 0 ? 14 : 31 - Integer.numberOfLeadingZeros(Math.max(512, data.maxTextureSize)), 9, 14)
            .setDefaultValue(11)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.max_texture_size.tooltip"))
            .setTextGetter(value -> value >= 14 ? Component.translatable("gui.mmdskin.mod_settings.max_texture_size.unlimited")
                : Component.literal((1 << value) + " px"))
            .setSaveConsumer(value -> data.maxTextureSize = value >= 14 ? 0 : 1 << value)
            .build());

        performanceCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.texture_compression"),
                data.textureCompression)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.texture_compression.tooltip"))
            .setSaveConsumer(value -> data.textureCompression = value)
            .build());

        performanceCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.max_visible_models"),
                data.maxVisibleModelsPerFrame, 1, 50)
            .setDefaultValue(10)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.max_visible_models.tooltip"))
            .setSaveConsumer(value -> data.maxVisibleModelsPerFrame = value)
            .build());

        ConfigCategory toonCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.toon"));

        toonCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.toon_enabled"),
                data.toonRenderingEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_enabled.tooltip"))
            .setSaveConsumer(value -> data.toonRenderingEnabled = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startEnumSelector(
                Component.translatable("gui.mmdskin.mod_settings.toon_style"),
                ToonStyle.class,
                ToonStyle.fromName(data.toonStyle))
            .setDefaultValue(ToonStyle.ANIME_CEL)
            .setEnumNameProvider(value -> Component.translatable(((ToonStyle) value).translationKey()))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_style.tooltip"))
            .setSaveConsumer(value -> data.toonStyle = value.name())
            .build());

        toonCategory.addEntry(entryBuilder
            .startBooleanToggle(Component.translatable("gui.mmdskin.mod_settings.surface_rain"), data.surfaceRainEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.surface_rain.tooltip"))
            .setSaveConsumer(value -> data.surfaceRainEnabled = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(Component.translatable("gui.mmdskin.mod_settings.rain_drop_size"),
                data.rainDropSize, 40, 120)
            .setDefaultValue(IToonConfig.DEFAULT_RAIN_DROP_SIZE)
            .setTextGetter(value -> Component.literal(value + "%"))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.rain_drop_size.tooltip"))
            .setSaveConsumer(value -> data.rainDropSize = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(Component.translatable("gui.mmdskin.mod_settings.rain_drop_density"),
                data.rainDropDensity, 0, 150)
            .setDefaultValue(IToonConfig.DEFAULT_RAIN_DROP_DENSITY)
            .setTextGetter(value -> Component.literal(value + "%"))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.rain_drop_density.tooltip"))
            .setSaveConsumer(value -> data.rainDropDensity = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(Component.translatable("gui.mmdskin.mod_settings.rain_drop_frequency"),
                data.rainDropFrequency, 25, 200)
            .setDefaultValue(IToonConfig.DEFAULT_RAIN_DROP_FREQUENCY)
            .setTextGetter(value -> Component.literal(value + "%"))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.rain_drop_frequency.tooltip"))
            .setSaveConsumer(value -> data.rainDropFrequency = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_levels"),
                data.toonLevels, 2, 5)
            .setDefaultValue(4)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_levels.tooltip"))
            .setSaveConsumer(value -> data.toonLevels = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_rim_power"),
                Math.round(data.toonRimPower * 10), 10, 100)
            .setDefaultValue(56)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_rim_power.tooltip"))
            .setSaveConsumer(value -> data.toonRimPower = value / 10.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_rim_intensity"),
                Math.round(data.toonRimIntensity * 100), 0, 100)
            .setDefaultValue(2)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_rim_intensity.tooltip"))
            .setSaveConsumer(value -> data.toonRimIntensity = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_shadow_r"),
                Math.round(data.toonShadowR * 100), 0, 100)
            .setDefaultValue(78)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_shadow_r.tooltip"))
            .setSaveConsumer(value -> data.toonShadowR = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_shadow_g"),
                Math.round(data.toonShadowG * 100), 0, 100)
            .setDefaultValue(84)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_shadow_g.tooltip"))
            .setSaveConsumer(value -> data.toonShadowG = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_shadow_b"),
                Math.round(data.toonShadowB * 100), 0, 100)
            .setDefaultValue(94)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_shadow_b.tooltip"))
            .setSaveConsumer(value -> data.toonShadowB = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_specular_power"),
                Math.round(data.toonSpecularPower), 1, 128)
            .setDefaultValue(96)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_specular_power.tooltip"))
            .setSaveConsumer(value -> data.toonSpecularPower = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_specular_intensity"),
                Math.round(data.toonSpecularIntensity * 100), 0, 100)
            .setDefaultValue(2)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_specular_intensity.tooltip"))
            .setSaveConsumer(value -> data.toonSpecularIntensity = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.toon_model_antialiasing"),
                data.toonModelAntialiasing)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_model_antialiasing.tooltip"))
            .setSaveConsumer(value -> data.toonModelAntialiasing = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.camera_proximity_fade"),
                data.cameraProximityFadeEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.camera_proximity_fade.tooltip"))
            .setSaveConsumer(value -> data.cameraProximityFadeEnabled = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.first_person_fade_end_pitch"),
                data.firstPersonFadeEndPitchDegrees, 30, 90)
            .setDefaultValue(70)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.first_person_fade_end_pitch.tooltip"))
            .setSaveConsumer(value -> data.firstPersonFadeEndPitchDegrees = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.first_person_fade_transition"),
                data.firstPersonFadeTransitionDegrees, 1, 30)
            .setDefaultValue(10)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.first_person_fade_transition.tooltip"))
            .setSaveConsumer(value -> data.firstPersonFadeTransitionDegrees = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.toon_outline"),
                data.toonOutlineEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_outline.tooltip"))
            .setSaveConsumer(value -> data.toonOutlineEnabled = value)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_outline_width"),
                Math.round(data.toonOutlineWidth * 1000), 1, 20)
            .setDefaultValue(2)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_outline_width.tooltip"))
            .setSaveConsumer(value -> data.toonOutlineWidth = value / 1000.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_outline_r"),
                Math.round(data.toonOutlineR * 100), 0, 100)
            .setDefaultValue(6)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_outline_r.tooltip"))
            .setSaveConsumer(value -> data.toonOutlineR = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_outline_g"),
                Math.round(data.toonOutlineG * 100), 0, 100)
            .setDefaultValue(8)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_outline_g.tooltip"))
            .setSaveConsumer(value -> data.toonOutlineG = value / 100.0f)
            .build());

        toonCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.toon_outline_b"),
                Math.round(data.toonOutlineB * 100), 0, 100)
            .setDefaultValue(12)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.toon_outline_b.tooltip"))
            .setSaveConsumer(value -> data.toonOutlineB = value / 100.0f)
            .build());

        ConfigCategory physicsCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.physics"));

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.physics_enabled"),
                data.physicsEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_enabled.tooltip"))
            .setSaveConsumer(value -> data.physicsEnabled = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(Component.translatable("gui.mmdskin.mod_settings.player_ragdoll"), data.playerRagdollEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.player_ragdoll.tooltip"))
            .setSaveConsumer(value -> data.playerRagdollEnabled = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startEnumSelector(
                Component.translatable("gui.mmdskin.mod_settings.world_cloth_collision"),
                WorldClothCollisionMode.class,
                WorldClothCollisionMode.fromName(data.worldClothCollisionMode, data.worldClothCollisionEnabled))
            .setDefaultValue(WorldClothCollisionMode.OFF)
            .setEnumNameProvider(value -> Component.translatable(((WorldClothCollisionMode) value).translationKey()))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.world_cloth_collision.tooltip"))
            .setSaveConsumer(value -> {
                data.worldClothCollisionMode = value.name();
                data.worldClothCollisionEnabled = value.isEnabled();
            })
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.physics_gravity"),
                Math.round(data.physicsGravityY * -1), 10, 200)
            .setDefaultValue(98)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_gravity.tooltip"))
            .setSaveConsumer(value -> data.physicsGravityY = value * -1.0f)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.physics_fps"),
                Math.round(data.physicsFps), 30, 120)
            .setDefaultValue(60)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_fps.tooltip"))
            .setSaveConsumer(value -> data.physicsFps = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.physics_follow_frame_rate"),
                data.physicsFollowFrameRate)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_follow_frame_rate.tooltip"))
            .setSaveConsumer(value -> data.physicsFollowFrameRate = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.physics_substeps"),
                data.physicsMaxSubstepCount, 1, 10)
            .setDefaultValue(5)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_substeps.tooltip"))
            .setSaveConsumer(value -> data.physicsMaxSubstepCount = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.physics_inertia"),
                Math.round(data.physicsInertiaStrength * 100), 0, 300)
            .setDefaultValue(50)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_inertia.tooltip"))
            .setSaveConsumer(value -> data.physicsInertiaStrength = value / 100.0f)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.physics_max_linear_velocity"),
                Math.round(data.physicsMaxLinearVelocity), 0, 100)
            .setDefaultValue(12)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_max_linear_velocity.tooltip"))
            .setSaveConsumer(value -> data.physicsMaxLinearVelocity = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.physics_max_angular_velocity"),
                Math.round(data.physicsMaxAngularVelocity), 0, 100)
            .setDefaultValue(8)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_max_angular_velocity.tooltip"))
            .setSaveConsumer(value -> data.physicsMaxAngularVelocity = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.physics_joints_enabled"),
                data.physicsJointsEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_joints_enabled.tooltip"))
            .setSaveConsumer(value -> data.physicsJointsEnabled = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.physics_debug_log"),
                data.physicsDebugLog)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.physics_debug_log.tooltip"))
            .setSaveConsumer(value -> data.physicsDebugLog = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.max_physics_models"),
                data.maxPhysicsModelsPerFrame, 1, 50)
            .setDefaultValue(10)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.max_physics_models.tooltip"))
            .setSaveConsumer(value -> data.maxPhysicsModelsPerFrame = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startEnumSelector(
                Component.translatable("gui.mmdskin.mod_settings.breast_physics_mode"),
                BreastPhysicsMode.class,
                data.breastPhysicsMode)
            .setDefaultValue(BreastPhysicsMode.LIGHTWEIGHT)
            .setEnumNameProvider(value -> Component.translatable(((BreastPhysicsMode) value).translationKey()))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.breast_physics_mode.tooltip"))
            .setSaveConsumer(value -> data.breastPhysicsMode = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.breast_physics_enabled"),
                data.breastPhysicsEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.breast_physics_enabled.tooltip"))
            .setSaveConsumer(value -> data.breastPhysicsEnabled = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.breast_physics_strength"),
                Math.round(data.breastPhysicsStrength * 100), 0, 250)
            .setDefaultValue(100)
            .setTextGetter(value -> Component.literal(value + "%"))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.breast_physics_strength.tooltip"))
            .setSaveConsumer(value -> data.breastPhysicsStrength = value / 100.0f)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.breast_physics_stiffness"),
                Math.round(data.breastPhysicsStiffness * 100), 30, 250)
            .setDefaultValue(100)
            .setTextGetter(value -> Component.literal(value + "%"))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.breast_physics_stiffness.tooltip"))
            .setSaveConsumer(value -> data.breastPhysicsStiffness = value / 100.0f)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.breast_physics_damping"),
                Math.round(data.breastPhysicsDamping * 100), 30, 250)
            .setDefaultValue(100)
            .setTextGetter(value -> Component.literal(value + "%"))
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.breast_physics_damping.tooltip"))
            .setSaveConsumer(value -> data.breastPhysicsDamping = value / 100.0f)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.anti_clipping_enabled"),
                data.antiClippingEnabled)
            .setDefaultValue(true)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.anti_clipping_enabled.tooltip"))
            .setSaveConsumer(value -> data.antiClippingEnabled = value)
            .build());

        physicsCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.garment_contact_enabled"),
                data.garmentContactEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.garment_contact_enabled.tooltip"))
            .setSaveConsumer(value -> data.garmentContactEnabled = value)
            .build());

        ConfigCategory debugCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.debug"));

        debugCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.debug_hud"),
                data.debugHudEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.debug_hud.tooltip"))
            .setSaveConsumer(value -> data.debugHudEnabled = value)
            .build());

        ConfigCategory vrCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.vr"));

        vrCategory.addEntry(entryBuilder
            .startBooleanToggle(
                Component.translatable("gui.mmdskin.mod_settings.vr_enabled"),
                data.vrEnabled)
            .setDefaultValue(false)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.vr_enabled.tooltip"))
            .setSaveConsumer(value -> data.vrEnabled = value)
            .build());

        vrCategory.addEntry(entryBuilder
            .startIntSlider(
                Component.translatable("gui.mmdskin.mod_settings.vr_arm_ik_strength"),
                Math.round(data.vrArmIKStrength * 100.0F),
                0, 100)
            .setDefaultValue(100)
            .setTooltip(Component.translatable("gui.mmdskin.mod_settings.vr_arm_ik_strength.tooltip"))
            .setTextGetter(value -> Component.literal(value + "%"))
            .setSaveConsumer(value -> data.vrArmIKStrength = value.intValue() / 100.0F)
            .build());

        ConfigCategory mobReplacementCategory = builder.getOrCreateCategory(
            Component.translatable("gui.mmdskin.mod_settings.category.mob_replacement"));

        mobReplacementCategory.addEntry(entryBuilder
            .startTextDescription(Component.translatable("gui.mmdskin.mod_settings.mob_replacement.description"))
            .build());

        for (MobReplacementTargets.Target target : MobReplacementTargets.all()) {
            String entityTypeId = target.entityTypeId().toString();
            mobReplacementCategory.addEntry(new MobReplacementListEntry(
                target,
                getMobReplacementValue(data, entityTypeId),
                value -> saveMobReplacementSelection(data, entityTypeId, value)
            ));
        }

        builder.setSavingRunnable(() -> saveConfig(data));

        return builder.build();
    }

    static void saveConfig(ConfigData data) {
        cleanupInvalidMobReplacements(data);
        MmdSkinConfig.save();

        ClientRenderRuntime.get().renderBackendSettings().setGpuSkinningEnabled(data.gpuSkinningEnabled);
        ClientRenderRuntime.get().reloadModels();
        ClientRenderRuntime.get().applyPhysicsConfig(PhysicsConfigSnapshot.from(data));
    }

    static String getMobReplacementValue(ConfigData data, String entityTypeId) {
        String currentValue = data.mobModelReplacements.getOrDefault(entityTypeId, UIConstants.DEFAULT_MODEL_NAME);
        if (currentValue == null || currentValue.isBlank()) {
            return UIConstants.DEFAULT_MODEL_NAME;
        }
        return currentValue;
    }

    static List<String> createModelSelections() {
        List<String> selections = new ArrayList<>();
        selections.add(UIConstants.DEFAULT_MODEL_NAME);
        for (ModelCatalogEntry modelInfo : ModelCatalogEntry.scanModels()) {
            String folderName = modelInfo.getFolderName();
            if (!folderName.isBlank() && !selections.contains(folderName)) {
                selections.add(folderName);
            }
        }
        return selections;
    }

    static Component toModelSelectionComponent(String modelName) {
        if (modelName == null || modelName.isBlank() || UIConstants.DEFAULT_MODEL_NAME.equals(modelName)) {
            return Component.translatable("gui.mmdskin.mod_settings.mob_replacement.vanilla");
        }
        return Component.literal(modelName);
    }

    static void saveMobReplacementSelection(ConfigData data, String entityTypeId, String value) {
        if (value == null || value.isBlank() || UIConstants.DEFAULT_MODEL_NAME.equals(value)) {
            data.mobModelReplacements.remove(entityTypeId);
            return;
        }
        data.mobModelReplacements.put(entityTypeId, value);
    }

    static void cleanupInvalidMobReplacements(ConfigData data) {
        Iterator<String> iterator = data.mobModelReplacements.values().iterator();
        while (iterator.hasNext()) {
            String modelName = iterator.next();
            if (modelName == null || modelName.isBlank() || ModelCatalogEntry.findByFolderName(modelName) == null) {
                iterator.remove();
            }
        }
    }
}
