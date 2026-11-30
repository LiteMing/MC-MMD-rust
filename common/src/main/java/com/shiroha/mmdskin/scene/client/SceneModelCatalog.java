package com.shiroha.mmdskin.scene.client;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.asset.catalog.ModelContent;
import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.render.material.PbrMaterialMaps;

import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.TreeMap;

/**
 * 场景资源目录扫描与短期缓存。
 */
public final class SceneModelCatalog {
    private static final long CACHE_TTL_MILLIS = 5000L;
    private static final SceneModelCatalog INSTANCE = new SceneModelCatalog();

    private volatile List<ModelCatalogEntry> cachedModels;
    private volatile long cacheTimestamp;

    private SceneModelCatalog() {
    }

    public static SceneModelCatalog getInstance() {
        return INSTANCE;
    }

    public List<ModelCatalogEntry> listModels() {
        long now = System.currentTimeMillis();
        List<ModelCatalogEntry> snapshot = cachedModels;
        if (snapshot != null && (now - cacheTimestamp) < CACHE_TTL_MILLIS) {
            return snapshot;
        }

        List<ModelCatalogEntry> loadedModels = scanSceneModelDirectory();
        List<ModelCatalogEntry> immutableModels = List.copyOf(loadedModels);
        cachedModels = immutableModels;
        cacheTimestamp = now;
        return immutableModels;
    }

    public Optional<ModelCatalogEntry> findByFolderName(String folderName) {
        return listModels().stream()
                .filter(info -> info.getFolderName().equals(folderName))
                .findFirst();
    }

    public void invalidate() {
        cachedModels = null;
        cacheTimestamp = 0L;
    }

    public String importPmx(Path selected) throws IOException {
        Path model = selected.toRealPath();
        String filename = model.getFileName().toString();
        if (!filename.toLowerCase(Locale.ROOT).endsWith(".pmx") || !Files.isRegularFile(model)) {
            throw new IOException("Expected a PMX file");
        }
        String name = filename.substring(0, filename.length() - 4);
        if (!ModelContent.validRelativePath(filename) || !ModelContent.validRelativePath(name)) throw new IOException("Invalid scene name");
        var entry = buildModelInfo(model.getParent().toFile(), model.toFile(), false, false);
        var content = ModelContent.inspect(entry);
        var dependencies = new TreeMap<>(content.textures());
        Path source = content.core().getParent();
        var sidecar = ModelSidecar.parse(ModelSidecar.read(source));
        var resolver = new PbrMaterialMaps.Resolver(source, sidecar.texturePbr());
        for (Path texture : content.textures().values()) {
            addMaps(dependencies, source, resolver.resolve(texture.toString(), null));
        }
        for (var material : sidecar.materials().values()) {
            addMaps(dependencies, source, resolver.resolve("", material.pbr()));
        }
        if (sidecar != ModelSidecar.EMPTY) dependencies.put(ModelSidecar.FILE_NAME, source.resolve(ModelSidecar.FILE_NAME));
        Path root = Files.createDirectories(PathConstants.getSceneModelDir().toPath()).toRealPath();
        Path target = root.resolve(name);
        if (Files.exists(target)) throw new java.nio.file.FileAlreadyExistsException(name);
        // Publish the PMX only after its referenced textures have been copied.
        Files.createDirectory(target);
        var copies = new ArrayList<Path>();
        try {
            for (var texture : dependencies.entrySet()) {
                Path file = target.resolve(texture.getKey());
                for (Path dir = file.getParent(); !dir.equals(target); dir = dir.getParent()) {
                    if (!Files.isDirectory(dir)) copies.add(dir);
                }
                Files.createDirectories(file.getParent());
                copies.add(file);
                Files.copy(texture.getValue(), file);
            }
            Path staged = Files.createTempFile(target, ".scene-", ".tmp");
            copies.add(staged);
            Files.copy(content.core(), staged, StandardCopyOption.REPLACE_EXISTING);
            Files.move(staged, target.resolve(filename), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException error) {
            copies.stream().distinct().sorted(java.util.Comparator.reverseOrder()).forEach(file -> {
                try { Files.deleteIfExists(file); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            });
            try { Files.deleteIfExists(target); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
        invalidate();
        return name;
    }

    private static void addMaps(TreeMap<String, Path> files, Path root, PbrMaterialMaps maps) {
        for (String filename : List.of(maps.normal(), maps.packed(), maps.emission(), maps.faceSdf(), maps.hairAniso())) {
            if (filename.isEmpty()) continue;
            Path path = Path.of(filename);
            files.putIfAbsent(root.relativize(path).toString().replace('\\', '/'), path);
        }
    }

    private List<ModelCatalogEntry> scanSceneModelDirectory() {
        PathConstants.ensureSceneModelDir();
        File sceneDir = PathConstants.getSceneModelDir();
        if (!sceneDir.exists() || !sceneDir.isDirectory()) {
            return List.of();
        }

        File[] sceneFolders = sceneDir.listFiles(File::isDirectory);
        List<ModelCatalogEntry> models = new ArrayList<>();
        if (sceneFolders != null) {
            for (File sceneFolder : sceneFolders) {
                ModelCatalogEntry modelInfo = scanFolder(sceneFolder);
                if (modelInfo != null) models.add(modelInfo);
            }
        }
        File[] looseModels = sceneDir.listFiles(File::isFile);
        if (looseModels != null) {
            for (File model : looseModels) {
                String name = model.getName().toLowerCase(java.util.Locale.ROOT);
                if (name.endsWith(".pmx") || name.endsWith(".pmd") || name.endsWith(".vrm")) {
                    models.add(new ModelCatalogEntry(model.getName(), sceneDir.getAbsolutePath(),
                            model.getAbsolutePath(), model.getName(), name.endsWith(".pmd"), name.endsWith(".vrm"), model.length()));
                }
            }
        }

        models.sort((left, right) -> left.getFolderName().compareToIgnoreCase(right.getFolderName()));
        return models;
    }

    private ModelCatalogEntry scanFolder(File dir) {
        FileFilter pmxFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".pmx");
        FileFilter pmdFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".pmd");
        FileFilter vrmFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".vrm");

        File[] pmxFiles = dir.listFiles(pmxFilter);
        if (pmxFiles != null && pmxFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(pmxFiles);
            return buildModelInfo(dir, selectedFile, false, false);
        }

        File[] pmdFiles = dir.listFiles(pmdFilter);
        if (pmdFiles != null && pmdFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(pmdFiles);
            return buildModelInfo(dir, selectedFile, true, false);
        }

        File[] vrmFiles = dir.listFiles(vrmFilter);
        if (vrmFiles != null && vrmFiles.length > 0) {
            File selectedFile = pickPreferredModelFile(vrmFiles);
            return buildModelInfo(dir, selectedFile, false, true);
        }

        return null;
    }

    private ModelCatalogEntry buildModelInfo(File folder, File modelFile, boolean isPmd, boolean isVrm) {
        return new ModelCatalogEntry(folder.getName(), folder.getAbsolutePath(),
                modelFile.getAbsolutePath(), modelFile.getName(), isPmd, isVrm, modelFile.length());
    }

    private File pickPreferredModelFile(File[] files) {
        if (files.length == 1) {
            return files[0];
        }

        for (File file : files) {
            String name = file.getName().toLowerCase();
            if (name.equals("model.pmx") || name.equals("model.pmd")) {
                return file;
            }
        }

        Arrays.sort(files, (left, right) -> left.getName().compareToIgnoreCase(right.getName()));
        return files[0];
    }
}
