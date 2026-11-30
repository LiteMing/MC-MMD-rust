package com.shiroha.mmdskin.digitalhuman;

import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/**
 * Compact network-serializable action envelope used to push digital human commands
 * from server-side scripts/mods (KubeJS, JEV intent router, /mmdskin dh) to tracking clients.
 */
public record DigitalHumanAction(
        UUID entityId,
        Kind kind,
        String primaryText,
        String secondaryText,
        String owner,
        float f1,
        float f2,
        float f3,
        float f4,
        float f5,
        float durationSeconds,
        int i1,
        boolean flag) {

    public static final int MAX_TEXT_LENGTH = 512;
    public static final int MAX_ID_LENGTH = 128;

    public enum Kind {
        SET_MOOD,
        CLEAR_MOOD,
        SET_MOOD_TIMELINE,
        CLEAR_TIMELINE,
        SET_MORPH,
        CLEAR_MORPH,
        TRIGGER_WINK,
        SET_THINKING,
        SET_SPEECH_TEXT,
        SET_VISEME,
        STOP_SPEECH,
        PLAY_GESTURE,
        STOP_GESTURE,
        SET_AUTO_MOOD,
        SET_AUTO_GESTURE,
        SET_GESTURE_WEIGHT_CAP,
        SET_EXPRESSION_SCALE,
        SET_HEAD_POSE_OFFSET,
        SET_GAZE_OFFSET,
        RELEASE_OWNER,
        CLEAR_ALL;

        private static final Kind[] VALUES = values();

        public static Kind fromOrdinal(int ordinal) {
            return (ordinal >= 0 && ordinal < VALUES.length) ? VALUES[ordinal] : CLEAR_ALL;
        }
    }

    public static DigitalHumanAction setMood(UUID entityId, String moodId, float intensity, float durationSec, String owner) {
        return new DigitalHumanAction(entityId, Kind.SET_MOOD, safe(moodId, MAX_ID_LENGTH), "", safe(owner, MAX_ID_LENGTH),
                intensity, 0f, 0f, 0f, 0f, durationSec, 0, false);
    }

    public static DigitalHumanAction clearMood(UUID entityId) {
        return new DigitalHumanAction(entityId, Kind.CLEAR_MOOD, "", "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction setMoodTimeline(UUID entityId, String spec, float durationSec, String owner) {
        return new DigitalHumanAction(entityId, Kind.SET_MOOD_TIMELINE, "", safe(spec, MAX_TEXT_LENGTH), safe(owner, MAX_ID_LENGTH),
                0f, 0f, 0f, 0f, 0f, durationSec, 0, false);
    }

    public static DigitalHumanAction clearTimeline(UUID entityId) {
        return new DigitalHumanAction(entityId, Kind.CLEAR_TIMELINE, "", "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction setMorph(UUID entityId, String morphName, float weight, float durationSec, String owner) {
        return new DigitalHumanAction(entityId, Kind.SET_MORPH, safe(morphName, MAX_ID_LENGTH), "", safe(owner, MAX_ID_LENGTH),
                weight, 0f, 0f, 0f, 0f, durationSec, 0, false);
    }

    public static DigitalHumanAction clearMorph(UUID entityId, String morphName) {
        return new DigitalHumanAction(entityId, Kind.CLEAR_MORPH, safe(morphName, MAX_ID_LENGTH), "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction triggerWink(UUID entityId, boolean rightEye, float durationSec) {
        return new DigitalHumanAction(entityId, Kind.TRIGGER_WINK, "", "", "",
                0f, 0f, 0f, 0f, 0f, durationSec, 0, rightEye);
    }

    public static DigitalHumanAction setThinking(UUID entityId, boolean thinking, float timeoutSec, String owner) {
        return new DigitalHumanAction(entityId, Kind.SET_THINKING, "", "", safe(owner, MAX_ID_LENGTH),
                0f, 0f, 0f, 0f, 0f, timeoutSec, 0, thinking);
    }

    public static DigitalHumanAction setSpeechText(UUID entityId, String utteranceId, String text, int visibleGlyphs, boolean complete) {
        return new DigitalHumanAction(entityId, Kind.SET_SPEECH_TEXT, safe(utteranceId, MAX_ID_LENGTH), safe(text, MAX_TEXT_LENGTH), "",
                0f, 0f, 0f, 0f, 0f, 0f, visibleGlyphs, complete);
    }

    public static DigitalHumanAction setViseme(UUID entityId, float a, float i, float u, float e, float o, float durationSec) {
        return new DigitalHumanAction(entityId, Kind.SET_VISEME, "", "", "",
                a, i, u, e, o, durationSec, 0, false);
    }

    public static DigitalHumanAction stopSpeech(UUID entityId) {
        return new DigitalHumanAction(entityId, Kind.STOP_SPEECH, "", "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction playGesture(UUID entityId, String clipName, float weight, boolean loop,
                                                 float fadeSec, float durationSec, String owner) {
        return new DigitalHumanAction(entityId, Kind.PLAY_GESTURE, safe(clipName, MAX_ID_LENGTH), "", safe(owner, MAX_ID_LENGTH),
                weight, fadeSec, 0f, 0f, 0f, durationSec, 0, loop);
    }

    public static DigitalHumanAction stopGesture(UUID entityId, float fadeSec) {
        return new DigitalHumanAction(entityId, Kind.STOP_GESTURE, "", "", "",
                fadeSec, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction setAutoMood(UUID entityId, boolean enabled) {
        return new DigitalHumanAction(entityId, Kind.SET_AUTO_MOOD, "", "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, enabled);
    }

    public static DigitalHumanAction setAutoGesture(UUID entityId, boolean enabled) {
        return new DigitalHumanAction(entityId, Kind.SET_AUTO_GESTURE, "", "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, enabled);
    }

    public static DigitalHumanAction setGestureWeightCap(UUID entityId, float maxWeight) {
        return new DigitalHumanAction(entityId, Kind.SET_GESTURE_WEIGHT_CAP, "", "", "",
                maxWeight, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction setExpressionScale(UUID entityId, float scale) {
        return new DigitalHumanAction(entityId, Kind.SET_EXPRESSION_SCALE, "", "", "",
                scale, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction setHeadPoseOffset(UUID entityId, float pitchDeg, float yawDeg, float rollDeg, float durationSec) {
        return new DigitalHumanAction(entityId, Kind.SET_HEAD_POSE_OFFSET, "", "", "",
                pitchDeg, yawDeg, rollDeg, 0f, 0f, durationSec, 0, false);
    }

    public static DigitalHumanAction setGazeOffset(UUID entityId, float yawDeg, float pitchDeg, float durationSec) {
        return new DigitalHumanAction(entityId, Kind.SET_GAZE_OFFSET, "", "", "",
                yawDeg, pitchDeg, 0f, 0f, 0f, durationSec, 0, false);
    }

    public static DigitalHumanAction releaseOwner(UUID entityId, String owner) {
        return new DigitalHumanAction(entityId, Kind.RELEASE_OWNER, "", "", safe(owner, MAX_ID_LENGTH),
                0f, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public static DigitalHumanAction clearAll(UUID entityId) {
        return new DigitalHumanAction(entityId, Kind.CLEAR_ALL, "", "", "",
                0f, 0f, 0f, 0f, 0f, 0f, 0, false);
    }

    public void encode(FriendlyByteBuf out) {
        out.writeUUID(entityId);
        out.writeVarInt(kind.ordinal());
        out.writeUtf(primaryText != null ? primaryText : "", MAX_ID_LENGTH);
        out.writeUtf(secondaryText != null ? secondaryText : "", MAX_TEXT_LENGTH);
        out.writeUtf(owner != null ? owner : "", MAX_ID_LENGTH);
        out.writeFloat(f1);
        out.writeFloat(f2);
        out.writeFloat(f3);
        out.writeFloat(f4);
        out.writeFloat(f5);
        out.writeFloat(durationSeconds);
        out.writeVarInt(i1);
        out.writeBoolean(flag);
    }

    public static DigitalHumanAction decode(FriendlyByteBuf in) {
        UUID entityId = in.readUUID();
        Kind kind = Kind.fromOrdinal(in.readVarInt());
        String primaryText = in.readUtf(MAX_ID_LENGTH);
        String secondaryText = in.readUtf(MAX_TEXT_LENGTH);
        String owner = in.readUtf(MAX_ID_LENGTH);
        float f1 = in.readFloat();
        float f2 = in.readFloat();
        float f3 = in.readFloat();
        float f4 = in.readFloat();
        float f5 = in.readFloat();
        float duration = in.readFloat();
        int i1 = in.readVarInt();
        boolean flag = in.readBoolean();
        return new DigitalHumanAction(entityId, kind, primaryText, secondaryText, owner,
                f1, f2, f3, f4, f5, duration, i1, flag);
    }

    private static String safe(String value, int maxLen) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
