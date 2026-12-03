package com.shiroha.mmdskin.stage.client.playback;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import java.io.File;
import java.util.List;

/** The first clip drives the dancer. Additional files may contribute morph tracks only. */
public final class StageMotionLoader {
    private StageMotionLoader() {}

    public static long load(NativeAnimationPort animations, File folder, List<String> files) {
        if (files.isEmpty()) return 0;
        String base = StageDescriptor.resolveMotionPath(folder, files.get(0));
        if (base == null) return 0;
        long body = animations.loadAnimation(0, base);
        if (body == 0) return 0;
        boolean success = false;
        try {
            if (!animations.hasBoneData(body) && !animations.hasMorphData(body)) return 0;
            for (int i = 1; i < files.size(); i++) {
                String path = StageDescriptor.resolveMotionPath(folder, files.get(i));
                if (path == null) continue;
                long overlay = animations.loadAnimation(0, path);
                if (overlay == 0) continue;
                try {
                    if (!animations.hasBoneData(overlay) && animations.hasMorphData(overlay)) {
                        animations.overlayStageMorphs(body, overlay);
                    }
                } finally {
                    animations.deleteAnimation(overlay);
                }
            }
            success = true;
            return body;
        } finally {
            if (!success) animations.deleteAnimation(body);
        }
    }
}
