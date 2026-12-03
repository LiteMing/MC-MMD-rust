package com.shiroha.mmdskin.ui.selector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SelectorSearchTest {
    @Test
    void delegatesPinyinQueriesToTheConfiguredMatcher() {
        AtomicReference<String> seenQuery = new AtomicReference<>();
        SelectorSearch<String> search = new SelectorSearch<>(value -> value, "search",
                (value, query) -> {
                    seenQuery.set(query);
                    return value.equals("幽々子") && query.equals("youyouzi");
                });
        search.update(List.of("幽々子", "咲夜"));

        search.setQuery("youyouzi");

        assertEquals("youyouzi", seenQuery.get());
        assertEquals(List.of("幽々子"), search.results());
    }

    @Test
    void preservesCaseInsensitiveSubstringSearchWithoutJec() {
        SelectorSearch<String> search = new SelectorSearch<>(value -> value, "search");
        search.update(List.of("Yuyuko Saigyouji", "Sakuya Izayoi"));

        search.setQuery("SAIGYOUJI");

        assertEquals(List.of("Yuyuko Saigyouji"), search.results());
    }
}
