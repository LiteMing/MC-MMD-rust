package com.shiroha.mmdskin.player.animation;

/** Matches a short local movement trajectory to labeled samples in the bundled stride cycles. */
final class GaitMatcher {
    private static final int SAMPLE_COUNT = 12;
    private static final double DIAGONAL = Math.sqrt(0.5);
    private static final Clip[] CLIPS = {
        new Clip("North", 0, 1), new Clip("NorthEast", DIAGONAL, DIAGONAL),
        new Clip("East", 1, 0), new Clip("SouthEast", DIAGONAL, -DIAGONAL),
        new Clip("South", 0, -1), new Clip("SouthWest", -DIAGONAL, -DIAGONAL),
        new Clip("West", -1, 0), new Clip("NorthWest", -DIAGONAL, DIAGONAL)
    };

    private GaitMatcher() {}

    static Match match(double side, double forward, double nextSide, double nextForward,
                       double strideSpeed, float currentPhase, String playingKey, String prefix) {
        Clip bestClip = CLIPS[0];
        int bestSample = 0;
        double bestSpeed = 1;
        double bestCost = Double.POSITIVE_INFINITY;
        String currentSuffix = playingKey != null && playingKey.startsWith(prefix)
                ? playingKey.substring(prefix.length()) : "";
        for (Clip clip : CLIPS) {
            double along = side * clip.side + forward * clip.forward;
            double rate = Math.max(0.65, Math.min(1.65, along / strideSpeed));
            boolean playing = clip.suffix.equals(currentSuffix);
            for (int sample = 0; sample < SAMPLE_COUNT; sample++) {
                double phase = (double) sample / SAMPLE_COUNT;
                double estimated = strideSpeed * rate * stridePulse(phase);
                double predicted = strideSpeed * rate * stridePulse(phase + 0.21);
                double phaseDifference = Math.abs(phase - currentPhase);
                phaseDifference = Math.min(phaseDifference, 1.0 - phaseDifference);
                double cost = squared(side - clip.side * estimated, forward - clip.forward * estimated)
                        + 0.60 * squared(nextSide - clip.side * predicted, nextForward - clip.forward * predicted)
                        + 0.024 * phaseDifference * phaseDifference + (playing ? 0 : 0.00032);
                if (cost < bestCost) {
                    bestCost = cost;
                    bestClip = clip;
                    bestSample = sample;
                    bestSpeed = rate;
                }
            }
        }
        return new Match(prefix + bestClip.suffix, (float) bestSample / SAMPLE_COUNT, (float) bestSpeed);
    }

    private static double stridePulse(double phase) {
        return 1.0 + 0.09 * Math.cos(4.0 * Math.PI * phase);
    }

    private static double squared(double x, double z) {
        return x * x + z * z;
    }

    private record Clip(String suffix, double side, double forward) {}

    record Match(String key, float phase, float speed) {}
}
