package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

final class ModelEntityPanel {
    private static final int ROW_HEIGHT = 26;
    private static final int ROW_STEP = 28;

    private List<ModelEntityTarget> targets = List.of();
    private int x, y, width, height;
    private float scroll, targetScroll;

    void setTargets(List<ModelEntityTarget> targets) {
        this.targets = targets;
        clampScroll();
    }

    void layout(int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        clampScroll();
    }

    boolean contains(double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    boolean scroll(double mouseX, double mouseY, double delta) {
        if (!contains(mouseX, mouseY)) return false;
        targetScroll = Mth.clamp(targetScroll - (float) delta * ROW_STEP, 0f, maxScroll());
        return true;
    }

    ModelEntityTarget targetAt(double mouseX, double mouseY) {
        if (!contains(mouseX, mouseY) || mouseY < listTop() || mouseY >= listBottom()) return null;
        int localY = (int) mouseY - firstRowY();
        if (localY < 0 || localY % ROW_STEP >= ROW_HEIGHT) return null;
        int index = localY / ROW_STEP;
        return index < targets.size() ? targets.get(index) : null;
    }

    void draw(GuiGraphics graphics, Font font, UUID selected, int mouseX, int mouseY) {
        scroll = Mth.lerp(0.24f, scroll, targetScroll);
        if (Math.abs(scroll - targetScroll) < 0.25f) scroll = targetScroll;

        TranslucentTrayChrome.drawPanel(graphics, x, y, width, height);
        graphics.drawString(font, Component.translatable("gui.mmdskin.model_selector.targets"),
                x + 5, y + 4, TranslucentTrayChrome.TITLE_TEXT, false);
        int top = listTop(), bottom = listBottom();
        if (bottom <= top) return;
        TranslucentTrayChrome.fillListArea(graphics, x + 3, top, width - 6, bottom - top);
        graphics.enableScissor(x + 3, top, x + width - 3, bottom);
        int rowY = firstRowY();
        ModelEntityTarget hovered = targetAt(mouseX, mouseY);
        for (ModelEntityTarget target : targets) {
            if (rowY >= bottom) break;
            if (rowY + ROW_HEIGHT > top) {
                graphics.fill(x + 4, rowY, x + width - 5, rowY + ROW_HEIGHT,
                        TranslucentTrayChrome.cardBackground(target.uuid().equals(selected), target == hovered));
                graphics.drawString(font, font.plainSubstrByWidth(target.displayName(), width - 16), x + 7, rowY + 4,
                        target.localPlayer() ? TranslucentTrayChrome.ACCENT : TranslucentTrayChrome.BODY_TEXT, false);
                boolean hasModel = target.modelName() != null;
                String model = hasModel ? ModelCatalogEntry.displayNameForId(target.modelName())
                        : Component.translatable("gui.mmdskin.model_selector.unbound").getString();
                graphics.drawString(font, font.plainSubstrByWidth(model, width - 16), x + 7, rowY + 14,
                        hasModel ? TranslucentTrayChrome.SUBTITLE_TEXT : TranslucentTrayChrome.MUTED_TEXT, false);
            }
            rowY += ROW_STEP;
        }
        if (targets.isEmpty()) {
            String empty = Component.translatable("gui.mmdskin.model_selector.no_targets").getString();
            graphics.drawCenteredString(font, font.plainSubstrByWidth(empty, width - 12),
                    x + width / 2, (top + bottom) / 2 - 4, TranslucentTrayChrome.MUTED_TEXT);
        }
        graphics.disableScissor();

        float maxScroll = maxScroll();
        if (maxScroll > 0f) {
            int viewport = bottom - top;
            int thumbHeight = Math.max(12, viewport * viewport / (viewport + (int) maxScroll));
            int thumbY = top + Math.round((viewport - thumbHeight) * scroll / maxScroll);
            graphics.fill(x + width - 5, thumbY, x + width - 3, thumbY + thumbHeight, TranslucentTrayChrome.ACCENT);
        }
    }

    private int listTop() {
        return y + 17;
    }

    private int listBottom() {
        return y + height - 4;
    }

    private int firstRowY() {
        return listTop() + 2 - Math.round(scroll);
    }

    private float maxScroll() {
        return Math.max(0, targets.size() * ROW_STEP + 2 - (listBottom() - listTop()));
    }

    private void clampScroll() {
        targetScroll = Mth.clamp(targetScroll, 0f, maxScroll());
        scroll = Mth.clamp(scroll, 0f, maxScroll());
    }
}
