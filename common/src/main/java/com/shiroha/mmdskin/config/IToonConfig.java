package com.shiroha.mmdskin.config;

/**
 * Toon 渲染配置子接口
 */

public interface IToonConfig {

    default boolean isToonRenderingEnabled() { return true; }

    default boolean isToonWorldKeyLightEnabled() { return false; }

    default ToonStyle getToonStyle() { return ToonStyle.ANIME_CEL; }

    default boolean isSurfaceRainEnabled() { return false; }

    int DEFAULT_RAIN_DROP_SIZE = 70;
    int DEFAULT_RAIN_DROP_DENSITY = 100;
    int DEFAULT_RAIN_DROP_FREQUENCY = 100;

    default int getRainDropSize() { return DEFAULT_RAIN_DROP_SIZE; }
    default int getRainDropDensity() { return DEFAULT_RAIN_DROP_DENSITY; }
    default int getRainDropFrequency() { return DEFAULT_RAIN_DROP_FREQUENCY; }

    default int getToonLevels() { return 4; }

    default boolean isToonOutlineEnabled() { return false; }

    default boolean isToonModelAntialiasingEnabled() { return true; }

    default boolean isCameraProximityFadeEnabled() { return true; }

    default int getFirstPersonFadeEndPitchDegrees() { return 70; }

    default int getFirstPersonFadeTransitionDegrees() { return 10; }

    default float getToonOutlineWidth() { return 0.0022f; }

    default float getToonRimPower() { return 5.6f; }
    default float getToonRimIntensity() { return 0.02f; }

    default float getToonShadowR() { return 0.78f; }
    default float getToonShadowG() { return 0.84f; }
    default float getToonShadowB() { return 0.94f; }

    default float getToonSpecularPower() { return 96.0f; }
    default float getToonSpecularIntensity() { return 0.015f; }

    default float getToonOutlineR() { return 0.06f; }
    default float getToonOutlineG() { return 0.08f; }
    default float getToonOutlineB() { return 0.12f; }
}
