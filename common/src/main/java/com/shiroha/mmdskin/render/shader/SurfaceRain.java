package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.util.AssetsUtil;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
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
    private static final long DRY_NANOS = 12_000_000_000L;
    private static final SurfaceRain[] RESIDENT = new SurfaceRain[MAX_MESHES];
    private static int program = -1;
    private static int countUniform;
    private static int rainUniform;
    private static int pitchUniform;
    private static long lastAllocation;

    private final int[] previousBindings = new int[5];
    private final int[] moisture = new int[2];
    private int adjacency;
    private int active;
    private int residencySlot = -1;
    private long lastStep;
    private long lastRain;

    public int update(Entity entity, NativeRenderBackendPort backend, long handle, int vertexCount,
                      int positions, int normals, float pitch) {
        if (!ConfigManager.isSurfaceRainEnabled() || !GL.getCapabilities().OpenGL43) return 0;
        var camera = Minecraft.getInstance().getCameraEntity();
        if (entity == null || camera == null || entity.distanceToSqr(camera) > 16 * 16
                || vertexCount <= 0 || vertexCount > MAX_VERTICES) return 0;

        long now = System.nanoTime();
        if (adjacency != 0 && now - lastStep < STEP_NANOS) return moisture[active];
        float rain = entity.level().isRainingAt(entity.blockPosition().above())
                ? entity.level().getRainLevel(1.0f) : 0.0f;
        if (rain > 0.01f) {
            lastRain = now;
        } else if (adjacency == 0 || now - lastRain >= DRY_NANOS) {
            close();
            return 0;
        }

        if (!ensureProgram()) return 0;
        if (adjacency == 0) {
            if (lastAllocation != 0 && now - lastAllocation < STEP_NANOS) return 0;
            int slot = freeSlot(now);
            if (slot < 0 || !initialize(backend, handle, vertexCount)) return 0;
            lastAllocation = now;
            residencySlot = slot;
            RESIDENT[slot] = this;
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
            GL43C.glUniform1f(rainUniform, rain);
            float radians = (float) Math.toRadians(pitch);
            GL43C.glUniform3f(pitchUniform, 0, (float) Math.cos(radians), -(float) Math.sin(radians));
            GL43C.glDispatchCompute((vertexCount + 127) / 128, 1, 1);
            GL43C.glMemoryBarrier(GL43C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
            active = 1 - active;
            lastStep = now;
            return moisture[active];
        } finally {
            for (int i = 0; i < previousBindings.length; i++) {
                GL43C.glBindBufferBase(target, i, previousBindings[i]);
            }
            GL43C.glBindBuffer(target, genericBinding);
            GL43C.glUseProgram(previousProgram);
        }
    }

    public void close() {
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
