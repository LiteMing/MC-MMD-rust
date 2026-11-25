package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import com.shiroha.mmdskin.asset.catalog.RelayModelBundle;
import com.shiroha.mmdskin.config.PathConstants;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** Called on the asset worker. Only verified payloads are published through atomic directory renames. */
final class PresentationAssetCache {
    private static final long MAX_DISK_BYTES = 256L * 1024 * 1024;

    private PresentationAssetCache() {}

    static Path find(PresentationAssetPacket.Kind kind, String hash) throws IOException {
        if (PlayerPresentationState.hash(hash).isEmpty()) return null;
        Path root = PathConstants.getSkinRootDir().toPath().resolve("net-cache");
        Path directory = root.resolve(hash);
        Path asset = directory.resolve(filename(kind));
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(directory) || !Files.isRegularFile(asset, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(directory.resolve(".verified"), LinkOption.NOFOLLOW_LINKS)) return null;
        if (kind != PresentationAssetPacket.Kind.MODEL
                && (Files.size(asset) > kind.maximum || !ModelSidecar.sha256(Files.readAllBytes(asset)).equals(hash))) {
            delete(directory);
            return null;
        }
        Files.setLastModifiedTime(directory, FileTime.fromMillis(System.currentTimeMillis()));
        return asset;
    }

    static Path install(PresentationAssetPacket.Kind kind, String hash, byte[] data, Set<String> pinned,
                        BooleanSupplier authorized) throws IOException {
        if (!authorized.getAsBoolean()) return null;
        if (!ModelSidecar.sha256(data).equals(hash)) throw new IOException("Asset hash mismatch");
        var existing = find(kind, hash);
        if (existing != null) return existing;
        Path root = PathConstants.getSkinRootDir().toPath().resolve("net-cache");
        Files.createDirectories(root);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid net-cache directory");
        Path temp = Files.createTempDirectory(root, ".partial-");
        try {
            if (kind == PresentationAssetPacket.Kind.MODEL) RelayModelBundle.unpack(data, temp);
            else {
                if (kind == PresentationAssetPacket.Kind.SIDECAR) ModelSidecar.parse(data);
                if (kind == PresentationAssetPacket.Kind.MOTION
                        && (data.length < 50 || !new String(data, 0, 20, java.nio.charset.StandardCharsets.US_ASCII)
                                .startsWith("Vocaloid Motion Data"))) throw new IOException("Invalid VMD header");
                Files.write(temp.resolve(filename(kind)), data);
            }
            Files.writeString(temp.resolve(".verified"), kind.name());
            long incoming = size(temp);
            if (!authorized.getAsBoolean()) return null;
            prune(root, incoming, pinned);
            Path directory = root.resolve(hash);
            if (!authorized.getAsBoolean()) return null;
            Files.move(temp, directory, StandardCopyOption.ATOMIC_MOVE);
            return directory.resolve(filename(kind));
        } finally {
            if (Files.exists(temp)) delete(temp);
        }
    }

    private static void prune(Path root, long incoming, Set<String> pinned) throws IOException {
        record Item(Path path, long bytes, long used) {}
        var cached = new java.util.ArrayList<Item>();
        long total = incoming;
        try (Stream<Path> list = Files.list(root)) {
            for (Path entry : list.toList()) {
                if (!PlayerPresentationState.hash(entry.getFileName().toString()).isEmpty()
                        && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    long bytes = size(entry);
                    total += bytes;
                    if (!pinned.contains(entry.getFileName().toString())) {
                        cached.add(new Item(entry, bytes, Files.getLastModifiedTime(entry).toMillis()));
                    }
                }
            }
        }
        cached.sort(Comparator.comparingLong(Item::used));
        for (var item : cached) {
            if (total <= MAX_DISK_BYTES) break;
            delete(item.path);
            total -= item.bytes;
        }
        if (total > MAX_DISK_BYTES) throw new IOException("Active assets exceed disk cache budget");
    }

    private static long size(Path path) throws IOException {
        long total = 0;
        try (var tree = Files.walk(path)) {
            for (Path entry : tree.toList()) if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) total += Files.size(entry);
        }
        return total;
    }

    private static void delete(Path path) throws IOException {
        try (var tree = Files.walk(path)) {
            for (Path entry : tree.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(entry);
        }
    }

    private static String filename(PresentationAssetPacket.Kind kind) {
        return switch (kind) {
            case SIDECAR -> ModelSidecar.FILE_NAME;
            case MOTION -> "motion.vmd";
            case MODEL -> "model.pmx";
        };
    }
}
