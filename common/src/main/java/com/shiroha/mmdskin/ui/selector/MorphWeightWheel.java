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
    private static final int POINTER = 0xee101e30;

    record Sector(String name, float weight) {
        Sector {
            weight = Float.isFinite(weight) ? Mth.clamp(weight, 0, 1) : 0;
        }
        String percent() { return Math.round(weight * 100) + "%"; }
        int fill() {
            if (weight < .35f) return blend(0xff194c86, 0xff207ea5, weight / .35f);
            if (weight < .60f) return blend(0xff207ea5, 0xff80bbac, (weight - .35f) / .25f);
            return blend(0xff80bbac, 0xffffd25a, (weight - .60f) / .4f);
        }
        int progress() { return blend(0xff6ac7ff, 0xffffdd61, weight); }
        int remaining() {
            // Keep both sides of the moving edge legible under the same label.
            if (weight < .35f) return blend(fill(), 0xff101e30, .65f);
            return blend(fill(), 0xff7b8998, .70f);
        }
        int ink() { return weight < .35f ? 0xffffffff : 0xff000000; }
        private static int blend(int from, int to, float t) {
            int result = 0xff000000;
            for (int shift = 0; shift < 24; shift += 8) {
                int a = from >> shift & 255, b = to >> shift & 255;
                result |= Math.round(a + t * (b - a)) << shift;
            }
            return result;
        }
    }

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

    float progressRadius(Sector sector) {
        return inner + (outer - inner) * sector.weight();
    }

    void drawSector(GuiGraphics graphics, Sector sector, float start, float span) {
        float radius = progressRadius(sector);
        if (radius < outer) WheelGeometry.drawRing(graphics, x, y, radius, outer, start, span, sector.remaining());
        if (radius > inner) WheelGeometry.drawRing(graphics, x, y, inner, radius, start, span, sector.fill());
    }

    static float startAngle(int slot, int count) {
        float sweep = 360.0f / count;
        return -90.0f + (slot - .5f) * sweep;
    }

    static int pages(int count) { return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE); }

    void draw(GuiGraphics graphics, Font font, List<Sector> sectors, int selected,
              int page, int pages, double dx, double dy) {
        if (sectors.isEmpty()) return;
        graphics.flush();
        int count = sectors.size();
        float sweep = 360.0f / count;
        float gap = count == 1 ? 0 : GAP;
        float span = sweep - gap;
        WheelGeometry.drawRing(graphics, x, y, 0, inner - 1, 0, 360, 0xf5121d28);
        for (int i = 0; i < count; i++) {
            Sector sector = sectors.get(i);
            if (sector.name().isEmpty()) continue;
            float start = startAngle(i, count) + gap / 2;
            drawSector(graphics, sector, start, span);
            if (i == selected) {
                WheelGeometry.drawRing(graphics, x, y, outer + 1, outer + 3, start, span, 0xffffffff);
                WheelGeometry.drawRing(graphics, x, y, Math.max(0, inner - 2), inner, start, span, 0xffffffff);
            }
        }
        float scale = Mth.clamp(outer / 68f, .55f, 1f);
        float labelRadius = (inner + outer) * .5f - 2;
        for (int i = 0; i < count; i++) {
            Sector sector = sectors.get(i);
            if (sector.name().isEmpty()) continue;
            double angle = Math.toRadians(startAngle(i, count) + sweep / 2);
            float cx = x + labelRadius * (float) Math.cos(angle);
            float cy = y + labelRadius * (float) Math.sin(angle);
            int maxWidth = (int) (Math.min(outer * .50f, labelRadius * 1.65f
                    * Math.sin(Math.PI / Math.max(2, count))) / scale);
            graphics.pose().pushPose();
            graphics.pose().translate(Math.round(cx), Math.round(cy), 0);
            graphics.pose().scale(scale, scale, 1);
            String label = fit(font, sector.name(), maxWidth);
            String percent = sector.percent();
            graphics.drawString(font, label, -font.width(label) / 2, -font.lineHeight, sector.ink(), false);
            graphics.drawString(font, percent, -font.width(percent) / 2, 1, sector.ink(), false);
            graphics.pose().popPose();
        }
        boolean focused = selected >= 0 && !sectors.get(selected).name().isEmpty();
        if (focused) {
            var sector = sectors.get(selected);
            graphics.pose().pushPose();
            graphics.pose().translate(x, y, 0);
            graphics.pose().scale(scale, scale, 1);
            graphics.drawCenteredString(font, sector.percent(), 0, -font.lineHeight / 2, sector.progress());
            graphics.pose().popPose();
            drawPlate(graphics, font, sector.name(), y - outer - 12);
        }
        if (!focused || pages > 1) {
            int labelY = y + outer + 3;
            String text = pages > 1
                    ? Component.translatable("gui.mmdskin.model_morph.wheel_page", page + 1, pages).getString()
                    : Component.translatable("gui.mmdskin.model_morph.wheel_radius").getString();
            drawPlate(graphics, font, text, labelY);
        }
        if (focused && Math.hypot(dx, dy) >= inner) {
            // Show direction on the rim without covering the name or percentage at mid travel.
            float direction = (float) Math.toDegrees(Math.atan2(dy, dx));
            graphics.flush();
            WheelGeometry.drawRing(graphics, x, y, outer - 4, outer + 3, direction - 2.5f, 5, POINTER);
            WheelGeometry.drawRing(graphics, x, y, outer - 3, outer + 2, direction - 1.25f, 2.5f, 0xffffffff);
        } else if (!focused) drawCursor(graphics, dx, dy);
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
