package com.shiroha.mmdskin.asset.catalog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.List;
import org.joml.Quaternionf;

public record ModelSidecar(Scale scale, Map<String, Socket> sockets, Map<String, Material> materials,
                           Map<String, Pbr> texturePbr, Physics physics, SharingPolicy sharingPolicy, String hash) {
    public static final String FILE_NAME = "model.mmdskin.json";
    public static final int MAX_BYTES = 32 * 1024;
    private static final float RAD = (float) Math.PI / 180;
    public static final ModelSidecar EMPTY = new ModelSidecar(new Scale(1, Height.NORMAL), Map.of(), Map.of(), Map.of(),
            new Physics(new int[0], 1, 1), SharingPolicy.PRIVATE, "");

    public enum Height { SHORT, NORMAL, TALL }
    public enum SharingPolicy { PRIVATE, RELAY_ALLOWED, PUBLIC_MANIFEST }

    public record Scale(float multiplier, Height height) {}

    public record Socket(String bone, float x, float y, float z, float pitch, float yaw, float roll, float scale) {
        public void apply(PoseStack stack) {
            stack.translate(x, y, z);
            stack.mulPose(new Quaternionf().rotationXYZ(pitch * RAD, yaw * RAD, roll * RAD));
            stack.scale(scale, scale, scale);
        }
    }

    public record Pbr(Boolean enabled, String normal, String packed, String layout, Boolean flipNormalY, String emission,
                      String faceSdf, String hairAniso, String diffuse) {
        public Pbr(Boolean enabled, String normal, String packed, String layout, Boolean flipNormalY, String emission,
                   String faceSdf, String hairAniso) {
            this(enabled, normal, packed, layout, flipNormalY, emission, faceSdf, hairAniso, "");
        }
        public Pbr(Boolean enabled, String normal, String packed, String layout, Boolean flipNormalY, String emission) {
            this(enabled, normal, packed, layout, flipNormalY, emission, "", "", "");
        }
    }
    public record OverHair(float opacity) {}
    /** Optional two-tone skin response. RGB multipliers are linear, step is half-Lambert. */
    public record SkinBand(float red, float green, float blue, float step) {}
    public record SkinRamp(SkinBand body, SkinBand face) {}
    public record Material(Boolean face, Boolean pupil, Boolean alphaHair, Boolean noRain, Boolean emissive, Pbr pbr,
                           boolean frontHair, OverHair overHair, float faceTransparency, SkinRamp skinRamp) {
        public Material(Boolean face, Boolean pupil, Boolean alphaHair, Boolean noRain, Boolean emissive, Pbr pbr,
                        boolean frontHair, OverHair overHair, float faceTransparency) {
            this(face, pupil, alphaHair, noRain, emissive, pbr, frontHair, overHair, faceTransparency, null);
        }
        public Material(Boolean face, Boolean pupil, Boolean alphaHair, Boolean noRain, Boolean emissive, Pbr pbr,
                        boolean frontHair, OverHair overHair) {
            this(face, pupil, alphaHair, noRain, emissive, pbr, frontHair, overHair, 0);
        }
        public Material(Boolean face, Boolean pupil, Boolean alphaHair, Boolean noRain, Boolean emissive, Pbr pbr) {
            this(face, pupil, alphaHair, noRain, emissive, pbr, false, null);
        }
        public static final Material DEFAULT = new Material(null, null, null, null, null, null);
    }

    public record Physics(int[] exclusions, float damping, float inertia, List<String> meshClothExcludedRoots,
                          List<String> sleeveRoots, List<String> skirtRoots) {
        public Physics(int[] exclusions, float damping, float inertia, List<String> meshClothExcludedRoots,
                       List<String> sleeveRoots) {
            this(exclusions, damping, inertia, meshClothExcludedRoots, sleeveRoots, List.of());
        }
        public Physics(int[] exclusions, float damping, float inertia, List<String> meshClothExcludedRoots) {
            this(exclusions, damping, inertia, meshClothExcludedRoots, List.of());
        }
        public Physics(int[] exclusions, float damping, float inertia) {
            this(exclusions, damping, inertia, List.of());
        }
        public Physics {
            exclusions = exclusions.clone();
            meshClothExcludedRoots = List.copyOf(meshClothExcludedRoots);
            sleeveRoots = List.copyOf(sleeveRoots);
            skirtRoots = List.copyOf(skirtRoots);
        }
        @Override public int[] exclusions() { return exclusions.clone(); }
        public boolean customized() { return exclusions.length > 0 || damping != 1 || inertia != 1; }
    }

    public ModelSidecar withScale(Scale override) {
        return new ModelSidecar(override, sockets, materials, texturePbr, physics, sharingPolicy, hash);
    }

    public static byte[] read(Path folder) throws IOException {
        Path path = folder.resolve(FILE_NAME);
        if (!Files.isRegularFile(path)) return new byte[0];
        try (var in = Files.newInputStream(path)) {
            byte[] bytes = in.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Sidecar exceeds " + MAX_BYTES + " bytes");
            return bytes;
        }
    }

    public static ModelSidecar parse(byte[] bytes) {
        if (bytes.length == 0) return EMPTY;
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Sidecar exceeds byte limit");
        String json = new String(bytes, StandardCharsets.UTF_8);
        if (!json.isEmpty() && json.charAt(0) == '\uFEFF') json = json.substring(1);
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        var size = root.get("scale");
        var sizeObject = object(root, "scale");
        Scale scale = new Scale(size != null && size.isJsonPrimitive()
                ? number(size, 1, 0.25f, 4) : number(sizeObject.get("multiplier"), 1, 0.25f, 4),
                value(Height.class, sizeObject.get("height"), Height.NORMAL));
        Map<String, Socket> sockets = new HashMap<>();
        for (var entry : object(root, "sockets").entrySet()) {
            if (sockets.size() >= 32) break;
            JsonObject source = entry.getValue().getAsJsonObject();
            float[] offset = vector(source.get("offset"), 80);
            float[] rotation = vector(source.get("rot"), 360);
            sockets.put(entry.getKey(), new Socket(text(source.get("bone")),
                    offset[0], offset[1], offset[2], rotation[0], rotation[1], rotation[2],
                    number(source.get("scale"), 1, 0.01f, 20)));
        }
        Map<String, Material> materials = new HashMap<>();
        for (var entry : object(root, "materials").entrySet()) {
            if (materials.size() >= 512) break;
            var flags = entry.getValue().getAsJsonObject();
            boolean frontHair = Boolean.TRUE.equals(bool(flags, "frontHair"));
            float opacity = number(object(flags, "overHair").get("opacity"), 0, 0, 1);
            materials.put(entry.getKey(), new Material(bool(flags, "face"), bool(flags, "pupil"),
                    bool(flags, "alphaHair"), bool(flags, "noRain"), bool(flags, "emissive"),
                    parsePbr(object(flags, "pbr")), frontHair,
                    !frontHair && opacity > 0 ? new OverHair(opacity) : null,
                    frontHair ? number(flags.get("faceTransparency"), 0, 0, 1) : 0,
                    parseSkinRamp(object(flags, "skinRamp"))));
        }
        Map<String, Pbr> texturePbr = new HashMap<>();
        for (var entry : object(root, "texturePbr").entrySet()) {
            if (texturePbr.size() >= 512) break;
            if (ModelContent.validRelativePath(entry.getKey()) && entry.getValue().isJsonObject())
                texturePbr.put(entry.getKey(), parsePbr(entry.getValue().getAsJsonObject()));
        }
        JsonObject physics = object(root, "physics");
        int[] exclusions = new int[0];
        if (physics.has("collisionExclusions")) {
            var pairs = physics.getAsJsonArray("collisionExclusions");
            exclusions = new int[Math.min(pairs.size(), 256) * 2];
            for (int i = 0; i < exclusions.length / 2; i++) {
                var pair = pairs.get(i).getAsJsonArray();
                if (pair.size() != 2) throw new IllegalArgumentException("Expected two rigid-body indices");
                for (int j = 0; j < 2; j++) exclusions[i * 2 + j] = pair.get(j).getAsInt();
            }
        }
        var roots = new java.util.ArrayList<String>();
        if (physics.get("meshClothExcludedRoots") instanceof com.google.gson.JsonArray names) {
            for (var name : names) {
                if (roots.size() >= 64) break;
                String value = text(name);
                if (!value.isBlank() && value.length() <= 96 && value.indexOf('\n') < 0) roots.add(value);
            }
        }
        return new ModelSidecar(scale, Map.copyOf(sockets), Map.copyOf(materials), Map.copyOf(texturePbr),
                new Physics(exclusions, number(physics.get("dampingMultiplier"), 1, 0, 3),
                        number(physics.get("inertiaMultiplier"), 1, 0, 3), roots,
                        garmentRoots(physics.get("sleeveRoots"), 2), garmentRoots(physics.get("skirtRoots"), 32)),
                value(SharingPolicy.class, root.get("sharingPolicy"), SharingPolicy.PRIVATE), sha256(bytes));
    }

    private static List<String> garmentRoots(JsonElement entry, int limit) {
        if (!(entry instanceof com.google.gson.JsonArray names) || names.size() > limit) return List.of();
        var roots = new java.util.ArrayList<String>();
        for (var name : names) {
            String value = text(name);
            if (value.isBlank() || value.length() > 96 || value.chars().anyMatch(Character::isISOControl)
                    || roots.contains(value)) return List.of();
            roots.add(value);
        }
        return List.copyOf(roots);
    }

    private static SkinRamp parseSkinRamp(JsonObject fields) {
        if (fields.size() == 0) return null;
        SkinBand body = skinBand(fields.get("body"));
        SkinBand face = skinBand(fields.get("face"));
        return body == null || face == null ? null : new SkinRamp(body, face);
    }

    private static SkinBand skinBand(JsonElement item) {
        if (!(item instanceof com.google.gson.JsonArray a) || a.size() != 4) return null;
        float[] values = new float[4];
        for (int i = 0; i < values.length; i++) {
            float v = number(a.get(i), -1f, -1f, 2f);
            if (v < 0f || v > 1f) return null;
            values[i] = v;
        }
        if (values[3] <= 0f || values[3] >= 1f) return null;
        return new SkinBand(values[0], values[1], values[2], values[3]);
    }

    private static Pbr parsePbr(JsonObject p) {
        return new Pbr(bool(p, "enabled"), text(p.get("normal")), text(p.get("packed")),
                text(p.get("layout")), bool(p, "flipNormalY"), text(p.get("emission")),
                text(p.get("faceSdf")), text(p.get("hairAniso")), text(p.get("diffuse")));
    }

    private static JsonObject object(JsonObject json, String key) {
        JsonElement element = json.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
    }

    private static float[] vector(JsonElement element, float limit) {
        float[] result = new float[3];
        if (element == null) return result;
        var values = element.getAsJsonArray();
        if (values.size() != 3) throw new IllegalArgumentException("Expected a three-component vector");
        for (int i = 0; i < result.length; i++) result[i] = number(values.get(i), 0, -limit, limit);
        return result;
    }

    private static Boolean bool(JsonObject json, String key) {
        JsonElement value = json.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
                ? value.getAsBoolean() : null;
    }

    private static String text(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : "";
    }

    private static float number(JsonElement element, float fallback, float min, float max) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) return fallback;
        float n = element.getAsFloat();
        return Float.isFinite(n) ? Math.max(min, Math.min(max, n)) : fallback;
    }

    private static <E extends Enum<E>> E value(Class<E> type, JsonElement element, E fallback) {
        String name = text(element);
        for (var option : type.getEnumConstants()) {
            if (option.name().equalsIgnoreCase(name)) return option;
        }
        return fallback;
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }
}
