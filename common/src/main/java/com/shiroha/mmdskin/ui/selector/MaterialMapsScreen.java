package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.asset.catalog.MaterialSidecarEditor;
import com.shiroha.mmdskin.asset.catalog.ModelContent;
import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialEntryState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

final class MaterialMapsScreen extends Screen {
    private static final String LANG = "gui.mmdskin.material_maps.";
    private static final String[] CHANNELS = {"diffuse", "normal", "packed", "emission"};
    private enum Choice {
        AUTO(null), ON(true), OFF(false);
        final Boolean value;
        Choice(Boolean value) { this.value = value; }
        static Choice of(Boolean value) { return value == null ? AUTO : value ? ON : OFF; }
    }

    private final MaterialVisibilityScreen parent;
    private final MaterialEntryState material;
    private final Path folder;
    private final EditBox[] paths = new EditBox[4];
    private ModelSidecar.Pbr draft;
    private Choice glow;
    private CycleButton<Choice> pbrButton, glowButton;
    private CycleButton<String> layoutButton;
    private CycleButton<Boolean> flipButton;
    private Component status;
    private final String[] loadedPaths;
    private final boolean initialFlip;
    private int left, top, panelWidth, rowHeight;

    MaterialMapsScreen(MaterialVisibilityScreen parent, BaseModelInstance model, MaterialEntryState material) throws IOException {
        super(Component.translatable(LANG + "title"));
        this.parent = parent;
        this.material = material;
        this.folder = Path.of(model.getModelDir()).toRealPath();
        ModelSidecar sidecar = ModelSidecar.parse(ModelSidecar.read(folder));
        var entry = sidecar.materials().getOrDefault(Integer.toString(material.index()), sidecar.materials().get(material.name()));
        draft = entry == null ? new ModelSidecar.Pbr(null, "", "", "", null, "") : entry.pbr();
        glow = Choice.of(entry == null ? null : entry.emissive());
        var maps = model.loadedMaterialMaps(material.index());
        initialFlip = draft.flipNormalY() != null ? draft.flipNormalY() : maps != null && maps.flipNormalY();
        loadedPaths = maps == null ? new String[]{"", "", "", ""}
                : new String[]{model.loadedDiffuseTexture(material.index()), maps.normal(), maps.packed(),
                Boolean.FALSE.equals(glow.value) ? "" : maps.emission()};
    }

    @Override
    protected void init() {
        if (paths[0] != null) captureDraft();
        panelWidth = Math.min(380, width - 28);
        rowHeight = Math.min(43, Math.max(28, (height - 104) / 4));
        left = (width - panelWidth) / 2;
        top = Math.max(5, (height - (100 + 4 * rowHeight)) / 2);
        int half = (panelWidth - 6) / 2;
        pbrButton = addRenderableWidget(choiceButton("pbr", Choice.of(draft.enabled()), left, top + 21, half));
        glowButton = addRenderableWidget(choiceButton("glow", glow, left + half + 6, top + 21, half));
        String[] values = {draft.diffuse(), draft.normal(), draft.packed(), draft.emission()};
        for (int i = 0; i < paths.length; i++) {
            int index = i, y = top + 53 + i * rowHeight;
            EditBox field = new EditBox(font, left, y, panelWidth - 50, 18, Component.translatable(LANG + CHANNELS[i]));
            field.setMaxLength(240);
            field.setValue(values[i]);
            field.setSuggestion(values[i].isEmpty() ? Component.translatable(LANG + "auto").getString() : null);
            field.setResponder(value -> field.setSuggestion(value.isEmpty() ? Component.translatable(LANG + "auto").getString() : null));
            paths[i] = addRenderableWidget(field);
            addRenderableWidget(Button.builder(Component.translatable(LANG + "browse"), b -> chooseImage(index))
                    .bounds(left + panelWidth - 46, y, 46, 18).build());
        }
        int y = top + 46 + rowHeight * 4;
        String layout = draft.layout().toUpperCase(java.util.Locale.ROOT);
        var layouts = List.of("", "RMO", "MRA", "ORM", "ROUGHNESS");
        layoutButton = addRenderableWidget(CycleButton.<String>builder(value ->
                value.isEmpty() ? Component.translatable(LANG + "auto") : Component.literal(value))
                .withValues(layouts).withInitialValue(layouts.contains(layout) ? layout : "")
                .create(left, y, half, 18, Component.translatable(LANG + "layout")));
        flipButton = addRenderableWidget(CycleButton.onOffBuilder(draft.flipNormalY() == null ? initialFlip : draft.flipNormalY())
                .create(left + half + 6, y, half, 18, Component.translatable(LANG + "flip")));
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), b -> onClose())
                .bounds(left, y + 22, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(LANG + "save"), b -> save())
                .bounds(left + half + 6, y + 22, half, 20).build());
    }

    private CycleButton<Choice> choiceButton(String key, Choice choice, int x, int y, int w) {
        return CycleButton.<Choice>builder(value -> Component.translatable(LANG + value.name().toLowerCase(java.util.Locale.ROOT)))
                .withValues(Choice.values()).withInitialValue(choice)
                .create(x, y, w, 18, Component.translatable(LANG + key));
    }

    private void chooseImage(int index) {
        String file = TinyFileDialogs.tinyfd_openFileDialog(Component.translatable(LANG + CHANNELS[index]).getString(),
                folder.toString() + java.io.File.separator, null, null, false);
        if (file == null) return;
        try {
            Path path = Path.of(file).toRealPath();
            if (!path.startsWith(folder)) throw new IOException();
            paths[index].setValue(folder.relativize(path).toString().replace('\\', '/'));
            status = null;
        } catch (IOException e) {
            status = Component.translatable(LANG + "local_file");
        }
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        if (files.size() != 1) return;
        for (EditBox field : paths) {
            if (!field.isFocused()) continue;
            try {
                Path path = files.get(0).toRealPath();
                if (!path.startsWith(folder)) throw new IOException();
                field.setValue(folder.relativize(path).toString().replace('\\', '/'));
                status = null;
            } catch (IOException e) {
                status = Component.translatable(LANG + "local_file");
            }
            return;
        }
    }

    private void captureDraft() {
        draft = new ModelSidecar.Pbr(pbrButton.getValue().value, paths[1].getValue().strip().replace('\\', '/'),
                paths[2].getValue().strip().replace('\\', '/'), layoutButton.getValue(), flipButton.getValue(),
                paths[3].getValue().strip().replace('\\', '/'), "", "",
                paths[0].getValue().strip().replace('\\', '/'));
        glow = glowButton.getValue();
    }

    private void save() {
        captureDraft();
        try {
            for (String path : List.of(draft.diffuse(), draft.normal(), draft.packed(), draft.emission())) {
                if (!path.isEmpty() && (!ModelContent.validRelativePath(path)
                        || !Files.isRegularFile(folder.resolve(path)) || !folder.resolve(path).toRealPath().startsWith(folder))) {
                    status = Component.translatable(LANG + "local_file");
                    return;
                }
            }
            if (!draft.packed().isEmpty() && draft.layout().isEmpty()
                    && !draft.packed().toLowerCase(java.util.Locale.ROOT).matches(".*_(rmo|mra|orm|roughness)\\.[^.]+")) {
                status = Component.translatable(LANG + "layout_required");
                return;
            }
            BaseModelInstance model = parent.editorModel();
            if (model == null || model.getModelHandle() == 0 || !Path.of(model.getModelDir()).toRealPath().equals(folder)
                    || !model.supportsMaterialMaps(material.index())) {
                status = Component.translatable("message.mmdskin.player.model_not_found");
                return;
            }
            var sidecar = MaterialSidecarEditor.save(folder, material.index(), material.name(), draft, glow.value);
            model.applySidecar(sidecar);
            onClose();
        } catch (IOException | RuntimeException ex) {
            org.apache.logging.log4j.LogManager.getLogger(MaterialMapsScreen.class).warn("Could not save material sidecar", ex);
            status = Component.translatable(LANG + "save_failed");
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        graphics.drawString(font, font.plainSubstrByWidth(title.getString() + "  " + material.name(), panelWidth),
                left, top + 2, 0xFFF0F2F7);
        for (int i = 0; i < paths.length; i++) {
            String resolved = loadedPaths[i].isEmpty() ? Component.translatable(LANG + "empty").getString()
                    : Path.of(loadedPaths[i]).getFileName().toString();
            String label = Component.translatable(LANG + CHANNELS[i]).getString() + "  ·  " + resolved;
            graphics.drawString(font, font.plainSubstrByWidth(label, panelWidth), left, paths[i].getY() - 10, 0xFFD0D4DD);
        }
        if (status != null) graphics.drawString(font, font.plainSubstrByWidth(status.getString(), panelWidth),
                    left, top + 89 + rowHeight * 4, 0xFFFFAAAA);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() { minecraft.setScreen(parent); }

    @Override
    public boolean isPauseScreen() { return false; }
}
