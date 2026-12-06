package com.shiroha.mmdskin.ui.wheel;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import com.shiroha.mmdskin.ui.EditorCameraOrbit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/** Camera gestures scoped to one equipment preview viewport. */
final class EquipmentPreviewCamera {
    private final EditorCameraOrbit orbit = new EditorCameraOrbit();
    private double distance = 1;
    private double panX, panY;
    private double pressX, pressY;
    private int button = -1;
    private boolean dragged;

    boolean press(double x, double y, int button) {
        if (this.button >= 0 || button < GLFW.GLFW_MOUSE_BUTTON_LEFT || button > GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            return false;
        }
        this.button = button;
        pressX = x;
        pressY = y;
        dragged = false;
        return true;
    }

    boolean drag(double x, double y, int button, double dx, double dy) {
        if (this.button != button) return false;
        if (!dragged) {
            dx = x - pressX;
            dy = y - pressY;
            if (dx * dx + dy * dy < 9) return true;
            dragged = true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            panX += dx;
            panY += dy;
        } else {
            orbit.drag(dx, dy);
        }
        return true;
    }

    boolean release(int button) {
        if (this.button != button) return false;
        cancelDrag();
        return true;
    }

    void cancelDrag() { button = -1; }

    void zoom(double wheel) {
        distance = EditorCameraOrbit.zoomDistance(distance, wheel, 0.25, 4.0);
    }

    void render(GuiGraphics graphics, int x, int feetY, int baseSize, LivingEntity entity) {
        int size = (int) Math.round(baseSize / distance);
        float center = entity.getBbHeight() * 0.5f;
        float pitch = orbit.pitch();
        var tilt = Axis.XP.rotationDegrees(pitch);
        var orientation = Axis.ZP.rotationDegrees(180).mul(tilt)
                .rotateY((orbit.yaw() + entity.yBodyRot - 180) * Mth.DEG_TO_RAD);
        // Keep the model's center stationary while the camera tilts or zooms.
        int y = feetY + (int) Math.round(panY + center * (size * Mth.cos(pitch * Mth.DEG_TO_RAD) - baseSize));

        // The caller's preview scissor keeps both clears inside the viewport.
        // Orbiting can move parts of the model behind the depth written by the GUI background.
        graphics.flush();
        boolean depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        RenderSystem.depthMask(true);
        try {
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            InventoryScreen.renderEntityInInventory(graphics, x + (int) Math.round(panX), y, size,
                    orientation, tilt, entity);
        } finally {
            // GUI overlays, including the attachment handles, draw in front of the preview.
            RenderSystem.depthMask(true);
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.depthMask(depthWrite);
        }
    }
}
