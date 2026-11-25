package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.util.AssetsUtil;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryUtil;

/** Persistent moisture on a bounded subset of visible model meshes. Render thread only. */
public final class SurfaceRain {
    private static final int NEIGHBORS = 6;
    private static final int MAX_VERTICES = 96_000;
    private static final int MAX_INDICES = 720_000;
    private static final int MAX_MESHES = 8;
    private static final long STEP_NANOS = 100_000_000L;
    private static final long WEATHER_SAMPLE_NANOS = 200_000_000L;
    private static final double FULL_DETAIL_DISTANCE_SQUARED = 12 * 12;
    private static final double MAX_DISTANCE_SQUARED = 18 * 18;
    private static final SurfaceRain[] RESIDENT = new SurfaceRain[MAX_MESHES];
    private static int program = -1;
    private static int countUniform;
    private static int rainUniform;
    private static int deltaUniform;
    private static int pitchUniform;
    private static long lastAllocation;
    private static long lastPhaseUpdate;
    private static double sharedPhase;

    private final int[] previousBindings = new int[5];
    private final int[] moisture = new int[2];
    private int adjacency;
    private int active;
    private int residencySlot = -1;
    private long lastStep;
    private long lastWeatherSample;
    private long lastWetnessUpdate;
    private float exposure;
    private float wetness;
    private float drawWetness;
    private float droplets;
    private int referenceBuffer;
    private int ownedReferenceBuffer;
    private boolean referenceUnavailable;
    private float phase;
    private final Vector3f up = new Vector3f();
    private boolean topologyUnsupported;
    private final BlockPos.MutableBlockPos weatherProbe = new BlockPos.MutableBlockPos();

    public SurfaceRain update(Entity entity, NativeRenderBackendPort backend, long handle, int vertexCount,
                              int positions, int normals, int originalPositions, float pitch, Quaternionfc bodyRotation) {
        if (!ConfigManager.isSurfaceRainEnabled() || entity == null) {
            close();
            wetness = 0;
            exposure = 0;
            droplets = 0;
            lastWetnessUpdate = 0;
            lastWeatherSample = 0;
            return null;
        }
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double distanceSquared = entity.distanceToSqr(camera);
        if (distanceSquared >= MAX_DISTANCE_SQUARED) return null;

        long now = System.nanoTime();
        float elapsed = lastWetnessUpdate == 0 ? 0 : (now - lastWetnessUpdate) * 1e-9f;
        if (elapsed > 1f) {
            wetness = Math.max(0, wetness - (elapsed - 0.2f) / 12f);
            droplets = 0;
            elapsed = 0.2f;
        }
        lastWetnessUpdate = now;
        if (lastWeatherSample == 0 || now - lastWeatherSample >= WEATHER_SAMPLE_NANOS) {
            exposure = sampleExposure(entity);
            lastWeatherSample = now;
        }
        droplets = Mth.lerp(1f - (float) Math.exp(-elapsed * 4f), droplets, exposure);
        wetness = Mth.clamp(wetness + elapsed * (0.64f * exposure * (1f - wetness)
                - (1f - exposure) / 12f), 0f, 1f);
        if (wetness <= 0.002f) {
            close();
            return null;
        }

        drawWetness = wetness * (float) Mth.clamp((MAX_DISTANCE_SQUARED - distanceSquared)
                / (MAX_DISTANCE_SQUARED - FULL_DETAIL_DISTANCE_SQUARED), 0, 1);
        // Apply the rate before wrapping so all layers keep a continuous phase.
        if (lastPhaseUpdate != 0) {
            sharedPhase = (sharedPhase + (now - lastPhaseUpdate) * 1e-9
                    * ConfigManager.getRainDropFrequency()) % 128.0;
        }
        lastPhaseUpdate = now;
        phase = (float) sharedPhase;
        float radians = pitch * Mth.DEG_TO_RAD;
        up.set(0, Mth.cos(radians), -Mth.sin(radians));
        if (bodyRotation != null) bodyRotation.transformInverse(up.set(0, 1, 0));

        referenceBuffer = originalPositions;
        if (referenceBuffer == 0 && !referenceUnavailable && vertexCount > 0 && vertexCount <= MAX_VERTICES) {
            if (ownedReferenceBuffer == 0) {
                ownedReferenceBuffer = uploadReference(backend, handle, vertexCount);
                referenceUnavailable = ownedReferenceBuffer == 0;
            }
            referenceBuffer = ownedReferenceBuffer;
        }

        if ((lastStep == 0 || now - lastStep >= STEP_NANOS) && !topologyUnsupported
                && vertexCount > 0 && vertexCount <= MAX_VERTICES
                && GL.getCapabilities().OpenGL43 && ensureProgram()) {
            var profiler = RenderPerformanceProfiler.get();
            long start = profiler.startTimer();
            try {
                if (adjacency == 0 && exposure > 0.01f && (lastAllocation == 0 || now - lastAllocation >= STEP_NANOS)) {
                    int slot = freeSlot(now);
                    if (slot >= 0) {
                        lastAllocation = now;
                        if (initialize(backend, handle, vertexCount)) {
                            residencySlot = slot;
                            RESIDENT[slot] = this;
                        } else {
                            topologyUnsupported = true;
                        }
                    }
                }
                if (adjacency != 0) step(now, vertexCount, positions, normals);
            } finally {
                profiler.endTimer(RenderPerformanceProfiler.SECTION_SURFACE_RAIN, start);
            }
        }
        return this;
    }

    private float sampleExposure(Entity entity) {
        var level = entity.level();
        float rain = level.getRainLevel(1.0f);
        if (rain <= 0.01f) return 0;
        var bounds = entity.getBoundingBox();
        int y = Mth.floor(bounds.minY + bounds.getYsize() * 0.65);
        int minX = Mth.floor(bounds.minX), maxX = Mth.floor(bounds.maxX - 1e-5);
        int minZ = Mth.floor(bounds.minZ), maxZ = Mth.floor(bounds.maxZ - 1e-5);
        int exposed = level.isRainingAt(weatherProbe.set(minX, y, minZ)) ? 1 : 0;
        int samples = 1;
        if (minX != maxX) {
            if (level.isRainingAt(weatherProbe.set(maxX, y, minZ))) exposed++;
            samples++;
        }
        if (minZ != maxZ) {
            if (level.isRainingAt(weatherProbe.set(minX, y, maxZ))) exposed++;
            samples++;
            if (minX != maxX) {
                if (level.isRainingAt(weatherProbe.set(maxX, y, maxZ))) exposed++;
                samples++;
            }
        }
        return rain * exposed / samples;
    }

    public int buffer() { return moisture[active]; }
    public float wetness() { return drawWetness; }
    public float droplets() { return droplets; }
    public int referenceBuffer() { return referenceBuffer; }
    public float phase() { return phase; }
    public Vector3f up() { return up; }

    private static int uploadReference(NativeRenderBackendPort backend, long handle, int vertices) {
        var data = MemoryUtil.memAlloc(vertices * 3 * Float.BYTES);
        int previous = GL43C.glGetInteger(GL43C.GL_ARRAY_BUFFER_BINDING);
        try {
            if (backend.copyOriginalPositionsToBuffer(handle, data, vertices) != vertices) return 0;
            int buffer = GL43C.glGenBuffers();
            GL43C.glBindBuffer(GL43C.GL_ARRAY_BUFFER, buffer);
            GL43C.glBufferData(GL43C.GL_ARRAY_BUFFER, data, GL43C.GL_STATIC_DRAW);
            return buffer;
        } finally {
            GL43C.glBindBuffer(GL43C.GL_ARRAY_BUFFER, previous);
            MemoryUtil.memFree(data);
        }
    }

    private void step(long now, int vertexCount, int positions, int normals) {
        int target = GL43C.GL_SHADER_STORAGE_BUFFER;
        int genericBinding = GL43C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);
        int previousProgram = GL43C.glGetInteger(GL43C.GL_CURRENT_PROGRAM);
        for (int i = 0; i < previousBindings.length; i++) {
            previousBindings[i] = GL43C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, i);
        }
        try {
            GL43C.glUseProgram(program);
            GL43C.glBindBufferBase(target, 0, positions);
            GL43C.glBindBufferBase(target, 1, normals);
            GL43C.glBindBufferBase(target, 2, adjacency);
            GL43C.glBindBufferBase(target, 3, moisture[active]);
            GL43C.glBindBufferBase(target, 4, moisture[1 - active]);
            GL43C.glUniform1i(countUniform, vertexCount);
            GL43C.glUniform1f(rainUniform, exposure);
            float elapsed = lastStep == 0 ? 0.1f : Math.min(0.2f, (now - lastStep) * 1e-9f);
            GL43C.glUniform1f(deltaUniform, elapsed);
            GL43C.glUniform3f(pitchUniform, up.x, up.y, up.z);
            GL43C.glDispatchCompute((vertexCount + 127) / 128, 1, 1);
            GL43C.glMemoryBarrier(GL43C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
            active = 1 - active;
            lastStep = now;
        } finally {
            for (int i = 0; i < previousBindings.length; i++) {
                GL43C.glBindBufferBase(target, i, previousBindings[i]);
            }
            GL43C.glBindBuffer(target, genericBinding);
            GL43C.glUseProgram(previousProgram);
        }
    }

    public void close() {
        if (ownedReferenceBuffer != 0) {
            GL43C.glDeleteBuffers(ownedReferenceBuffer);
            ownedReferenceBuffer = 0;
        }
        referenceBuffer = 0;
        if (adjacency == 0) return;
        GL43C.glDeleteBuffers(adjacency);
        GL43C.glDeleteBuffers(moisture);
        Arrays.fill(moisture, 0);
        RESIDENT[residencySlot] = null;
        adjacency = 0;
        active = 0;
        residencySlot = -1;
        lastStep = 0;
    }

    private static int freeSlot(long now) {
        for (int i = 0; i < RESIDENT.length; i++) {
            SurfaceRain surface = RESIDENT[i];
            if (surface == null) return i;
            if (now - surface.lastStep > 2_000_000_000L) {
                surface.close();
                return i;
            }
        }
        return -1;
    }

    private static boolean ensureProgram() {
        if (program < 0) {
            program = ShaderCompiler.compileComputeProgram(AssetsUtil.getAssetsAsString("shader/surface_rain.comp.glsl"), "Surface rain");
            if (program != 0) {
                countUniform = GL43C.glGetUniformLocation(program, "VertexCount");
                rainUniform = GL43C.glGetUniformLocation(program, "RainStrength");
                deltaUniform = GL43C.glGetUniformLocation(program, "StepSeconds");
                pitchUniform = GL43C.glGetUniformLocation(program, "Up");
            }
        }
        return program > 0;
    }

    private boolean initialize(NativeRenderBackendPort backend, long handle, int vertices) {
        long indexCount = backend.getIndexCount(handle);
        int indexBytes = backend.getIndexElementSize(handle);
        long address = backend.getIndexDataAddress(handle);
        if (indexCount <= 0 || indexCount > MAX_INDICES || address == 0
                || (indexBytes != 1 && indexBytes != 2 && indexBytes != 4)) return false;
        var indices = MemoryUtil.memAlloc((int) indexCount * indexBytes).order(ByteOrder.nativeOrder());
        var zeros = MemoryUtil.memCallocFloat(vertices);
        int previous = GL43C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);
        try {
            backend.copyNativeDataToBuffer(indices, address, indices.capacity());
            int[] neighbors = new int[vertices * NEIGHBORS];
            Arrays.fill(neighbors, -1);
            for (int i = 0; i + 2 < indexCount; i += 3) {
                int a = indexAt(indices, i, indexBytes);
                int b = indexAt(indices, i + 1, indexBytes);
                int c = indexAt(indices, i + 2, indexBytes);
                if (a < 0 || b < 0 || c < 0 || a >= vertices || b >= vertices || c >= vertices) continue;
                connect(neighbors, a, b);
                connect(neighbors, b, c);
                connect(neighbors, c, a);
            }
            adjacency = GL43C.glGenBuffers();
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, adjacency);
            GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, neighbors, GL43C.GL_STATIC_DRAW);
            GL43C.glGenBuffers(moisture);
            for (int buffer : moisture) {
                GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
                GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, zeros, GL43C.GL_DYNAMIC_DRAW);
            }
            return true;
        } finally {
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, previous);
            MemoryUtil.memFree(indices);
            MemoryUtil.memFree(zeros);
        }
    }

    private static int indexAt(java.nio.ByteBuffer indices, int index, int bytes) {
        return switch (bytes) {
            case 1 -> Byte.toUnsignedInt(indices.get(index));
            case 2 -> Short.toUnsignedInt(indices.getShort(index * 2));
            default -> indices.getInt(index * 4);
        };
    }

    private static void connect(int[] neighbors, int a, int b) {
        if (a == b) return;
        int aSlot = findSlot(neighbors, a, b);
        int bSlot = findSlot(neighbors, b, a);
        if (aSlot >= 0 && bSlot >= 0) {
            neighbors[aSlot] = b;
            neighbors[bSlot] = a;
        }
    }

    private static int findSlot(int[] neighbors, int vertex, int neighbor) {
        int start = vertex * NEIGHBORS;
        for (int i = start; i < start + NEIGHBORS; i++) {
            if (neighbors[i] == -1 || neighbors[i] == neighbor) return i;
        }
        return -1;
    }
}
