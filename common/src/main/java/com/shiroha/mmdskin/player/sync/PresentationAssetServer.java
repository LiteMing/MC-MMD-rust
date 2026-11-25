package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.apache.logging.log4j.LogManager;

/** Bounded in-memory relay spool. All network and cache ownership lives on the server thread. */
public final class PresentationAssetServer {
    private static final int MAX_SPOOL = 48 * 1024 * 1024;
    private static final int MAX_CONCURRENT = 4;
    private static final int MAX_SMALL_OBJECTS = 256;
    private static final Map<UUID, Upload> UPLOADS = new HashMap<>();
    private static final Map<UUID, Download> DOWNLOADS = new HashMap<>();
    private static final LinkedHashMap<Key, byte[]> CACHE = new LinkedHashMap<>(16, 0.75f, true);
    private static final Map<UUID, Integer> LAST_REQUEST = new HashMap<>();
    private static final Map<UUID, UploadBudget> UPLOAD_BUDGETS = new HashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<UUID, java.util.concurrent.atomic.AtomicInteger> QUEUED =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static void enqueue(ServerPlayer sender, PresentationAssetPacket packet) {
        if (sender == null || sender.getServer() == null || !packet.valid()
                || packet.kind() == PresentationAssetPacket.Kind.MODEL && !settings.enabled) return;
        var queued = QUEUED.computeIfAbsent(sender.getUUID(), id -> new java.util.concurrent.atomic.AtomicInteger());
        if (queued.incrementAndGet() > 64) {
            queued.decrementAndGet();
            return;
        }
        sender.getServer().execute(() -> {
            try { receive(sender, packet); }
            finally { queued.decrementAndGet(); }
        });
    }
    private static final Map<UUID, Grant> UPLOAD_GRANTS = new HashMap<>();
    private record Grant(UUID observer, Key key, int expires) {}
    private static BiConsumer<ServerPlayer, PresentationAssetPacket> outbound;
    private static int spoolBytes;
    private static volatile Settings settings = Settings.DEFAULT;

    private PresentationAssetServer() {}

    private record Key(UUID owner, PresentationAssetPacket.Kind kind, String hash) {
        Key(PresentationAssetPacket p) { this(p.owner(), p.kind(), p.hash()); }
    }
    private record Settings(boolean enabled, int maxModelBytes, int bytesPerTick) {
        static final Settings DEFAULT = new Settings(false, 12 * 1024 * 1024, 192 * 1024);
    }
    private static final class Upload {
        final Key key;
        final byte[] bytes;
        final java.security.MessageDigest digest = ModelSidecar.sha256();
        int length, lastTick;

        Upload(Key key, int size, int tick) {
            this.key = key;
            bytes = new byte[size];
            lastTick = tick;
        }
    }
    private static final class UploadBudget {
        int tick, available;

        boolean consume(int now, int bytes) {
            int rate = settings.bytesPerTick;
            available = (int) Math.min(4L * rate, available + (long) Math.max(0, now - tick) * rate);
            tick = now;
            if (bytes > available) return false;
            available -= bytes;
            return true;
        }
    }

    private static final class Download {
        final PresentationAssetPacket request;
        final byte[] bytes;
        int offset;
        Download(PresentationAssetPacket request, byte[] bytes) { this.request = request; this.bytes = bytes; }
    }

    public static void start(MinecraftServer server, BiConsumer<ServerPlayer, PresentationAssetPacket> send) {
        ServerModelRegistry.clear();
        outbound = send;
        var file = server.getWorldPath(LevelResource.ROOT).resolve("serverconfig").resolve("mmdskin-relay.properties");
        var properties = new Properties();
        try {
            if (Files.exists(file)) {
                try (var in = Files.newInputStream(file)) { properties.load(in); }
            } else {
                Files.createDirectories(file.getParent());
                Files.writeString(file, "enablePrivateModelRelay=false\nmaxModelUploadMiB=12\nperPlayerKiBPerSecond=3840\n");
            }
            settings = new Settings(Boolean.parseBoolean(properties.getProperty("enablePrivateModelRelay", "false")),
                    bounded(properties, "maxModelUploadMiB", 12, 1, 12) * 1024 * 1024,
                    bounded(properties, "perPlayerKiBPerSecond", 3840, 480, 3840) / 480 * PresentationAssetPacket.CHUNK_BYTES);
        } catch (IOException e) {
            settings = Settings.DEFAULT;
            LogManager.getLogger().warn("Could not load MMDskin relay settings", e);
        }
    }

    private static int bounded(Properties values, String key, int fallback, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(values.getProperty(key)))); }
        catch (NumberFormatException e) { return fallback; }
    }

    static boolean relayEnabled() { return settings.enabled; }

    public static PresentationPacket hello() {
        return PresentationPacket.hello(settings.enabled, settings.maxModelBytes,
                settings.bytesPerTick / PresentationAssetPacket.CHUNK_BYTES);
    }

    private static void receive(ServerPlayer sender, PresentationAssetPacket packet) {
        var server = sender == null ? null : sender.getServer();
        if (server == null || server.getPlayerList().getPlayer(sender.getUUID()) != sender
                || packet.type() == PresentationAssetPacket.Type.CANCEL || !packet.valid()
                || !packet.authorizedBy(ServerModelRegistry.state(packet.owner()))
                || packet.kind() == PresentationAssetPacket.Kind.MODEL && !settings.enabled) return;
        int tick = server.getTickCount();
        if (packet.type() == PresentationAssetPacket.Type.REQUEST) {
            var owner = server.getPlayerList().getPlayer(packet.owner());
            UUID observer = sender.getUUID();
            if (owner == null || !allowed(sender, owner) || DOWNLOADS.containsKey(observer)
                    || DOWNLOADS.size() >= MAX_CONCURRENT
                    || tick - LAST_REQUEST.getOrDefault(observer, tick - 4) < 4) return;
            LAST_REQUEST.put(observer, tick);
            byte[] bytes = CACHE.get(new Key(packet));
            if (bytes != null) DOWNLOADS.put(observer, new Download(packet, bytes));
            else if (outbound != null && activeGrant(server, owner, tick) == null) {
                grantUpload(observer, packet, tick);
                outbound.accept(owner, packet);
            }
            return;
        }

        UUID owner = sender.getUUID();
        if (!owner.equals(packet.owner()) || packet.kind() == PresentationAssetPacket.Kind.MODEL
                && packet.total() > settings.maxModelBytes) return;
        if (activeGrant(server, sender, tick) == null) return;
        acceptUploadChunk(packet, tick, cancel -> {
            if (outbound != null) outbound.accept(sender, cancel);
        });
    }

    static void grantUpload(UUID observer, PresentationAssetPacket request, int tick) {
        UPLOAD_GRANTS.put(request.owner(), new Grant(observer, new Key(request), tick + 800));
    }

    // The caller has verified player identity, visibility and the configured model size.
    static void acceptUploadChunk(PresentationAssetPacket packet, int tick, Consumer<PresentationAssetPacket> reply) {
        UUID owner = packet.owner();
        Key key = new Key(packet);
        var grant = UPLOAD_GRANTS.get(owner);
        if (grant == null || !grant.key.equals(key) || CACHE.containsKey(key)) return;
        Upload upload = UPLOADS.get(owner);
        int expectedOffset = upload == null ? 0 : upload.length;
        if (expectedOffset != packet.offset()
                || upload != null && (!upload.key.equals(key) || upload.bytes.length != packet.total())
                || upload == null && UPLOADS.size() >= MAX_CONCURRENT
                || !UPLOAD_BUDGETS.computeIfAbsent(owner, id -> new UploadBudget()).consume(tick, packet.bytes().length)) {
            cancelUpload(owner, reply);
            return;
        }
        if (upload == null) {
            upload = new Upload(key, packet.total(), tick);
            UPLOADS.put(owner, upload);
        }
        upload.lastTick = tick;
        System.arraycopy(packet.bytes(), 0, upload.bytes, upload.length, packet.bytes().length);
        upload.digest.update(packet.bytes());
        upload.length += packet.bytes().length;
        if (upload.length == upload.bytes.length) {
            UPLOADS.remove(owner);
            UPLOAD_GRANTS.remove(owner);
            if (!java.util.HexFormat.of().formatHex(upload.digest.digest()).equals(key.hash)) return;

            while (spoolBytes + upload.bytes.length > MAX_SPOOL || CACHE.size() >= MAX_SMALL_OBJECTS) {
                var entries = CACHE.entrySet().iterator();
                if (!entries.hasNext()) break;
                spoolBytes -= entries.next().getValue().length;
                entries.remove();
            }
            CACHE.put(key, upload.bytes);
            spoolBytes += upload.bytes.length;
        }
    }

    private static void cancelUpload(UUID owner, Consumer<PresentationAssetPacket> reply) {
        UPLOADS.remove(owner);
        var grant = UPLOAD_GRANTS.remove(owner);
        if (grant != null) reply.accept(PresentationAssetPacket.cancel(grant.key.kind, owner, grant.key.hash));
    }

    public static void tick(MinecraftServer server, BiConsumer<ServerPlayer, PresentationAssetPacket> send) {
        var uploads = UPLOADS.entrySet().iterator();
        while (uploads.hasNext()) {
            var entry = uploads.next();
            if (server.getTickCount() - entry.getValue().lastTick <= 80) continue;
            uploads.remove();
            var grant = UPLOAD_GRANTS.remove(entry.getKey());
            var owner = server.getPlayerList().getPlayer(entry.getKey());
            if (grant != null && owner != null) {
                send.accept(owner, PresentationAssetPacket.cancel(grant.key.kind, grant.key.owner, grant.key.hash));
            }
        }
        if (!UPLOAD_GRANTS.isEmpty()) UPLOAD_GRANTS.values().removeIf(grant -> grant.expires < server.getTickCount());
        if (DOWNLOADS.isEmpty()) return;
        var iterator = DOWNLOADS.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var download = entry.getValue();
            var p = download.request;
            var viewer = server.getPlayerList().getPlayer(entry.getKey());
            var owner = server.getPlayerList().getPlayer(p.owner());
            if (viewer == null || owner == null || !allowed(viewer, owner)
                    || !p.authorizedBy(ServerModelRegistry.state(p.owner()))) {
                iterator.remove();
                continue;
            }
            for (int budget = settings.bytesPerTick; budget >= PresentationAssetPacket.CHUNK_BYTES
                    && download.offset < download.bytes.length; budget -= PresentationAssetPacket.CHUNK_BYTES) {
                int end = Math.min(download.bytes.length, download.offset + PresentationAssetPacket.CHUNK_BYTES);
                send.accept(viewer, PresentationAssetPacket.chunk(p.kind(), p.owner(), p.hash(), download.offset,
                        download.bytes.length, Arrays.copyOfRange(download.bytes, download.offset, end)));
                download.offset = end;
            }
            if (download.offset == download.bytes.length) iterator.remove();
        }
    }

    private static Grant activeGrant(MinecraftServer server, ServerPlayer owner, int tick) {
        var grant = UPLOAD_GRANTS.get(owner.getUUID());
        if (grant == null || grant.expires < tick) return null;
        var observer = server.getPlayerList().getPlayer(grant.observer);
        return observer != null && allowed(observer, owner) ? grant : null;
    }

    private static boolean allowed(ServerPlayer viewer, ServerPlayer owner) {
        return viewer.level() == owner.level() && !viewer.equals(owner)
                && ServerModelRegistry.tracking(viewer.getUUID(), owner.getUUID());
    }

    static void selectionChanged(ServerPlayer owner, PlayerPresentationState next) {
        var grant = UPLOAD_GRANTS.get(owner.getUUID());
        if (grant != null && !PresentationAssetPacket.request(grant.key.kind, owner.getUUID(), grant.key.hash).authorizedBy(next)) {
            UPLOAD_GRANTS.remove(owner.getUUID());
            UPLOADS.remove(owner.getUUID());
        }
    }

    static void stopTracking(ServerPlayer observer, ServerPlayer owner) {
        var grant = UPLOAD_GRANTS.get(owner.getUUID());
        if (grant != null && grant.observer.equals(observer.getUUID())) {
            cancelUpload(owner.getUUID(), cancel -> {
                if (outbound != null) outbound.accept(owner, cancel);
            });
        }
        var transfer = DOWNLOADS.get(observer.getUUID());
        if (transfer != null && transfer.request.owner().equals(owner.getUUID())) DOWNLOADS.remove(observer.getUUID());
    }

    static void disconnect(UUID id) {
        UPLOADS.remove(id);
        DOWNLOADS.remove(id);
        DOWNLOADS.values().removeIf(download -> download.request.owner().equals(id));
        LAST_REQUEST.remove(id);
        UPLOAD_BUDGETS.remove(id);
        QUEUED.remove(id);
        UPLOAD_GRANTS.remove(id);
        UPLOAD_GRANTS.entrySet().removeIf(entry -> {
            if (!entry.getValue().observer.equals(id)) return false;
            UPLOADS.remove(entry.getKey());
            return true;
        });
        CACHE.entrySet().removeIf(entry -> {
            if (!entry.getKey().owner.equals(id)) return false;
            spoolBytes -= entry.getValue().length;
            return true;
        });
    }

    static void clear() {
        UPLOADS.clear();
        DOWNLOADS.clear();
        CACHE.clear();
        LAST_REQUEST.clear();
        UPLOAD_BUDGETS.clear();
        QUEUED.clear();
        UPLOAD_GRANTS.clear();
        outbound = null;
        spoolBytes = 0;
        settings = Settings.DEFAULT;
    }
}
