package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.shiroha.mmdskin.player.render.ModelClay;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** Shared by the material editor and the released stage camera. */
public final class ClayHistoryPanel {
    private static final String LANG = "gui.mmdskin.clay.";
    private static final int LEFT = 10, ROW = 16;
    private final Predicate<List<ClayStroke>> save;
    private final LongSupplier modelHandle;
    private List<ClayStroke> strokes;
    private int first, selected, width, height, top = 10;
    public static final float DEFAULT_PATCH_RADIUS = 0.12f;
    public static final float DEFAULT_SPHERE_RADIUS = 0.095f;
    private static final float MIN_RADIUS = 0.005f, MAX_RADIUS = 0.40f;
    // Share the active brush between the stage viewport and the material editor.
    private static float patchRadius = DEFAULT_PATCH_RADIUS, sphereRadius = DEFAULT_SPHERE_RADIUS;
    private boolean stretch, collision;
    private int activeSlider = -1;

    public ClayHistoryPanel(List<ClayStroke> strokes, Predicate<List<ClayStroke>> save, LongSupplier modelHandle) {
        this.strokes = List.copyOf(strokes);
        this.save = save;
        this.modelHandle = modelHandle;
        selected = strokes.size() - 1;
        first = Math.max(0, selected);
    }

    public void layout(int width, int height) { layout(width, height, 10); }

    void layout(int width, int height, int top) {
        this.width = width;
        this.height = height;
        this.top = top;
        first = Math.min(first, maxScroll());
    }

    public static float defaultPatchRadius() { return patchRadius; }
    public static float defaultSphereRadius() { return sphereRadius; }
    public static float adjustSphereRadius(double delta) {
        if (!Double.isFinite(delta) || delta == 0.0) return sphereRadius;
        double scaled = sphereRadius * Math.pow(1.15, -delta);
        sphereRadius = (float) Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, scaled));
        return sphereRadius;
    }
    public float patchRadius() { return patchRadius; }
    public float sphereRadius() { return sphereRadius; }

    public boolean stretch() { return stretch; }
    public int arrangementFlags() { return (collision ? ClayStroke.COLLISION : 0) | (stretch ? ClayStroke.STRETCH : 0); }

    public void add(ClayStroke stroke) {
        var next = new ArrayList<>(strokes);
        next.add(stroke);
        if (replace(next)) {
            selected = strokes.size() - 1;
            first = maxScroll();
        }
    }

    public void render(GuiGraphics g, Font font, int mx, int my) {
        TranslucentTrayChrome.drawPanel(g, LEFT, top, width, height);
        int slot = (width - 10) / 2;
        button(g, font, marked("stretch", stretch), LEFT + 4, top + 4, slot, mx, my);
        button(g, font, marked("new_collision", collision), LEFT + 6 + slot, top + 4, slot, mx, my);
        slider(g, font, "patch_radius", patchRadius, top + 24);
        slider(g, font, "sphere_radius", sphereRadius, top + 46);
        if (strokes.isEmpty()) {
            g.drawWordWrap(font, Component.translatable(LANG + "empty"), LEFT + 5, rowsTop() + 1,
                    width - 10, TranslucentTrayChrome.SUBTITLE_TEXT);
            return;
        }
        for (int i = first; i < Math.min(strokes.size(), first + visibleRows()); i++) {
            int y = rowsTop() + (i - first) * ROW;
            String label = (i + 1) + "  " + strokes.get(i).bone();
            g.fill(LEFT + 4, y, LEFT + width - 4, y + ROW - 1, TranslucentTrayChrome.cardBackground(i == selected, mx >= LEFT && mx < LEFT + width && my >= y && my < y + ROW));
            g.drawString(font, font.plainSubstrByWidth(label, width - 13), LEFT + 7, y + 4, TranslucentTrayChrome.BODY_TEXT);
        }
        ClayStroke stroke = strokes.get(selected);
        int row = controlsTop();
        int half = (width - 10) / 2;
        button(g, font, marked("position", on(stroke, ClayStroke.LOCK_POSITION)), LEFT + 4, row, half, mx, my);
        button(g, font, marked("direction", on(stroke, ClayStroke.LOCK_DIRECTION)), LEFT + 6 + half, row, half, mx, my);
        button(g, font, marked("collision", on(stroke, ClayStroke.COLLISION)), LEFT + 4, row + 18, half, mx, my);
        button(g, font, marked("edit_stretch", on(stroke, ClayStroke.STRETCH)), LEFT + 6 + half, row + 18, half, mx, my);
        int third = (width - 8) / 3;
        button(g, font, "−", LEFT + 4, row + 36, 15, mx, my);
        button(g, font, "+", LEFT + width - third - 21, row + 36, 15, mx, my);
        g.drawCenteredString(font, Math.round(stroke.strength() * 100) + "%", LEFT + (width - third) / 2, row + 40, TranslucentTrayChrome.SUBTITLE_TEXT);
        button(g, font, text("remove"), LEFT + width - third - 4, row + 36, third, mx, my);
    }

    public boolean click(double x, double y) {
        if (!contains(x, y)) return false;
        if (x < LEFT + 4 || x >= LEFT + width - 4) return true;
        if (y >= top + 4 && y < top + 20) {
            int slot = (width - 10) / 2;
            if (x < LEFT + 4 + slot) stretch = !stretch;
            else if (x >= LEFT + 6 + slot) collision = !collision;
            return true;
        }
        if (y >= top + 24 && y < top + 66) {
            activeSlider = y < top + 45 ? 0 : 1;
            return drag(x, y);
        }
        if (strokes.isEmpty()) return true;
        if (y >= rowsTop() && y < rowsTop() + visibleRows() * ROW) {
            int i = first + (int) (y - rowsTop()) / ROW;
            if (i < strokes.size()) selected = i;
            return true;
        }
        int localY = (int) Math.floor(y) - controlsTop();
        if (localY < 0 || localY >= 52 || localY % 18 >= 16) return true;
        var next = new ArrayList<>(strokes);
        ClayStroke stroke = next.get(selected);
        if (localY < 36) {
            int half = (width - 10) / 2;
            if (x >= LEFT + 4 + half && x < LEFT + 6 + half) return true;
            boolean left = x < LEFT + 4 + half;
            int option = localY < 18 ? (left ? ClayStroke.LOCK_POSITION : ClayStroke.LOCK_DIRECTION)
                    : (left ? ClayStroke.COLLISION : ClayStroke.STRETCH);
            boolean capture = !on(stroke, option) && (option == ClayStroke.LOCK_POSITION || option == ClayStroke.LOCK_DIRECTION);
            var anchor = stroke.releasedPose();
            if (capture && anchor == null) anchor = ModelClay.capture(modelHandle.getAsLong(), stroke.bone());
            if (capture && anchor == null) {
                net.minecraft.client.Minecraft.getInstance().gui.setOverlayMessage(Component.translatable(LANG + "no_pose"), false);
                return true;
            }
            next.set(selected, stroke.toggle(option, anchor));
        } else {
            int third = (width - 8) / 3;
            if (x >= LEFT + width - third - 4) next.remove(selected);
            else if (x < LEFT + 19) next.set(selected, stroke.withStrength(stroke.strength() - 0.1f));
            else if (x >= LEFT + width - third - 21 && x < LEFT + width - third - 6)
                next.set(selected, stroke.withStrength(stroke.strength() + 0.1f));
            else return true;
        }
        replace(next);
        return true;
    }

    public boolean drag(double x, double y) {
        if (activeSlider < 0) return false;
        double progress = Math.max(0, Math.min(1, (x - (LEFT + 7)) / Math.max(1, width - 14)));
        float value = Math.round((MIN_RADIUS + progress * (MAX_RADIUS - MIN_RADIUS)) * 1000f) / 1000f;
        if (activeSlider == 0) patchRadius = value;
        else sphereRadius = value;
        return true;
    }

    public boolean release() {
        boolean captured = activeSlider >= 0;
        activeSlider = -1;
        return captured;
    }

    private void slider(GuiGraphics g, Font font, String key, float value, int y) {
        String label = text(key) + "  " + Math.round(value * 1000) / 10f + " cm";
        g.drawString(font, font.plainSubstrByWidth(label, width - 8), LEFT + 4, y, TranslucentTrayChrome.BODY_TEXT);
        int x = LEFT + 7;
        int thumb = x + Math.round((width - 14) * (value - MIN_RADIUS) / (MAX_RADIUS - MIN_RADIUS));
        g.fill(x, y + 13, LEFT + width - 6, y + 15, TranslucentTrayChrome.SUBTITLE_TEXT);
        g.fill(thumb - 2, y + 10, thumb + 3, y + 18, TranslucentTrayChrome.ACCENT);
    }

    public boolean scroll(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        first = Math.max(0, Math.min(maxScroll(), first - (int) Math.signum(delta)));
        return true;
    }

    public boolean contains(double x, double y) {
        return x >= LEFT && x < LEFT + width && y >= top && y < top + height;
    }

    private boolean replace(List<ClayStroke> next) {
        if (!save.test(next)) return false;
        strokes = List.copyOf(next);
        selected = Math.min(selected, strokes.size() - 1);
        first = Math.min(first, maxScroll());
        return true;
    }

    private int rowsTop() { return top + 69; }
    private int controlsTop() { return top + height - 56; }
    private int visibleRows() { return Math.max(0, (controlsTop() - rowsTop() - 2) / ROW); }
    private int maxScroll() { return Math.max(0, strokes.size() - Math.max(1, visibleRows())); }
    private static boolean on(ClayStroke stroke, int flag) { return (stroke.flags() & flag) != 0; }
    private static String text(String key) { return Component.translatable(LANG + key).getString(); }
    private static String marked(String key, boolean checked) { return (checked ? "☑ " : "☐ ") + text(key); }

    private static void button(GuiGraphics g, Font font, String label, int x, int y, int w, int mx, int my) {
        TranslucentTrayChrome.drawButton(g, font, x, y, w, 16, font.plainSubstrByWidth(label, w - 3),
                mx >= x && mx < x + w && my >= y && my < y + 16, true);
    }
}
