package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.joml.Vector3f;

/** Builds the visible-to-hidden difference on the source mesh. Positions and UVs share barycentric weights. */
final class ClothFragmentGeometry {
    private static final float EDGE_RESOLUTION_SQUARED = 0.12f * 0.12f;

    record Vertex(Vector3f rest, Vector3f posed, float u, float v) {
        Vertex lerp(Vertex other, float t) {
            return new Vertex(new Vector3f(rest).lerp(other.rest,t),new Vector3f(posed).lerp(other.posed,t),
                    u+(other.u-u)*t,v+(other.v-v)*t);
        }
    }

    record Triangle(Vertex a, Vertex b, Vertex c) {
        float area() {
            return new Vector3f(b.rest).sub(a.rest).cross(new Vector3f(c.rest).sub(a.rest)).length() * 0.5f;
        }
        Vector3f center() {
            return new Vector3f(a.rest).add(b.rest).add(c.rest).mul(1f/3);
        }
        Vector3f posedCenter() {
            return new Vector3f(a.posed).add(b.posed).add(c.posed).mul(1f/3);
        }
        float spanSquared() {
            return Math.max(a.rest.distanceSquared(b.rest),Math.max(b.rest.distanceSquared(c.rest),c.rest.distanceSquared(a.rest)));
        }
    }

    record Bounds(float x0,float y0,float z0,float x1,float y1,float z1) {
        static Bounds of(Triangle t) {
            var a=t.a.rest; var b=t.b.rest; var c=t.c.rest;
            return new Bounds(Math.min(a.x,Math.min(b.x,c.x)),Math.min(a.y,Math.min(b.y,c.y)),Math.min(a.z,Math.min(b.z,c.z)),
                    Math.max(a.x,Math.max(b.x,c.x)),Math.max(a.y,Math.max(b.y,c.y)),Math.max(a.z,Math.max(b.z,c.z)));
        }
        boolean intersects(Bounds b) {
            return x0<=b.x1 && x1>=b.x0 && y0<=b.y1 && y1>=b.y0 && z0<=b.z1 && z1>=b.z0;
        }
    }

    private record Cell(int x,int y,int z) {}

    static List<List<Triangle>> components(List<Triangle> triangles) {
        int[] parent = new int[triangles.size()];
        var points = new HashMap<Cell,Integer>();
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        for (int i = 0; i < parent.length; i++) {
            var t = triangles.get(i);
            join(points,parent,i,t.a.rest);
            join(points,parent,i,t.b.rest);
            join(points,parent,i,t.c.rest);
        }
        var components = new HashMap<Integer,List<Triangle>>();
        for (int i = 0; i < parent.length; i++) {
            components.computeIfAbsent(root(parent,i),ignored -> new ArrayList<>()).add(triangles.get(i));
        }
        return components.values().stream()
                .filter(part -> part.stream().mapToDouble(Triangle::area).sum() >= 0.035)
                .sorted((a,b) -> Integer.compare(b.size(),a.size()))
                .limit(16).toList();
    }

    private static void join(HashMap<Cell,Integer> points,int[] parent,int i,Vector3f p) {
        var key = new Cell(Math.round(p.x*250),Math.round(p.y*250),Math.round(p.z*250));
        var other = points.putIfAbsent(key,i);
        if (other != null) parent[root(parent,i)] = root(parent,other);
    }

    private static int root(int[] parent,int i) {
        while (i != parent[i]) { parent[i] = parent[parent[i]]; i = parent[i]; }
        return i;
    }

    static final class Mask {
        final boolean all;
        final float cell;
        final Set<Cell> stage = new HashSet<>();
        final List<Patch> patches = new ArrayList<>();
        final List<Patch> detached = new ArrayList<>();
        final List<Stroke> strokes = new ArrayList<>();

        Mask(boolean all, float cell, int[] cells, double[][] rows) {
            this(all,cell,cells,rows,null);
        }

        Mask(boolean all, float cell, int[] cells, double[][] rows, double[][] fills) {
            this(all, cell, cells, rows, fills, null);
        }

        Mask(boolean all, float cell, int[] cells, double[][] rows, double[][] fills, double[][] paths) {
            this.all=all;
            this.cell=cell;
            if (Float.isFinite(cell) && cell>0 && cells!=null && cells.length<=120_000) {
                for (int i=0; i+2<cells.length; i+=3) stage.add(new Cell(cells[i],cells[i+1],cells[i+2]));
            }
            readPatches(rows,patches);
            readPatches(fills,detached);
            patches.addAll(detached);
            if (paths != null && paths.length <= 16) for (double[] row : paths) {
                var stroke = Stroke.parse(row);
                if (stroke != null) strokes.add(stroke);
            }
        }

        private static void readPatches(double[][] rows,List<Patch> target) {
            if (rows==null || rows.length>1024) return;
            for (double[] row:rows) {
                var patch=Patch.parse(row);
                if (patch!=null) target.add(patch);
            }
        }

        boolean fromDetached(Triangle triangle) {
            if (detached.isEmpty()) return false;
            var center=triangle.center();
            for (var patch:detached) if (patch.contains(center)) return true;
            return false;
        }

        private int grid(float x) { return (int)Math.floor(x/cell); }

        boolean stageContains(Vector3f p) {
            return !stage.isEmpty() && stage.contains(new Cell(grid(p.x),grid(p.y),grid(p.z)));
        }

        boolean stageIntersects(Bounds b) {
            if (stage.isEmpty()) return false;
            int x0=grid(b.x0),x1=grid(b.x1),y0=grid(b.y0),y1=grid(b.y1),z0=grid(b.z0),z1=grid(b.z1);
            if ((long)(x1-x0+1)*(y1-y0+1)*(z1-z0+1)>64) return true;
            for (int x=x0; x<=x1; x++) for (int y=y0; y<=y1; y++) for (int z=z0; z<=z1; z++)
                if (stage.contains(new Cell(x,y,z))) return true;
            return false;
        }

        boolean mayRemove(Bounds bounds) {
            if (all || stageIntersects(bounds)) return true;
            for (var patch : patches) if (patch.bounds.intersects(bounds)) return true;
            for (var stroke : strokes) if (stroke.bounds.intersects(bounds)) return true;
            return false;
        }

        boolean containsStroke(Vector3f point) {
            for (var stroke : strokes) if (stroke.contains(point)) return true;
            return false;
        }
    }

    private record Patch(Bounds bounds, float x,float y,float z,float rx,float ry,float rz,
                         float strength,float jagged,int seed,float nx,float ny,float nz,float half) {
        static Patch parse(double[] row) {
            if (row==null || row.length!=13) return null;
            for (double x:row) if (!Double.isFinite(x) || Math.abs(x)>Integer.MAX_VALUE+1.0) return null;
            float x=(float)row[0],y=(float)row[1],z=(float)row[2];
            float rx=(float)row[3],ry=(float)row[4],rz=(float)row[5],strength=(float)row[6], jagged=(float)row[7];
            if (!(rx>0 && ry>0 && rz>0 && rx<=8 && ry<=8 && rz<=8 && strength>0 && strength<=1 && jagged>=0 && jagged<=1)) return null;
            int seed=(int)row[8];
            seed=(seed ^ seed>>>12 ^ seed>>>24)&4095;
            jagged=Math.round(jagged*4095)/4095f;
            var normal=new Vector3f((float)row[9],(float)row[10],(float)row[11]);
            float half=(float)row[12];
            if (normal.lengthSquared()<1e-8f) half=0;
            else normal.normalize();
            float extent=(float)Math.sqrt(strength+jagged*0.475f);
            var bounds=new Bounds(x-rx*extent,y-ry*extent,z-rz*extent,x+rx*extent,y+ry*extent,z+rz*extent);
            return new Patch(bounds,x,y,z,1/rx,1/ry,1/rz,strength,jagged,seed,normal.x,normal.y,normal.z,half);
        }

        boolean contains(Vector3f p) {
            float dx=p.x-x,dy=p.y-y,dz=p.z-z;
            if (half>0 && Math.abs(dx*nx+dy*ny+dz*nz)>=half) return false;
            dx*=rx; dy*=ry; dz*=rz;
            float distance=dx*dx+dy*dy+dz*dz;
            if (distance>=strength+jagged*0.475f) return false;
            // Same folded seed and noise as surface_cutout.glsl.
            if (jagged>0 && distance>=strength-jagged*0.475f) {
                float n=0.65f*noise(dx*3.2f+seed,dy*3.2f+seed,dz*3.2f+seed)
                        +0.35f*noise(dx*7.1f+seed*1.37f,dy*7.1f+seed*1.37f,dz*7.1f+seed*1.37f);
                distance+=(n-0.5f)*jagged*0.95f;
            }
            return distance<strength;
        }
    }

    /** One source-space cut stroke, sampled as xyz and unit normal xyz pairs. */
    private record Stroke(Bounds bounds, float[] points, float[] normals, float halfWidth, float halfThickness) {
        static Stroke parse(double[] row) {
            if (row == null || row.length < 14 || row.length > 386 || (row.length - 2) % 6 != 0) return null;
            for (double value : row) if (!Double.isFinite(value) || Math.abs(value) > Integer.MAX_VALUE) return null;
            float width = (float) row[0], thickness = (float) row[1];
            if (!(width > 0 && width <= 0.5f && thickness > 0 && thickness <= 2f)) return null;
            int count = (row.length - 2) / 6;
            float[] points = new float[count * 3], normals = new float[count * 3];
            float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
            float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (int i = 0; i < count; i++) {
                int source = 2 + i * 6, at = i * 3;
                points[at] = (float) row[source]; points[at + 1] = (float) row[source + 1]; points[at + 2] = (float) row[source + 2];
                normals[at] = (float) row[source + 3]; normals[at + 1] = (float) row[source + 4]; normals[at + 2] = (float) row[source + 5];
                float normal2 = normals[at] * normals[at] + normals[at + 1] * normals[at + 1] + normals[at + 2] * normals[at + 2];
                if (normal2 < 1e-8f) return null;
                float inverse = 1f / (float) Math.sqrt(normal2);
                normals[at] *= inverse; normals[at + 1] *= inverse; normals[at + 2] *= inverse;
                minX = Math.min(minX, points[at]); minY = Math.min(minY, points[at + 1]); minZ = Math.min(minZ, points[at + 2]);
                maxX = Math.max(maxX, points[at]); maxY = Math.max(maxY, points[at + 1]); maxZ = Math.max(maxZ, points[at + 2]);
            }
            float radius = width + thickness;
            return new Stroke(new Bounds(minX-radius,minY-radius,minZ-radius,maxX+radius,maxY+radius,maxZ+radius),
                    points,normals,width,thickness);
        }

        boolean contains(Vector3f point) {
            for (int i = 0; i + 1 < points.length / 3; i++) {
                int a = i * 3, b = a + 3;
                float nx = normals[a] + normals[b], ny = normals[a + 1] + normals[b + 1], nz = normals[a + 2] + normals[b + 2];
                float normal2 = nx * nx + ny * ny + nz * nz;
                if (normal2 < 1e-8f) { nx = normals[a]; ny = normals[a + 1]; nz = normals[a + 2]; }
                else { float inverse = 1f / (float) Math.sqrt(normal2); nx *= inverse; ny *= inverse; nz *= inverse; }
                float dx = points[b] - points[a], dy = points[b + 1] - points[a + 1], dz = points[b + 2] - points[a + 2];
                float length2 = dx * dx + dy * dy + dz * dz;
                float t = length2 > 1e-12f ? Math.max(0,Math.min(1,((point.x-points[a])*dx+(point.y-points[a+1])*dy+(point.z-points[a+2])*dz)/length2)) : 0;
                float rx = point.x-points[a]-dx*t, ry = point.y-points[a+1]-dy*t, rz = point.z-points[a+2]-dz*t;
                float depth = rx*nx+ry*ny+rz*nz;
                if (Math.abs(depth) >= halfThickness) continue;
                rx -= nx*depth; ry -= ny*depth; rz -= nz*depth;
                if (rx*rx+ry*ry+rz*rz < halfWidth*halfWidth) return true;
            }
            return false;
        }
    }

    static void cut(Triangle t,Mask before,Mask after,List<Triangle> output) {
        var bounds=Bounds.of(t);
        var newPatches=matching(after,bounds);
        var newStrokes=matchingStrokes(after,bounds);
        boolean newStage=after.stageIntersects(bounds);
        if (!after.all && !newStage && newPatches.isEmpty() && newStrokes.isEmpty()) return;
        var oldPatches=matching(before,bounds);
        var oldStrokes=matchingStrokes(before,bounds);
        boolean oldStage=before.stageIntersects(bounds);
        if (after.all && !before.all && !oldStage && oldPatches.isEmpty() && oldStrokes.isEmpty()) {
            add(output,t);
            return;
        }
        var delta=new Delta(before,after,oldPatches,newPatches,oldStrokes,newStrokes);
        subdivide(t,delta,output,0);
    }

    private static List<Patch> matching(Mask mask,Bounds bounds) {
        if (mask.all || mask.patches.isEmpty()) return List.of();
        var matching=new ArrayList<Patch>();
        for (Patch patch:mask.patches) if (patch.bounds.intersects(bounds)) matching.add(patch);
        return matching;
    }

    private static List<Stroke> matchingStrokes(Mask mask,Bounds bounds) {
        var matching=new ArrayList<Stroke>();
        for (var stroke:mask.strokes) if (stroke.bounds.intersects(bounds)) matching.add(stroke);
        return matching;
    }

    private record Delta(Mask before,Mask after,List<Patch> oldPatches,List<Patch> newPatches,
                         List<Stroke> oldStrokes,List<Stroke> newStrokes) {
        boolean contains(Vertex v) {
            return missing(after,newPatches,newStrokes,v.rest) && !missing(before,oldPatches,oldStrokes,v.rest);
        }
        private static boolean missing(Mask mask,List<Patch> patches,List<Stroke> strokes,Vector3f p) {
            if (mask.all || mask.stageContains(p)) return true;
            for (var stroke:strokes) if (stroke.contains(p)) return true;
            for (Patch patch:patches) if (patch.contains(p)) return true;
            return false;
        }
    }

    private static void subdivide(Triangle t,Delta delta,List<Triangle> output,int depth) {
        var a=t.a; var b=t.b; var c=t.c;
        if (depth<4 && t.spanSquared()>EDGE_RESOLUTION_SQUARED) {
            var ab=a.lerp(b,0.5f); var bc=b.lerp(c,0.5f); var ca=c.lerp(a,0.5f);
            subdivide(new Triangle(a,ab,ca),delta,output,depth+1);
            subdivide(new Triangle(ab,b,bc),delta,output,depth+1);
            subdivide(new Triangle(ca,bc,c),delta,output,depth+1);
            subdivide(new Triangle(ab,bc,ca),delta,output,depth+1);
        } else {
            var center=a.lerp(b,0.5f).lerp(c,1f/3);
            boolean ca=delta.contains(a),cb=delta.contains(b),cc=delta.contains(c),cm=delta.contains(center);
            if (ca && cb && cc && cm) add(output,t);
            else if (ca || cb || cc || cm) {
                clip(a,b,center,ca,cb,cm,delta,output);
                clip(b,c,center,cb,cc,cm,delta,output);
                clip(c,a,center,cc,ca,cm,delta,output);
            }
        }
    }

    private static void clip(Vertex a,Vertex b,Vertex c,boolean ia,boolean ib,boolean ic,Delta delta,List<Triangle> output) {
        if (!ia && !ib && !ic) return;
        if (ia && ib && ic) { add(output,new Triangle(a,b,c)); return; }
        var polygon=new ArrayList<Vertex>(4);
        edge(a,b,ia,ib,delta,polygon);
        edge(b,c,ib,ic,delta,polygon);
        edge(c,a,ic,ia,delta,polygon);
        add(output,new Triangle(polygon.get(0),polygon.get(1),polygon.get(2)));
        if (polygon.size()==4) add(output,new Triangle(polygon.get(0),polygon.get(2),polygon.get(3)));
    }

    private static void edge(Vertex a,Vertex b,boolean ia,boolean ib,Delta delta,List<Vertex> output) {
        if (ia) output.add(a);
        if (ia==ib) return;
        float low=0,high=1;
        for (int i=0; i<6; i++) {
            float mid=(low+high)*0.5f;
            if (delta.contains(a.lerp(b,mid))==ia) low=mid;
            else high=mid;
        }
        output.add(a.lerp(b,ia ? low : high));
    }

    private static void add(List<Triangle> output,Triangle t) {
        if (t.area()>1e-9f) output.add(t);
    }

    private static float fract(float x) { return x-(float)Math.floor(x); }

    private static float hash(float x,float y,float z) {
        x=fract(x*0.1031f); y=fract(y*0.1031f); z=fract(z*0.1031f);
        float dot=x*(y+33.33f)+y*(z+33.33f)+z*(x+33.33f);
        return fract((x+y+2*dot)*(z+dot));
    }

    private static float mix(float a,float b,float t) { return a+(b-a)*t; }

    static float noise(float x,float y,float z) {
        float a=(float)Math.floor(x),b=(float)Math.floor(y),c=(float)Math.floor(z);
        float u=x-a,v=y-b,w=z-c;
        u=u*u*(3-2*u); v=v*v*(3-2*v); w=w*w*(3-2*w);
        return mix(mix(mix(hash(a,b,c),hash(a+1,b,c),u),mix(hash(a,b+1,c),hash(a+1,b+1,c),u),v),
                mix(mix(hash(a,b,c+1),hash(a+1,b,c+1),u),mix(hash(a,b+1,c+1),hash(a+1,b+1,c+1),u),v),w);
    }
}
