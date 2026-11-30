package com.shiroha.mmdskin.digitalhuman;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Compact, Rhino/KubeJS-friendly multi-segment emotion timeline for automatic
 * mid-dialogue expression switching.
 *
 * Spec syntax (semicolon-separated keyframes):
 * {@code "<timeSec>:<mood>[:intensity[:extra1,extra2]]"}
 *
 * Extras support:
 * - {@code morphName=weight} (e.g. {@code 照れ=0.9}, {@code ハイライト消し=1.0})
 * - {@code wink=left} or {@code wink=right}
 *
 * Example:
 * {@code "0:surprised:0.95;1.6:shy:0.9:照れ=0.9;3.2:playful:0.9:wink=right;4.8:happy:0.95"}
 */
public final class DigitalHumanMoodTimeline {

    /** Built-in 4-beat showcase sequence for immediate in-game testing via {@code /mmdskin dh <target> timeline demo}. */
    public static final String DEMO_SPEC =
            "0:surprised:0.95;1.6:shy:0.9:照れ=0.9;3.4:playful:0.9:wink=right;5.0:happy:0.95";

    public record ExtraMorph(String name, float weight) {
    }

    public record Keyframe(
            float timeSeconds,
            DigitalHumanMood mood,
            float intensity,
            List<ExtraMorph> extraMorphs,
            boolean triggerWinkLeft,
            boolean triggerWinkRight) {
    }

    private final List<Keyframe> keyframes;
    private final float totalDurationSeconds;

    private DigitalHumanMoodTimeline(List<Keyframe> keyframes, float totalDurationSeconds) {
        this.keyframes = List.copyOf(keyframes);
        this.totalDurationSeconds = totalDurationSeconds;
    }

    /**
     * Parses a timeline spec string. Returns {@code null} if no valid keyframes were parsed.
     */
    public static DigitalHumanMoodTimeline parse(String spec, float explicitTotalDurationSec) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        String resolvedSpec = "demo".equalsIgnoreCase(spec.trim()) ? DEMO_SPEC : spec.trim();
        String[] segments = resolvedSpec.split("[;\\n]+");
        List<Keyframe> frames = new ArrayList<>();

        for (String rawSeg : segments) {
            String seg = rawSeg.trim();
            if (seg.isEmpty()) continue;
            String[] parts = seg.split(":", 4);
            if (parts.length < 2) continue;

            float timeSec;
            try {
                timeSec = Math.max(0.0f, Float.parseFloat(parts[0].trim()));
            } catch (NumberFormatException ignored) {
                continue;
            }

            DigitalHumanMood mood = DigitalHumanMood.parse(parts[1].trim());
            if (mood == null) continue;

            float intensity = 0.90f;
            if (parts.length >= 3 && !parts[2].isBlank()) {
                try {
                    intensity = Math.max(0.05f, Math.min(1.0f, Float.parseFloat(parts[2].trim())));
                } catch (NumberFormatException ignored) {
                }
            }

            List<ExtraMorph> extras = new ArrayList<>();
            boolean winkL = false;
            boolean winkR = false;
            if (parts.length >= 4 && !parts[3].isBlank()) {
                for (String token : parts[3].split(",")) {
                    String t = token.trim();
                    int eq = t.indexOf('=');
                    if (eq <= 0 || eq >= t.length() - 1) continue;
                    String k = t.substring(0, eq).trim();
                    String v = t.substring(eq + 1).trim();
                    if ("wink".equalsIgnoreCase(k)) {
                        if ("right".equalsIgnoreCase(v) || "r".equalsIgnoreCase(v)) winkR = true;
                        else if ("left".equalsIgnoreCase(v) || "l".equalsIgnoreCase(v)) winkL = true;
                    } else {
                        try {
                            float w = Math.max(0.0f, Math.min(1.0f, Float.parseFloat(v)));
                            extras.add(new ExtraMorph(k, w));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            frames.add(new Keyframe(timeSec, mood, intensity, List.copyOf(extras), winkL, winkR));
        }

        if (frames.isEmpty()) {
            return null;
        }
        frames.sort(Comparator.comparingDouble(Keyframe::timeSeconds));

        float lastTime = frames.get(frames.size() - 1).timeSeconds();
        float totalDur = explicitTotalDurationSec > 0.0f
                ? Math.max(explicitTotalDurationSec, lastTime + 0.5f)
                : (lastTime + 2.2f);
        return new DigitalHumanMoodTimeline(frames, totalDur);
    }

    public List<Keyframe> keyframes() {
        return keyframes;
    }

    public float totalDurationSeconds() {
        return totalDurationSeconds;
    }

    /** Returns the active keyframe index at {@code elapsedSec}, or -1 if before the first keyframe. */
    public int activeIndexAt(float elapsedSec) {
        int active = -1;
        for (int i = 0; i < keyframes.size(); i++) {
            if (keyframes.get(i).timeSeconds() <= elapsedSec) {
                active = i;
            } else {
                break;
            }
        }
        return active;
    }

    public Keyframe keyframeAt(int index) {
        return (index >= 0 && index < keyframes.size()) ? keyframes.get(index) : null;
    }
}
