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
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.OverlayTexture;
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
import java.util.WeakHashMap;

/** Short-lived world geometry copied from a model draw. Cutouts and material visibility stay with the model. */
public final class ClothFragmentApi {
    private static final int MAX_ACTIVE = 128, LIFETIME = 28, FADE = 8;
    private static final double REFERENCE_SCALE = 0.09;
    private static final double MOTION_TRACK_TICKS = 4;
    private static final List<Fragment> ACTIVE = new ArrayList<>();
    private static final Gson JSON = new Gson();
    private static final Map<BaseModelInstance,RestMesh> REST = new WeakHashMap<>();
    private static Object level;

    private ClothFragmentApi() {}

    private record Batch(int[] slots, float cell, Mask before, Mask after, int seed, boolean scissors) {
        boolean lineCut() {
            return before != null && after != null && !after.all && (scissors ||
                    after.paths != null && after.paths.length > 0 && !java.util.Arrays.deepEquals(before.paths, after.paths));
        }
    }
    private record Mask(boolean all, int[] cells, double[][] patches, double[][] detached, double[][] paths) {
        Mask(boolean all, int[] cells, double[][] patches, double[][] detached) {
            this(all, cells, patches, detached, null);
        }
        ClothFragmentGeometry.Mask mask(float cell) { return new ClothFragmentGeometry.Mask(all, cell, cells, patches, detached, paths); }
    }
    private record Vertex(Vector3f position, float u, float v) {}
    private record Appearance(String texture, float r, float g, float b) {
        static Appearance from(ModelMaterial material) {
            var rgb = material.pmx == null ? null : material.pmx.values();
            return new Appearance(material.diffuseTexturePath(),rgb == null ? 1 : rgb[0],
                    rgb == null ? 1 : rgb[1],rgb == null ? 1 : rgb[2]);
        }
    }
    private record Face(Appearance appearance, Vertex[] vertices) {}
    /** {@code light} scales color (baked toon light, 1 under a shader pack); {@code packedLight} feeds the pack's lightmap. */
    private record DrawFace(Face face, Matrix4f matrix, float bend, int alpha, float light, int packedLight) {}
    private record DrawMaterial(String texture, boolean cull, boolean fading) {}
    private record Fragment(Face front, Face back, Vec3 origin, Vec3 velocity, Vec3 direction,
                            double forwardSpeed, Vector3f axis, float spin, double start, float birthLight,
                            MotionTrack tracking) {}

    private static final class MotionTrack {
        private LivingEntity entity;
        private final Vec3 origin;
        private Vec3 direction;
        private double redirectedAt;

        MotionTrack(LivingEntity entity) {
            this.entity = entity;
            origin = entity.position();
        }

        void sample(double age) {
            if (entity == null) return;
            if (age > MOTION_TRACK_TICKS || entity.isRemoved()) {
                entity = null;
                return;
            }
            Vec3 moved = entity.position().subtract(origin);
            if (moved.lengthSqr() >= 0.0001) {
                direction = moved.normalize();
                redirectedAt = age;
                entity = null;
            }
        }
    }
    record RestMesh(float[] positions, float[] uv, int[] indices, Map<Integer,ClothFragmentGeometry.Bounds[]> bounds) {}
    record Mesh(RestMesh rest, float[] posed) {
        ClothFragmentGeometry.Vertex vertex(int i) {
            return new ClothFragmentGeometry.Vertex(point(rest.positions, i), point(posed, i), rest.uv[2*i], rest.uv[2*i+1]);
        }
        private Vector3f point(float[] positions, int vertex) {
            return new Vector3f(positions[vertex * 3], positions[vertex * 3 + 1], positions[vertex * 3 + 2]);
        }
    }

    /** Call after the target's world draw. Returns the number emitted or -1 when the draw is unavailable. */
    public static int emit(LivingEntity entity, String model, String payload, double dx, double dy, double dz) {
        return emit(entity, model, payload, dx, dy, dz, 0f);
    }

    public static int emit(LivingEntity entity, String model, String payload, double dx, double dy, double dz, float partialTick) {
        return emit(entity, model, payload, dx, dy, dz, partialTick, false);
    }

    /** Tracks the source briefly when the initial motion is a fallback direction. */
    public static int emit(LivingEntity entity, String model, String payload, double dx, double dy, double dz,
                           float partialTick, boolean trackMotion) {
        if (payload == null || payload.length() > 2_000_000) return 0;
        if (!RenderSystem.isOnRenderThread() || IrisCompat.isRenderingShadows()) return -1;
        var drawMatrix = new Matrix4d();
        var draw = PlayerBoneRenderFrame.copySurfaceDraw(entity, model, drawMatrix);
        if (draw == null) return -1;
        changeLevel();
        drawMatrix.invert();
        var motion = new Vec3(dx, dy, dz);
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) return 0;
        double start = entity.level().getGameTime() + partialTick;
        float birthLight = LightingHelper.sampleLight(entity,Minecraft.getInstance(),0,true).intensity();
        Batch[] batches = JSON.fromJson(payload, Batch[].class);
        if (batches == null || batches.length > 12) return 0;
        var islands = SurfaceCutoutIslands.Change.EMPTY;
        if (java.util.Arrays.stream(batches).anyMatch(batch -> batch != null && batch.lineCut())) {
            islands = SurfaceCutoutIslands.forEmission(entity, model);
            if (islands == null) return -1;
        }
        var api = NativeFunc.GetInst();
        Mesh mesh = null;
        int emitted = 0;
        var tracking = trackMotion ? new MotionTrack(entity) : null;
        for (Batch batch : batches) {
            if (batch == null || batch.slots == null || batch.slots.length < 1 || batch.slots.length > 64 ||
                    batch.before == null || batch.after == null || batch.before.all) continue;
            // Two slots describe front/back faces. Longer lists are distinct materials on one garment.
            boolean scissors = batch.lineCut();
            var random = new Random(batch.seed);
            var seen = new java.util.HashSet<Integer>();
            for (int slot : batch.slots) {
                if (!seen.add(slot)) continue;
                var front = draw.model().surfaceMaterial(slot);
                if (!textured(front)) continue;
                var range = materialRange(api, draw.handle(), slot);
                if (range == null) continue;
                var before = batch.before.mask(batch.cell);
                var after = batch.after.mask(batch.cell);
                if (scissors) {
                    String name = api.GetMaterialName(draw.handle(), slot);
                    before.addIslands(islands.before(), model, name);
                    after.addIslands(islands.after(), model, name);
                    if (!prepareScissors(before, after)) continue;
                }
                if (mesh == null) {
                    mesh = readMesh(api, draw);
                    if (mesh == null) return -1;
                }
                var triangles = cutMesh(mesh, range, before, after);
                var backing = new ArrayList<ClothFragmentGeometry.Triangle>();
                Appearance rearStyle = null;
                if (batch.slots.length == 2 && slot == batch.slots[0] && slot != batch.slots[1]) {
                    int rearSlot = batch.slots[1];
                    var rear = draw.model().surfaceMaterial(rearSlot);
                    var rearRange = textured(rear) ? materialRange(api, draw.handle(), rearSlot) : null;
                    if (rearRange != null) {
                        backing.addAll(cutMesh(mesh, rearRange, before, after));
                        rearStyle = Appearance.from(rear);
                        seen.add(rearSlot);
                    }
                }
                if (scissors) {
                    emitted += emitDetached(triangles, backing, Appearance.from(front), rearStyle, drawMatrix,
                            motion, start, birthLight, random, tracking);
                } else {
                    emitted += emitMaterial(triangles, backing, Appearance.from(front), rearStyle, drawMatrix,
                            motion, start, birthLight, random, after, tracking);
                }
            }
        }
        return emitted;
    }

    private static boolean textured(ModelMaterial material) {
        return material != null && material.tex != 0 && !material.diffuseTexturePath().isEmpty();
    }

    /** A scissor line has no loose volume. Only newly detached cloth can enter the particle mesh. */
    static boolean prepareScissors(ClothFragmentGeometry.Mask before, ClothFragmentGeometry.Mask after) {
        if (after.detached.isEmpty() || before.detached.equals(after.detached)) return false;
        before.strokes.addAll(after.strokes);
        before.stage.addAll(after.stage);
        after.strokes.clear();
        after.stage.clear();
        after.patches.clear();
        after.patches.addAll(after.detached);
        return true;
    }

    private static int emitMaterial(List<ClothFragmentGeometry.Triangle> triangles, List<ClothFragmentGeometry.Triangle> backing,
                                    Appearance frontStyle, Appearance rearStyle, Matrix4d transform, Vec3 motion, double start,
                                    float birthLight, Random random, ClothFragmentGeometry.Mask after, MotionTrack tracking) {
        var axisX = transform.transformDirection(new Vector3d(1, 0, 0));
        var axisY = transform.transformDirection(new Vector3d(0, 1, 0));
        var axisZ = transform.transformDirection(new Vector3d(0, 0, 1));
        double scale = Math.cbrt(axisX.length() * axisY.length() * axisZ.length());
        var separated = new ArrayList<ClothFragmentGeometry.Triangle>();
        var separatedBacking = new ArrayList<ClothFragmentGeometry.Triangle>();
        triangles.removeIf(t -> collectDetached(t,after,separated));
        backing.removeIf(t -> collectDetached(t,after,separatedBacking));
        return emitPieces(triangles,backing,frontStyle,rearStyle,transform,motion,start,birthLight,random,scale,
                        after.all,tracking)
                + emitDetached(separated,separatedBacking,frontStyle,rearStyle,transform,motion,start,birthLight,random,tracking);
    }

    private static boolean collectDetached(ClothFragmentGeometry.Triangle triangle, ClothFragmentGeometry.Mask mask,
                                           List<ClothFragmentGeometry.Triangle> output) {
        return mask.fromDetached(triangle) && output.add(triangle);
    }

    private static int emitPieces(List<ClothFragmentGeometry.Triangle> triangles, List<ClothFragmentGeometry.Triangle> backing,
                                  Appearance frontStyle, Appearance rearStyle, Matrix4d transform, Vec3 motion, double start, float birthLight,
                                  Random random, double scale, boolean complete, MotionTrack tracking) {
        double area = 0;
        for (var triangle : triangles) area += triangle.area();
        int count = capFragments(area * Math.pow(scale / REFERENCE_SCALE, 2), complete, triangles.size());
        if (count == 0) return 0;
        var centers = pickCenters(triangles, count, area, random);
        var pieces = group(triangles, centers);
        var backs = backing.isEmpty() ? null : group(backing, centers);
        return spawn(pieces, backs, frontStyle, rearStyle, transform, motion, start, birthLight, random, complete, tracking);
    }

    private static int emitDetached(List<ClothFragmentGeometry.Triangle> triangles, List<ClothFragmentGeometry.Triangle> backing,
                                    Appearance frontStyle, Appearance rearStyle, Matrix4d transform, Vec3 motion, double start,
                                    float birthLight, Random random, MotionTrack tracking) {
        if (triangles.isEmpty() && backing.isEmpty()) return 0;
        var pieces = ClothFragmentGeometry.components(triangles.isEmpty() ? backing : triangles);
        if (pieces.isEmpty()) return 0;
        if (triangles.isEmpty()) return spawn(pieces,null,rearStyle,null,transform,motion,start,birthLight,random,false,tracking);
        var centers = pieces.stream().map(piece -> piece.get(0).center()).toList();
        var backs = backing.isEmpty() ? null : group(backing, centers);
        return spawn(pieces, backs, frontStyle, rearStyle, transform, motion, start, birthLight, random, false, tracking);
    }

    private static int spawn(List<List<ClothFragmentGeometry.Triangle>> pieces, List<List<ClothFragmentGeometry.Triangle>> backs,
                             Appearance frontStyle, Appearance rearStyle, Matrix4d transform, Vec3 motion, double start,
                             float birthLight, Random random, boolean complete, MotionTrack tracking) {
        int emitted = 0;
        for (int i = 0; i < pieces.size(); i++) {
            var piece = pieces.get(i);
            if (piece.isEmpty()) continue;
            var center = new Vector3f();
            float pieceArea = 0;
            for (var t : piece) {
                float weight = t.area();
                center.fma(weight, t.posedCenter());
                pieceArea += weight;
            }
            center.div(pieceArea);
            var position = transform.transformPosition(new Vector3d(center));
            if (!position.isFinite()) continue;
            var origin = new Vec3(position.x, position.y, position.z);
            Face firstFace = face(frontStyle, piece, transform, center);
            Face backFace = backs == null || backs.get(i).isEmpty() ? null
                    : face(rearStyle, backs.get(i), transform, center);
            Vec3 direction = motion.lengthSqr() > 1e-5 ? motion.normalize()
                    : new Vec3(random.nextDouble() - 0.5, 0.15, random.nextDouble() - 0.5).normalize();
            Vec3 lateral = direction.cross(new Vec3(0,1,0));
            double speed = (complete ? 0.15 : 0.10) + random.nextDouble()*0.09;
            Vec3 velocity = direction.scale(speed).add(lateral.scale((random.nextDouble() - 0.5)*0.09))
                    .add(0,0.04 + random.nextDouble()*0.06,0);
            var spinAxis = new Vector3f((float) random.nextDouble() - 0.5f,1,(float) random.nextDouble() - 0.5f).normalize();
            if (ACTIVE.size() >= MAX_ACTIVE) release(ACTIVE.remove(0));
            TextureRepository.addRef(firstFace.appearance.texture);
            if (backFace != null) TextureRepository.addRef(backFace.appearance.texture);
            ACTIVE.add(new Fragment(firstFace,backFace,origin,velocity,direction,speed,spinAxis,
                    0.30f + random.nextFloat()*0.30f,start,birthLight,tracking));
            emitted++;
        }
        return emitted;
    }


    static int capFragments(double area, boolean complete, int available) {
        if (!Double.isFinite(area) || area < 0.15) return 0;
        return Math.min(available, Math.min(complete ? 32 : 8, Math.max(1, (int) Math.round(Math.sqrt(area) * (complete ? 2 : 1.5)))));
    }

    private static List<ClothFragmentGeometry.Triangle> cutMesh(Mesh mesh, int[] range,
            ClothFragmentGeometry.Mask before, ClothFragmentGeometry.Mask after) {
        var cut = new ArrayList<ClothFragmentGeometry.Triangle>();
        var indices = mesh.rest.indices;
        int end = Math.min(range[1], indices.length);
        var bounds = mesh.rest.bounds.computeIfAbsent(range[0], ignored -> {
            var result = new ClothFragmentGeometry.Bounds[Math.max(0,(end-range[0])/3)];
            float[] p = mesh.rest.positions;
            for (int i = range[0], j = 0; j < result.length; i += 3, j++) {
                int a=indices[i]*3,b=indices[i+1]*3,c=indices[i+2]*3;
                result[j] = new ClothFragmentGeometry.Bounds(
                        Math.min(p[a],Math.min(p[b],p[c])),Math.min(p[a+1],Math.min(p[b+1],p[c+1])),Math.min(p[a+2],Math.min(p[b+2],p[c+2])),
                        Math.max(p[a],Math.max(p[b],p[c])),Math.max(p[a+1],Math.max(p[b+1],p[c+1])),Math.max(p[a+2],Math.max(p[b+2],p[c+2])));
            }
            return result;
        });
        for (int i = range[0], j = 0; j < bounds.length; i += 3, j++) {
            if (!after.mayRemove(bounds[j])) continue;
            ClothFragmentGeometry.cut(new ClothFragmentGeometry.Triangle(mesh.vertex(indices[i]),
                    mesh.vertex(indices[i+1]), mesh.vertex(indices[i+2])), before, after, cut);
        }
        return cut;
    }

    private static List<Vector3f> pickCenters(List<ClothFragmentGeometry.Triangle> triangles, int count, double area, Random random) {
        int candidates = Math.min(512, triangles.size());
        var points = new ArrayList<Vector3f>(candidates);
        int at = 0;
        double sum = triangles.get(0).area();
        for (int i = 0; i < candidates; i++) {
            double target = area * (i + 0.5) / candidates;
            while (sum < target && at + 1 < triangles.size()) sum += triangles.get(++at).area();
            points.add(triangles.get(at).center());
        }
        var centers = new ArrayList<Vector3f>(count);
        centers.add(points.get(random.nextInt(candidates)));
        while (centers.size() < count) {
            Vector3f farthest = null;
            float largest = 0;
            for (var point : points) {
                float distance = point.distanceSquared(centers.get(nearest(point, centers)));
                if (distance > largest) { largest = distance; farthest = point; }
            }
            if (farthest == null) break;
            centers.add(farthest);
        }
        return centers;
    }

    private static int nearest(Vector3f point, List<Vector3f> centers) {
        int index = 0;
        float minimum = point.distanceSquared(centers.get(0));
        for (int i = 1; i < centers.size(); i++) {
            float distance = point.distanceSquared(centers.get(i));
            if (distance < minimum) { minimum = distance; index = i; }
        }
        return index;
    }

    private static List<List<ClothFragmentGeometry.Triangle>> group(List<ClothFragmentGeometry.Triangle> triangles, List<Vector3f> centers) {
        var groups = new ArrayList<List<ClothFragmentGeometry.Triangle>>(centers.size());
        for (int i = 0; i < centers.size(); i++) groups.add(new ArrayList<>());
        for (var triangle : triangles) groups.get(nearest(triangle.center(), centers)).add(triangle);
        return groups;
    }

    private static Face face(Appearance material, List<ClothFragmentGeometry.Triangle> triangles, Matrix4d transform, Vector3f center) {
        Vertex[] vertices = new Vertex[triangles.size() * 3];
        int i = 0;
        for (var triangle : triangles) {
            vertices[i++] = vertex(triangle.a(), transform, center);
            vertices[i++] = vertex(triangle.b(), transform, center);
            vertices[i++] = vertex(triangle.c(), transform, center);
        }
        return new Face(material, vertices);
    }

    private static Vertex vertex(ClothFragmentGeometry.Vertex v, Matrix4d transform, Vector3f center) {
        var p = transform.transformDirection(new Vector3d(v.posed()).sub(center));
        return new Vertex(new Vector3f((float) p.x, (float) p.y, (float) p.z), v.u(), v.v());
    }

    static int[] materialRange(NativeFunc api, long handle, int material) {
        for (long i = 0, n = api.GetSubMeshCount(handle); i < n; i++) {
            if (api.GetSubMeshMaterialID(handle,i) != material) continue;
            int first = api.GetSubMeshBeginIndex(handle,i);
            return new int[]{first,first+api.GetSubMeshVertexCount(handle,i)};
        }
        return null;
    }

    /** Rest mesh of a draw's model instance: positions, UVs and indices, read once and cached. */
    static RestMesh restMesh(NativeFunc api, PlayerBoneRenderFrame.SurfaceDraw draw) {
        synchronized (REST) {
            var cached = REST.get(draw.model());
            if (cached != null) return cached;
        }
        long handle = draw.handle();
        int n = Math.toIntExact(api.GetVertexCount(handle)), count = Math.toIntExact(api.GetIndexCount(handle));
        int width = (int) api.GetIndexElementSize(handle);
        if (n <= 0 || n > 500000 || count <= 0 || count > 3000000 || (width != 1 && width != 2 && width != 4)) return null;
        ByteBuffer data = MemoryUtil.memAlloc(Math.max(n*12,count*width));
        try {
            if (api.CopyOriginalPositionsToBuffer(handle,data,n) == 0) return null;
            float[] rest = new float[n*3];
            data.asFloatBuffer().get(rest);
            long indexAddress = api.GetIndices(handle);
            if (indexAddress == 0) return null;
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
            if (api.CopyOriginalUvsToBuffer(handle,data) != n) return null;
            float[] uv = new float[n*2];
            data.asFloatBuffer().get(uv);
            var mesh = new RestMesh(rest,uv,indices,new java.util.concurrent.ConcurrentHashMap<>());
            synchronized (REST) { REST.put(draw.model(),mesh); }
            return mesh;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    /** Rest mesh (cached per model instance) and this frame's posed positions, from the same world draw. */
    static Mesh readMesh(NativeFunc api, PlayerBoneRenderFrame.SurfaceDraw draw) {
        var cached = restMesh(api, draw);
        if (cached == null) return null;
        long handle = draw.handle();
        int n = cached.positions().length / 3;
        ByteBuffer data = MemoryUtil.memAlloc(n*12);
        try {
            float[] posed = new float[n*3];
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
            return new Mesh(cached,posed);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static double travel(double age) {
        return (1-Math.pow(0.9,age))/0.1;
    }

    static Vec3 flightDisplacement(Vec3 initialVelocity, Vec3 initialDirection, double speed, double age,
                                   Vec3 direction, double redirectedAt) {
        double distance = travel(age);
        Vec3 displacement = initialVelocity.scale(distance);
        if (direction != null && age > redirectedAt) {
            double remaining = distance-travel(redirectedAt);
            displacement = displacement.add(direction.subtract(initialDirection).scale(speed*remaining));
        }
        return displacement.add(0,-0.0022*age*age,0);
    }

    public static void render(Matrix4f pose, double x, double y, double z, float partialTick) {
        if (!RenderSystem.isOnRenderThread() || IrisCompat.isRenderingShadows()) return;
        changeLevel();
        var world = Minecraft.getInstance().level;
        if (world == null || ACTIVE.isEmpty()) return;
        var lighting = ClothFragmentShading.lighting(IrisCompat.isIrisShaderActive());
        double tick = world.getGameTime() + partialTick;
        ACTIVE.removeIf(f -> {
            if (tick - f.start < LIFETIME) return false;
            release(f);
            return true;
        });
        if (ACTIVE.isEmpty()) return;
        Map<DrawMaterial,List<DrawFace>> groups = new HashMap<>();
        for (Fragment f : ACTIVE) {
            double age = Math.max(0,tick - f.start);
            if (f.tracking != null) f.tracking.sample(age);
            Vec3 displacement = flightDisplacement(f.velocity,f.direction,f.forwardSpeed,age,
                    f.tracking == null ? null : f.tracking.direction,f.tracking == null ? 0 : f.tracking.redirectedAt);
            Vec3 worldPosition = f.origin.add(displacement), position = worldPosition.subtract(x,y,z);
            var spin = new Quaternionf().rotateAxis((float) age * f.spin,f.axis);
            int alpha = (int) Math.round(255 * Math.min(1,(LIFETIME-age)/FADE));
            float bend = (float) (1.8 * Math.min(age/4,1) * Math.sin(age*0.45));
            var matrix = new Matrix4f(pose).translate((float) position.x,(float) position.y,(float) position.z).rotate(spin);
            int local = LightingHelper.packedLightAt(world,worldPosition);
            float light = 1;
            if (lighting == ClothFragmentShading.Lighting.BAKED) {
                float intensity = f.birthLight;
                if (age > 0) {
                    float sampled = LightingHelper.sampleLight(null,Minecraft.getInstance(),local,true).intensity();
                    intensity += (sampled - intensity) * (float)Math.min(age/3,1);
                }
                light = LightingHelper.toonBodyLight(intensity);
            }
            append(groups,f.front,matrix,bend,alpha,light,local,f.back != null);
            if (f.back != null) append(groups,f.back,matrix,bend,alpha,light,local,true);
        }
        if (lighting == ClothFragmentShading.Lighting.SHADER) drawShaderLit(groups);
        else drawBaked(groups);
    }

    private static void drawBaked(Map<DrawMaterial,List<DrawFace>> groups) {
        var shader = RenderSystem.getShader();
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        var state = DrawState.capture();
        try {
            for (var entry : groups.entrySet()) {
                var texture = TextureRepository.getDiffuseTexture(entry.getKey().texture);
                if (texture == null) continue;
                state.apply(entry.getKey());
                RenderSystem.setShaderTexture(0,texture.tex);
                var builder = Tesselator.getInstance().getBuilder();
                builder.begin(VertexFormat.Mode.TRIANGLES,DefaultVertexFormat.POSITION_TEX_COLOR);
                for (var piece : entry.getValue()) {
                    var color = piece.face.appearance;
                    int r = channel(color.r * piece.light), g = channel(color.g * piece.light), b = channel(color.b * piece.light);
                    for (Vertex v : piece.face.vertices) {
                        var p = ClothFragmentShading.bend(v.position,piece.bend);
                        builder.vertex(piece.matrix,p.x,p.y,p.z).uv(v.u,v.v).color(r,g,b,piece.alpha).endVertex();
                    }
                }
                BufferUploader.drawWithShader(builder.end());
            }
        } finally {
            RenderSystem.setShader(() -> shader);
            state.restore();
        }
    }

    /**
     * Shader-pack draw through the same vanilla entity programs the model binds, which the pack replaces with its own:
     * world lightmap coordinate, face normals after spin and bend, unlit material color.
     */
    private static void drawShaderLit(Map<DrawMaterial,List<DrawFace>> groups) {
        var minecraft = Minecraft.getInstance();
        var shader = RenderSystem.getShader();
        var state = DrawState.capture();
        int overlay = RenderSystem.getShaderTexture(1), lightmap = RenderSystem.getShaderTexture(2);
        minecraft.gameRenderer.lightTexture().turnOnLightLayer();
        minecraft.gameRenderer.overlayTexture().setupOverlayColor();
        try {
            for (var entry : groups.entrySet()) {
                var texture = TextureRepository.getDiffuseTexture(entry.getKey().texture);
                if (texture == null) continue;
                RenderSystem.setShader(entry.getKey().fading ? GameRenderer::getRendertypeEntityTranslucentShader
                        : GameRenderer::getRendertypeEntityCutoutNoCullShader);
                ShaderInstance program = RenderSystem.getShader();
                if (program == null) continue;
                state.apply(entry.getKey());
                RenderSystem.setShaderTexture(0,texture.tex);
                var builder = Tesselator.getInstance().getBuilder();
                builder.begin(VertexFormat.Mode.TRIANGLES,DefaultVertexFormat.NEW_ENTITY);
                for (var piece : entry.getValue()) {
                    var color = piece.face.appearance;
                    int r = channel(color.r * piece.light), g = channel(color.g * piece.light), b = channel(color.b * piece.light);
                    var vertices = piece.face.vertices;
                    for (int i = 0; i + 2 < vertices.length; i += 3) {
                        var a = ClothFragmentShading.bend(vertices[i].position,piece.bend);
                        var bb = ClothFragmentShading.bend(vertices[i+1].position,piece.bend);
                        var c = ClothFragmentShading.bend(vertices[i+2].position,piece.bend);
                        var n = ClothFragmentShading.normal(piece.matrix,a,bb,c);
                        entityVertex(builder,piece,vertices[i],a,n,r,g,b);
                        entityVertex(builder,piece,vertices[i+1],bb,n,r,g,b);
                        entityVertex(builder,piece,vertices[i+2],c,n,r,g,b);
                    }
                }
                BufferUploader.drawWithShader(builder.end());
            }
        } finally {
            RenderSystem.setShader(() -> shader);
            RenderSystem.setShaderTexture(1,overlay);
            RenderSystem.setShaderTexture(2,lightmap);
            state.restore();
        }
    }

    private static void entityVertex(com.mojang.blaze3d.vertex.BufferBuilder builder, DrawFace piece, Vertex source,
                                     Vector3f position, Vector3f normal, int r, int g, int b) {
        builder.vertex(piece.matrix,position.x,position.y,position.z).color(r,g,b,piece.alpha).uv(source.u,source.v)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(piece.packedLight).normal(normal.x,normal.y,normal.z).endVertex();
    }

    /** GL state the fragment draws change, restored afterwards. */
    private record DrawState(int texture, boolean cull, boolean blend, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                             boolean depthWrite) {
        static DrawState capture() {
            return new DrawState(RenderSystem.getShaderTexture(0),GL46C.glIsEnabled(GL46C.GL_CULL_FACE),
                    GL46C.glIsEnabled(GL46C.GL_BLEND),GL46C.glGetInteger(GL46C.GL_BLEND_SRC_RGB),
                    GL46C.glGetInteger(GL46C.GL_BLEND_DST_RGB),GL46C.glGetInteger(GL46C.GL_BLEND_SRC_ALPHA),
                    GL46C.glGetInteger(GL46C.GL_BLEND_DST_ALPHA),GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK));
        }

        void apply(DrawMaterial material) {
            if (material.cull) RenderSystem.enableCull();
            else RenderSystem.disableCull();
            if (material.fading) {
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
            } else RenderSystem.disableBlend();
            RenderSystem.depthMask(depthWrite && !material.fading);
        }

        void restore() {
            RenderSystem.setShaderTexture(0,texture);
            RenderSystem.depthMask(depthWrite);
            RenderSystem.blendFuncSeparate(srcRgb,dstRgb,srcAlpha,dstAlpha);
            if (blend) RenderSystem.enableBlend();
            else RenderSystem.disableBlend();
            if (cull) RenderSystem.enableCull();
            else RenderSystem.disableCull();
        }
    }

    private static int channel(float value) {
        return Math.round(255 * Math.max(0,Math.min(1,value)));
    }

    private static void append(Map<DrawMaterial,List<DrawFace>> groups, Face face, Matrix4f matrix, float bend, int alpha,
                               float light, int packedLight, boolean cull) {
        groups.computeIfAbsent(new DrawMaterial(face.appearance.texture,cull,alpha<255),ignored -> new ArrayList<>())
                .add(new DrawFace(face,matrix,bend,alpha,light,packedLight));
    }

    private static void changeLevel() {
        var next = Minecraft.getInstance().level;
        if (level != next) {
            ACTIVE.forEach(ClothFragmentApi::release);
            ACTIVE.clear();
            synchronized (REST) { REST.clear(); }
            level = next;
        }
    }

    private static void release(Fragment fragment) {
        TextureRepository.release(fragment.front.appearance.texture);
        if (fragment.back != null) TextureRepository.release(fragment.back.appearance.texture);
    }
}
