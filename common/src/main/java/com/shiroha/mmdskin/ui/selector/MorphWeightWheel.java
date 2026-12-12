package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.ui.wheel.WheelGeometry;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** The side wheel and its hit tests share the same drag offset from the current page's origin. */
record MorphWeightWheel(int x, int y, int inner, int outer) {
    static final int PAGE_SIZE = 6;
    private static final int MARGIN = 14;
    private static final int MOVEMENT = 4;
    private static final float GAP = 3.0f;
    private static final int TEXT = 0xffeff8fb;
    private static final int ACCENT = 0xff9eddf6;

    static MorphWeightWheel at(double clickX, double clickY, int width, int height) {
        int radius = Math.max(4, Math.min(72, Math.min(width / 4, height / 2) - MARGIN));
        int inset = radius + MARGIN;
        int x = clickX <= width / 2.0 ? width - inset : inset;
        int y = height < inset * 2 ? height / 2 : Mth.clamp((int)Math.round(clickY), inset, height - inset);
        return new MorphWeightWheel(x, y, Math.max(1, Math.round(radius * .32f)), radius);
    }

    int choose(double dx, double dy, int count) {
        if (count == 0 || Math.hypot(dx, dy) < Math.max(inner, MOVEMENT)) return -1;
        if (count == 1) return 0;
        double sweep = 360.0 / count;
        double angle = Math.toDegrees(Math.atan2(dy, dx)) - startAngle(0, count);
        double normalized = angle - 360.0 * Math.floor(angle / 360.0);
        double inside = normalized % sweep;
        if (inside < GAP / 2 || inside > sweep - GAP / 2) return -1;
        return Math.min(count - 1, (int) (normalized / sweep));
    }

    static int retainSelection(int selected, int next, int count) {
        if (next >= 0 && next < count) return next;
        return selected >= 0 && selected < count ? selected : -1;
    }

    float weight(double dx, double dy) {
        return Mth.clamp((float)((Math.hypot(dx, dy) - inner) / (outer - inner)), 0, 1);
    }

    static float startAngle(int slot, int count) {
        float sweep = 360.0f / count;
        return -90.0f + (slot - .5f) * sweep;
    }

    static int pages(int count) { return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE); }

    void draw(GuiGraphics graphics, Font font, List<String> names, int selected, float weight,
              int page, int pages, double dx, double dy) {
        graphics.flush();
        int count = names.size();
        float sweep = 360.0f / count;
        for (int i = 0; i < count; i++) {
            if (names.get(i).isEmpty()) continue;
            float gap = count == 1 ? 0 : GAP;
            float start = startAngle(i, count) + gap / 2;
            float span = sweep - gap;
            WheelGeometry.drawRing(graphics, x, y, inner, outer, start, span,
                    i == selected ? 0xf02a4558 : 0xe9182633);
            WheelGeometry.drawRing(graphics, x, y, outer - 1, outer, start, span,
                    i == selected ? ACCENT : 0x805a788d);
            if (i == selected && weight > 0) {
                WheelGeometry.drawRing(graphics, x, y, inner, inner + weight * (outer - inner), start, span, 0x80619fba);
            }
        }
        WheelGeometry.drawRing(graphics, x, y, 0, inner - 1, 0, 360, 0xee121d28);
        float labelRadius = inner + (outer - inner) * .52f;
        int textWidth = Math.max(8, (int) Math.min(96, labelRadius * 2 * Math.sin(Math.PI / Math.max(2, count)) * .90));
        for (int i = 0; i < count; i++) {
            if (names.get(i).isEmpty()) continue;
            double angle = Math.toRadians(startAngle(i, count) + sweep / 2);
            int left = Math.round(x + labelRadius * (float) Math.cos(angle));
            int top = Math.round(y + labelRadius * (float) Math.sin(angle)) - font.lineHeight / 2;
            graphics.drawCenteredString(font, fit(font, names.get(i), textWidth), left, top, TEXT);
        }
        if (selected >= 0) {
            graphics.drawCenteredString(font, Math.round(weight * 100) + "%", x, y - font.lineHeight / 2, TEXT);
            drawPlate(graphics, font, names.get(selected), y - outer - 12);
        }
        if (selected < 0 || pages > 1) {
            int labelY = y + outer + 3;
            String text = pages > 1
                    ? Component.translatable("gui.mmdskin.model_morph.wheel_page", page + 1, pages).getString()
                    : Component.translatable("gui.mmdskin.model_morph.wheel_radius").getString();
            drawPlate(graphics, font, text, labelY);
        }
        drawCursor(graphics, dx, dy);
    }

    private void drawCursor(GuiGraphics graphics, double dx, double dy) {
        double scale = outer / Math.max(outer, Math.hypot(dx, dy));
        int px = x + (int) Math.round(dx * scale);
        int py = y + (int) Math.round(dy * scale);
        graphics.fill(px - 4, py - 1, px + 5, py + 2, 0xff08131d);
        graphics.fill(px - 1, py - 4, px + 2, py + 5, 0xff08131d);
        graphics.fill(px - 3, py, px + 4, py + 1, 0xffffffff);
        graphics.fill(px, py - 3, px + 1, py + 4, 0xffffffff);
    }

    private void drawPlate(GuiGraphics graphics, Font font, String name, int top) {
        String text = fit(font, name, outer * 2);
        int half = (font.width(text) + 1) / 2;
        graphics.fill(x - half - 4, top - 2, x + half + 4, top + font.lineHeight + 1, 0xee121d28);
        graphics.drawCenteredString(font, text, x, top, TEXT);
    }

    private static String fit(Font font, String name, int width) {
        if (font.width(name) <= width) return name;
        return font.plainSubstrByWidth(name, Math.max(0, width - font.width("…"))) + "…";
    }
}
