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
}
