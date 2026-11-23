package com.shiroha.mmdskin.util;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;
import java.util.function.Function;

public class KeyMappingUtil {
    private static Function<KeyMapping, InputConstants.Key> boundKeyGetter = (k) -> InputConstants.UNKNOWN;

    public static void setBoundKeyGetter(Function<KeyMapping, InputConstants.Key> getter) {
        boundKeyGetter = getter;
    }

    public static InputConstants.Key getBoundKey(KeyMapping keyMapping) {
        if (keyMapping == null) return InputConstants.UNKNOWN;
        return boundKeyGetter.apply(keyMapping);
    }

    public static boolean isPhysicallyDown(KeyMapping mapping, long window) {
        InputConstants.Key key = getBoundKey(mapping);
        if (key == null || key.getValue() < 0) return false;
        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS;
        }
        if (key.getType() == InputConstants.Type.KEYSYM) {
            return InputConstants.isKeyDown(window, key.getValue());
        }
        return mapping.isDown();
    }
}
