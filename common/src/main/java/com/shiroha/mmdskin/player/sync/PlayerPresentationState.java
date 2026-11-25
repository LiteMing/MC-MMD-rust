package com.shiroha.mmdskin.player.sync;

import net.minecraft.network.FriendlyByteBuf;

public record PlayerPresentationState(String modelName, String contentHash, String sidecarHash,
                                      String activeCustomAnim, long animStartServerTick, boolean animLoop,
                                      String activeMorph, Stance combatStance, Height height,
                                      String animationHash, String fallback, String relayHash) {
    public enum Stance { AUTO, BATTLE, PEACE }
    public enum Height { SHORT, NORMAL, TALL }

    public static final PlayerPresentationState EMPTY = new PlayerPresentationState("", "", "", "", 0, false,
            "", Stance.AUTO, Height.NORMAL, "", "", "");

    public PlayerPresentationState {
        modelName = portableName(modelName) ? modelName : "";
        contentHash = hash(contentHash);
        sidecarHash = hash(sidecarHash);
        activeCustomAnim = action(activeCustomAnim) ? activeCustomAnim : "";
        activeMorph = morph(activeMorph) ? activeMorph : "";
        combatStance = combatStance == null ? Stance.AUTO : combatStance;
        height = height == null ? Height.NORMAL : height;
        animationHash = hash(animationHash);
        fallback = "sit".equals(fallback) || "wave".equals(fallback) ? fallback : "";
        relayHash = contentHash.isEmpty() ? "" : hash(relayHash);
    }

    public boolean sameAnimation(PlayerPresentationState other) {
        return activeCustomAnim.equals(other.activeCustomAnim) && animStartServerTick == other.animStartServerTick
                && animLoop == other.animLoop && animationHash.equals(other.animationHash);
    }

    public PlayerPresentationState atTick(long tick) {
        return new PlayerPresentationState(modelName, contentHash, sidecarHash, activeCustomAnim, tick, animLoop,
                activeMorph, combatStance, height, animationHash, fallback, relayHash);
    }

    void write(FriendlyByteBuf out) {
        out.writeUtf(modelName, 160).writeUtf(contentHash, 64).writeUtf(sidecarHash, 64)
                .writeUtf(activeCustomAnim, 256).writeVarLong(animStartServerTick).writeBoolean(animLoop);
        out.writeUtf(activeMorph, 192).writeEnum(combatStance).writeEnum(height)
                .writeUtf(animationHash, 64).writeUtf(fallback, 8).writeUtf(relayHash, 64);
    }

    static PlayerPresentationState read(FriendlyByteBuf in) {
        return new PlayerPresentationState(in.readUtf(160), in.readUtf(64), in.readUtf(64),
                in.readUtf(256), in.readVarLong(), in.readBoolean(), in.readUtf(192),
                in.readEnum(Stance.class), in.readEnum(Height.class), in.readUtf(64), in.readUtf(8), in.readUtf(64));
    }

    public static String hash(String value) {
        if (value == null || value.length() != 64) return "";
        for (int i = 0; i < 64; i++) {
            char c = value.charAt(i);
            if (!(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'f')) return "";
        }
        return value;
    }

    static boolean portableName(String value) {
        return value != null && value.length() <= 160 && !value.isBlank() && !value.equals(".")
                && !value.contains("..") && value.chars().noneMatch(c -> Character.isISOControl(c) || "/\\:*?\"<>|".indexOf(c) >= 0);
    }

    static boolean action(String value) {
        return portableName(value) || value != null && value.startsWith("#gesture:") && value.length() <= 256
                && com.shiroha.mmdskin.player.animation.GesturePlayback.decode(value) != null;
    }

    static boolean morph(String value) {
        if (value == null || value.length() > 192) return false;
        int i = value.indexOf(':');
        return portableName(i > 0 ? value.substring(i + 1) : value)
                && (i < 0 || value.startsWith("preset:") || value.startsWith("vpd:"));
    }
}
