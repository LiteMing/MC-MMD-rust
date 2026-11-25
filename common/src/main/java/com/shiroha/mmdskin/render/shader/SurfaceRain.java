package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.util.AssetsUtil;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryUtil;

/** Persistent moisture on a bounded subset of visible model meshes. Render thread only. */
public final class SurfaceRain {
    private static final int NEIGHBORS = 6;
    private static final int MAX_VERTICES = 96_000;
    private static final int MAX_REFERENCE_VERTICES = 1_000_000;
    private static final int MAX_INDICES = 720_000;
    private static final int MAX_MESHES = 8;
    private static final long STEP_NANOS = 100_000_000L;
    private static final long WEATHER_SAMPLE_NANOS = 200_000_000L;
    private static final float SHELTER_DROPLET_FADE_SECONDS = 0.72f;
    private static final double FULL_DETAIL_DISTANCE_SQUARED = 12 * 12;
    private static final double MAX_DISTANCE_SQUARED = 18 * 18;
    private static final SurfaceRain[] RESIDENT = new SurfaceRain[MAX_MESHES];
    private static int program = -1;
    private static int countUniform;
    private static int rainUniform;
    private static int deltaUniform;
    private static int pitchUniform;
    private static int hasTopDepthUniform;
    private static int topProjectionUniform;
    private static int topBiasUniform;
    private static int topCenterUniform;
    private static int topProbeUniform;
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

    public int ensureReferenceBuffer(NativeRenderBackendPort backend, long handle, int vertexCount,
                                     int originalPositions) {
        if (originalPositions != 0) {
            referenceBuffer = originalPositions;
            return referenceBuffer;
        }
        if (referenceBuffer != 0) return referenceBuffer;
        if (referenceUnavailable || vertexCount <= 0 || vertexCount > MAX_REFERENCE_VERTICES) return 0;
        if (ownedReferenceBuffer == 0) {
            ownedReferenceBuffer = uploadReference(backend, handle, vertexCount);
            referenceUnavailable = ownedReferenceBuffer == 0;
        }
        referenceBuffer = ownedReferenceBuffer;
        return referenceBuffer;
    }

    public record OccluderMesh(int uv, int indices, int indexBytes, int indexType,
                               ModelMaterial[] materials, ByteBuffer submeshes, int submeshCount,
                               SubMeshDrawHelper.AlphaResolver alpha, Supplier<float[]> bounds) {}

    public SurfaceRain update(Entity entity, NativeRenderBackendPort backend, long handle, int vertexCount,
                              int positions, int normals, int originalPositions, float pitch, Quaternionfc bodyRotation,
                              OccluderMesh occluders) {
        boolean enabled = ConfigManager.isSurfaceRainEnabled();
        if (enabled && entity != null && vertexCount <= MAX_VERTICES) {
            ensureReferenceBuffer(backend, handle, vertexCount, originalPositions);
        }
        if (!enabled || entity == null) {
            if (!enabled && program >= 0) clearShaders();
            clearWetSurface();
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
        droplets = exposure == 0f ? Math.max(0f, droplets - elapsed / SHELTER_DROPLET_FADE_SECONDS)
                : Mth.lerp(1f - (float) Math.exp(-elapsed * 4f), droplets, exposure);
        wetness = Mth.clamp(wetness + elapsed * (0.64f * exposure * (1f - wetness)
                - (1f - exposure) / 12f), 0f, 1f);
        if (wetness <= 0.002f) {
            clearWetSurface();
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
                if (adjacency != 0) step(now, vertexCount, positions, normals, occluders);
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
        double y = bounds.maxY - Math.min(0.10, bounds.getYsize() * 0.10);
        double insetX = Math.min(0.12, bounds.getXsize() * 0.25);
        double insetZ = Math.min(0.12, bounds.getZsize() * 0.25);
        double minX = bounds.minX + insetX, maxX = bounds.maxX - insetX;
        double minZ = bounds.minZ + insetZ, maxZ = bounds.maxZ - insetZ;
        int exposed = exposedAt(level, (minX + maxX) * 0.5, y, (minZ + maxZ) * 0.5)
                + exposedAt(level, minX, y, minZ) + exposedAt(level, minX, y, maxZ)
                + exposedAt(level, maxX, y, minZ) + exposedAt(level, maxX, y, maxZ);
        return rain * exposed / 5f;
    }

    private int exposedAt(Level level, double x, double y, double z) {
        int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
        weatherProbe.set(bx, by, bz);
        if (!level.hasChunkAt(weatherProbe) || !level.isRainingAt(weatherProbe)) return 0;

        // The vanilla rain check covers the full column using MOTION_BLOCKING.
        // Check near the head for collision geometry that the heightmap omits.
        int scanLimit = Math.min(level.getMaxBuildHeight(), by + 12);
        for (int scanY = Math.max(by, level.getMinBuildHeight()); scanY < scanLimit; scanY++) {
            weatherProbe.setY(scanY);
            var state = level.getBlockState(weatherProbe);
            if (state.isAir()) continue;
            var shape = state.getCollisionShape(level, weatherProbe, CollisionContext.empty());
            for (var box : shape.toAabbs()) {
                if (box.maxY + scanY > y && x >= bx + box.minX && x <= bx + box.maxX
                        && z >= bz + box.minZ && z <= bz + box.maxZ) return 0;
            }
        }
        return 1;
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

    private void step(long now, int vertexCount, int positions, int normals, OccluderMesh occluders) {
        boolean hasTopDepth = exposure > 0.01f && RainTopDepth.draw(up, positions, occluders);
        int previousTextureUnit = 0, previousTexture = 0, previousSampler = 0;
        if (hasTopDepth) {
            previousTextureUnit = GL43C.glGetInteger(GL43C.GL_ACTIVE_TEXTURE);
            GL43C.glActiveTexture(GL43C.GL_TEXTURE0);
            previousTexture = GL43C.glGetInteger(GL43C.GL_TEXTURE_BINDING_2D);
            previousSampler = GL43C.glGetInteger(GL43C.GL_SAMPLER_BINDING);
            GL43C.glBindSampler(0, 0);
            GL43C.glBindTexture(GL43C.GL_TEXTURE_2D, RainTopDepth.texture());
        }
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
            GL43C.glUniform1i(hasTopDepthUniform, hasTopDepth ? 1 : 0);
            if (hasTopDepth) RainTopDepth.uploadProjection(
                    topProjectionUniform, topBiasUniform, topCenterUniform, topProbeUniform);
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
            if (hasTopDepth) {
                GL43C.glBindTexture(GL43C.GL_TEXTURE_2D, previousTexture);
                GL43C.glBindSampler(0, previousSampler);
                GL43C.glActiveTexture(previousTextureUnit);
            }
        }
    }

    public static void clearShaders() {
        RainTopDepth.clear();
        if (program > 0) GL43C.glDeleteProgram(program);
        program = -1;
    }

    public void close() {
        clearWetSurface();
        if (ownedReferenceBuffer != 0) {
            GL43C.glDeleteBuffers(ownedReferenceBuffer);
            ownedReferenceBuffer = 0;
        }
        referenceBuffer = 0;
        referenceUnavailable = false;
    }

    private void clearWetSurface() {
        if (adjacency != 0) {
            GL43C.glDeleteBuffers(adjacency);
            GL43C.glDeleteBuffers(moisture);
            Arrays.fill(moisture, 0);
            adjacency = 0;
        }
        if (residencySlot >= 0 && RESIDENT[residencySlot] == this) {
            RESIDENT[residencySlot] = null;
        }
        active = 0;
        residencySlot = -1;
        lastStep = 0;
    }

    private static int freeSlot(long now) {
        for (int i = 0; i < RESIDENT.length; i++) {
            SurfaceRain surface = RESIDENT[i];
            if (surface == null) return i;
            if (now - surface.lastStep > 2_000_000_000L) {
                surface.clearWetSurface();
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
                hasTopDepthUniform = GL43C.glGetUniformLocation(program, "HasTopDepth");
                topProjectionUniform = GL43C.glGetUniformLocation(program, "TopProjView");
                topBiasUniform = GL43C.glGetUniformLocation(program, "TopBias");
                topCenterUniform = GL43C.glGetUniformLocation(program, "TopCenter");
                topProbeUniform = GL43C.glGetUniformLocation(program, "TopProbeDistance");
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
