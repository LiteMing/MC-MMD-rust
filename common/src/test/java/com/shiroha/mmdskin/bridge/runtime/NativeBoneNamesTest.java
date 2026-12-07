package com.shiroha.mmdskin.bridge.runtime;

import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NativeBoneNamesTest {
    @Test
    void preservesRawNamesAndIndicesInTheNativeQuoteOnlyFormat() {
        List<String> names = List.of("", "頭", "PMX\\node\\rig\\turn\\u0123", "ends in slash\\",
                "literal\\\\slashes", "quote\",", "a\\\"b", "line\nbreak", "[brackets], comma", "😀", "\\", "");
        String payload = names.stream().map(name -> "\"" + name.replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "[", "]"));

        assertEquals(names, NativeBoneNames.parse(payload));
        assertEquals(List.of("ends in slash\\"), NativeBoneNames.parse("[\"ends in slash\\\"]"));
        assertEquals(List.of("Head", " Neck "), NativeBoneNames.parse(" [ \"Head\", \" Neck \" ] "));
    }

    @Test
    void rejectsMalformedBoneArrays() {
        for (String malformed : List.of("", "not-json", "[head]", "[\"head]", "[\"head\",]",
                "[,\"head\"]", "[\"head\" \"neck\"]", "[\"head\",42]")) {
            assertEquals(List.of(), NativeBoneNames.parse(malformed), malformed);
        }
        assertEquals(List.of(), NativeBoneNames.parse(null));
        assertEquals(List.of(), NativeBoneNames.parse("[]"));
    }
}
