package com.shiroha.mmdskin.asset.catalog;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.TreeMap;
import java.util.TreeSet;

/** PMX dependency list and content identity independent of the installation folder. */
public record ModelContent(Path core, java.util.Map<String, Path> textures, String hash) {
    public static final long MAX_CORE = 64L * 1024 * 1024;
    private static final ConcurrentHashMap<Path, Indexed> INDEX = new ConcurrentHashMap<>();

    private record FileStamp(long size, java.nio.file.attribute.FileTime modified) {
        static FileStamp read(Path path) throws IOException {
            var attributes = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class);
            return new FileStamp(attributes.size(), attributes.lastModifiedTime());
        }
    }

    private record Indexed(ModelContent content, Map<Path, FileStamp> stamps) {
        boolean current() {
            try {
                for (var entry : stamps.entrySet()) {
                    if (!entry.getValue().equals(FileStamp.read(entry.getKey()))) return false;
                }
                return true;
            } catch (IOException e) { return false; }
        }
    }

    public static ModelContent inspect(ModelCatalogEntry entry) throws IOException {
        Path core = Path.of(entry.getModelFilePath()).toRealPath();
        var prior = INDEX.get(core);
        if (prior != null && prior.current()) return prior.content;
        if (Files.size(core) > MAX_CORE) throw new IOException("Model exceeds core byte limit");
        var textures = new TreeMap<String, Path>();
        if (!entry.isPMD() && !entry.isVRM()) {
            Path root = core.getParent();
            for (String name : referencedTextures(core)) {
                String relative = name.replace('\\', '/');
                if (!validRelativePath(relative)) continue;
                Path candidate = root.resolve(relative);
                if (!Files.isRegularFile(candidate)) continue;
                Path actual = candidate.toRealPath();
                if (actual.startsWith(root)) textures.put(relative, actual);
            }
        }
        MessageDigest digest = ModelSidecar.sha256();
        digest.update(entry.getFormatDescription().getBytes(StandardCharsets.UTF_8));
        digest.update(fileHash(core, MAX_CORE));
        long total = Files.size(core);
        for (var texture : textures.entrySet()) {
            total += Files.size(texture.getValue());
            if (total > 256L * 1024 * 1024) throw new IOException("Model exceeds dependency byte limit");
            digest.update(texture.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(fileHash(texture.getValue(), MAX_CORE));
        }
        var content = new ModelContent(core, java.util.Collections.unmodifiableMap(textures), HexFormat.of().formatHex(digest.digest()));
        var stamps = new java.util.HashMap<Path, FileStamp>();
        stamps.put(core, FileStamp.read(core));
        for (Path texture : textures.values()) stamps.put(texture, FileStamp.read(texture));
        if (INDEX.size() >= 256) INDEX.clear();
        INDEX.put(core, new Indexed(content, Map.copyOf(stamps)));
        return content;
    }

    private static byte[] fileHash(Path path, long limit) throws IOException {
        if (Files.size(path) > limit) throw new IOException("File exceeds content limit");
        var digest = ModelSidecar.sha256();
        try (var in = new DigestInputStream(Files.newInputStream(path), digest)) {
            byte[] buffer = new byte[16384];
            long read = 0;
            for (int n; (n = in.read(buffer)) != -1;) {
                if ((read += n) > limit) throw new IOException("File exceeds content limit");
            }
        }
        return digest.digest();
    }

    public static boolean validRelativePath(String value) {
        if (value.isEmpty() || value.length() > 240 || value.indexOf('\\') >= 0) return false;
        for (String part : value.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.endsWith(".") || part.endsWith(" ")
                    || part.chars().anyMatch(c -> Character.isISOControl(c) || ":*?\"<>|".indexOf(c) >= 0)) return false;
            String stem = part.split("\\.", 2)[0].toUpperCase(Locale.ROOT);
            if (stem.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) return false;
        }
        return true;
    }

    static TreeSet<String> referencedTextures(Path file) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != 0x504d5820) throw new IOException("Not a PMX");
            in.skipNBytes(4);
            int globals = in.readUnsignedByte();
            if (globals < 8) throw new IOException("Invalid PMX header");
            int encoding = in.readUnsignedByte(), uv = in.readUnsignedByte();
            int index = width(in), texture = width(in);
            width(in);
            int bone = width(in);
            width(in);
            width(in);
            if (encoding > 1 || uv > 4) throw new IOException("Invalid PMX settings");
            in.skipNBytes(globals - 8);
            for (int i = 0; i < 4; i++) in.skipNBytes(count(in, 1024 * 1024));
            int vertices = count(in, 600_000);
            for (int i = 0; i < vertices; i++) {
                in.skipNBytes(32L + 16L * uv);
                int weight = switch (in.readUnsignedByte()) {
                    case 0 -> bone;
                    case 1 -> 2 * bone + 4;
                    case 2, 4 -> 4 * bone + 16;
                    case 3 -> 2 * bone + 40;
                    default -> throw new IOException("Invalid PMX weight");
                };
                in.skipNBytes(weight + 4L);
            }
            in.skipNBytes((long) count(in, 3_600_000) * index);
            String[] names = new String[count(in, 1024)];
            for (int i = 0; i < names.length; i++) {
                int size = count(in, 4096);
                byte[] bytes = in.readNBytes(size);
                if (bytes.length != size) throw new IOException("Truncated PMX texture list");
                names[i] = new String(bytes, encoding == 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
            }
            var refs = new TreeSet<String>();
            int materials = count(in, 4096);
            for (int i = 0; i < materials; i++) {
                for (int j = 0; j < 2; j++) in.skipNBytes(count(in, 1024 * 1024));
                in.skipNBytes(65);
                reference(refs, names, signedIndex(in, texture));
                reference(refs, names, signedIndex(in, texture));
                in.skipNBytes(1);
                if (in.readUnsignedByte() == 0) reference(refs, names, signedIndex(in, texture));
                else in.skipNBytes(1);
                in.skipNBytes(count(in, 1024 * 1024));
                in.skipNBytes(4);
            }
            return refs;
        }
    }

    private static int width(DataInputStream in) throws IOException {
        int width = in.readUnsignedByte();
        if (width == 1 || width == 2 || width == 4) return width;
        throw new IOException("Invalid PMX index width");
    }

    private static int count(DataInputStream in, int limit) throws IOException {
        int count = Integer.reverseBytes(in.readInt());
        if (count < 0 || count > limit) throw new IOException("Invalid PMX count: " + count);
        return count;
    }

    private static int signedIndex(DataInputStream in, int width) throws IOException {
        return switch (width) {
            case 1 -> in.readByte();
            case 2 -> Short.reverseBytes(in.readShort());
            default -> Integer.reverseBytes(in.readInt());
        };
    }

    private static void reference(TreeSet<String> refs, String[] names, int index) {
        if (index >= 0 && index < names.length) refs.add(names[index]);
    }
}
