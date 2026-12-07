package com.shiroha.mmdskin.bridge.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Decodes the quoted bone-name array returned by the native model query. */
public final class NativeBoneNames {
    private NativeBoneNames() {}

    public static List<String> parse(String payload) {
        if (payload == null) return List.of();
        String array = payload.strip();
        if (array.length() < 2 || array.charAt(0) != '[' || array.charAt(array.length() - 1) != ']') {
            return List.of();
        }

        List<String> names = new ArrayList<>();
        // GetBoneNames only escapes quotes. Scan from the closing quote so a literal
        // trailing backslash cannot hide it. The opening quote follows '[' or ','.
        int end = previousNonWhitespace(array, array.length() - 2);
        while (end > 0) {
            if (array.charAt(end) != '"') return List.of();
            int start = end - 1;
            while (start > 0 && (array.charAt(start) != '"' || array.charAt(start - 1) == '\\')) {
                start--;
            }
            if (start == 0) return List.of();
            names.add(array.substring(start + 1, end).replace("\\\"", "\""));

            int separator = previousNonWhitespace(array, start - 1);
            if (separator == 0) break;
            if (array.charAt(separator) != ',') return List.of();
            end = previousNonWhitespace(array, separator - 1);
            if (end == 0) return List.of();
        }
        Collections.reverse(names);
        return List.copyOf(names);
    }

    private static int previousNonWhitespace(String text, int index) {
        while (Character.isWhitespace(text.charAt(index))) index--;
        return index;
    }
}
