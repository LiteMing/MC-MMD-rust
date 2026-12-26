package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.player.sync.MorphEditClient.Target;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.expression.ModelMorphCatalog.MorphEntry;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialScreenContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** The material screen owns the widgets, focus, drag capture and persistence lifecycle. */
final class ModelMorphPanel {
    private static final String LANG = "gui.mmdskin.model_morph.";
    private final MaterialScreenContext context;
    private final List<MorphEntry> all;
    private Map<String, Float> weights = Map.of();
    private Target target;
    private final List<MorphSlider> sliders = new ArrayList<>();
    private final Consumer<AbstractWidget> add, remove;
    private final Font font;
    private final java.util.function.IntConsumer selectMorph;
    private Set<Integer> partMorphs;
    private List<MorphEntry> filtered = List.of();
    private String partName = "", query = "";
    private int page, capacity, width, height;
    private static final int LEFT = 14, TOP = 34;
    private Button previous, next, reset;
    private final MorphEditHistory history;
    private MorphSlider dragging;
    private boolean nonDefaultOnly;

    ModelMorphPanel(MaterialScreenContext context, Font font, Consumer<AbstractWidget> add, Consumer<AbstractWidget> remove,
                    java.util.function.IntConsumer selectMorph, MorphEditHistory history) {
        this.history = history;
        this.selectMorph = selectMorph;
        this.context = context;
        this.font = font;
        this.add = add;
        this.remove = remove;
        all = ModelMorphCatalog.getOrCreate(context.modelHandle()).entries();
        target = MorphEditClient.target(context.modelHandle());
        weights = MorphEditClient.weights(target);
    }

    void layout(int panelWidth, int screenHeight) {
        cancel();
        width = panelWidth - 8;
        height = screenHeight;
        capacity = Math.max(1, (height - 145) / 22);
        sliders.clear();
        var search = new EditBox(font, LEFT, TOP + 27, width, 17, Component.translatable(LANG + "search"));
        search.setHint(Component.translatable(LANG + "search"));
        search.setValue(query);
        search.setResponder(value -> { query = value; page = 0; filter(); });
        add.accept(search);
        add.accept(Button.builder(filterLabel(), button -> {
            nonDefaultOnly = !nonDefaultOnly;
            page = 0;
            button.setMessage(filterLabel());
            filter();
        }).bounds(LEFT, TOP + 47, width, 17).build());
        int bottom = height - 33;
        previous = Button.builder(Component.literal("<"), b -> { page--; rebuildRows(); }).bounds(LEFT, bottom, 21, 17).build();
        next = Button.builder(Component.literal(">"), b -> { page++; rebuildRows(); }).bounds(LEFT + 24, bottom, 21, 17).build();
        add.accept(previous);
        add.accept(next);
        reset = Button.builder(Component.translatable(LANG + "reset"), b -> resetWeights())
                .bounds(LEFT + 49, bottom, width - 49, 17).build();
        add.accept(reset);
        filter();
        refresh();
    }

    boolean contains(double x, double y) {
        return x >= LEFT - 4 && x <= LEFT + width + 4 && y >= TOP - 4 && y < height - 10;
    }

    boolean scroll(double x, double y, double delta) {
        if (!contains(x, y)) return false;
        if (dragging != null) return true;
        page += (int) -Math.signum(delta);
        rebuildRows();
        return true;
    }

    void select(ModelPartPicker.Hit hit, String name) {
        partName = name;
        partMorphs = null;
        if (hit != null) {
            partMorphs = new HashSet<>();
            int[] indices = NativeFunc.GetInst().GetTriangleMorphs(context.modelHandle(), hit.firstIndex(), hit.material());
            if (indices != null) for (int index : indices) partMorphs.add(index);
        }
        page = 0;
        filter();
    }

    private Component filterLabel() {
        return Component.translatable(LANG + (nonDefaultOnly ? "non_default_on" : "non_default"));
    }

    private void filter() {
        String find = query.strip().toLowerCase(Locale.ROOT);
        filtered = matching(all, partMorphs, weights, nonDefaultOnly, find);
        rebuildRows();
    }

    static List<MorphEntry> matching(List<MorphEntry> entries, Set<Integer> part, Map<String, Float> weights,
                                     boolean nonDefault, String find) {
        return entries.stream().filter(e -> part == null || part.contains(e.index()))
                .filter(e -> !nonDefault || weights.getOrDefault(e.originalName(), 0f) > 0f)
                .filter(e -> e.originalName().toLowerCase(Locale.ROOT).contains(find)).toList();
    }

    private void rebuildRows() {
        sliders.forEach(remove);
        sliders.clear();
        int pages = Math.max(1, (filtered.size() + capacity - 1) / capacity);
        page = Mth.clamp(page, 0, pages - 1);
        previous.active = page > 0;
        next.active = page + 1 < pages;
        for (int i = 0; i < capacity && page * capacity + i < filtered.size(); i++) {
            var morph = filtered.get(page * capacity + i);
            var slider = new MorphSlider(morph, TOP + 68 + i * 22);
            sliders.add(slider);
            add.accept(slider);
        }
    }

    private final class MorphSlider extends AbstractSliderButton {
        private final MorphEntry morph;
        private float proposed;

        MorphSlider(MorphEntry morph, int y) {
            super(LEFT, y, ModelMorphPanel.this.width, 20, Component.empty(), 0);
            this.morph = morph;
            sync();
        }

        void sync() {
            proposed = weights.getOrDefault(morph.originalName(), 0f);
            value = proposed;
            updateMessage();
        }

        @Override public void onClick(double x, double y) {
            selectMorph.accept(morph.index());
            super.onClick(x, y);
        }
        @Override public boolean keyPressed(int key, int scan, int modifiers) {
            if (!active) return false;
            boolean handled = super.keyPressed(key, scan, modifiers);
            if (handled) save();
            return handled;
        }
        @Override protected void updateMessage() {
            String suffix = "  " + Math.round(value * 100) + "%";
            setMessage(Component.literal(font.plainSubstrByWidth(morph.originalName(),
                    getWidth() - 12 - font.width(suffix)) + suffix));
        }
        @Override protected void applyValue() {
            if (!active || MorphEditClient.busy(target)) return;
            dragging = this;
            proposed = Math.round(value * 100) / 100f;
            MorphEditClient.preview(target, morph.index(), proposed);
        }
    }

    private void resetWeights() {
        var originals = new HashMap<String, Float>();
        var updates = new HashMap<String, Float>();
        for (var morph : filtered) {
            String key = morph.originalName();
            if (weights.getOrDefault(key, 0f) == 0) continue;
            originals.put(key, weights.get(key));
            updates.put(key, 0f);
        }
        if (!updates.isEmpty()) history.submit(target, originals, updates, null);
        refresh();
    }

    private void refresh() {
        var current = MorphEditClient.target(context.modelHandle());
        if (current != target) {
            cancel();
            target = current;
            history.clear();
        }
        var latest = MorphEditClient.weights(target);
        if (dragging != null && weights != latest) {
            String key = dragging.morph.originalName();
            if (!weights.getOrDefault(key, 0f).equals(latest.getOrDefault(key, 0f))) cancel();
        }
        if (dragging == null && weights != latest) {
            var previous = weights;
            weights = latest;
            if (nonDefaultOnly && !previous.equals(weights)) filter();
            else if (!previous.equals(weights)) sliders.forEach(MorphSlider::sync);
        }
        boolean enabled = target != null && target.mode() != MorphEditClient.Mode.READ_ONLY && !MorphEditClient.busy(target);
        reset.active = enabled;
        for (var slider : sliders) slider.active = enabled;
    }

    void draw(GuiGraphics graphics) {
        refresh();
        TranslucentTrayChrome.drawPanel(graphics, LEFT - 4, TOP - 4, width + 8, height - TOP - 6);
        graphics.drawString(font, Component.translatable(LANG + "title"), LEFT, TOP, TranslucentTrayChrome.TITLE_TEXT);
        String scope = target != null && target.mode() == MorphEditClient.Mode.READ_ONLY
                ? Component.translatable(LANG + "unsupported").getString()
                : MorphEditClient.busy(target) ? Component.translatable(LANG + "pending").getString()
                : partMorphs == null ? Component.translatable(LANG + "all").getString() : partName;
        graphics.drawString(font, font.plainSubstrByWidth(scope + " · " + filtered.size(), width),
                LEFT, TOP + 13, TranslucentTrayChrome.SUBTITLE_TEXT);
        if (filtered.isEmpty()) graphics.drawCenteredString(font, Component.translatable(LANG + "empty"),
                LEFT + width / 2, TOP + 72, TranslucentTrayChrome.DETAIL_TEXT);
    }

    void cancel() {
        if (dragging == null) return;
        MorphEditClient.clearPreview(context.modelHandle());
        dragging.sync();
        dragging = null;
    }

    void save() {
        if (dragging == null) return;
        String name = dragging.morph.originalName();
        float proposed = dragging.proposed;
        cancel();
        float previous = weights.getOrDefault(name, 0f);
        if (previous != proposed) history.submit(target, Map.of(name, previous), Map.of(name, proposed), null);
        refresh();
    }
}
