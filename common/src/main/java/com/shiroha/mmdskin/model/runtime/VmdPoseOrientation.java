package com.shiroha.mmdskin.model.runtime;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 解析 VMD 根骨骼（全ての親 / センター / グルーブ）在首帧的 OpenGL 空间朝向，
 * 用于自动适配不同作者的 swim.vmd（直立 vs 预俯仰）与 sleep.vmd（头朝 -Z vs +Z）。
 */
public record VmdPoseOrientation(float upX, float upY, float upZ, boolean valid) {

    public static final VmdPoseOrientation UNKNOWN = new VmdPoseOrientation(0.0f, 1.0f, 0.0f, false);

    private static final int HEADER_BYTES = 50;
    private static final int FRAME_RECORD_BYTES = 111;
    private static final int MAX_INSPECT_RECORDS = 100_000;
    private static final float UPRIGHT_UP_Y_THRESHOLD = 0.70710678f; // cos(45°)
    private static final float SLEEP_POSITIVE_Z_THRESHOLD = 0.35f;

    // Shift-JIS 编码的根骨骼名称
    private static final byte[] BONE_ROOT = {(byte) 0x91, (byte) 0x53, (byte) 0x82, (byte) 0xC4, (byte) 0x82, (byte) 0xCC, (byte) 0x90, (byte) 0x65}; // 全ての親
    private static final byte[] BONE_CENTER = {(byte) 0x83, (byte) 0x5A, (byte) 0x83, (byte) 0x93, (byte) 0x83, (byte) 0x5E, (byte) 0x81, (byte) 0x5B}; // センター
    private static final byte[] BONE_GROOVE = {(byte) 0x83, (byte) 0x4F, (byte) 0x83, (byte) 0x8B, (byte) 0x81, (byte) 0x5B, (byte) 0x83, (byte) 0x75}; // グルーブ

    /** 游泳动画根骨骼未预俯仰（保持直立）时返回 true，应由渲染层按游泳仰俯角自动水平倾斜。 */
    public boolean isSwimAnimationUpright() {
        return valid && upY > UPRIGHT_UP_Y_THRESHOLD;
    }

    /**
     * 睡眠动画朝向补偿角：
     * - 根骨骼 up 指向 -Z（内置 sleep.vmd）：bedDir.toYRot() + 180° 使头部落于枕头侧；
     * - 根骨骼 up 指向 +Z（部分自定义 sleep.vmd）：bedDir.toYRot() + 0° 使头部落于枕头侧。
     */
    public float sleepYawOffsetDegrees() {
        if (valid && upZ > SLEEP_POSITIVE_Z_THRESHOLD) {
            return 0.0f;
        }
        return 180.0f;
    }

    /** 将 VMD 左手系四元数按与 Rust 加载器一致的规则 (rx, ry, -rz, -rw) 转换到 OpenGL 空间并求上方向。 */
    public static VmdPoseOrientation fromVmdRootQuaternion(float rx, float ry, float rz, float rw) {
        Quaternionf q = toOpenGlQuat(rx, ry, rz, rw);
        Vector3f up = q.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        return new VmdPoseOrientation(up.x, up.y, up.z, true);
    }

    public static VmdPoseOrientation inspect(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return UNKNOWN;
        }
        try {
            byte[] data = Files.readAllBytes(path);
            return inspectBytes(data);
        } catch (IOException e) {
            return UNKNOWN;
        }
    }

    public static VmdPoseOrientation inspectBytes(byte[] data) {
        if (data == null || data.length < HEADER_BYTES + 4) {
            return UNKNOWN;
        }
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int count = buf.getInt(HEADER_BYTES);
        if (count <= 0) {
            return UNKNOWN;
        }
        int limit = Math.min(count, MAX_INSPECT_RECORDS);

        long rootFrame = Long.MAX_VALUE;
        long centerFrame = Long.MAX_VALUE;
        long grooveFrame = Long.MAX_VALUE;
        Quaternionf rootQuat = new Quaternionf();
        Quaternionf centerQuat = new Quaternionf();
        Quaternionf grooveQuat = new Quaternionf();
        boolean hasAny = false;

        int offset = HEADER_BYTES + 4;
        for (int i = 0; i < limit && offset + FRAME_RECORD_BYTES <= data.length; i++, offset += FRAME_RECORD_BYTES) {
            int match = matchBone(data, offset);
            if (match == 0) {
                continue;
            }
            long frame = Integer.toUnsignedLong(buf.getInt(offset + 15));
            float rx = buf.getFloat(offset + 31);
            float ry = buf.getFloat(offset + 35);
            float rz = buf.getFloat(offset + 39);
            float rw = buf.getFloat(offset + 43);
            if (!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz) || !Float.isFinite(rw)) {
                continue;
            }
            if (match == 1 && frame < rootFrame) {
                rootFrame = frame;
                rootQuat.set(toOpenGlQuat(rx, ry, rz, rw));
                hasAny = true;
            } else if (match == 2 && frame < centerFrame) {
                centerFrame = frame;
                centerQuat.set(toOpenGlQuat(rx, ry, rz, rw));
                hasAny = true;
            } else if (match == 3 && frame < grooveFrame) {
                grooveFrame = frame;
                grooveQuat.set(toOpenGlQuat(rx, ry, rz, rw));
                hasAny = true;
            }
        }

        if (!hasAny) {
            return UNKNOWN;
        }
        Quaternionf combined = new Quaternionf(rootQuat).mul(centerQuat).mul(grooveQuat).normalize();
        Vector3f up = combined.transform(new Vector3f(0.0f, 1.0f, 0.0f));
        return new VmdPoseOrientation(up.x, up.y, up.z, true);
    }

    private static Quaternionf toOpenGlQuat(float rx, float ry, float rz, float rw) {
        float lenSq = rx * rx + ry * ry + rz * rz + rw * rw;
        if (!(lenSq > 1e-12f)) {
            return new Quaternionf();
        }
        return new Quaternionf(rx, ry, -rz, -rw).normalize();
    }

    private static int matchBone(byte[] data, int offset) {
        int nameLen = 0;
        while (nameLen < 15 && data[offset + nameLen] != 0) {
            nameLen++;
        }
        if (matchesBytes(data, offset, nameLen, BONE_ROOT)) return 1;
        if (matchesBytes(data, offset, nameLen, BONE_CENTER)) return 2;
        if (matchesBytes(data, offset, nameLen, BONE_GROOVE)) return 3;
        return 0;
    }

    private static boolean matchesBytes(byte[] data, int offset, int len, byte[] expected) {
        if (len != expected.length) {
            return false;
        }
        return Arrays.equals(data, offset, offset + len, expected, 0, expected.length);
    }
}
