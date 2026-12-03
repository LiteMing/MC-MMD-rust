package com.shiroha.mmdskin.ui.selector;

import java.lang.reflect.Method;
import java.util.Locale;

/** Uses Just Enough Characters' pinyin matcher when it is present, with plain text fallback. */
final class PinyinSearchMatcher {
    private static final Method JEC_CONTAINS = findJecMatcher();

    private PinyinSearchMatcher() {
    }

    static boolean contains(String candidate, String query) {
        if (candidate == null || query == null) return false;
        Method matcher = JEC_CONTAINS;
        if (matcher != null) {
            try {
                if (Boolean.TRUE.equals(matcher.invoke(null, candidate, query))) return true;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            }
        }
        return candidate.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT));
    }

    private static Method findJecMatcher() {
        String className = "me.towdium.jecharacters.utils.Match";
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        ClassLoader ownLoader = PinyinSearchMatcher.class.getClassLoader();
        Method matcher = loadJecMatcher(className, contextLoader);
        if (matcher != null || ownLoader == contextLoader) return matcher;
        return loadJecMatcher(className, ownLoader);
    }

    private static Method loadJecMatcher(String className, ClassLoader loader) {
        try {
            Class<?> matchClass = Class.forName(className, true, loader);
            return matchClass.getMethod("contains", String.class, CharSequence.class);
        } catch (ReflectiveOperationException | LinkageError | SecurityException ignored) {
            return null;
        }
    }
}
