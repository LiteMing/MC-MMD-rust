package com.shiroha.mmdskin.player.render;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BattlePoseApi;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.scene.RenderScene;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;
import com.mojang.blaze3d.systems.RenderSystem;

public final class EquipmentAttachments {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, Map<String, Attachment>> CONFIGS = new HashMap<>();
    private static final Map<Long, Vector3f> PIVOT_CENTERS = new HashMap<>();
    private static final long DEFAULTS_CHECK_INTERVAL = 1_000_000_000L;
    private static final Pattern VARIANT = Pattern.compile("[a-z0-9_]{1,64}");
    private static final float[] BONE_MATRIX = new float[16];
    private static final Vector3f ZERO = new Vector3f();
    private static final float RAD = (float) Math.PI / 180;
    private static Map<String, Attachment> defaults = Map.of();
    private static FileTime defaultsModified;
    private static FileTime localModified;
    private static long defaultsCheckedAt = System.nanoTime() - DEFAULTS_CHECK_INTERVAL;
    private static Preview preview;
    private static Matrix4f previewTransform;

    public record Attachment(String asset, String bone, boolean stow,
                             float x, float y, float z, float pitch, float yaw, float roll, float scale,
                             boolean centerPivot, float handScale) {
        public Attachment(String asset, String bone, boolean stow,
                          float x, float y, float z, float pitch, float yaw, float roll, float scale) {
            this(asset, bone, stow, x, y, z, pitch, yaw, roll, scale, false, 0f);
        }

        public Attachment {
            asset = asset == null ? "" : asset.strip();
            bone = bone == null ? "" : bone.strip();
            x = bounded(x, -80, 80, 0);
            y = bounded(y, -80, 80, 0);
            z = bounded(z, -80, 80, 0);
            pitch = bounded(pitch, -360, 360, 0);
            yaw = bounded(yaw, -360, 360, 0);
            roll = bounded(roll, -360, 360, 0);
            scale = bounded(scale, 0.01f, 20, 1);
            handScale = bounded(handScale, 0, 20, 0);
        }

        private static float bounded(float value, float min, float max, float fallback) {
            return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
        }
    }

    private record Preview(String model, String key, Attachment attachment) {}

    private EquipmentAttachments() {}

    public static String key(AbstractClientPlayer player, EquipmentSlot slot) {
        return key(player.getItemBySlot(slot), slot);
    }

    static String key(ItemStack stack, EquipmentSlot slot) {
        if (stack.isEmpty()) return "";
        String key = slot.getName() + "/" + BuiltInRegistries.ITEM.getKey(stack.getItem());
        String variant = rawVariant(stack);
        if (!variant.isEmpty() && VARIANT.matcher(variant).matches()) key += "#" + variant;
        return key;
    }

    static String rawVariant(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag == null ? "" : tag.getString("rest_garment");
    }

    public static Attachment get(String model, String key) {
        if (key == null || key.isEmpty()) return null;
        if (model != null && !model.isBlank()) {
            Attachment binding = CONFIGS.computeIfAbsent(model, EquipmentAttachments::load).get(key);
            if (binding != null) return binding;
        }
        refreshDefaults();
        Attachment binding = defaults.get(key);
        if (binding != null || !(key.startsWith("mainhand/") || key.startsWith("offhand/"))) return binding;
        String itemId = key.substring(key.indexOf('/') + 1);
        binding = defaults.get("hand/" + itemId);
        if (binding == null) binding = defaults.get(itemId);
        if (binding != null) return binding;
        if (itemId.indexOf('#') >= 0) {
            itemId = itemId.substring(0, itemId.indexOf('#'));
            binding = defaults.get("hand/" + itemId);
        }
        return binding != null ? binding : defaults.get(itemId);
    }

    static void refreshDefaults() {
        long now = System.nanoTime();
        if (now - defaultsCheckedAt < DEFAULTS_CHECK_INTERVAL) return;
        defaultsCheckedAt = now;

        Path folder = PathConstants.getEquipmentDir().toPath();
        Path file = folder.resolve("defaults.json");
        Path local = folder.resolve("defaults.local.json");
        FileTime modified = modifiedTime(file);
        FileTime localTime = modifiedTime(local);
        if (java.util.Objects.equals(modified, defaultsModified)
                && java.util.Objects.equals(localTime, localModified)) return;
        var merged = new HashMap<>(loadBindings(file));
        merged.putAll(loadBindings(local));
        defaults = merged;
        defaultsModified = modified;
        localModified = localTime;
        EquipmentIcons.invalidateBindings();
    }

    private static FileTime modifiedTime(Path file) {
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return attributes.isRegularFile() ? attributes.lastModifiedTime() : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    public static void clearCache() {
        CONFIGS.clear();
        PIVOT_CENTERS.clear();
        defaults = Map.of();
        defaultsModified = null;
        localModified = null;
        EquipmentIcons.clear();
        defaultsCheckedAt = System.nanoTime() - DEFAULTS_CHECK_INTERVAL;
    }

    public static void releasePivot(long modelHandle) {
        PIVOT_CENTERS.remove(modelHandle);
    }

    public static void setPreview(String model, String key, Attachment attachment) {
        preview = attachment == null ? null : new Preview(model, key, attachment);
    }

    public static void beginPreviewFrame() {
        previewTransform = null;
    }

    public static Matrix4f previewTransform() {
        return previewTransform;
    }

    public static void save(String model, String key, Attachment attachment) throws IOException {
        Map<String, Attachment> bindings = new HashMap<>(CONFIGS.computeIfAbsent(model, EquipmentAttachments::load));
        if (attachment.asset().isEmpty()) bindings.remove(key);
        else bindings.put(key, attachment);
        Path file = file(model);
        Path pending = Files.createTempFile(file.getParent(), "equipment-", ".json");
        try {
            try (var writer = Files.newBufferedWriter(pending)) {
                GSON.toJson(bindings, writer);
            }
            Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            CONFIGS.put(model, bindings);
            EquipmentIcons.invalidateBindings();
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static Map<String, Attachment> load(String model) {
        return loadBindings(file(model));
    }

    private static Map<String, Attachment> loadBindings(Path file) {
        if (Files.isRegularFile(file)) {
            try (var reader = Files.newBufferedReader(file)) {
                Map<String, Attachment> loaded = GSON.fromJson(reader, new TypeToken<Map<String, Attachment>>() {});
                if (loaded != null) return loaded;
            } catch (IOException | RuntimeException e) {
                LogManager.getLogger().warn("Could not read {}", file, e);
            }
        }
        return Map.of();
    }

    private static Path file(String model) {
        String folder = model.replace('/', '_').replace('\\', '_');
        if (folder.equals(".") || folder.equals("..")) throw new IllegalArgumentException("Invalid model folder");
        return PathConstants.getModelDir(folder).toPath().resolve("equipment.json");
    }

    public static boolean isStowed(AbstractClientPlayer player, String model, EquipmentSlot slot) {
        return shouldStow(player, get(model, key(player, slot)));
    }

    private static boolean shouldStow(AbstractClientPlayer player, Attachment attachment) {
        return attachment != null && attachment.stow && !attachment.asset.isEmpty()
                && !BattlePoseApi.isInBattle(player) && !player.isUsingItem() && !player.swinging;
    }

    public static boolean render(AbstractClientPlayer player, ManagedModel avatar, EquipmentSlot slot,
                                 PoseStack stack, int light, float tickDelta) {
        String model = avatar.modelName();
        String key = key(player, slot);
        if (key.isEmpty()) return false;
        boolean editing = InventoryRenderHelper.isRenderingPreview() && preview != null
                && preview.model.equals(model) && preview.key.equals(key);
        Attachment attachment = editing ? preview.attachment : get(model, key);
        if (attachment == null || attachment.asset.isEmpty()) {
            if (slot.getType() == EquipmentSlot.Type.HAND) {
                avatar.entityState().equipmentStow[slot == EquipmentSlot.MAINHAND ? 0 : 1] = -1;
            }
            return false;
        }

        var nativeFunc = NativeFunc.GetInst();
        long handle = avatar.modelInstance().modelHandle();
        boolean hand = slot.getType() == EquipmentSlot.Type.HAND;
        boolean stowed = hand && shouldStow(player, attachment);
        if (!resolveBone(nativeFunc, handle, player, slot, attachment.bone)) return false;
        Matrix4f boneTransform = new Matrix4f().set(BONE_MATRIX);
        String socketName = switch (slot) {
            case MAINHAND, OFFHAND -> {
                HumanoidArm arm = slot == EquipmentSlot.MAINHAND ? player.getMainArm() : player.getMainArm().getOpposite();
                yield arm == HumanoidArm.LEFT ? "leftHand" : "rightHand";
            }
            case CHEST -> "back";
            case LEGS, FEET -> "waist";
            default -> "";
        };
        var socket = avatar.sidecar().sockets().get(socketName);
        if (attachment.bone.isEmpty() && socket != null && !socket.bone().isEmpty()
                && findBone(nativeFunc, handle, socket.bone())) boneTransform.set(BONE_MATRIX);
        if (hand && attachment.stow) {
            float blend = stowBlend(avatar, slot, stowed);
            if (blend > 0 && findBone(nativeFunc, handle, "上半身2", "上半身", "Chest", "Spine", "J_Bip_C_Chest")) {
                var backSocket = avatar.sidecar().sockets().get("back");
                if (backSocket != null && !backSocket.bone().isEmpty()) {
                    findBone(nativeFunc, handle, backSocket.bone());
                }
                Matrix4f back = new Matrix4f().set(BONE_MATRIX);
                if (backSocket == null) back.translate(0, 0, -1.8f);
                Quaternionf rotation = boneTransform.getNormalizedRotation(new Quaternionf())
                        .slerp(back.getNormalizedRotation(new Quaternionf()), blend);
                Vector3f position = boneTransform.getTranslation(new Vector3f())
                        .lerp(back.getTranslation(new Vector3f()), blend);
                boneTransform.translationRotate(position, rotation);
            }
        }

        ManagedModel equipment = acquireAsset(attachment);
        stack.pushPose();
        try {
            stack.mulPoseMatrix(boneTransform);
            stack.last().normal().mul(boneTransform.get3x3(new org.joml.Matrix3f()));
            var activeSocket = stowed ? avatar.sidecar().sockets().get("back") : socket;
            if (activeSocket != null) activeSocket.apply(stack);
            stack.translate(attachment.x, attachment.y, attachment.z);
            if (editing) {
                previewTransform = new Matrix4f(RenderSystem.getProjectionMatrix()).mul(InventoryRenderHelper.modelView(stack.last().pose()));
            }
            if (equipment == null) return false;
            var modelInstance = equipment.modelInstance();
            Vector3f center = attachment.centerPivot
                    ? PIVOT_CENTERS.computeIfAbsent(modelInstance.modelHandle(), EquipmentAttachments::loadPivotCenter)
                    : null;
            applyAssetTransform(stack, attachment, modelInstance.modelSpaceScale(), center);
            modelInstance.render(player, 0, 0, ZERO, tickDelta, stack, light, RenderScene.ITEM);
            return true;
        } finally {
            stack.popPose();
        }
    }

    static void applyAssetTransform(PoseStack stack, Attachment attachment, float equipSpace, Vector3f center) {
        stack.mulPose(new Quaternionf().rotationXYZ(attachment.pitch * RAD, attachment.yaw * RAD, attachment.roll * RAD));
        float displayScale = attachment.handScale > 0f ? attachment.handScale : attachment.scale;
        float scale = displayScale / equipSpace;
        stack.scale(scale, scale, scale);
        if (center != null) {
            stack.translate(-center.x * equipSpace, -center.y * equipSpace, -center.z * equipSpace);
        }
    }

    private static Vector3f loadPivotCenter(long modelHandle) {
        var nativeFunc = NativeFunc.GetInst();
        long count = nativeFunc.GetVertexCount(modelHandle);
        int vertexBytes = 3 * Float.BYTES;
        if (count <= 0 || count > Integer.MAX_VALUE / vertexBytes) return ZERO;
        var bytes = MemoryUtil.memAlloc((int) count * vertexBytes).order(ByteOrder.nativeOrder());
        try {
            if (nativeFunc.CopyOriginalPositionsToBuffer(modelHandle, bytes, (int) count) != count) return ZERO;
            return restMeshCenter(bytes.asFloatBuffer());
        } finally {
            MemoryUtil.memFree(bytes);
        }
    }

    static Vector3f restMeshCenter(FloatBuffer positions) {
        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
        Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);
        Vector3f vertex = new Vector3f();
        while (positions.remaining() >= 3) {
            vertex.set(positions.get(), positions.get(), positions.get());
            if (vertex.isFinite()) {
                min.min(vertex);
                max.max(vertex);
            }
        }
        return min.isFinite() ? min.mul(0.5f).fma(0.5f, max) : ZERO;
    }

    public static ManagedModel acquireAsset(Attachment attachment) {
        var key = new ModelRequestKey(ModelSubjectKind.EQUIPMENT, "shared", attachment.asset());
        return ClientRenderRuntime.get().modelRepository().acquire(key);
    }

    private static float stowBlend(ManagedModel avatar, EquipmentSlot slot, boolean stowed) {
        var state = avatar.entityState();
        int index = slot == EquipmentSlot.MAINHAND ? 0 : 1;
        long now = System.nanoTime();
        float target = stowed ? 1 : 0;
        float current = state.equipmentStow[index];
        float step = Math.min(1, (now - state.equipmentStowTime[index]) / 180_000_000f);
        float result = current < 0 ? target
                : current + Math.max(-step, Math.min(step, target - current));
        state.equipmentStowTime[index] = now;
        state.equipmentStow[index] = result;
        return result * result * (3 - 2 * result);
    }

    private static boolean resolveBone(NativeFunc nativeFunc, long handle, AbstractClientPlayer player,
                                       EquipmentSlot slot, String bone) {
        if (!bone.isEmpty()) return nativeFunc.GetBoneTransform(handle, bone, BONE_MATRIX);
        return switch (slot) {
            case MAINHAND, OFFHAND -> {
                HumanoidArm arm = slot == EquipmentSlot.MAINHAND ? player.getMainArm() : player.getMainArm().getOpposite();
                yield arm == HumanoidArm.RIGHT
                        ? findBone(nativeFunc, handle,
                                "右item", "右アイテム", "右持ち物", "right_item", "rightitem", "ritem", "item_r",
                                "右手首", "RightHand", "right_hand", "J_Bip_R_Hand")
                        : findBone(nativeFunc, handle,
                                "左item", "左アイテム", "左持ち物", "left_item", "leftitem", "litem", "item_l",
                                "左手首", "LeftHand", "left_hand", "J_Bip_L_Hand");
            }
            case HEAD -> findBone(nativeFunc, handle, "頭", "Head", "head", "J_Bip_C_Head");
            case CHEST -> findBone(nativeFunc, handle, "上半身2", "上半身", "Chest", "Spine", "J_Bip_C_Chest");
            case LEGS, FEET -> findBone(nativeFunc, handle, "下半身", "Hips", "hips", "J_Bip_C_Hips");
        };
    }

    private static boolean findBone(NativeFunc nativeFunc, long handle, String... names) {
        for (String name : names) {
            if (nativeFunc.GetBoneTransform(handle, name, BONE_MATRIX)) return true;
        }
        return false;
    }
}
