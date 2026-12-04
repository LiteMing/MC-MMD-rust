package com.shiroha.mmdskin.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Keeps the screen and its released cursor alive while the world remains interactive. */
public abstract class CursorOnlyScreen extends Screen {
    private boolean cursorOnly, f1Down, restoreVisibleHud;

    protected CursorOnlyScreen(Component title) { super(title); }

    public final boolean cursorOnly() { return cursorOnly; }

    public static boolean active(Screen screen) {
        return screen instanceof CursorOnlyScreen controls && controls.cursorOnly();
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_F1) {
            if (!f1Down) {
                f1Down = true;
                cursorOnly = !cursorOnly;
                if (cursorOnly) {
                    restoreVisibleHud = !minecraft.options.hideGui;
                    minecraft.options.hideGui = true;
                } else {
                    restoreHud();
                }
                setDragging(false);
                setFocused(null);
                interfaceVisibilityChanged();
            }
            return true;
        }
        if (cursorOnly && key != GLFW.GLFW_KEY_ESCAPE) return true;
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_F1) { f1Down = false; return true; }
        return cursorOnly || super.keyReleased(key, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        return cursorOnly || super.charTyped(character, modifiers);
    }

    @Override
    public void tick() {
        super.tick();
        if (!minecraft.isWindowActive()) f1Down = false;
    }

    protected abstract void interfaceVisibilityChanged();

    private void restoreHud() {
        if (restoreVisibleHud) minecraft.options.hideGui = false;
        restoreVisibleHud = false;
    }

    @Override
    public void removed() {
        restoreHud();
        cursorOnly = f1Down = false;
        super.removed();
    }
}
