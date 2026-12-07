package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.config.ModelAnimConfig;
import com.shiroha.mmdskin.config.PathConstants;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** 文件职责：为单个模型实例管理动画句柄缓存与释放。 */
public final class AnimationLibrary {
    private static final Logger logger = LogManager.getLogger();
    private static final String[] ANIMATION_EXTENSIONS = {".vmd", ".fbx"};
    private static final Set<String> warnedAnimations = ConcurrentHashMap.newKeySet();
    private static volatile String defaultAnimDir;
    private static volatile String customAnimDir;
    private static final String PHASED_SLEEP = "@bundled-sleep";
    private static java.nio.file.Path bundledSleepPath;

    private final NativeAnimationPort nativeAnimationPort;
    private final ModelInstance modelInstance;
    private final Map<String, Long> handlesByName = new ConcurrentHashMap<>();
    private final Map<String, Boolean> overrideNames = new ConcurrentHashMap<>();
    private final Map<String, VmdPoseOrientation> poseOrientations = new ConcurrentHashMap<>();

    public AnimationLibrary(ModelInstance modelInstance, NativeAnimationPort nativeAnimationPort) {
        this.modelInstance = modelInstance;
        this.nativeAnimationPort = nativeAnimationPort;
        initializeDirectories();
    }

    public long animation(String animationName) {
        if (animationName == null || animationName.isBlank()) {
            return 0L;
        }
        long handle = handlesByName.computeIfAbsent(animationName, this::loadAnimation);
        if (handle == 0L && warnedAnimations.add(animationName)) {
            logger.warn("Animation not found: {}", animationName);
        }
        return handle;
    }

    public long animationIfPresent(String animationName) {
        return handlesByName.computeIfAbsent(animationName, this::loadAnimation);
    }

    public long bundledSleepAnimation() { return animation(PHASED_SLEEP); }

    private static synchronized java.nio.file.Path bundledSleepPath() throws IOException {
        if (bundledSleepPath != null) return bundledSleepPath;
        var installed = java.nio.file.Path.of(defaultAnimDir, "sleep.vmd");
        if (!hasReplacedDefaultAnimation("sleep") && Files.isRegularFile(installed)) return bundledSleepPath = installed;
        try (var data = AnimationLibrary.class.getResourceAsStream("/assets/mmdskin/default_anim/sleep.vmd")) {
            if (data == null) throw new IOException("Bundled sleep.vmd is missing");
            var temp = Files.createTempFile("mmdskin-sleep-", ".vmd");
            temp.toFile().deleteOnExit();
            Files.copy(data, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return bundledSleepPath = temp;
        }
    }

    public void invalidate() {
        handlesByName.values().forEach(this::deleteHandle);
        handlesByName.clear();
        overrideNames.clear();
        poseOrientations.clear();
    }

    public void invalidate(String name) {
        deleteHandle(handlesByName.remove(name));
        overrideNames.remove(name);
        poseOrientations.remove(name);
    }

    public boolean isSwimAnimationUpright() {
        return poseOrientation("swim").isSwimAnimationUpright();
    }

    public float sleepYawOffsetDegrees() {
        return poseOrientation("sleep").sleepYawOffsetDegrees();
    }

    public VmdPoseOrientation poseOrientation(String animationName) {
        if (animationName == null || animationName.isBlank()) {
            return VmdPoseOrientation.UNKNOWN;
        }
        return poseOrientations.computeIfAbsent(animationName, this::resolveVmdPoseOrientation);
    }

    private VmdPoseOrientation resolveVmdPoseOrientation(String animationName) {
        java.nio.file.Path resolved = resolveVmdPath(animationName);
        return resolved != null ? VmdPoseOrientation.inspect(resolved) : VmdPoseOrientation.UNKNOWN;
    }

    private java.nio.file.Path resolveVmdPath(String animationName) {
        String modelDir = modelInstance.modelDir();
        if (modelDir != null) {
            String mappedFile = ModelAnimConfig.getMappedFile(modelDir, animationName);
            File mapped = ModelAnimConfig.findMappedFile(modelDir, mappedFile);
            if (mapped != null && mapped.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".vmd")) return mapped.toPath();
            File animsVmd = new File(PathConstants.getModelAnimsDirByPath(modelDir), animationName + ".vmd");
            if (animsVmd.isFile()) return animsVmd.toPath();
            File rootVmd = new File(modelDir, animationName + ".vmd");
            if (rootVmd.isFile()) return rootVmd.toPath();
        }
        if (customAnimDir != null && !customAnimDir.isBlank()) {
            File customVmd = new File(customAnimDir, animationName + ".vmd");
            if (customVmd.isFile()) return customVmd.toPath();
        }
        if (defaultAnimDir != null && !defaultAnimDir.isBlank()) {
            File defaultVmd = new File(defaultAnimDir, animationName + ".vmd");
            if (defaultVmd.isFile()) return defaultVmd.toPath();
        }
        return null;
    }

    public boolean hasLocomotionOverride(String name) {
        return overrideNames.computeIfAbsent(name, key -> {
            String modelDirectory = modelInstance.modelDir();
            if (modelDirectory != null && (ModelAnimConfig.getMappedFile(modelDirectory, key) != null
                    || containsAnimation(PathConstants.getModelAnimsDirByPath(modelDirectory), key)
                    || containsAnimation(new File(modelDirectory), key))) return true;
            return containsAnimation(new File(customAnimDir), key) || hasReplacedDefaultAnimation(key);
        });
    }

    private static boolean hasReplacedDefaultAnimation(String name) {
        File directory = new File(defaultAnimDir);
        File motion = new File(directory, name + ".vmd");
        if (!motion.isFile()) return containsAnimation(directory, name);

        try (InputStream packaged = AnimationLibrary.class.getResourceAsStream(
                "/assets/mmdskin/default_anim/" + motion.getName());
             InputStream installed = Files.newInputStream(motion.toPath())) {
            return packaged == null || !IOUtils.contentEquals(installed, packaged);
        } catch (IOException e) {
            logger.warn("Could not compare default animation {}", motion, e);
            return false;
        }
    }

    private static boolean containsAnimation(File directory, String name) {
        for (String extension : ANIMATION_EXTENSIONS) {
            if (new File(directory, name + extension).isFile()) return true;
        }
        return false;
    }

    public void dispose() {
        invalidate();
    }

    public long externalAnimation(java.nio.file.Path path) {
        return com.shiroha.mmdskin.player.sync.PresentationClient.motionHandle(path);
    }

    public static java.nio.file.Path customVmd(String directory, String name) {
        var root = java.nio.file.Path.of(directory);
        String mapped = ModelAnimConfig.getMappedFile(directory, name);
        File file = ModelAnimConfig.findMappedFile(directory, mapped);
        if (file != null && file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".vmd")) return file.toPath();
        for (var parent : java.util.List.of(root.resolve("anims"), root, PathConstants.getCustomAnimDir().toPath(),
                PathConstants.getDefaultAnimDir().toPath())) {
            var candidate = parent.resolve(name + ".vmd");
            if (Files.isRegularFile(candidate)
                    && (!parent.equals(PathConstants.getDefaultAnimDir().toPath()) || hasReplacedDefaultAnimation(name))) {
                return candidate;
            }
        }
        return null;
    }

    private long loadAnimation(String animationName) {
        if (PHASED_SLEEP.equals(animationName)) {
            try {
                return nativeAnimationPort.loadAnimation(modelInstance.modelHandle(), bundledSleepPath().toString());
            } catch (IOException e) {
                logger.warn("Could not load bundled sleep.vmd", e);
                return 0;
            }
        }
        String modelDir = modelInstance.modelDir();
        long animationHandle = 0L;

        if (modelDir != null) {
            String mappedFile = ModelAnimConfig.getMappedFile(modelDir, animationName);
            if (mappedFile != null) {
                animationHandle = tryLoadMapped(modelDir, mappedFile, animationName);
            }
        }

        if (animationHandle == 0L && modelDir != null) {
            animationHandle = tryLoadFromDirectory(PathConstants.getModelAnimsDirByPath(modelDir).getAbsolutePath(), animationName);
        }
        if (animationHandle == 0L && modelDir != null) {
            animationHandle = tryLoadFromDirectory(modelDir, animationName);
        }
        if (animationHandle == 0L) {
            animationHandle = tryLoadFromDirectory(customAnimDir, animationName);
        }
        if (animationHandle == 0L) {
            animationHandle = tryLoadFromDirectory(defaultAnimDir, animationName);
        }

        return animationHandle;
    }

    private long tryLoadMapped(String modelDir, String mappedFile, String animationName) {
        File target = ModelAnimConfig.findMappedFile(modelDir, mappedFile);
        if (target != null) {
            return nativeAnimationPort.loadAnimation(modelInstance.modelHandle(), target.getAbsolutePath());
        }
        logger.warn("Mapped animation file not found: {} -> {} (slot: {})", modelDir, mappedFile, animationName);
        return 0L;
    }

    private long tryLoadFromDirectory(String directory, String animationName) {
        if (directory == null || directory.isBlank()) {
            return 0L;
        }
        for (String extension : ANIMATION_EXTENSIONS) {
            File file = new File(directory, animationName + extension);
            if (file.exists()) {
                return nativeAnimationPort.loadAnimation(modelInstance.modelHandle(), file.getAbsolutePath());
            }
        }

        File dirFile = new File(directory);
        if (dirFile.isDirectory()) {
            File[] fbxFiles = dirFile.listFiles((dir, name) -> name.toLowerCase().endsWith(".fbx"));
            if (fbxFiles != null) {
                for (File fbx : fbxFiles) {
                    long handle = nativeAnimationPort.loadAnimation(modelInstance.modelHandle(), fbx.getAbsolutePath() + "#" + animationName);
                    if (handle != 0L) {
                        return handle;
                    }
                }
            }
        }
        return 0L;
    }

    private void deleteHandle(Long handle) {
        if (handle != null && handle != 0L) {
            nativeAnimationPort.deleteAnimation(handle);
        }
    }

    private static synchronized void initializeDirectories() {
        if (defaultAnimDir != null && customAnimDir != null) {
            return;
        }
        PathConstants.ensureDirectoryExists(PathConstants.getDefaultAnimDir());
        PathConstants.ensureDirectoryExists(PathConstants.getCustomAnimDir());
        defaultAnimDir = PathConstants.getDefaultAnimDir().getAbsolutePath();
        customAnimDir = PathConstants.getCustomAnimDir().getAbsolutePath();
    }
}
