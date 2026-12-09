package com.shiroha.mmdskin.api;

import com.google.gson.Gson;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Short-lived world geometry copied from a model draw. Cutouts and material visibility stay with the model. */
public final class ClothFragmentApi {
    private static final int MAX_ACTIVE = 128, LIFETIME = 24;
    private static final double REFERENCE_SCALE = 0.09;
    private static final List<Fragment> ACTIVE = new ArrayList<>();
    private static final Gson JSON = new Gson();
    private static Object level;

    private ClothFragmentApi() {}

    private record Batch(int[] slots, double area, double[] anchors, int seed, boolean complete) {}
    private record Vertex(Vector3f position, float u, float v) {}
    private record Face(String texture, Vertex[] vertices) {}
    private record Fragment(Face front, Face back, Vec3 origin, Vec3 velocity, Vector3f axis,
                            float spin, long start) {}
    private record Mesh(float[] rest, float[] posed, float[] uv, int[] indices) {
        Vector3f point(float[] positions, int vertex) {
            return new Vector3f(positions[vertex * 3], positions[vertex * 3 + 1], positions[vertex * 3 + 2]);
        }
    }

    /** Call after the target's world draw. Returns the number emitted or -1 when the draw is unavailable. */
    public static int emit(LivingEntity entity, String model, String payload, double dx, double dy, double dz) {
        if (payload == null || payload.length() > 12000) return 0;
        if (!RenderSystem.isOnRenderThread() || IrisCompat.isRenderingShadows()) return -1;
        var drawMatrix = new Matrix4d();
        var draw = PlayerBoneRenderFrame.copySurfaceDraw(entity, model, drawMatrix);
        if (draw == null) return -1;
        changeLevel();
        drawMatrix.invert();
        var motion = new Vec3(dx, dy, dz);
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) return 0;
        long start = entity.level().getGameTime();
        Batch[] batches = JSON.fromJson(payload, Batch[].class);
        if (batches == null || batches.length > 12) return 0;
        var api = NativeFunc.GetInst();
        var mesh = readMesh(api, draw);
        if (mesh == null) return -1;
        int emitted = 0;
        for (Batch batch : batches) emitted += emitBatch(api, draw, drawMatrix, mesh, motion, start, batch);
        return emitted;
    }

    private static int emitBatch(NativeFunc api, PlayerBoneRenderFrame.SurfaceDraw draw, Matrix4d transform,
                                  Mesh mesh, Vec3 motion, long start, Batch batch) {
        if (batch == null || batch.slots == null || batch.slots.length < 1 || batch.slots.length > 2 ||
                batch.anchors == null || batch.anchors.length % 3 != 0 || batch.anchors.length < 3 ||
                batch.anchors.length > 96 || !Double.isFinite(batch.area) || batch.area <= 0) return 0;
        int material = batch.slots[0];
        var front = draw.model().surfaceMaterial(material);
        if (front == null || front.tex == 0 || front.diffuseTexturePath().isEmpty()) return 0;
        long handle = draw.handle();
        int number = batch.anchors.length / 3;
        var range = materialRange(api, handle, material);
        if (range == null) return 0;
        var rear = batch.slots.length == 2 ? draw.model().surfaceMaterial(batch.slots[1]) : null;
        var rearRange = rear == null ? null : materialRange(api, handle, batch.slots[1]);
        Random random = new Random(batch.seed);
        var axisX = transform.transformDirection(new Vector3d(1, 0, 0));
        var axisY = transform.transformDirection(new Vector3d(0, 1, 0));
        var axisZ = transform.transformDirection(new Vector3d(0, 0, 1));
        double scale = Math.cbrt(axisX.length() * axisY.length() * axisZ.length());
        if (!Double.isFinite(scale) || scale <= 0) return 0;
        int limit = capFragments(batch.area * Math.pow(scale / REFERENCE_SCALE, 2), batch.complete, number);
        if (limit == 0) return 0;
        double targetArea = batch.area * scale * scale * 0.35 / limit;
        int emitted = 0;
        for (int i = 0; i < limit; i++) {
            int offset = (i * number / limit) * 3;
            double anchor = batch.anchors[offset], u = batch.anchors[offset + 1], v = batch.anchors[offset + 2];
            if (!Double.isFinite(anchor) || !Double.isFinite(u) || !Double.isFinite(v) ||
                    anchor != Math.rint(anchor) || u < 0 || v < 0 || u + v > 1.0001) continue;
            int first = (int) anchor;
            if (first < range[0] || first > range[1] - 3 || first % 3 != 0 || first > mesh.indices.length - 3) continue;
            int a = mesh.indices[first], b = mesh.indices[first+1], c = mesh.indices[first+2];
            Vector3f pa = mesh.point(mesh.posed,a), pb = mesh.point(mesh.posed,b), pc = mesh.point(mesh.posed,c);
            Vector3f center = combine(pa,pb,pc,u,v);
            var position = transform.transformPosition(new Vector3d(center));
            if (!position.isFinite()) continue;
            var origin = new Vec3(position.x, position.y, position.z);
            var offsets = new Vector3f[]{worldOffset(transform,pa,center),worldOffset(transform,pb,center),worldOffset(transform,pc,center)};
            double actual = new Vector3f(offsets[1]).sub(offsets[0]).cross(new Vector3f(offsets[2]).sub(offsets[0])).length() * 0.5;
            if (!(actual > 1e-10)) continue;
            double longest = Math.max(offsets[0].distance(offsets[1]),Math.max(offsets[1].distance(offsets[2]),offsets[2].distance(offsets[0])));
            float resize = (float) Math.min(Math.sqrt(targetArea * (0.65 + random.nextDouble() * 0.7) / actual),
                    3.6 * Math.sqrt(targetArea) / longest);
            for (Vector3f p : offsets) p.mul(resize);
            Face firstFace = face(front.diffuseTexturePath(),mesh,offsets,a,b,c);
            Face backFace = null;
            if (rear != null && rear.tex != 0 && rearRange != null) {
                int paired = nearestTriangle(mesh,rearRange,combine(mesh.point(mesh.rest,a),mesh.point(mesh.rest,b),mesh.point(mesh.rest,c),u,v));
                if (paired >= 0) backFace = reverseFace(rear.diffuseTexturePath(),mesh,offsets,paired,a,b,c);
            }
            Vec3 direction = motion.lengthSqr() > 1e-5 ? motion.normalize()
                    : new Vec3(random.nextDouble() - 0.5, 0.15, random.nextDouble() - 0.5).normalize();
            Vec3 lateral = direction.cross(new Vec3(0,1,0));
            double speed = (batch.complete ? 0.15 : 0.10) + random.nextDouble()*0.09;
            Vec3 velocity = direction.scale(speed).add(lateral.scale((random.nextDouble() - 0.5)*0.09))
                    .add(0,0.04 + random.nextDouble()*0.06,0);
            var spinAxis = new Vector3f((float) random.nextDouble() - 0.5f,1,(float) random.nextDouble() - 0.5f).normalize();
            if (ACTIVE.size() >= MAX_ACTIVE) release(ACTIVE.remove(0));
            TextureRepository.addRef(firstFace.texture);
            if (backFace != null) TextureRepository.addRef(backFace.texture);
            ACTIVE.add(new Fragment(firstFace,backFace,origin,velocity,spinAxis,0.30f + random.nextFloat()*0.30f,start));
            emitted++;
        }
        return emitted;
    }

    static int capFragments(double area, boolean complete, int available) {
        if (area < 0.15) return 0;
        return Math.min(available,Math.min(complete ? 32 : 8,Math.max(1,(int) Math.round(Math.sqrt(area)*(complete ? 2 : 1.5)))));
    }

    private static Vector3f worldOffset(Matrix4d transform, Vector3f point, Vector3f center) {
        var p = transform.transformDirection(new Vector3d(point).sub(center));
        return new Vector3f((float)p.x,(float)p.y,(float)p.z);
    }

    private static Vector3f combine(Vector3f a, Vector3f b, Vector3f c, double u, double v) {
        return new Vector3f(a).mul((float)(1-u-v)).fma((float)u,b).fma((float)v,c);
    }

    private static Face face(String texture, Mesh mesh, Vector3f[] offsets, int a, int b, int c) {
        int[] ids = {a,b,c};
        Vertex[] vertices = new Vertex[3];
        for (int i = 0; i < 3; i++) vertices[i] = new Vertex(offsets[i],mesh.uv[2*ids[i]],mesh.uv[2*ids[i]+1]);
        return new Face(texture,vertices);
    }

    private static Face reverseFace(String texture, Mesh mesh, Vector3f[] offsets, int first, int a, int b, int c) {
        int ia = mesh.indices[first], ib = mesh.indices[first+1], ic = mesh.indices[first+2];
        var origin = mesh.point(mesh.rest,ia);
        var ab = mesh.point(mesh.rest,ib).sub(origin);
        var ac = mesh.point(mesh.rest,ic).sub(origin);
        float aa = ab.dot(ab), bb = ac.dot(ac), mixed = ab.dot(ac), determinant = aa*bb - mixed*mixed;
        if (determinant <= 1e-12f) return null;
        int[] source = {a,b,c};
        Vertex[] vertices = new Vertex[3];
        for (int i = 0; i < 3; i++) {
            var point = mesh.point(mesh.rest,source[i]).sub(origin);
            float alongAB = point.dot(ab), alongAC = point.dot(ac);
            float u = Math.max(0,(alongAB*bb - alongAC*mixed)/determinant);
            float v = Math.max(0,(alongAC*aa - alongAB*mixed)/determinant);
            if (u+v > 1) { float total = u+v; u /= total; v /= total; }
            float w = 1-u-v;
            vertices[i] = new Vertex(offsets[i],mesh.uv[ia*2]*w+mesh.uv[ib*2]*u+mesh.uv[ic*2]*v,
                    mesh.uv[ia*2+1]*w+mesh.uv[ib*2+1]*u+mesh.uv[ic*2+1]*v);
        }
        return new Face(texture,vertices);
    }

    private static int nearestTriangle(Mesh mesh, int[] range, Vector3f center) {
        int nearest = -1;
        float best = 0.15f * 0.15f;
        for (int i = range[0]; i < Math.min(range[1],mesh.indices.length)-2; i+=3) {
            var p = mesh.point(mesh.rest,mesh.indices[i]).add(mesh.point(mesh.rest,mesh.indices[i+1]))
                    .add(mesh.point(mesh.rest,mesh.indices[i+2])).mul(1f/3);
            float d = p.distanceSquared(center);
            if (d < best) { best = d; nearest = i; }
        }
        return nearest;
    }

    private static int[] materialRange(NativeFunc api, long handle, int material) {
        for (long i = 0, n = api.GetSubMeshCount(handle); i < n; i++) {
            if (api.GetSubMeshMaterialID(handle,i) != material) continue;
            int first = api.GetSubMeshBeginIndex(handle,i);
            return new int[]{first,first+api.GetSubMeshVertexCount(handle,i)};
        }
        return null;
    }

    private static Mesh readMesh(NativeFunc api, PlayerBoneRenderFrame.SurfaceDraw draw) {
        long handle = draw.handle();
        int n = Math.toIntExact(api.GetVertexCount(handle)), count = Math.toIntExact(api.GetIndexCount(handle));
        int width = (int) api.GetIndexElementSize(handle);
        if (n <= 0 || n > 500000 || count <= 0 || count > 3000000 || (width != 1 && width != 2 && width != 4)) return null;
        ByteBuffer data = MemoryUtil.memAlloc(Math.max(n*12,count*width));
        try {
            if (api.CopyOriginalPositionsToBuffer(handle,data,n) == 0) return null;
            float[] rest = new float[n*3], posed = new float[n*3], uv = new float[n*2];
            data.asFloatBuffer().get(rest);
            if (draw.positionBuffer() == 0) {
                long source = api.GetPoss(handle);
                if (source == 0) return null;
                api.CopyDataToByteBuffer(data,source,n*12);
            } else {
                int previous = GL46C.glGetInteger(GL46C.GL_COPY_READ_BUFFER_BINDING);
                GL46C.glBindBuffer(GL46C.GL_COPY_READ_BUFFER,draw.positionBuffer());
                try {
                    GL46C.glMemoryBarrier(GL46C.GL_BUFFER_UPDATE_BARRIER_BIT);
                    if (GL46C.glGetBufferParameteri64(GL46C.GL_COPY_READ_BUFFER,GL46C.GL_BUFFER_SIZE) < n*12L) return null;
                    GL46C.glGetBufferSubData(GL46C.GL_COPY_READ_BUFFER,0,data.slice(0,n*12));
                } finally {
                    GL46C.glBindBuffer(GL46C.GL_COPY_READ_BUFFER,previous);
                }
            }
            data.asFloatBuffer().get(posed);
            long uvAddress = api.GetUVs(handle), indexAddress = api.GetIndices(handle);
            if (uvAddress == 0 || indexAddress == 0) return null;
            api.CopyDataToByteBuffer(data,uvAddress,n*8);
            data.asFloatBuffer().get(uv);
            api.CopyDataToByteBuffer(data,indexAddress,count*width);
            int[] indices = new int[count];
            for (int i = 0; i < count; i++) {
                int index = switch (width) {
                    case 1 -> Byte.toUnsignedInt(data.get(i));
                    case 2 -> Short.toUnsignedInt(data.getShort(i*2));
                    default -> data.getInt(i*4);
                };
                if (index < 0 || index >= n) return null;
                indices[i] = index;
            }
            return new Mesh(rest,posed,uv,indices);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    public static void render(Matrix4f pose, double x, double y, double z, float partialTick) {
        if (!RenderSystem.isOnRenderThread() || IrisCompat.isRenderingShadows()) return;
        changeLevel();
        var world = Minecraft.getInstance().level;
        if (world == null || ACTIVE.isEmpty()) return;
        long tick = world.getGameTime();
        ACTIVE.removeIf(f -> {
            if (tick - f.start < LIFETIME) return false;
            release(f);
            return true;
        });
        if (ACTIVE.isEmpty()) return;
        Map<String,List<Vertex>> groups = new HashMap<>();
        for (Fragment f : ACTIVE) {
            double age = Math.max(0,tick - f.start + partialTick);
            double damping = (1-Math.pow(0.9,age))/0.1;
            Vec3 displacement = f.velocity.scale(damping).add(0,-0.0022*age*age,0);
            Vec3 position = f.origin.add(displacement).subtract(x,y,z);
            var spin = new Quaternionf().rotateAxis((float) age * f.spin,f.axis);
            float size = (float) Math.min(1,(LIFETIME-age)/5);
            if (size <= 0) continue;
            append(groups,f.front,false,spin,position,size);
            append(groups,f.back == null ? f.front : f.back,true,spin,position,size);
        }
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        int previous = RenderSystem.getShaderTexture(0);
        boolean cull = GL46C.glIsEnabled(GL46C.GL_CULL_FACE);
        RenderSystem.enableCull();
        try {
            for (var entry : groups.entrySet()) {
                var texture = TextureRepository.getDiffuseTexture(entry.getKey());
                if (texture == null) continue;
                RenderSystem.setShaderTexture(0,texture.tex);
                var builder = Tesselator.getInstance().getBuilder();
                builder.begin(VertexFormat.Mode.TRIANGLES,DefaultVertexFormat.POSITION_TEX);
                for (Vertex v : entry.getValue()) builder.vertex(pose,v.position.x,v.position.y,v.position.z).uv(v.u,v.v).endVertex();
                BufferUploader.drawWithShader(builder.end());
            }
        } finally {
            RenderSystem.setShaderTexture(0,previous);
            if (!cull) RenderSystem.disableCull();
        }
    }

    private static void append(Map<String,List<Vertex>> groups, Face face, boolean back, Quaternionf spin, Vec3 position, float size) {
        var batch = groups.computeIfAbsent(face.texture,ignored -> new ArrayList<>());
        for (int i = 0; i < 3; i++) {
            Vertex v = face.vertices[back ? 2-i : i];
            var p = new Vector3f(v.position).mul(size).rotate(spin).add((float)position.x,(float)position.y,(float)position.z);
            batch.add(new Vertex(p,v.u,v.v));
        }
    }

    private static void changeLevel() {
        var next = Minecraft.getInstance().level;
        if (level != next) {
            ACTIVE.forEach(ClothFragmentApi::release);
            ACTIVE.clear();
            level = next;
        }
    }

    private static void release(Fragment fragment) {
        TextureRepository.release(fragment.front.texture);
        if (fragment.back != null) TextureRepository.release(fragment.back.texture);
    }
}
