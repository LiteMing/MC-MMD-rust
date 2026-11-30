package com.shiroha.mmdskin.render.shader;

import java.nio.ByteBuffer;
import org.joml.Vector3f;

/** Connected terrain supports in the local simulation volume. Single surfaces use the ordinary solver. */
final class ClothContactRegion {
    private final Vector3f[] centers = new Vector3f[64];
    private final Vector3f[] extents = new Vector3f[64];
    private final long[] touching = new long[64];
    private final Vector3f low = new Vector3f(), high = new Vector3f();
    final Vector3f center = new Vector3f(), direction = new Vector3f();
    long members, floors;
    float spread, influence;
    private long available, broad;
    private final Vector3f terrainMin = new Vector3f(), terrainMax = new Vector3f();

    void update(ByteBuffer boxes, int count) {
        available = count == 64 ? -1L : (1L << count) - 1L;
        broad = 0;
        terrainMin.set(Float.POSITIVE_INFINITY);
        terrainMax.set(Float.NEGATIVE_INFINITY);
        for (int i = 0; i < count; i++) {
            int b = i * 48;
            if (centers[i] == null) {
                centers[i] = new Vector3f();
                extents[i] = new Vector3f();
            }
            centers[i].set(boxes.getFloat(b), boxes.getFloat(b+4), boxes.getFloat(b+8));
            float hx = boxes.getFloat(b+16), hy = boxes.getFloat(b+20), hz = boxes.getFloat(b+24);
            float x = boxes.getFloat(b+32), y = boxes.getFloat(b+36), z = boxes.getFloat(b+40), w = boxes.getFloat(b+44);
            extents[i].set(
                    Math.abs(1-2*(y*y+z*z))*hx + 2*Math.abs(x*y-w*z)*hy + 2*Math.abs(x*z+w*y)*hz,
                    2*Math.abs(x*y+w*z)*hx + Math.abs(1-2*(x*x+z*z))*hy + 2*Math.abs(y*z-w*x)*hz,
                    2*Math.abs(x*z-w*y)*hx + 2*Math.abs(y*z+w*x)*hy + Math.abs(1-2*(x*x+y*y))*hz);
            if (Math.min(hx,hz) > 0.85f && hy < Math.min(hx,hz) && x*x+z*z < 1e-8f) broad |= 1L << i;
            // Narrow phase expands each box in its local axes by up to 28 mm
            // (24 mm edge margin plus the maximum 4 mm layer bias).
            float padding = (x == 0 && y == 0 && z == 0) ? .0281f : .0486f;
            for (int axis = 0; axis < 3; axis++) {
                float c = centers[i].get(axis), half = extents[i].get(axis) + padding;
                terrainMin.setComponent(axis, Math.min(terrainMin.get(axis), c - half));
                terrainMax.setComponent(axis, Math.max(terrainMax.get(axis), c + half));
            }
            touching[i] = 1L << i;
            for (int j = 0; j < i; j++) {
                Vector3f a=centers[i], c=centers[j], e=extents[i], f=extents[j];
                if (Math.abs(a.x-c.x) <= e.x+f.x+.035f && Math.abs(a.y-c.y) <= e.y+f.y+.035f
                        && Math.abs(a.z-c.z) <= e.z+f.z+.035f) {
                    touching[i] |= 1L << j;
                    touching[j] |= 1L << i;
                }
            }
        }
    }

    // The torso only chooses an axis to test. Every predicted particle must
    // clear the same plane before the GPU can omit a constraint pass.
    void separationPlane(float x, float y, float z, org.joml.Vector4f out) {
        float best = Float.NEGATIVE_INFINITY;
        for (int axis = 0; axis < 3; axis++) {
            float origin = axis == 0 ? x : axis == 1 ? y : z;
            float high = origin - terrainMax.get(axis), low = terrainMin.get(axis) - origin;
            if (Math.max(high, low) > best) {
                best = Math.max(high, low);
                boolean positive = high >= low;
                out.set(0, 0, 0, positive ? -terrainMax.get(axis) : terrainMin.get(axis));
                out.setComponent(axis, positive ? 1f : -1f);
            }
        }
    }

    boolean select(float x, float y, float z) {
        floors = 0;
        for (long bits=broad; bits!=0; bits &= bits-1) {
            int i=Long.numberOfTrailingZeros(bits);
            if (centers[i].y+extents[i].y <= y+.16f) floors |= 1L << i;
        }
        long obstacles = available & ~floors;
        if (Long.bitCount(obstacles) < 2) return false;
        // Use a common escape direction only when the solids form one contact
        // region. Disconnected obstacles can require opposing exit directions.
        members = Long.lowestOneBit(obstacles);
        long frontier = members;
        while (frontier != 0) {
            int i=Long.numberOfTrailingZeros(frontier);
            long added=touching[i] & obstacles & ~members;
            frontier = (frontier & (frontier-1)) | added;
            members |= added;
        }
        if (members != obstacles) return false;
        low.set(Float.POSITIVE_INFINITY);
        high.set(Float.NEGATIVE_INFINITY);
        for (long bits=members; bits!=0; bits &= bits-1) {
            int i=Long.numberOfTrailingZeros(bits);
            Vector3f c=centers[i], e=extents[i];
            low.set(Math.min(low.x,c.x-e.x),Math.min(low.y,c.y-e.y),Math.min(low.z,c.z-e.z));
            high.set(Math.max(high.x,c.x+e.x),Math.max(high.y,c.y+e.y),Math.max(high.z,c.z+e.z));
        }
        if (y < low.y-.15f || y > high.y+1.0f) return false;
        center.set(high).add(low).mul(.5f);
        // Sliding along a face must not rotate the escape ray as the scan window
        // clips a different length of the same obstacle each frame.
        float nearestX = Math.max(low.x, Math.min(x, high.x));
        float nearestZ = Math.max(low.z, Math.min(z, high.z));
        float dx = x - nearestX, dz = z - nearestZ;
        float gap = (float) Math.hypot(dx, dz);
        if (gap <= .015f) return false;
        dx /= gap;
        dz /= gap;
        if (gap > 1.8f) return false;
        influence=smooth((gap-.015f)/.12f)*(1f-smooth((gap-1.45f)/.35f));
        if (influence == 0f) return false;
        // Keep the drape centered across the obstacle, but follow the player
        // along the face. At corners use the same projection onto the normal.
        float depth = (nearestX - center.x) * dx + (nearestZ - center.z) * dz;
        center.x = nearestX - depth * dx;
        center.z = nearestZ - depth * dz;
        float side=smooth((gap+.12f)/.48f)*smooth((high.y-y+.24f)/.5f);
        direction.set(dx*side,1f-side,dz*side).normalize();
        spread=(1f-side)*.65f;
        return true;
    }
    private static float smooth(float x) {
        x=Math.max(0,Math.min(1,x));
        return x*x*(3f-2f*x);
    }
}
