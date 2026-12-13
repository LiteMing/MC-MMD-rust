package com.shiroha.mmdskin.config;

/**
 * 物理引擎配置子接口（Bullet3）
 */

public interface IPhysicsConfig {

    default boolean isPhysicsEnabled() { return true; }
    default boolean isPlayerRagdollEnabled() { return false; }
    default boolean isWorldClothCollisionEnabled() { return false; }
    default WorldClothCollisionMode getWorldClothCollisionMode() {
        return isWorldClothCollisionEnabled() ? WorldClothCollisionMode.FAST : WorldClothCollisionMode.OFF;
    }
    default boolean isMeshClothSimulationEnabled() {
        return getWorldClothCollisionMode().isMeshCloth();
    }

    default float getPhysicsGravityY() { return -98.0f; }

    default float getPhysicsFps() { return 60.0f; }

    default boolean isPhysicsFollowFrameRate() { return false; }

    default int getPhysicsMaxSubstepCount() { return 5; }

    default float getPhysicsInertiaStrength() { return 0.5f; }

    default float getPhysicsMaxLinearVelocity() { return 20.0f; }

    default float getPhysicsMaxAngularVelocity() { return 20.0f; }

    default boolean isPhysicsJointsEnabled() { return true; }


    default boolean isPhysicsDebugLog() { return false; }

    default int getMaxPhysicsModelsPerFrame() { return 10; }

    default float getPhysicsLodMaxDistance() { return 24.0f; }

    default boolean isBreastPhysicsEnabled() { return true; }

    default float getBreastPhysicsStrength() { return 1.0f; }

    default float getBreastPhysicsStiffness() { return 1.0f; }

    default float getBreastPhysicsDamping() { return 1.0f; }

    default BreastPhysicsMode getBreastPhysicsMode() { return BreastPhysicsMode.LIGHTWEIGHT; }

    default boolean isAntiClippingEnabled() { return true; }
    default boolean isGarmentContactEnabled() { return false; }
}
