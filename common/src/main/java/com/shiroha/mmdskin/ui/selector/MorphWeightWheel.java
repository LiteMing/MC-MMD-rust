package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.ui.wheel.WheelGeometry;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** Angle chooses a morph once. Radius controls its absolute weight. */
record MorphWeightWheel(int x, int y, int inner, int outer) {
    static final int PAGE_SIZE = 6;
    private static final int MARGIN = 14;
    private static final int MOVEMENT = 4;
    private static final float GAP = 3.0f;
    private static final int TEXT = 0xffeff8fb;
    private static final int ACCENT = 0xff9eddf6;

    static MorphWeightWheel at(double clickX, double clickY, int width, int height) {
        int radius = Math.max(4, Math.min(72, (Math.min(width, height) - 2 * MARGIN) / 2));
        int inset = radius + MARGIN;
        int x = width < inset * 2 ? width / 2 : Mth.clamp((int)Math.round(clickX), inset, width - inset);
        int y = height < inset * 2 ? height / 2 : Mth.clamp((int)Math.round(clickY), inset, height - inset);
        return new MorphWeightWheel(x, y, Math.max(1, Math.round(radius * .32f)), radius);
    }

    int choose(double mouseX, double mouseY, double clickX, double clickY, int count) {
        if (count == 0 || Math.hypot(mouseX - clickX, mouseY - clickY) < MOVEMENT) return -1;
        double radius = distance(mouseX, mouseY);
        if (radius < inner || distance(clickX, clickY) > inner && radius > outer) return -1;
        double sweep = 360.0 / count;
        double angle = Math.toDegrees(Math.atan2(mouseY - y, mouseX - x)) - startAngle(0, count);
        double normalized = angle - 360.0 * Math.floor(angle / 360.0);
        double inside = normalized % sweep;
        if (inside < GAP / 2 || inside > sweep - GAP / 2) return -1;
        return Math.min(count - 1, (int) (normalized / sweep));
    }

    static int retainSelection(int selected, int next, int count) {
        if (next >= 0 && next < count) return next;
        return selected >= 0 && selected < count ? selected : -1;
    }

    float weight(double mouseX, double mouseY) {
        return Mth.clamp((float)((distance(mouseX, mouseY) - inner) / (outer - inner)), 0, 1);
    }

    private double distance(double mouseX, double mouseY) {
        return Math.hypot(mouseX - x, mouseY - y);
    }

    static float startAngle(int slot, int count) {
        float sweep = 360.0f / count;
        return -90.0f + (slot - .5f) * sweep;
    }

    static int pages(int count) { return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE); }

    void draw(GuiGraphics graphics, Font font, List<String> names, int selected, float weight, int page, int pages) {
        graphics.flush();
        int count = names.size();
        float sweep = 360.0f / count;
        for (int i = 0; i < count; i++) {
            if (names.get(i).isEmpty()) continue;
            float start = startAngle(i, count) + GAP / 2;
            float span = sweep - GAP;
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
        int textWidth = Math.max(8, (int) Math.min(96, labelRadius * 2 * Math.sin(Math.toRadians(sweep / 2)) * .90));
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
        } else {
            int labelY = y + outer + 3;
            String text = pages > 1
                    ? Component.translatable("gui.mmdskin.model_morph.wheel_page", page + 1, pages).getString()
                    : Component.translatable("gui.mmdskin.model_morph.wheel_radius").getString();
            drawPlate(graphics, font, text, labelY);
        }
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
