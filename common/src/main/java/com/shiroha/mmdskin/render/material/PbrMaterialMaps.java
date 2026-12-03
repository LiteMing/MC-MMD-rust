package com.shiroha.mmdskin.render.material;

import com.shiroha.mmdskin.asset.catalog.ModelContent;
import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Resolves material-local maps once, against the model's own texture files. */
public record PbrMaterialMaps(String normal, String packed, Layout layout, boolean flipNormalY, String emission, String faceSdf, String hairAniso) {
    public PbrMaterialMaps(String normal, String packed, Layout layout, boolean flipNormalY, String emission) {
        this(normal, packed, layout, flipNormalY, emission, "", "");
    }
    public enum Layout { NONE, RMO, MRA, ORM, ROUGHNESS }
    static final PbrMaterialMaps EMPTY = new PbrMaterialMaps("", "", Layout.NONE, false, "");

    public static final class Resolver {
        private final Path root;
        private final Map<Path, Map<String, Path>> directories = new HashMap<>();
        private final Map<String, PbrMaterialMaps> automatic = new HashMap<>();

        private final Map<Path, ModelSidecar.Pbr> textureOverrides = new HashMap<>();

        public Resolver(Path directory) {
            this(directory, Map.of());
        }

        public Resolver(Path directory, Map<String, ModelSidecar.Pbr> texturePbr) {
            root = realPath(directory);
            if (root != null) texturePbr.forEach((diffuse, maps) -> {
                String path = explicit(diffuse);
                if (!path.isEmpty()) textureOverrides.put(Path.of(path), maps);
            });
        }

        public PbrMaterialMaps resolve(String diffuse, ModelSidecar.Pbr override) {
            if (root == null) return EMPTY;
            return apply(automatic.computeIfAbsent(diffuse, this::discover), override);
        }

        public String resolveDiffuse(String diffuse, ModelSidecar.Pbr override) {
            if (override == null || override.diffuse().isEmpty()) return diffuse == null ? "" : diffuse;
            String replacement = explicit(override.diffuse());
            return replacement.isEmpty() ? diffuse == null ? "" : diffuse : replacement;
        }

        private PbrMaterialMaps apply(PbrMaterialMaps maps, ModelSidecar.Pbr override) {
            if (override == null) return maps;
            String emission = override.emission().isEmpty() ? maps.emission : explicit(override.emission());
            String sdf = override.faceSdf().isEmpty() ? maps.faceSdf : explicit(override.faceSdf());
            String hair = override.hairAniso().isEmpty() ? maps.hairAniso : explicit(override.hairAniso());
            if (Boolean.FALSE.equals(override.enabled())) return new PbrMaterialMaps("", "", Layout.NONE, false, emission, sdf, hair);
            String normal = override.normal().isEmpty() ? maps.normal : explicit(override.normal());
            String packed = override.packed().isEmpty() ? maps.packed : explicit(override.packed());
            Layout layout = !override.layout().isEmpty() ? layout(override.layout())
                    : override.packed().isEmpty() ? maps.layout : layoutOf(packed);
            return new PbrMaterialMaps(normal, layout == Layout.NONE ? "" : packed, layout,
                    override.flipNormalY() == null ? maps.flipNormalY : override.flipNormalY(), emission, sdf, hair);
        }

        private String explicit(String name) {
            String relative = name.replace('\\', '/');
            if (!ModelContent.validRelativePath(relative)) return "";
            return localFile(root.resolve(relative));
        }

        private String localFile(Path path) {
            Path real = realPath(path);
            return real != null && real.startsWith(root) && Files.isRegularFile(real) ? real.toString() : "";
        }

        private static Path realPath(Path path) {
            try { return path.toRealPath(); }
            catch (IOException ex) { return null; }
        }

        private Map<String, Path> files(Path directory) {
            return directories.computeIfAbsent(directory, dir -> {
                Path real = realPath(dir);
                if (real == null || !real.startsWith(root) || !Files.isDirectory(real)) return Map.of();
                var files = new HashMap<String, Path>();
                try (var entries = Files.newDirectoryStream(real)) {
                    for (Path entry : entries) {
                        String name = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (files.putIfAbsent(name, entry) != null) files.put(name, dir); // ambiguous case
                    }
                } catch (IOException ex) { return Map.of(); }
                return files;
            });
        }

        private PbrMaterialMaps discover(String filename) {
            if (filename.isEmpty()) return EMPTY;
            Path diffuse;
            try { diffuse = realPath(Path.of(filename)); }
            catch (InvalidPathException ex) { return EMPTY; }
            if (diffuse == null || !diffuse.startsWith(root)) return EMPTY;
            String name = diffuse.getFileName().toString().toLowerCase(Locale.ROOT);
            int dot = name.lastIndexOf('.');
            if (dot < 1) return EMPTY;
            String rawStem = name.substring(0, dot);
            String stem = rawStem.replaceFirst("_(base_?color|albedo|diffuse|da|d)$", "");
            Path parent = diffuse.getParent();
            String normal = "", packed = "", emission = "";
            String sdf = "", hair = "";
            boolean ambiguousPacked = false;
            for (Path dir : new Path[]{parent, parent.resolve("normalmap"), parent.resolve("法线贴图")}) {
                var files = files(dir);
                if (sdf.isEmpty()) sdf = find(files, rawStem, stem, "_sdf");
                if (hair.isEmpty()) hair = find(files, rawStem, stem, "_anisomaskps", "_hairaniso");
                if (emission.isEmpty()) emission = find(files, rawStem, stem, "_e", "_emissive", "_emission");
                if (normal.isEmpty()) normal = find(files, rawStem, stem, "_n", "_normal");
                if (packed.isEmpty() && !ambiguousPacked) {
                    for (String suffix : new String[]{"_rmo", "_mra", "_orm"}) {
                        String match = find(files, rawStem, stem, suffix);
                        if (match.isEmpty()) continue;
                        if (!packed.isEmpty()) { packed = ""; ambiguousPacked = true; break; }
                        packed = match;
                    }
                }
            }
            if (normal.isEmpty()) normal = find(files(parent.resolve("Normal Maps")), rawStem, stem, "_n", "_normal");
            if (packed.isEmpty() && !ambiguousPacked) {
                packed = find(files(parent), rawStem, stem, "_roughness");
                if (packed.isEmpty()) packed = find(files(parent.resolve("Roughness Maps")), rawStem, stem, "_roughness");
            }
            return apply(new PbrMaterialMaps(normal, packed, layoutOf(packed), false, emission, sdf, hair), textureOverrides.get(diffuse));
        }

        private String find(Map<String, Path> files, String rawStem, String strippedStem, String... suffixes) {
            String match = findStem(files, rawStem, suffixes);
            return !match.isEmpty() || rawStem.equals(strippedStem) ? match : findStem(files, strippedStem, suffixes);
        }

        private String findStem(Map<String, Path> files, String stem, String[] suffixes) {
            for (String suffix : suffixes) {
                for (String ext : new String[]{".png", ".dds", ".tga", ".bmp"}) {
                    Path match = files.get(stem + suffix + ext);
                    if (match != null) return localFile(match);
                }
            }
            return "";
        }

        private static Layout layoutOf(String path) {
            int dot = path.lastIndexOf('.');
            int start = path.lastIndexOf('_');
            return start >= 0 && dot > start ? layout(path.substring(start + 1, dot)) : Layout.NONE;
        }

        private static Layout layout(String value) {
            try { return Layout.valueOf(value.toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException ex) { return Layout.NONE; }
        }
    }
}
