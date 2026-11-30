package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.bridge.runtime.NativeMorphPort;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanClientController;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;

/**
 * Compatibility facade delegating to the mod-agnostic {@link DigitalHumanClientController}.
 * Retained so existing internal or external callers continue working seamlessly.
 */
public final class NpcSpeechPresentationController {
    public record PoseOffsets(
            float headPitchRad,
            float headYawRad,
            float headRollRad,
            float eyePitchRad,
            float eyeYawRad) {
        public static final PoseOffsets ZERO = new PoseOffsets(0f, 0f, 0f, 0f, 0f);
    }

    private NpcSpeechPresentationController() {
    }

    public static void configureRuntimeCollaborators(NativeMorphPort port) {
        DigitalHumanClientController.configureRuntimeCollaborators(port);
        CChatPresentationAdapter.registerIfAvailable();
    }

    public static void update(LivingEntity entity, ManagedModel managed) {
        DigitalHumanClientController.update(entity, managed);
    }

    public static PoseOffsets getPoseOffsets(UUID entityId) {
        DigitalHumanFaceSolver.PoseOffsets p = DigitalHumanClientController.getPoseOffsets(entityId);
        if (p == DigitalHumanFaceSolver.PoseOffsets.ZERO) {
            return PoseOffsets.ZERO;
        }
        return new PoseOffsets(p.headPitchRad(), p.headYawRad(), p.headRollRad(), p.eyePitchRad(), p.eyeYawRad());
    }

    public static void removeEntity(UUID entityId) {
        DigitalHumanClientController.removeEntity(entityId);
    }

    public static void clear() {
        DigitalHumanClientController.clear();
    }
}
