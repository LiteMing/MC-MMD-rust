package com.shiroha.mmdskin.digitalhuman;

import java.util.UUID;

/**
 * Pluggable client-side observation SPI for external dialogue/AI mods (e.g. CreatureChat,
 * TTS bridges, custom AI companions). Any mod or script can register a provider via
 * {@link com.shiroha.mmdskin.api.DigitalHumanApi#registerProvider(String, DigitalHumanProvider)}.
 */
@FunctionalInterface
public interface DigitalHumanProvider {

    /**
     * Observes the current speech / thinking state for an entity, or returns {@link Snapshot#INACTIVE}
     * if this provider has no active state for the entity.
     */
    Snapshot observe(UUID entityId);

    /**
     * Snapshot returned by a {@link DigitalHumanProvider}.
     *
     * @param speaking       true while the entity is actively speaking / streaming text
     * @param thinking       true while waiting for an AI/LLM reply
     * @param utteranceId    unique identifier per utterance (used for syllable/gesture lifecycle)
     * @param fullText       full or streamed utterance text (may be empty if external visemes are used)
     * @param visibleGlyphs  current revealed character count for typewriter lip-sync
     * @param moodHint       optional explicit mood supplied by the provider (null -> fallback text analysis if autoMood enabled)
     * @param moodIntensity  intensity [0..1] when {@code moodHint} is non-null
     */
    record Snapshot(
            boolean speaking,
            boolean thinking,
            String utteranceId,
            String fullText,
            int visibleGlyphs,
            DigitalHumanMood moodHint,
            float moodIntensity) {

        public static final Snapshot INACTIVE = new Snapshot(false, false, "", "", 0, null, 0.0f);

        public boolean isActive() {
            return speaking || thinking;
        }
    }
}
