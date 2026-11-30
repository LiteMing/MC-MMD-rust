package com.shiroha.mmdskin.ui.selector;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** Keeps the query when Minecraft rebuilds a screen or a child editor closes. */
public final class SelectorSearch<T> {
    private final Function<T, String> name;
    private final String hint;
    private String query = "";
    private List<T> source = List.of(), results = List.of();

    public SelectorSearch(Function<T,String> name, String hint) {
        this.name = name;
        this.hint = hint;
    }

    public List<T> results() { return results; }

    public void update(List<T> entries) {
        source = entries;
        String needle = query.strip().toLowerCase(Locale.ROOT);
        results = needle.isEmpty() ? source : source.stream().filter(entry -> {
            String label = name.apply(entry);
            return label != null && label.toLowerCase(Locale.ROOT).contains(needle);
        }).toList();
    }

    public EditBox field(Font font, int x, int y, int width, Runnable resetScroll) {
        var label = Component.translatable(hint);
        var box = new EditBox(font, x, y, width, 17, label);
        box.setHint(label);
        box.setValue(query);
        box.setResponder(value -> {
            query = value;
            update(source);
            resetScroll.run();
        });
        return box;
    }
}
