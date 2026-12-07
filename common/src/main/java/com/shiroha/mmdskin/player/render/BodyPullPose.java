package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.NativeFunc;
import org.joml.Quaternionf;

/** Rotation from PMX rest directions to the animated body's model-space directions. */
public final class BodyPullPose {
    private BodyPullPose() {}

    public static Quaternionf posedFromRest(long model) {
        var rotation = new Quaternionf();
        float[] values = new float[4];
        if (NativeFunc.GetInst().GetBodyPullRotation(model, values)) {
            rotation.set(values[0], values[1], values[2], values[3]);
        }
        return rotation;
    }
}
