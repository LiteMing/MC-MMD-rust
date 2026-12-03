package com.shiroha.mmdskin.config;

import java.util.Objects;

/** 文件职责：封装提交给 native 运行时的物理配置快照。 */
public record PhysicsConfigSnapshot(
        boolean enabled,
        float gravityY,
        float physicsFps,
        boolean followFrameRate,
        int maxSubstepCount,
        float inertiaStrength,
        float maxLinearVelocity,
        float maxAngularVelocity,
        boolean jointsEnabled,
        boolean debugLog,
        boolean breastPhysicsEnabled,
        int breastPhysicsMode,
        float breastPhysicsStrength,
        float breastPhysicsStiffness,
        float breastPhysicsDamping,
        boolean antiClippingEnabled) {

    public static PhysicsConfigSnapshot from(ConfigData data) {
        Objects.requireNonNull(data, "data");
        return new PhysicsConfigSnapshot(
                data.physicsEnabled,
                data.physicsGravityY,
                data.physicsFps,
                data.physicsFollowFrameRate,
                data.physicsMaxSubstepCount,
                data.physicsInertiaStrength,
                data.physicsMaxLinearVelocity,
                data.physicsMaxAngularVelocity,
                data.physicsJointsEnabled,
                data.physicsDebugLog,
                data.breastPhysicsEnabled,
                data.breastPhysicsMode == null
                        ? BreastPhysicsMode.LIGHTWEIGHT.nativeValue()
                        : data.breastPhysicsMode.nativeValue(),
                data.breastPhysicsStrength,
                data.breastPhysicsStiffness,
                data.breastPhysicsDamping,
                data.antiClippingEnabled);
    }
}
