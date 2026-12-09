package com.shiroha.mmdskin.api;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceWeatherMaskTest {
    private final SurfaceWeatherMaskApi.Surface skin = new SurfaceWeatherMaskApi.Surface("model");
    private long now = 1_000_000_000L;

    private void weather(boolean wet, boolean snowy, float rain, float snow) {
        skin.update(now,wet,snowy,rain,snow);
        now += 1_000_000_000L;
    }

    private void stroke(String key, double from, double to) {
        assertTrue(skin.append(9,key,new Vec3(from,0,0),new Vec3(to,0,0),
                .3f,1,.1f,1,.5f,4));
    }

    @Test void oneStraightStrokeUsesOneSegmentAndTurningLeavesOnlyOneWetTip() {
        weather(true,false,1,0);
        stroke("gesture",0,.1);
        stroke("gesture",.1,.2);
        assertEquals(1,skin.segments().size());
        stroke("gesture",.2,0);
        assertEquals(2,skin.segments().size());
        assertEquals(0,skin.segments().get(0).tipRidge());
        assertEquals(.5f,skin.segments().get(1).tipRidge());
        stroke("other",4,4.2);
        assertEquals(3,skin.segments().size());
    }

    @Test void firstFrameBackDoesNotApplyNewRainToTheEntireUnseenInterval() {
        weather(true,false,0,0);
        stroke("gesture",0,.2);
        now += 5_000_000_000L;
        weather(true,false,1,0);
        assertEquals(.95f,skin.rainStrength(skin.segments().get(0)),1e-5f);
    }

    @Test void aBusyMaterialCannotEvictAnotherMaterial() {
        weather(true,false,1,0);
        stroke("first",0,.2);
        for (int i=0; i<SurfaceWeatherMaskApi.LIMIT+1; i++) {
            skin.append(10,"other"+i,new Vec3(0,0,0),new Vec3(.2,0,0),.3f,1,1,1,0,4);
        }
        assertEquals(1,skin.segments().stream().filter(s -> s.material == 9).count());
        assertEquals(SurfaceWeatherMaskApi.LIMIT,skin.segments().stream().filter(s -> s.material == 10).count());
    }

    @Test void refillOnlyUsesNewPrecipitationAndClearedRainCannotMaskFutureSnow() {
        weather(true,false,1,0);
        stroke("finger",1,2);
        var segment = skin.segments().get(0);
        for (int i=0; i<8; i++) weather(true,false,0,0);
        assertEquals(1,skin.rainStrength(segment));
        weather(true,false,1,0);
        assertEquals(.75f,skin.rainStrength(segment));
        weather(false,true,0,1);
        assertTrue(skin.segments().isEmpty());
        stroke("snow",1,2);
        segment = skin.segments().get(0);
        assertEquals(0,skin.rainStrength(segment));
        weather(false,true,0,1);
        assertEquals(.75f,skin.snowStrength(segment));
        weather(true,false,1,0);
        assertTrue(skin.segments().isEmpty());
    }

    @Test void dousedWaterHoldsDriesAndIsSoakedUpByAWipe() {
        var water = new SurfaceWeatherMaskApi.Water("model");
        long t0 = 5_000_000_000L, second = 1_000_000_000L;
        assertTrue(water.add(3, "pour", new Vec3(0,0,0), new Vec3(.2,0,0), .4f, 1, t0));
        assertTrue(water.add(3, "pour", new Vec3(.2,0,0), new Vec3(.5,0,0), .4f, 1, t0));
        assertEquals(1, water.puddles().size(), "one straight pour extends one capsule");
        assertTrue(water.wet(t0 + 10 * second));
        assertEquals(1, water.amount(water.puddles().get(0)), 1e-6);
        long half = t0 + (long) ((SurfaceWeatherMaskApi.WATER_HOLD_SECONDS + SurfaceWeatherMaskApi.WATER_DRY_SECONDS / 2) * second);
        assertTrue(water.wet(half));
        assertEquals(.5f, water.amount(water.puddles().get(0)), 1e-3);
        assertFalse(water.absorb(4, new Vec3(0,0,0), new Vec3(.5,0,0), .4f, 1, half), "another material is untouched");
        assertTrue(water.absorb(3, new Vec3(.1,.3,0), new Vec3(.3,.3,0), .3f, .4f, half));
        assertEquals(.3f, water.amount(water.puddles().get(0)), 1e-3);
        long dry = t0 + (long) ((SurfaceWeatherMaskApi.WATER_HOLD_SECONDS + SurfaceWeatherMaskApi.WATER_DRY_SECONDS) * second)
                + 60 * second;
        assertFalse(water.wet(dry));
        assertTrue(water.puddles().isEmpty());
    }

    @Test void dousingIsBoundedPerMaterialAndEvictsTheDriest() {
        var water = new SurfaceWeatherMaskApi.Water("model");
        for (int i = 0; i < SurfaceWeatherMaskApi.WATER_LIMIT + 4; i++)
            water.add(1, "k" + i, new Vec3(i * 3,0,0), new Vec3(i * 3,0,0), .3f, .1f + i * .01f, 1_000L);
        water.add(2, "other", new Vec3(0,0,0), new Vec3(0,0,0), .3f, .5f, 1_000L);
        assertEquals(SurfaceWeatherMaskApi.WATER_LIMIT, water.puddles().stream().filter(p -> p.material == 1).count());
        assertEquals(1, water.puddles().stream().filter(p -> p.material == 2).count());
    }

    @Test void anAgedCapsuleDriesOnTheServerSchedule() {
        var water = new SurfaceWeatherMaskApi.Water("model");
        long now = 100_000_000_000L, second = 1_000_000_000L;
        float age = SurfaceWeatherMaskApi.WATER_HOLD_SECONDS + SurfaceWeatherMaskApi.WATER_DRY_SECONDS / 4;
        water.put(2, "server/1", new Vec3(0,0,0), new Vec3(.3,0,0), .4f, .8f, now - (long) (age * second), now);
        assertTrue(water.wet(now));
        assertEquals(.6f, water.amount(water.puddles().get(0)), 1e-3);
        water.put(2, "server/2", new Vec3(0,0,0), new Vec3(.3,0,0), .4f, .8f, now, now);
        assertEquals(2, water.puddles().size(), "snapshot capsules never merge into each other");
    }
}
