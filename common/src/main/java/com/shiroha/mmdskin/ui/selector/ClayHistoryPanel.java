package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

final class ClayHistoryPanel {
    private static final int ROW_HEIGHT = 35;
    private static final int TOP = 10;
    private static final int LEFT = 10;
    private final Predicate<List<ClayStroke>> save;
    private List<ClayStroke> strokes;
    private int first;
    private int width;
    private int height;

    ClayHistoryPanel(List<ClayStroke> strokes, Predicate<List<ClayStroke>> save) {
        this.strokes = List.copyOf(strokes);
        this.save = save;
    }

    void layout(int width, int height) {
        this.width = width;
        this.height = height;
        first = Math.min(first, maxScroll());
    }

    void add(ClayStroke stroke) {
        List<ClayStroke> next = new ArrayList<>(strokes);
        next.add(stroke);
        if (replace(next)) first = maxScroll();
    }

    void render(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
        TranslucentTrayChrome.drawPanel(graphics, LEFT, TOP, width, height);
        graphics.drawString(font, Component.translatable("gui.mmdskin.clay.title"),
                LEFT + 5, TOP + 6, TranslucentTrayChrome.TITLE_TEXT, false);
        if (strokes.isEmpty()) {
            graphics.drawWordWrap(font, Component.translatable("gui.mmdskin.clay.empty"),
                    LEFT + 5, TOP + 20, width - 10, TranslucentTrayChrome.SUBTITLE_TEXT);
        }
        for (int index = first; index < Math.min(first + visibleRows(), strokes.size()); index++) {
            ClayStroke stroke = strokes.get(index);
            int y = rowY(index);
            graphics.drawString(font, font.plainSubstrByWidth(stroke.bone(), width - 12), LEFT + 6, y,
                    TranslucentTrayChrome.BODY_TEXT, false);
            graphics.drawCenteredString(font, Math.round(stroke.strength() * 100) + "%", LEFT + (width - 36) / 2, y + 16,
                    TranslucentTrayChrome.SUBTITLE_TEXT);
            button(graphics, font, "-", LEFT + 5, y + 12, 16, mouseX, mouseY);
            button(graphics, font, "+", LEFT + width - 57, y + 12, 16, mouseX, mouseY);
            button(graphics, font, Component.translatable("gui.mmdskin.clay.remove").getString(),
                    LEFT + width - 37, y + 12, 32, mouseX, mouseY);
        }
    }

    boolean click(double mouseX, double mouseY) {
        if (!contains(mouseX, mouseY)) return false;
        int localY = (int) mouseY - rowY(first);
        if (localY < 0 || localY % ROW_HEIGHT < 12 || localY % ROW_HEIGHT >= 28) return true;
        int index = first + localY / ROW_HEIGHT;
        if (index >= strokes.size() || index >= first + visibleRows()) return true;
        List<ClayStroke> next = new ArrayList<>(strokes);
        ClayStroke stroke = next.get(index);
        if (mouseX >= LEFT + width - 37 && mouseX < LEFT + width - 5) {
            next.remove(index);
        } else if (mouseX >= LEFT + 5 && mouseX < LEFT + 21) {
            next.set(index, withStrength(stroke, stroke.strength() - 0.1f));
        } else if (mouseX >= LEFT + width - 57 && mouseX < LEFT + width - 41) {
            next.set(index, withStrength(stroke, stroke.strength() + 0.1f));
        } else {
            return true;
        }
        replace(next);
        return true;
    }

    boolean scroll(double mouseX, double mouseY, double delta) {
        if (!contains(mouseX, mouseY)) return false;
        first = Math.max(0, Math.min(maxScroll(), first - (int) Math.signum(delta)));
        return true;
    }

    boolean contains(double x, double y) {
        return x >= LEFT && x < LEFT + width && y >= TOP && y < TOP + height;
    }

    private boolean replace(List<ClayStroke> next) {
        if (!save.test(next)) return false;
        strokes = List.copyOf(next);
        first = Math.min(first, maxScroll());
        return true;
    }

    private static ClayStroke withStrength(ClayStroke stroke, float strength) {
        return new ClayStroke(stroke.bone(), stroke.x(), stroke.y(), stroke.z(),
                Math.max(0f, Math.min(2f, strength)));
    }

    private int visibleRows() {
        return Math.max(0, (height - 22) / ROW_HEIGHT);
    }

    private int maxScroll() {
        return Math.max(0, strokes.size() - visibleRows());
    }

    private int rowY(int index) {
        return TOP + 22 + (index - first) * ROW_HEIGHT;
    }

    private static void button(GuiGraphics graphics, Font font, String label, int x, int y, int width,
                               int mouseX, int mouseY) {
        boolean hovered = mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + 16;
        TranslucentTrayChrome.drawButton(graphics, font, x, y, width, 16, label, hovered, true);
    }
}
