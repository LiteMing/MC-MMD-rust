package com.shiroha.mmdskin.semantics;

import com.shiroha.mmdskin.compat.cchat.SpeechMorphResolver;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMorphResolver;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Client runtime association between loaded model handles and semantic data. */
public final class ModelSemanticsRuntime {
    private static final ConcurrentHashMap<Long, Binding> HANDLES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> HASHES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Path> FOLDERS = new ConcurrentHashMap<>();
    private static final AtomicLong REVISION = new AtomicLong();
    private static volatile ModelSemanticsStore store;
    private ModelSemanticsRuntime() {}
    private record Binding(String modelId, String hash, Path folder) {}
    public static void configureStore(ModelSemanticsStore value) { store = value; }
    public static void bindHandle(long handle, String modelId, String hash, Path folder) {
        if (handle == 0 || hash == null || !hash.matches("[0-9a-f]{64}")) return;
        HANDLES.put(handle, new Binding(modelId, hash, folder)); HASHES.put(modelId, hash); FOLDERS.put(modelId, folder);
    }
    public static void unbindHandle(long handle) { HANDLES.remove(handle); }
    public static ModelSemantics semanticsForHandle(long handle) {
        Binding binding = HANDLES.get(handle); ModelSemanticsStore current = store;
        if (binding == null || current == null) return null;
        try { return current.get(binding.hash(), binding.folder()); } catch (IOException | RuntimeException e) { return null; }
    }
    public static String hashForHandle(long handle) { Binding b = HANDLES.get(handle); return b == null ? "" : b.hash(); }
    public static long revision() { return REVISION.get(); }
    public static void onSemanticsChanged(String hash) {
        REVISION.incrementAndGet();
        HANDLES.forEach((handle, binding) -> { if (binding.hash().equals(hash)) {
            DigitalHumanMorphResolver.invalidate(handle); SpeechMorphResolver.invalidate(handle);
        }});
    }
}
