package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.asset.catalog.AssetSourceProvider;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.asset.catalog.ModelContent;
import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import com.shiroha.mmdskin.asset.catalog.RelayModelBundle;
import com.shiroha.mmdskin.api.BattlePoseApi;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.model.runtime.AnimationLibrary;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.animation.GesturePlayback;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;

/** Network callbacks and the tick loop run on the client thread. File work is serialized on a background worker. */
public final class PresentationClient {
    private static final java.util.concurrent.ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "MMD-Presentation-Assets");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<UUID, Remote> REMOTES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Path> CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<Path, Long> MOTIONS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, ModelSidecar> SIDECARS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile Map<String, ModelCatalogEntry> localNames = Map.of();
    private static final Map<String, ModelCatalogEntry> LOCAL = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<UUID, String> MODEL_KEYS = new HashMap<>();
    private static final Map<String, ModelCatalogEntry> RELAY = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Long> LOOKUPS = new HashMap<>();
    private static final ArrayDeque<Outbound> UPLOADS = new ArrayDeque<>();
    private static final List<AssetSourceProvider> SOURCES = List.of(
            query -> LOCAL.get(query.contentHash()),
            query -> RELAY.get(query.relayHash()),
            query -> localNames.get(query.modelName()),
            query -> ModelCatalogEntry.findFallback(query.height()));
    private static Consumer<PresentationPacket> signal;
    private static Consumer<PresentationAssetPacket> asset;
    private static volatile boolean privateRelay;
    private static volatile int generation;
    private static boolean enabled, preparing, indexing;
    private static int ticks, uploadChunksPerTick, modelByteLimit;
    private static byte[] preparedMotion;
    private static String selection = "", wantedAction = "", wantedMorph = "";
    private static PlayerPresentationState declaration = PlayerPresentationState.EMPTY;
    private static PlayerPresentationState published;
    private static Incoming incoming;
    private static boolean restartAction, restoreLocalPresentation;
    private static int actionRevision;
    private static Remote localClock;
    private static long localActionTick = Long.MIN_VALUE;
    private static String observedStance = "";
    private static PreparedModel preparedModel;
    private static int nextSidecarCheck;
    private record PreparedModel(String name, boolean relay, long sidecarTime, String hash,
                                 PlayerPresentationState.Height height, String sidecarHash, String relayHash,
                                 byte[] sidecar, byte[] bundle) {}
    private static int nextIndexTick;



    private PresentationClient() {}

    private record Remote(PlayerPresentationState state, long sample, long received) {
        float elapsedFrames() {
            return Math.max(0, sample - state.animStartServerTick()) * 1.5f
                    + Math.max(0, System.nanoTime() - received) * 30e-9f;
        }
    }
    private record Outbound(PresentationAssetPacket.Kind kind, String hash, byte[] bytes, int offset) {}
    private static final class Incoming {
        final PresentationAssetPacket request;
        final int requestedAt;
        byte[] bytes;
        int offset;
        Incoming(PresentationAssetPacket request) { this.request = request; requestedAt = ticks; }
    }

    public static void bind(Consumer<PresentationPacket> signals, Consumer<PresentationAssetPacket> assets) {
        signal = signals;
        asset = assets;
    }

    public static boolean active() { return enabled; }

    public static void receive(PresentationPacket packet) {
        switch (packet.type()) {
            case HELLO -> {
                enabled = true;
                privateRelay = packet.privateRelay();
                uploadChunksPerTick = packet.uploadChunksPerTick();
                modelByteLimit = packet.modelByteLimit();
                published = null;
            }
            case SNAPSHOT -> {
                var player = Minecraft.getInstance().player;
                if (player != null && packet.owner().equals(player.getUUID())) {
                    localClock = new Remote(packet.state(), packet.serverTick(), System.nanoTime());
                    applyLocalClock(player, packet);
                } else {
                    REMOTES.put(packet.owner(), new Remote(packet.state(), packet.serverTick(), System.nanoTime()));
                    if (incoming != null && incoming.request.owner().equals(packet.owner())
                            && !incoming.request.authorizedBy(packet.state())) incoming = null;
                }
            }
            case FORGET -> {
                String previousKey = MODEL_KEYS.remove(packet.owner());
                String sidecar = sidecarRevision(packet.owner().toString(), previousKey);
                REMOTES.remove(packet.owner());
                if (previousKey != null) {
                    var request = new com.shiroha.mmdskin.model.runtime.ModelRequestKey(
                            com.shiroha.mmdskin.model.runtime.ModelSubjectKind.PLAYER,
                            packet.owner().toString(), previousKey, sidecar);
                    com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime.get().modelRepository().reloadSubject(request);
                }
                if (incoming != null && incoming.request.owner().equals(packet.owner())) incoming = null;
            }
            default -> {}
        }
    }

    private static void applyLocalClock(Player player, PresentationPacket packet) {
        var state = packet.state();
        if (state.animStartServerTick() == localActionTick || state.activeCustomAnim().isEmpty()
                || !state.activeCustomAnim().equals(wantedAction)) return;
        localActionTick = state.animStartServerTick();
        var resolved = com.shiroha.mmdskin.player.model.PlayerModelResolver.resolve(player);
        if (resolved == null || resolved.model().entityState().playStageAnim) return;
        var model = resolved.model();
        var local = model.entityState().gesture;
        if (local != null && !local.encode().equals(state.activeCustomAnim()) && GesturePlayback.decode(state.activeCustomAnim()) == null) return;
        long handle = model.modelInstance().getModelHandle();
        float elapsed = Math.max(0, packet.serverTick() - state.animStartServerTick()) * 1.5f;
        var nf = com.shiroha.mmdskin.NativeFunc.GetInst();
        if (local != null) {
            float span = local.end() - local.start();
            if (span > 0 && (local.loop() || elapsed < span)) nf.SeekLayer(handle, local.upperBody() ? 1 : 0,
                    local.start() + elapsed % span);
        } else if (model.entityState().playCustomAnim) {
            long animation = model.animationLibrary().animationIfPresent(state.activeCustomAnim());
            float span = animation == 0 ? 0 : nf.GetAnimMaxFrame(animation);
            if (span > 0 && (state.animLoop() || elapsed < span)) nf.SeekLayer(handle, 0, elapsed % span);
        }
    }

    public static void receive(PresentationAssetPacket packet) {
        if (!enabled || !packet.valid()) return;
        if (packet.type() == PresentationAssetPacket.Type.CANCEL) {
            UPLOADS.removeIf(item -> item.kind == packet.kind() && item.hash.equals(packet.hash()));
            return;
        }
        if (packet.type() == PresentationAssetPacket.Type.REQUEST) {
            var player = Minecraft.getInstance().player;
            if (player != null && player.getUUID().equals(packet.owner()) && packet.authorizedBy(declaration)
                    && preparedModel != null
                    && UPLOADS.stream().noneMatch(item -> item.hash.equals(packet.hash()))) {
                byte[] data = switch (packet.kind()) {
                    case SIDECAR -> preparedModel.sidecar;
                    case MOTION -> preparedMotion;
                    case MODEL -> privateRelay ? preparedModel.bundle : null;
                };
                queue(packet.kind(), packet.hash(), data);
            }
            return;
        }
        if (incoming == null) return;
        var request = incoming.request;
        var owner = REMOTES.get(packet.owner());
        if (owner == null || !packet.authorizedBy(owner.state) || !request.owner().equals(packet.owner())
                || !request.hash().equals(packet.hash()) || request.kind() != packet.kind()
                || incoming.offset != packet.offset()) return;
        if (incoming.bytes == null) incoming.bytes = new byte[packet.total()];
        if (incoming.bytes.length != packet.total()) { incoming = null; return; }
        System.arraycopy(packet.bytes(), 0, incoming.bytes, incoming.offset, packet.bytes().length);
        incoming.offset += packet.bytes().length;
        if (incoming.offset == incoming.bytes.length) {
            var data = incoming.bytes;
            incoming = null;
            var pins = new HashSet<String>();
            for (var remote : REMOTES.values()) {
                pins.add(remote.state.animationHash());
                pins.add(remote.state.sidecarHash());
                pins.add(remote.state.relayHash());
            }
            int epoch = generation;
            WORKER.execute(() -> {
                try {
                    var result = PresentationAssetCache.install(packet.kind(), packet.hash(), data, pins,
                            () -> authorized(epoch, request));
                    if (result == null) return;
                    LogManager.getLogger().info("Installed MMDskin {} asset {} ({} bytes)",
                            packet.kind(), packet.hash(), data.length);
                    publishAsset(epoch, request, result);
                } catch (IOException | RuntimeException e) {
                    Minecraft.getInstance().execute(() -> {
                        if (authorized(epoch, request)) LOOKUPS.put(packet.hash(), (long) ticks + 1200);
                    });
                    LogManager.getLogger().warn("Could not install MMDskin asset {}", packet.hash(), e);
                }
            });
        }
    }

    public static String model(UUID owner) {
        Remote remote = REMOTES.get(owner);
        if (remote == null) return null;
        var state = remote.state;
        if (state.modelName().isEmpty() || state.modelName().equals(UIConstants.DEFAULT_MODEL_NAME)) return UIConstants.DEFAULT_MODEL_NAME;
        var query = new AssetSourceProvider.Query(state.modelName(), state.contentHash(), state.relayHash(),
                ModelSidecar.Height.valueOf(state.height().name()));
        for (var provider : SOURCES) {
            var entry = provider.find(query);
            if (entry != null) {
                MODEL_KEYS.put(owner, entry.getFolderName());
                return entry.getFolderName();
            }
        }
        return UIConstants.DEFAULT_MODEL_NAME;
    }

    public static ModelCatalogEntry relayEntry(String key) {
        return key.startsWith("@relay:") ? RELAY.get(key.substring(7)) : null;
    }

    /** Body state uses the server-declared name even when the verified asset has a different local key. */
    static String bodyModel(UUID owner, String localKey) {
        var remote = REMOTES.get(owner);
        if (remote == null) return localKey;
        var state = remote.state;
        if (state.contentHash().isEmpty()) return state.modelName().equals(localKey) ? localKey : null;
        var exact = LOCAL.get(state.contentHash());
        var relay = RELAY.get(state.relayHash());
        return (exact != null && localKey.equals(exact.getFolderName())
                || relay != null && localKey.equals(relay.getFolderName())) ? state.modelName() : null;
    }

    public static boolean ownsCurrentModel(String subject, String model) {
        try {
            var remote = REMOTES.get(UUID.fromString(subject));
            return remote != null && model.equals(MODEL_KEYS.get(UUID.fromString(subject)));
        } catch (IllegalArgumentException e) { return false; }
    }

    public static String sidecarRevision(String subject, String modelName) {
        try {
            Remote remote = REMOTES.get(UUID.fromString(subject));
            if (remote == null || modelName == null || modelName.startsWith("@fallback:")) return "";
            var state = remote.state;
            var local = LOCAL.get(state.contentHash());
            boolean matchesCore = local != null && modelName.equals(local.getFolderName())
                    || !state.relayHash().isEmpty() && modelName.equals("@relay:" + state.relayHash());
            if (state.sidecarHash().isEmpty()) return matchesCore ? "default" : "";
            if (!SIDECARS.containsKey(state.sidecarHash())) return "";
            return matchesCore ? state.sidecarHash() : "scale-" + state.sidecarHash();
        } catch (IllegalArgumentException e) { return ""; }
    }

    public static long motionHandle(Path path) { return MOTIONS.getOrDefault(path, 0L); }

    public static ModelSidecar resolveSidecar(String revision, ModelSidecar local) {
        if (revision.equals("default")) return ModelSidecar.EMPTY;
        if (revision.startsWith("scale-")) {
            var remote = SIDECARS.get(revision.substring(6));
            return remote == null ? local : local.withScale(remote.scale());
        }
        return SIDECARS.getOrDefault(revision, local);
    }

    static void select(String name) {
        if (!selection.equals(name)) {
            selection = name;
            wantedAction = "";
            wantedMorph = "";
            restoreLocalPresentation = false;
            UPLOADS.clear();
            published = null;
        }
    }

    static void action(String name) {
        wantedAction = name == null ? "" : name;
        restartAction = true;
        actionRevision++;
        published = null;
    }

    static void morph(String name) {
        wantedMorph = name == null ? "" : name;
        published = null;
    }

    public static void apply(Player player, ManagedModel model) {
        Remote remote = REMOTES.get(player.getUUID());
        if (remote == null) {
            if (model.entityState().presentationAnimation != null) {
                var state = model.entityState();
                state.presentationAnimation = state.presentationMorph = null;
                BattlePoseApi.setMode(player, BattlePoseApi.Mode.AUTO);
                if (!state.playStageAnim && !state.scriptedAnimationPlaying) {
                    MmdSkinRendererPlayerHelper.resetModelAnimationState(player, model);
                    MorphSyncHelper.applyRemoteMorph(model, player.getName().getString(), "__reset__");
                }
            }
            return;
        }
        if (model.entityState().playStageAnim || model.entityState().scriptedAnimationPlaying) return;
        var state = remote.state;
        var e = model.entityState();
        BattlePoseApi.setMode(player, BattlePoseApi.Mode.valueOf(state.combatStance().name()));
        String revision = state.activeCustomAnim() + "/" + state.animStartServerTick() + "/" + state.animationHash();
        Path motion = CACHE.get(state.animationHash());
        String current = revision + (motion == null ? "" : "#cached");
        if (!current.equals(e.presentationAnimation)) {
            if (state.activeCustomAnim().isEmpty()) {
                MmdSkinRendererPlayerHelper.resetModelAnimationState(player, model);
                e.presentationAnimation = current;
            } else {
                String action = state.activeCustomAnim();
                if (!state.animationHash().isEmpty() && motion == null) action = switch (state.fallback()) {
                    case "sit" -> "ride";
                    case "wave" -> "#gesture:1:1:0:36:120:wave";
                    default -> "";
                };
                if (action.isEmpty()) {
                    if (e.presentationAnimation != null) MmdSkinRendererPlayerHelper.resetModelAnimationState(player, model);
                    e.presentationAnimation = current;
                } else {
                    if (!MmdSkinRendererPlayerHelper.startPresentationAction(model, action, motion,
                            state.animLoop(), remote.elapsedFrames()) && e.presentationAnimation != null) {
                        MmdSkinRendererPlayerHelper.resetModelAnimationState(player, model);
                    }
                    e.presentationAnimation = current;
                }
            }
        }
        if (e.gesture != null && state.animLoop() && (motion != null || state.animationHash().isEmpty())) {
            alignGesture(model, e.gesture, remote.elapsedFrames());
        }
        if (!state.activeMorph().equals(e.presentationMorph)) {
            MorphSyncHelper.applyRemoteMorph(model, player.getName().getString(), state.activeMorph().isEmpty() ? "__reset__" : state.activeMorph());
            e.presentationMorph = state.activeMorph();
        }
    }

    private static void alignGesture(ManagedModel model, GesturePlayback gesture, float elapsed) {
        var e = model.entityState();
        if (e.presentationClockTick == ticks || ticks % 5 != 0) return;
        e.presentationClockTick = ticks;
        float span = gesture.end() - gesture.start();
        if (span <= 0) return;
        long handle = model.modelInstance().getModelHandle();
        int layer = gesture.upperBody() ? 1 : 0;
        var nf = com.shiroha.mmdskin.NativeFunc.GetInst();
        float expected = gesture.start() + elapsed % span;
        float delta = Math.abs(expected - nf.GetLayerFrame(handle, layer));
        if (Math.min(delta, Math.abs(span - delta)) > 2.5f) nf.SeekLayer(handle, layer, expected);
    }

    public static void tick() {
        MorphEditClient.tick();
        BodyPreviewClient.tick();
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || signal == null || asset == null) return;
        if (!enabled) return;
        ticks++;
        String name = ModelSelectorConfig.getInstance().getPlayerModel(mc.player.getName().getString());
        select(name == null ? "" : name);
        if (restoreLocalPresentation) restoreLocalPresentation(mc.player);
        if (localClock != null && localClock.state.animLoop()
                && localClock.state.activeCustomAnim().equals(wantedAction) && ticks % 5 == 0) {
            var resolved = com.shiroha.mmdskin.player.model.PlayerModelResolver.resolve(mc.player);
            if (resolved != null && resolved.model().entityState().gesture != null) {
                alignGesture(resolved.model(), resolved.model().entityState().gesture, localClock.elapsedFrames());
            }
        }
        var mode = BattlePoseApi.getMode(mc.player);
        String stance = mode.name();
        if (!observedStance.equals(stance)) {
            observedStance = stance;
            published = null;
        }
        if (ticks % 200 == 0) {
            var referenced = new HashSet<String>();
            for (var remote : REMOTES.values()) {
                var state = remote.state;
                referenced.add(state.sidecarHash());
                referenced.add(state.animationHash());
                referenced.add(state.relayHash());
            }
            CACHE.entrySet().removeIf(entry -> {
                if (referenced.contains(entry.getKey())) return false;
                Long handle = MOTIONS.remove(entry.getValue());
                if (handle != null) com.shiroha.mmdskin.NativeFunc.GetInst().DeleteAnimation(handle);
                SIDECARS.remove(entry.getKey());
                RELAY.remove(entry.getKey());
                return true;
            });
            LOOKUPS.keySet().removeIf(hash -> !referenced.contains(hash));
        }
        if ((published == null || ticks >= nextSidecarCheck) && !preparing && ticks % 2 == 0) {
            prepare(PlayerPresentationState.Stance.valueOf(stance));
        }
        if (!indexing && !REMOTES.isEmpty() && ticks >= nextIndexTick) indexLocal();
        sendChunks(mc.player.getUUID());
        fetchMissing();
    }

    private static void restoreLocalPresentation(Player player) {
        var resolved = com.shiroha.mmdskin.player.model.PlayerModelResolver.resolve(player);
        if (resolved == null) return;
        restoreLocalPresentation = false;
        var model = resolved.model();
        var entity = model.entityState();
        if (entity.playStageAnim || entity.scriptedAnimationPlaying) return;
        if (localClock != null && !wantedAction.isEmpty() && wantedAction.equals(localClock.state.activeCustomAnim())) {
            MmdSkinRendererPlayerHelper.startPresentationAction(model, wantedAction, null,
                    localClock.state.animLoop(), localClock.elapsedFrames());
        }
        if (!wantedMorph.isEmpty()) MorphSyncHelper.applyRemoteMorph(model, resolved.playerName(), wantedMorph);
    }

    private static void prepare(PlayerPresentationState.Stance stance) {
        int epoch = generation;
        String name = selection, action = wantedAction, morph = wantedMorph;
        boolean relay = privateRelay, restart = restartAction;
        int maxModelBytes = modelByteLimit;
        int revision = actionRevision;
        PreparedModel prior = preparedModel;
        nextSidecarCheck = ticks + 40;
        PlayerPresentationState sending = declaration;
        preparing = true;
        WORKER.execute(() -> {
            String contentHash = "", relayHash = "", sidecarHash = "", animationHash = "";
            byte[] sidecarData = null, modelBytes = null, motionBytes = null;
            var height = PlayerPresentationState.Height.NORMAL;
            var entry = name.equals(UIConstants.DEFAULT_MODEL_NAME) ? null : ModelCatalogEntry.findByFolderName(name);
            var gesture = GesturePlayback.decode(action);
            boolean loop = !action.isEmpty() && (gesture == null || gesture.loop());
            String actionId = gesture == null ? action : gesture.animation();
            if (entry != null) {
                try {
                    Path folder = Path.of(entry.getFolderPath());
                    Path recipe = folder.resolve(ModelSidecar.FILE_NAME);
                    long modified = Files.isRegularFile(recipe) ? Files.getLastModifiedTime(recipe).toMillis() : 0;
                    if (prior != null && prior.name.equals(name) && prior.relay == relay && prior.sidecarTime == modified) {
                        contentHash = prior.hash;
                        height = prior.height;
                        sidecarHash = prior.sidecarHash;
                        relayHash = prior.relayHash;
                        sidecarData = prior.sidecar;
                        modelBytes = prior.bundle;
                    } else {
                        sidecarData = ModelSidecar.read(folder);
                        var sidecar = ModelSidecar.parse(sidecarData);
                        sidecarHash = sidecar.hash();
                        height = PlayerPresentationState.Height.valueOf(sidecar.scale().height().name());
                        var content = ModelContent.inspect(entry);
                        contentHash = content.hash();
                        LOCAL.put(contentHash, entry);
                        if (relay && sidecar.sharingPolicy() == ModelSidecar.SharingPolicy.RELAY_ALLOWED
                                && !entry.isPMD() && !entry.isVRM()) {
                            byte[] packed = RelayModelBundle.pack(content);
                            if (packed.length <= maxModelBytes) {
                                modelBytes = packed;
                                relayHash = ModelSidecar.sha256(packed);
                            }
                        }
                    }
                } catch (IOException | RuntimeException error) {
                    LogManager.getLogger().warn("Could not prepare MMDskin presentation for {}: {}", name, error.getMessage());
                }
                if (PlayerPresentationState.portableName(actionId)) {
                    try {
                        Path clip = AnimationLibrary.customVmd(entry.getFolderPath(), actionId);
                        if (clip != null && Files.size(clip) <= PresentationAssetPacket.Kind.MOTION.maximum) {
                            motionBytes = Files.readAllBytes(clip);
                            if (motionBytes.length <= PresentationAssetPacket.Kind.MOTION.maximum) animationHash = ModelSidecar.sha256(motionBytes);
                        }
                    } catch (IOException ignored) {}
                }
            }
            String lower = actionId.toLowerCase(java.util.Locale.ROOT);
            String fallback = lower.contains("sit") || lower.equals("ride") ? "sit" : lower.contains("wave") ? "wave" : "";
            var next = new PlayerPresentationState(name, contentHash, sidecarHash, action, restart ? Long.MIN_VALUE : 0,
                    loop, morph, stance, height, animationHash, fallback, relayHash);
            byte[] sidecar = sidecarData, bundle = modelBytes, motion = motionBytes;
            long timestamp = 0;
            if (entry != null) {
                try { timestamp = Files.getLastModifiedTime(Path.of(entry.getFolderPath()).resolve(ModelSidecar.FILE_NAME)).toMillis(); }
                catch (IOException ignored) {}
            }
            PreparedModel prepared = new PreparedModel(name, relay, timestamp, contentHash, height, sidecarHash,
                    relayHash, sidecar, bundle);
            Minecraft.getInstance().execute(() -> {
                if (epoch != generation) return;
                preparing = false;
                if (relay != privateRelay || maxModelBytes != modelByteLimit) return;
                if (revision != actionRevision || !selection.equals(name) || !wantedAction.equals(action) || !wantedMorph.equals(morph)
                        || !observedStance.equals(stance.name())) return;
                preparedModel = prepared;
                preparedMotion = motion;
                if (!restart && samePayload(declaration, next)) {
                    published = declaration;
                    return;
                }
                if (!next.equals(sending) || restart) {
                    signal.accept(PresentationPacket.declare(next));
                    if (!next.sidecarHash().equals(declaration.sidecarHash())
                            && entry != null && sending.modelName().equals(name)) {
                        var repository = com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime.get().modelRepository();
                        if (sidecar == null || next.contentHash().isEmpty()
                                || !repository.refreshMaterialSidecar(name, next.contentHash(), ModelSidecar.parse(sidecar))) {
                            repository.reloadModel(name);
                            restoreLocalPresentation = true;
                        }
                    }
                }
                declaration = next;
                published = next;
                restartAction = false;
            });
        });
    }

    private static boolean samePayload(PlayerPresentationState a, PlayerPresentationState b) {
        return a.atTick(0).equals(b.atTick(0));
    }

    private static void queue(PresentationAssetPacket.Kind kind, String hash, byte[] bytes) {
        if (!hash.isEmpty() && bytes != null && bytes.length != 0) UPLOADS.add(new Outbound(kind, hash, bytes, 0));
    }

    private static void sendChunks(UUID player) {
        for (int i = 0; i < uploadChunksPerTick && !UPLOADS.isEmpty(); i++) {
            Outbound next = UPLOADS.removeFirst();
            var request = PresentationAssetPacket.request(next.kind, player, next.hash);
            if (!request.authorizedBy(declaration) || next.kind == PresentationAssetPacket.Kind.MODEL && !privateRelay) continue;
            int end = Math.min(next.bytes.length, next.offset + PresentationAssetPacket.CHUNK_BYTES);
            asset.accept(PresentationAssetPacket.chunk(next.kind, player, next.hash, next.offset, next.bytes.length,
                    Arrays.copyOfRange(next.bytes, next.offset, end)));
            if (end < next.bytes.length) UPLOADS.addFirst(new Outbound(next.kind, next.hash, next.bytes, end));
        }
    }

    private static void fetchMissing() {
        if (incoming != null && ticks - incoming.requestedAt < (incoming.bytes == null ? 20 : 600)) return;
        incoming = null;
        if (ticks % 5 != 0) return;
        for (var item : REMOTES.entrySet()) {
            var state = item.getValue().state;
            for (var kind : PresentationAssetPacket.Kind.values()) {
                var template = PresentationAssetPacket.request(kind, item.getKey(), "");
                String hash = template.advertisedBy(state);
                if (hash.isEmpty() || CACHE.containsKey(hash) || kind == PresentationAssetPacket.Kind.MODEL
                        && (!privateRelay || LOCAL.containsKey(state.contentHash()))) continue;
                var request = PresentationAssetPacket.request(kind, item.getKey(), hash);
                long previous = LOOKUPS.getOrDefault(hash, -100L);
                if (ticks - previous < 25) continue;
                LOOKUPS.put(hash, (long) ticks);
                int epoch = generation;
                WORKER.execute(() -> {
                    if (!authorized(epoch, request)) return;
                    try {
                        Path found = PresentationAssetCache.find(kind, hash);
                        if (found != null) {
                            publishAsset(epoch, request, found);
                            LogManager.getLogger().debug("Loaded cached MMDskin {} asset {}", kind, hash);
                            return;
                        }
                    } catch (IOException ignored) {}
                    Minecraft.getInstance().execute(() -> {
                        if (incoming != null || !authorized(epoch, request)) return;
                        incoming = new Incoming(request);
                        asset.accept(request);
                    });
                });
                return;
            }
        }
    }

    private static boolean authorized(int epoch, PresentationAssetPacket request) {
        var remote = REMOTES.get(request.owner());
        return epoch == generation && remote != null && request.authorizedBy(remote.state)
                && (request.kind() != PresentationAssetPacket.Kind.MODEL || privateRelay);
    }

    private static void publishAsset(int epoch, PresentationAssetPacket request, Path path) throws IOException {
        if (!authorized(epoch, request)) return;
        var kind = request.kind();
        String hash = request.hash();
        ModelSidecar sidecar = kind == PresentationAssetPacket.Kind.SIDECAR
                ? ModelSidecar.parse(ModelSidecar.read(path.getParent())) : null;
        long size = Files.size(path);
        long motion = kind == PresentationAssetPacket.Kind.MOTION
                ? com.shiroha.mmdskin.NativeFunc.GetInst().LoadAnimation(0, path.toString()) : 0;
        if (kind == PresentationAssetPacket.Kind.MOTION && motion == 0) throw new IOException("Failed to decode VMD");
        Minecraft.getInstance().execute(() -> {
            if (!authorized(epoch, request)) {
                if (motion != 0) com.shiroha.mmdskin.NativeFunc.GetInst().DeleteAnimation(motion);
                return;
            }
            if (motion != 0) {
                Long duplicate = MOTIONS.putIfAbsent(path, motion);
                if (duplicate != null) com.shiroha.mmdskin.NativeFunc.GetInst().DeleteAnimation(motion);
            }
            CACHE.put(hash, path);
            if (sidecar != null) SIDECARS.put(hash, sidecar);
            if (kind == PresentationAssetPacket.Kind.MODEL) {
                RELAY.put(hash, new ModelCatalogEntry("@relay:" + hash, path.getParent().toString(),
                        path.toString(), path.getFileName().toString(), false, false, size));
            }
        });
    }

    private static void indexLocal() {
        indexing = true;
        int epoch = generation;
        WORKER.execute(() -> {
            Map<String, ModelCatalogEntry> index = new HashMap<>();
            ModelCatalogEntry.loadFallbacks();
            var names = new HashMap<String, ModelCatalogEntry>();
            for (var entry : ModelCatalogEntry.scanModels()) {
                names.put(entry.getFolderName(), entry);
                try { index.putIfAbsent(ModelContent.inspect(entry).hash(), entry); }
                catch (IOException | RuntimeException ignored) {}
            }
            Minecraft.getInstance().execute(() -> {
                if (epoch != generation) return;
                LOCAL.clear();
                LOCAL.putAll(index);
                localNames = Map.copyOf(names);
                indexing = false;
                nextIndexTick = ticks + 600;
            });
        });
    }

    public static void disconnect() {
        generation++;
        enabled = privateRelay = preparing = indexing = false;
        REMOTES.clear();
        MODEL_KEYS.clear();
        CACHE.clear();
        SIDECARS.clear();
        if (!MOTIONS.isEmpty()) {
            MOTIONS.values().forEach(handle -> com.shiroha.mmdskin.NativeFunc.GetInst().DeleteAnimation(handle));
            MOTIONS.clear();
        }
        RELAY.clear();
        LOCAL.clear();
        localNames = Map.of();
        LOOKUPS.clear();
        UPLOADS.clear();
        incoming = null;
        published = null;
        declaration = PlayerPresentationState.EMPTY;
        preparedModel = null;
        preparedMotion = null;
        nextSidecarCheck = 0;
        selection = wantedAction = wantedMorph = "";
        observedStance = "";
        restartAction = restoreLocalPresentation = false;
        ticks = nextIndexTick = 0;
        localActionTick = Long.MIN_VALUE;
        localClock = null;
    }
}
