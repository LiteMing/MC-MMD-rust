package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.api.DigitalHumanApi;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanProvider;
import java.util.UUID;

/**
 * Thin optional adapter that plugs CreatureChat speech/thinking observation into
 * MMDSkin's mod-agnostic {@link DigitalHumanApi} provider registry.
 *
 * When CreatureChat is absent, this adapter is a zero-cost no-op.
 * Any explicit mood, morph, or gesture pushed by KubeJS / JEV / commands via
 * {@link DigitalHumanApi} automatically takes precedence over this provider.
 */
public final class CChatPresentationAdapter {
    public static final String PROVIDER_ID = "cchat";

    private static volatile boolean registered;

    private CChatPresentationAdapter() {
    }

    public static void registerIfAvailable() {
        if (registered) {
            return;
        }
        registered = true;
        DigitalHumanApi.registerProvider(PROVIDER_ID, CChatPresentationAdapter::observe);
    }

    private static DigitalHumanProvider.Snapshot observe(UUID entityId) {
        if (!CChatSpeechBridge.isAvailable()) {
            return DigitalHumanProvider.Snapshot.INACTIVE;
        }
        CChatSpeechBridge.SpeechObservation obs = CChatSpeechBridge.observe(entityId);
        if (obs == null || (!obs.isSpeaking() && !obs.pending())) {
            return DigitalHumanProvider.Snapshot.INACTIVE;
        }
        return new DigitalHumanProvider.Snapshot(
                obs.isSpeaking(),
                obs.pending(),
                obs.utteranceId(),
                obs.fullText(),
                obs.visibleGlyphs(),
                null,
                0.0f);
    }
}
