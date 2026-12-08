package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.NativeFunc;
import org.joml.Matrix4d;
import org.joml.Vector3d;

final class HeadDragConstraint {
    private static final double MAX_ANGLE = Math.toRadians(25.0);
    private static final double MAX_TURN_RATE = Math.toRadians(180.0);

    private final Matrix4d boneToModel;
    private final Matrix4d modelToBone;
    private final Vector3d baseSegment;
    private final Vector3d baseDirection;
    private final double length;
    private final Vector3d currentDirection;
    private long lastUpdate;

    private HeadDragConstraint(Matrix4d boneToModel, Matrix4d parentToModel, long now) {
        this.boneToModel = new Matrix4d(boneToModel);
        modelToBone = new Matrix4d(boneToModel).invert();
        baseSegment = boneToModel.getTranslation(new Vector3d()).sub(parentToModel.getTranslation(new Vector3d()));
        length = baseSegment.length();
        baseDirection = new Vector3d(baseSegment).normalize();
        currentDirection = new Vector3d(baseDirection);
        lastUpdate = now;
    }

    static HeadDragConstraint create(NativeFunc nativeFunc, long model, String bone, Matrix4d boneToModel, long now) {
        String parent = switch (bone) {
            case "頭", "head", "Head" -> "首";
            case "首", "neck", "Neck" -> "上半身2";
            default -> null;
        };
        if (parent == null) return null;
        float[] transform = new float[16];
        if (!nativeFunc.GetBoneTransform(model, parent, transform)) return null;
        Matrix4d parentToModel = new Matrix4d(new org.joml.Matrix4f().set(transform));
        Vector3d segment = boneToModel.getTranslation(new Vector3d()).sub(parentToModel.getTranslation(new Vector3d()));
        if (!segment.isFinite() || segment.lengthSquared() < 1e-8) return null;
        return new HeadDragConstraint(boneToModel, parentToModel, now);
    }

    static HeadDragConstraint fromTransforms(Matrix4d boneToModel, Matrix4d parentToModel, long now) {
        Vector3d segment = boneToModel.getTranslation(new Vector3d()).sub(parentToModel.getTranslation(new Vector3d()));
        if (!segment.isFinite() || segment.lengthSquared() < 1e-8) return null;
        return new HeadDragConstraint(boneToModel, parentToModel, now);
    }

    Vector3d constrainLocalOffset(Vector3d localOffset, long now) {
        Vector3d requested = boneToModel.transformDirection(new Vector3d(localOffset));
        Vector3d desired = new Vector3d(baseSegment).add(requested);
        if (!desired.isFinite() || desired.lengthSquared() < 1e-8) return new Vector3d();

        Vector3d desiredDirection = rotateTowards(baseDirection, desired.normalize(), MAX_ANGLE);
        double elapsed = Math.max(0.0, (now - lastUpdate) / 1_000_000_000.0);
        double maxStep = MAX_TURN_RATE * elapsed;
        currentDirection.set(rotateTowards(currentDirection, desiredDirection, maxStep));
        lastUpdate = now;

        Vector3d modelOffset = new Vector3d(currentDirection).mul(length).sub(baseSegment);
        return modelToBone.transformDirection(modelOffset);
    }

    Vector3d toModelDirection(Vector3d localDirection) {
        return boneToModel.transformDirection(new Vector3d(localDirection));
    }

    double angleFromRest(Vector3d localOffset) {
        Vector3d modelOffset = boneToModel.transformDirection(new Vector3d(localOffset));
        Vector3d desired = new Vector3d(baseSegment).add(modelOffset);
        return desired.lengthSquared() < 1e-8 ? 0 : baseDirection.angle(desired.normalize());
    }

    private static Vector3d rotateTowards(Vector3d from, Vector3d to, double maxAngle) {
        double angle = from.angle(to);
        if (angle <= maxAngle || angle < 1e-10) return new Vector3d(to);
        Vector3d axis = new Vector3d(from).cross(to);
        if (axis.lengthSquared() < 1e-10) {
            axis = new Vector3d(from).cross(Math.abs(from.y) < 0.9 ? new Vector3d(0, 1, 0)
                    : new Vector3d(1, 0, 0));
        }
        axis.normalize();
        return new Vector3d(from).rotateAxis(maxAngle, axis.x, axis.y, axis.z).normalize();
    }
}
