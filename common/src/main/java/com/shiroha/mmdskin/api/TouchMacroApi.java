package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.ui.selector.TouchMacroManager;
import java.util.List;
import java.util.UUID;

/**
 * Public client-side API for triggering, looping, and stopping recorded PMX touch macros
 * from client scripts (e.g. KubeJS client scripts) or other mods without opening BodyInteractionScreen.
 * Multiple distinct macros can play concurrently on the same model.
 */
public final class TouchMacroApi {
    private TouchMacroApi() {}

    /** Play a saved macro once on its originally recorded target (or matching nearby model). */
    public static boolean play(String name) {
        return TouchMacroManager.playForApi(name, null, null, false);
    }

    /** Play or loop a saved macro on its originally recorded target (or matching nearby model). */
    public static boolean play(String name, boolean loop) {
        return TouchMacroManager.playForApi(name, null, null, loop);
    }

    /** Play or loop a saved macro on a specific entity UUID. Multiple macros may run concurrently. */
    public static boolean play(String name, UUID targetUuid, boolean loop) {
        return TouchMacroManager.playForApi(name, targetUuid, null, loop);
    }

    /** Play or loop a saved macro on a target selector ("@s", "crosshair", UUID string, or name substring). */
    public static boolean play(String name, String targetSpec, boolean loop) {
        return TouchMacroManager.playForApi(name, null, targetSpec, loop);
    }

    /** Stop one specific macro (on the given entity, or across all entities if targetUuid is null). */
    public static boolean stop(String name, UUID targetUuid) {
        return TouchMacroManager.stopSingle(name, targetUuid);
    }

    /** Stop all running macros on the given entity. Returns how many were stopped. */
    public static int stopTarget(UUID targetUuid) {
        return TouchMacroManager.stopTarget(targetUuid);
    }

    /** Stop all running macros on every entity. Returns how many were stopped. */
    public static int stopAll() {
        return TouchMacroManager.stopAllCount();
    }

    /** Check whether a macro (or any macro if name is null/blank) is playing on targetUuid (or any entity if null). */
    public static boolean isPlaying(String name, UUID targetUuid) {
        return TouchMacroManager.isPlaying(name, targetUuid);
    }

    /** List all saved touch macro names on disk. */
    public static List<String> list() {
        return TouchMacroManager.listNames();
    }

    /** Arm recording of the next left-drag gesture in BodyInteractionScreen under the given name. */
    public static boolean armRecord(String name) {
        if (!TouchMacroManager.isValidName(name)) return false;
        TouchMacroManager.armRecord(name);
        return true;
    }

    /** Cancel any armed or active recording. */
    public static void cancelRecord() {
        TouchMacroManager.cancelRecord();
    }
}
