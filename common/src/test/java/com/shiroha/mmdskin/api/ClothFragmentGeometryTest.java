package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClothFragmentGeometryTest {
    private static final ClothFragmentGeometry.Mask INTACT = new ClothFragmentGeometry.Mask(false,0,null,null);
    private static final ClothFragmentGeometry.Mask GONE = new ClothFragmentGeometry.Mask(true,0,null,null);

    private static ClothFragmentGeometry.Vertex vertex(float x,float y,float z) {
        return new ClothFragmentGeometry.Vertex(new Vector3f(x,y,z),new Vector3f(x*2,y*2,z),x/2+0.5f,y/2+0.5f);
    }

    private static List<ClothFragmentGeometry.Triangle> cut(float z,ClothFragmentGeometry.Mask before,ClothFragmentGeometry.Mask after) {
        var a=vertex(-1,-1,z); var b=vertex(1,-1,z); var c=vertex(1,1,z); var d=vertex(-1,1,z);
        var output=new ArrayList<ClothFragmentGeometry.Triangle>();
        ClothFragmentGeometry.cut(new ClothFragmentGeometry.Triangle(a,b,c),before,after,output);
        ClothFragmentGeometry.cut(new ClothFragmentGeometry.Triangle(a,c,d),before,after,output);
        return output;
    }

    private static ClothFragmentGeometry.Mask circle(double radius) {
        return new ClothFragmentGeometry.Mask(false,0,null,new double[][]{{0,0,0,radius,radius,1,1,0,0,0,0,1,0.09}});
    }

    @Test void holeCutsAMultiTriangleShapeWithOriginalTextureCoordinates() {
        var cut=cut(0,INTACT,circle(0.5));
        assertTrue(cut.size()>8);
        assertEquals(Math.PI*0.25,cut.stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum(),0.01);
        for (var triangle:cut) for (var v:List.of(triangle.a(),triangle.b(),triangle.c())) {
            assertEquals(v.rest().x/2+0.5,v.u(),1e-5);
            assertEquals(v.rest().y/2+0.5,v.v(),1e-5);
            assertEquals(v.rest().x*2,v.posed().x,1e-5);
        }
        assertTrue(cut(0.2f,INTACT,circle(0.5)).isEmpty());
    }

    @Test void expansionAndBurstExcludePreviouslyMissingCloth() {
        var before=circle(0.5);
        var expanded=cut(0,before,circle(0.7));
        var burst=cut(0,before,GONE);
        assertEquals(Math.PI*(0.49-0.25),expanded.stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum(),0.014);
        assertEquals(4-Math.PI*0.25,burst.stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum(),0.01);
    }

    @Test void stageCellsParticipateInBothSidesOfTheDifference() {
        var stage=new ClothFragmentGeometry.Mask(false,1,new int[]{0,0,0},null);
        assertEquals(1,cut(0,INTACT,stage).stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum(),0.015);
        assertEquals(3,cut(0,stage,GONE).stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum(),0.015);
    }

    @Test void disconnectedCoverageAddsASeparatePieceAndReducesTheLaterBurst() {
        double[] fill={0.3,0,0,0.55,0.85,1,1,0,0,0,0,1,0.09};
        var detached=new ClothFragmentGeometry.Mask(false,0,null,null,new double[][]{fill});
        var slice=cut(0,INTACT,detached);
        assertTrue(slice.stream().anyMatch(detached::fromDetached));
        var burst=cut(0,detached,GONE);
        assertTrue(burst.stream().noneMatch(detached::fromDetached));
        double remaining=burst.stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum();
        assertEquals(4-slice.stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum(),remaining,0.02);
        assertTrue(ClothFragmentApi.capFragments(remaining,true,32)<ClothFragmentApi.capFragments(4,true,32));
    }

    @Test void aContinuousPathProducesFragmentGeometryWhereItsStrokeWasCut() {
        double[] stroke = {0.08,0.2,
                -1,0,0, 0,0,1,
                 1,0,0, 0,0,1};
        var cutMask = new ClothFragmentGeometry.Mask(false,0,null,null,null,new double[][]{stroke});
        var triangles = cut(0,INTACT,cutMask);
        assertTrue(!triangles.isEmpty(), "the cutter removes a narrow but continuous strip");
        assertTrue(triangles.stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum() < 4);
    }

    @Test void slopedHairlineIsContinuousAcrossDepthOffsets() {
        double[][] path = {{0.003,0.18, 0,0,0, 0,0,1, 1,0,0.25, 0,0,1}};
        var mask = new ClothFragmentGeometry.Mask(false,0,null,null,null,path);
        assertTrue(mask.containsStroke(new Vector3f(.5f,0,.25f)));
        assertFalse(mask.containsStroke(new Vector3f(.5f,.004f,.25f)));
        assertFalse(mask.containsStroke(new Vector3f(.5f,0,.35f)));
    }

    @Test void scissorsEmitOnlyNewlyDetachedComponents() {
        double[][] stroke = {{0.024,0.18, -1,0,0, 0,0,1, 1,0,0, 0,0,1}};
        var before = new ClothFragmentGeometry.Mask(false,0,null,null);
        var after = new ClothFragmentGeometry.Mask(false,0,null,null,null,stroke);
        assertFalse(ClothFragmentApi.prepareScissors(before,after));
        var patch = new SurfaceCutoutApi.Patch("m","island",java.util.Set.of("cloth"),
                0,-0.4f,0,0.6f,0.45f,0.2f,1,0,0,0,1);
        after.addIslands(List.of(patch), "m", "cloth");
        assertTrue(ClothFragmentApi.prepareScissors(before,after));
        var pieces = ClothFragmentGeometry.components(cut(0,before,after));
        assertEquals(1,pieces.size());
        assertTrue(pieces.get(0).stream().mapToDouble(ClothFragmentGeometry.Triangle::area).sum() > 0.7);
        assertTrue(pieces.get(0).stream().noneMatch(t -> before.containsStroke(t.center())));
        assertTrue(cut(0.4f,before,after).isEmpty());
        before.addIslands(List.of(patch), "m", "cloth");
        assertFalse(ClothFragmentApi.prepareScissors(before,after));
        assertTrue(cut(0,before,after).isEmpty());
    }

    @Test void lateKnockbackRedirectsFlightWithoutChangingBirthOrJumping() {
        Vec3 initial = new Vec3(0,0,-1), observed = new Vec3(1,0,0);
        Vec3 velocity = initial.scale(0.15).add(0,0.06,0);
        assertEquals(Vec3.ZERO,ClothFragmentApi.flightDisplacement(velocity,initial,0.15,0,observed,2));
        Vec3 before = ClothFragmentApi.flightDisplacement(velocity,initial,0.15,2,null,0);
        assertEquals(before,ClothFragmentApi.flightDisplacement(velocity,initial,0.15,2,observed,2));
        Vec3 after = ClothFragmentApi.flightDisplacement(velocity,initial,0.15,4,observed,2);
        assertTrue(after.x > before.x);
        assertEquals(before.z,after.z,1e-8);
    }
}
