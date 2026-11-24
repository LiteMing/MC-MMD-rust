package com.shiroha.mmdskin.texture.runtime;

import com.shiroha.mmdskin.bridge.runtime.NativeTexturePort;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import org.apache.logging.log4j.LogManager;

/** Makes local PMX companion textures available to Iris's own entity shader. */
final class IrisPbrTextures {
    private static final String IRIS = "net.irisshaders.iris.texture.";
    private static final String LOADER = IRIS + "pbr.loader.PBRTextureLoader";
    private static final String[] EXTENSIONS = {".png", ".dds", ".tga", ".bmp"};
    private static boolean discovered;
    private static Object tracker;
    private static Method track;

    private IrisPbrTextures() {}

    static void register(int id, String filename, NativeTexturePort port) {
        if (!discovered) discover();
        if (track == null) return;
        try {
            Path diffuse = Path.of(filename);
            if (!Files.isRegularFile(diffuse)) return;
            Path normal = companion(diffuse, "_n");
            Path specular = companion(diffuse, "_s");
            if (normal == null && specular == null) return;
            track.invoke(tracker, id, new ModelTexture(id, normal, specular, port));
        } catch (InvalidPathException ignored) {
            // Embedded textures do not have companion files.
        } catch (ReflectiveOperationException e) {
            LogManager.getLogger().warn("Could not register model PBR textures with Iris", e);
        }
    }

    private static void discover() {
        discovered = true;
        try {
            Class<?> trackerClass = Class.forName(IRIS + "TextureTracker");
            Class<?> loaderClass = Class.forName(LOADER);
            Class<?> consumerClass = Class.forName(LOADER + "$PBRTextureConsumer");
            Class<?> registryClass = Class.forName(IRIS + "pbr.loader.PBRTextureLoaderRegistry");
            Method normal = consumerClass.getMethod("acceptNormalTexture", AbstractTexture.class);
            Method specular = consumerClass.getMethod("acceptSpecularTexture", AbstractTexture.class);
            Object loader = Proxy.newProxyInstance(loaderClass.getClassLoader(), new Class<?>[]{loaderClass},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "load" -> {
                            ModelTexture model = (ModelTexture) args[0];
                            load(normal, args[2], model.normal, model.port);
                            load(specular, args[2], model.specular, model.port);
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "MMDskin PBR texture loader";
                        default -> null;
                    });
            var instance = registryClass.getField("INSTANCE").get(null);
            registryClass.getMethod("register", Class.class, loaderClass).invoke(instance, ModelTexture.class, loader);
            tracker = trackerClass.getField("INSTANCE").get(null);
            track = trackerClass.getMethod("trackTexture", int.class, AbstractTexture.class);
        } catch (ClassNotFoundException ignored) {
            // Optional shader integration.
        } catch (ReflectiveOperationException | LinkageError e) {
            LogManager.getLogger().warn("Could not initialize Iris model PBR integration", e);
        }
    }

    private static Path companion(Path diffuse, String suffix) {
        String filename = diffuse.getFileName().toString();
        int dot = filename.lastIndexOf('.');
        String stem = (dot > 0 ? filename.substring(0, dot) : filename) + suffix;
        for (String extension : EXTENSIONS) {
            Path candidate = diffuse.resolveSibling(stem + extension);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    private static void load(Method accept, Object consumer, Path path, NativeTexturePort port) {
        if (path == null) return;
        TextureRepository.Texture texture = null;
        try {
            texture = TextureGpuLoader.loadToGpu(path.toString(), port);
            if (texture != null) accept.invoke(consumer, new ModelTexture(texture.tex, null, null, port));
        } catch (ReflectiveOperationException | RuntimeException e) {
            TextureGpuLoader.deleteGlTexture(texture);
            LogManager.getLogger().warn("Could not load model PBR texture {}", path, e);
        }
    }

    private static final class ModelTexture extends AbstractTexture {
        private final Path normal;
        private final Path specular;
        private final NativeTexturePort port;

        private ModelTexture(int id, Path normal, Path specular, NativeTexturePort port) {
            this.id = id;
            this.normal = normal;
            this.specular = specular;
            this.port = port;
        }

        @Override
        public void load(ResourceManager resources) {}
    }
}
