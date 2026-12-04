package com.shiroha.mmdskin.render.terrain;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.player.render.PlayerRenderHelper;
import net.minecraft.client.Minecraft;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/** Reuses the nearest world-space boxes between client ticks. Native code rebases them at each fixed physics step. */
public final class WorldClothTerrain {
    private static final int MAX_FAST_BOXES = 24;
    static final int MAX_SDF_BOXES = 128;
    private static final int STRIDE = 10;
    /** 身体相对竖直方向倾斜超过 45° 时视为俯卧/翻滚高夹挤风险姿态，暂停世界方块布料碰撞。 */
    private static final float MIN_UPRIGHT_UP_Y = 0.70710678f;
    /** 单帧四元数夹角超过 20°（cos(10°)）视为大幅度快速扭转，触发布料碰撞暂停与稳定冷却。 */
    private static final float RAPID_ROTATION_MIN_ABS_DOT = 0.98480775f;
    /** 单帧瞬移/剧烈位移超过 0.6 格时触发稳定冷却，避免布料穿透方块后弹飞。 */
    private static final double RAPID_DISPLACEMENT_SQ = 0.6d * 0.6d;
    /** 低矮碰撞箱（如活板门爬行、游泳、鞘翅、睡眠）高度阈值。 */
    private static final float MIN_UPRIGHT_BB_HEIGHT = 1.0f;
    /** 姿态恢复直立与平稳后的稳定冷却 tick 数（约 0.5 秒）。 */
    static final long STABILIZE_COOLDOWN_TICKS = 10L;

    private final float[] boxes = new float[MAX_SDF_BOXES * STRIDE];
    private final double[] distances = new double[MAX_SDF_BOXES];
    private final float[] sortScratch = new float[STRIDE];
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
    private final Quaternionf rotation = new Quaternionf();
    private final Quaternionf lastRotation = new Quaternionf();
    private final Vector3f translation = new Vector3f();
    private Level scanLevel;
    private int count;
    private int originX, originY, originZ;
    private double scanX, scanY, scanZ;
    private double lastX, lastY, lastZ;
    private boolean hasLastTransform;
    private long cooldownUntilTick = Long.MIN_VALUE;
    private long scanTick = Long.MIN_VALUE;
    private long generation = Long.MIN_VALUE;
    private boolean sent;
    private boolean lastMeshClothScan;
    private long fastTerrainSignature;
    private double fastTerrainX, fastTerrainY, fastTerrainZ;
    private boolean hasFastTerrainSignature;
    private boolean fastTerrainChanged;

    /** 纯策略判断：检测身体是否处于大幅倾斜、剧烈扭转或位移跳变状态，需要暂停世界方块布料碰撞。 */
    public static boolean isBodyUnstableForClothCollision(boolean suppressedPose,
                                                          float bbHeight,
                                                          Quaternionfc currentRotation,
                                                          Quaternionfc previousRotation,
                                                          double displacementSq,
                                                          boolean meshCloth) {
        if (suppressedPose || bbHeight < MIN_UPRIGHT_BB_HEIGHT || currentRotation == null) {
            return true;
        }
        // 单位四元数变换 (0, 1, 0) 后的 Y 分量 = 1 - 2*(x^2 + z^2)
        float upY = 1.0f - 2.0f * (currentRotation.x() * currentRotation.x() + currentRotation.z() * currentRotation.z());
        if (upY < MIN_UPRIGHT_UP_Y) {
            return true;
        }
        if (!meshCloth && previousRotation != null) {
            float absDot = Math.abs(previousRotation.x() * currentRotation.x() + previousRotation.y() * currentRotation.y() + previousRotation.z() * currentRotation.z() + previousRotation.w() * currentRotation.w());
            if (absDot < RAPID_ROTATION_MIN_ABS_DOT) {
                return true;
            }
        }
        // Mesh cloth resets its motion history and projects onto the destination terrain.
        return !meshCloth && displacementSq > RAPID_DISPLACEMENT_SQ;
    }

    public void update(AbstractClientPlayer player, ModelInstance model, MutableRenderPose pose,
                       float outerScale, float tickDelta) {
        float scale = outerScale * model.modelSpaceScale();
        boolean suppressedPose = !player.isAlive()
                || player.isSpectator()
                || player.isFallFlying()
                || player.isSleeping()
                || player.isVisuallySwimming()
                || player.isSwimming();
        if (!(scale > 0 && Float.isFinite(scale))) {
            clear(model);
            hasLastTransform = false;
            return;
        }

        double x = Mth.lerp(tickDelta, player.xo, player.getX());
        double y = Mth.lerp(tickDelta, player.yo, player.getY());
        double z = Mth.lerp(tickDelta, player.zo, player.getZ());
        var renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(player);
        var stageOrigin = StageActorPlacement.origin(player);
        if (stageOrigin != null) {
            x = stageOrigin.x();
            y = stageOrigin.y();
            z = stageOrigin.z();
        } else if (renderer != null) {
            Vec3 renderOffset = renderer.getRenderOffset(player, tickDelta);
            x += renderOffset.x;
            y += renderOffset.y + PlayerRenderHelper.crouchOriginCorrection(player);
            z += renderOffset.z;
        }
        long tick = player.level().getGameTime();

        rotation.rotationY(-pose.bodyYaw * Mth.DEG_TO_RAD);
        if (pose.rotation() == null) rotation.rotateX(pose.bodyPitch * Mth.DEG_TO_RAD);
        else rotation.mul(pose.rotation());
        rotation.normalize();

        double displacementSq = hasLastTransform
                ? Mth.lengthSquared(x - lastX, y - lastY, z - lastZ)
                : 0.0d;
        boolean meshRequested = ConfigManager.isMeshClothSimulationEnabled()
                && player == Minecraft.getInstance().player;
        boolean unstable = isBodyUnstableForClothCollision(
                suppressedPose,
                player.getBbHeight(),
                rotation,
                hasLastTransform ? lastRotation : null,
                displacementSq, meshRequested);

        lastRotation.set(rotation);
        lastX = x;
        lastY = y;
        lastZ = z;
        hasLastTransform = true;

        if (unstable) {
            cooldownUntilTick = tick + STABILIZE_COOLDOWN_TICKS;
            clear(model);
            return;
        }
        if (cooldownUntilTick != Long.MIN_VALUE) {
            if (tick < cooldownUntilTick && tick >= cooldownUntilTick - STABILIZE_COOLDOWN_TICKS - 40L) {
                clear(model);
                return;
            }
            cooldownUntilTick = Long.MIN_VALUE;
        }

        boolean meshCloth = false;
        if (meshRequested) {
            meshCloth = model.prepareWorldMeshCloth(x, y, z, fastTerrainChanged || scanLevel != player.level());
        } else {
            model.suspendWorldMeshCloth();
        }
        fastTerrainChanged = false;
        boolean refresh = scanLevel != player.level() || generation != VisualTerrainCache.generation()
                || lastMeshClothScan != meshCloth
                || scanTick > tick || scanTick == Long.MIN_VALUE
                || (tick != scanTick && (tick - scanTick >= 3
                || Mth.lengthSquared(x - scanX, y - scanY, z - scanZ) > 0.05 * 0.05));
        if (refresh) {
            scan(player, x, y, z, tick, meshCloth);
            if (meshRequested && !meshCloth) observeFastGeometry(x, y, z);
            else hasFastTerrainSignature = false;
        }
        if (count == 0) {
            clear(model);
            return;
        }

        translation.set(pose.translation);
        // The render backends rotate explicit body rotations about the torso pivot.
        if (pose.rotation() != null) {
            translation.y -= 0.86f;
            translation.rotate(rotation);
            translation.y += 0.86f;
        } else {
            translation.rotate(rotation);
        }
        x += translation.x * outerScale;
        y += translation.y * outerScale;
        z += translation.z * outerScale;
        model.setWorldClothTerrain(refresh || !sent ? boxes : null, count,
                x - originX, y - originY, z - originZ, originX, originY, originZ, scale, rotation);
        sent = true;
    }

    public void clear(ModelInstance model) {
        model.suspendWorldMeshCloth();
        if (sent) {
            model.setWorldClothTerrain(null, 0, 0, 0, 0, 0, 0, 0, 1, rotation.identity());
            sent = false;
        }
    }

    private void observeFastGeometry(double x, double y, double z) {
        long signature = count;
        for (int i = 0; i < count; i++) {
            int base = i * STRIDE;
            int boxHash = Double.hashCode(originX + (double) boxes[base]);
            boxHash = 31 * boxHash + Double.hashCode(originY + (double) boxes[base + 1]);
            boxHash = 31 * boxHash + Double.hashCode(originZ + (double) boxes[base + 2]);
            for (int component = 3; component < STRIDE; component++) {
                boxHash = 31 * boxHash + Float.hashCode(boxes[base + component]);
            }
            signature += Integer.toUnsignedLong(boxHash);
        }
        if (hasFastTerrainSignature && Mth.lengthSquared(x - fastTerrainX, y - fastTerrainY, z - fastTerrainZ) < 0.0025) {
            fastTerrainChanged = signature != fastTerrainSignature;
        }
        fastTerrainSignature = signature;
        fastTerrainX = x;
        fastTerrainY = y;
        fastTerrainZ = z;
        hasFastTerrainSignature = true;
    }

    private void scan(AbstractClientPlayer player, double x, double y, double z, long tick, boolean meshCloth) {
        scanX = x;
        scanY = y;
        scanZ = z;
        scanTick = tick;
        scanLevel = player.level();
        generation = VisualTerrainCache.generation();
        lastMeshClothScan = meshCloth;
        originX = Mth.floor(x);
        originY = Mth.floor(y);
        originZ = Mth.floor(z);
        count = 0;

        int maxBoxes = meshCloth ? MAX_SDF_BOXES : MAX_FAST_BOXES;
        double horizRadius = meshCloth ? 1.8 : 0.9;
        // Match the lower edge of the snapped four-metre native cloth volume.
        double bottom = meshCloth ? Math.floor(y * 4.0) * 0.25 - 1.25 : y - 0.2;
        double top = meshCloth ? (y + 2.2) : (y + 1.9);

        var level = player.level();
        var context = CollisionContext.of(player);
        // Include the supporting block even if its top is exactly at the bottom of the scan.
        int minX = Mth.floor(x - horizRadius), maxX = Mth.floor(x + horizRadius);
        int minZ = Mth.floor(z - horizRadius), maxZ = Mth.floor(z + horizRadius);
        int minY = Mth.floor(bottom) - 1, maxY = Mth.floor(top);
        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                for (int by = minY; by <= maxY; by++) {
                    position.set(bx, by, bz);
                    var state = level.getBlockState(position);
                    var shape = state.getCollisionShape(level, position, context);
                    var surface = VisualTerrainCache.surface(state, shape);
                    if (surface == null) continue;
                    for (var box : surface.proxies(shape, state.getOffset(level, position))) {
                        var bounds = box.bounds();
                        if (bx + bounds.maxX < x - horizRadius || bx + bounds.minX > x + horizRadius
                                || by + bounds.maxY < bottom || by + bounds.minY > top
                                || bz + bounds.maxZ < z - horizRadius || bz + bounds.minZ > z + horizRadius) continue;
                        double distance = Mth.lengthSquared(
                                x - Mth.clamp(x, bx + bounds.minX, bx + bounds.maxX),
                                y + 0.55 - Mth.clamp(y + 0.55, by + bounds.minY, by + bounds.maxY),
                                z - Mth.clamp(z, bz + bounds.minZ, bz + bounds.maxZ));
                        append(box, bx - originX, by - originY, bz - originZ, distance, maxBoxes);
                    }
                }
            }
        }
        // 按距角色中心由近及远排序，确保 Bullet 物理取前 24 个最近盒，3D SDF 接收全部盒
        sortBoxesByDistance(boxes, distances, count, sortScratch);
    }

    static void sortBoxesByDistance(float[] boxes, double[] distances, int count, float[] scratch) {
        for (int i = 1; i < count; i++) {
            double keyDist = distances[i];
            int j = i - 1;
            if (distances[j] <= keyDist) {
                continue;
            }
            System.arraycopy(boxes, i * STRIDE, scratch, 0, STRIDE);
            while (j >= 0 && distances[j] > keyDist) {
                distances[j + 1] = distances[j];
                System.arraycopy(boxes, j * STRIDE, boxes, (j + 1) * STRIDE, STRIDE);
                j--;
            }
            distances[j + 1] = keyDist;
            System.arraycopy(scratch, 0, boxes, (j + 1) * STRIDE, STRIDE);
        }
    }

    private void append(VisualTerrainCache.Proxy box, int x, int y, int z, double distance, int maxBoxes) {
        int index = count;
        if (index == maxBoxes) {
            index = 0;
            for (int i = 1; i < count; i++) {
                if (distances[i] > distances[index]) index = i;
            }
            if (distance >= distances[index]) return;
        } else {
            count++;
        }
        distances[index] = distance;
        int i = index * STRIDE;
        boxes[i] = x + box.center().x;
        boxes[i + 1] = y + box.center().y;
        boxes[i + 2] = z + box.center().z;
        boxes[i + 3] = box.halfExtents().x;
        boxes[i + 4] = box.halfExtents().y;
        boxes[i + 5] = box.halfExtents().z;
        boxes[i + 6] = box.rotation().x;
        boxes[i + 7] = box.rotation().y;
        boxes[i + 8] = box.rotation().z;
        boxes[i + 9] = box.rotation().w;
    }
}
