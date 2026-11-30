package com.shiroha.mmdskin.render.shader;

/** Per-model policy. A cheap FAST frame alone cannot establish that mesh cloth is cheap again. */
final class ClothFrameBudget {
    private static final long FRAME_BUDGET_NS = 16_666_667L;
    private static final long MIN_MESH_BUDGET_NS = 3_000_000L;
    private static final long MAX_MESH_BUDGET_NS = 8_000_000L;
    private static final long RECOVERY_NS = 1_000_000_000L;
    private static final double CONTACT_RADIUS_SQ = 0.55 * 0.55;

    private int overBudget;
    private boolean hasExpensiveContact;
    private boolean fast;
    private long stableSince;
    private double contactX, contactY, contactZ;

    boolean useMesh(long now, long frameTime, long meshTime, double x, double y, double z,
                    double sampleX, double sampleY, double sampleZ, boolean terrainChanged) {
        if (terrainChanged) hasExpensiveContact = false;
        if (meshTime > 0L && !fast) {
            long otherWork = Math.max(0L, frameTime - meshTime);
            long budget = Math.max(MIN_MESH_BUDGET_NS, Math.min(MAX_MESH_BUDGET_NS, FRAME_BUDGET_NS - otherWork));
            // A single exceptional frame can come from shader warmup or unrelated rendering.
            if (frameTime > FRAME_BUDGET_NS && meshTime > budget) {
                if (++overBudget >= 2) {
                    hasExpensiveContact = true;
                    contactX = sampleX;
                    contactY = sampleY;
                    contactZ = sampleZ;
                    fast = true;
                }
            } else {
                overBudget = 0;
            }
        }
        double dx = x - contactX, dy = y - contactY, dz = z - contactZ;
        boolean atExpensiveContact = hasExpensiveContact && dx * dx + dy * dy + dz * dz <= CONTACT_RADIUS_SQ;
        if (atExpensiveContact) fast = true;
        if (!fast) return true;
        if (atExpensiveContact || frameTime <= 0 || frameTime > FRAME_BUDGET_NS + 250_000L) {
            stableSince = 0L;
        } else if (stableSince == 0L) {
            stableSince = now;
        } else if (now - stableSince >= RECOVERY_NS) {
            fast = false;
            stableSince = 0L;
            overBudget = 0;
        }
        return !fast;
    }
}
