package com.shiroha.mmdskin.surface;

import com.shiroha.mmdskin.api.SurfaceCanvasApi;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceChannelsTest {
    @Test void presetsKeepTheOldBitsComponentsAndGroups() {
        assertEquals(SurfaceCanvasApi.CHANNEL_DIRT, SurfaceChannels.byId("legacy.dirt").bit());
        assertEquals(SurfaceCanvasApi.CHANNEL_BLOOD, SurfaceChannels.byId("legacy.blood").bit());
        assertEquals(SurfaceCanvasApi.CHANNEL_HEAT, SurfaceChannels.byId("legacy.heat").bit());
        assertEquals(SurfaceCanvasApi.CHANNEL_SOOT, SurfaceChannels.byId("legacy.soot").bit());
        assertEquals(SurfaceCanvasApi.CHANNEL_PAINT, SurfaceChannels.byId("legacy.paint").bit());
        assertEquals(15, SurfaceChannels.bits(SurfaceChannels.Group.MASK));
        assertEquals(1 | 2 | 8, SurfaceChannels.persistentBits(SurfaceChannels.Group.MASK), "heat decays and is not persistent");
        assertEquals(16, SurfaceChannels.bits(SurfaceChannels.Group.PAINT));
        assertArrayEquals(new boolean[]{true, false, true, false}, SurfaceChannels.components(1 | 4));
        assertEquals(SurfaceChannels.Group.PAINT, SurfaceChannels.groupOf(16));
        assertEquals(SurfaceChannels.Group.MASK, SurfaceChannels.groupOf(2));
        assertEquals(SurfaceChannels.Group.MASK, SurfaceChannels.groupOf(1 | 16), "mixed bits stamp the mask group, as before");
        assertEquals(java.util.List.of("legacy.dirt", "legacy.heat", "legacy.soot", "legacy.blood"),
                SurfaceChannels.maskSlots().stream().map(SurfaceChannels.Channel::id).toList(), "0.9.50 application order");
        for (int style = 1; style <= SurfaceChannels.DECAL_STYLES; style++) assertNotNull(SurfaceChannels.style(style));
    }

    @Test void lookUniformsPackFourVec4PerSlot() {
        float[] looks = SurfaceChannels.lookUniforms();
        assertEquals(4 * 16, looks.length);
        // Slot 3 is blood: contour mode on component 1, threshold 0.22.
        assertEquals(SurfaceChannels.LOOK_CONTOUR, looks[48]);
        assertEquals(1, looks[49]);
        assertEquals(.22f, looks[61]);
        assertEquals(5 * 3 * 4, SurfaceChannels.decalPalette().length);
        assertEquals(.62f, SurfaceChannels.decalPalette()[0]);
    }

    @Test void registrationRejectsCollisionsAndBumpsTheRevision() {
        var look = new SurfaceChannels.Look(SurfaceChannels.LOOK_MIX, .5f, false, new float[]{1, 0, 0}, null, 0, 0, 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> SurfaceChannels.register(
                new SurfaceChannels.Channel("x.bit", 2, SurfaceChannels.Group.PAINT, -1, true, look)), "bit 2 is blood");
        assertThrows(IllegalArgumentException.class, () -> SurfaceChannels.register(
                new SurfaceChannels.Channel("x.full", 32, SurfaceChannels.Group.MASK, 0, true, look)), "component 0 is dirt");
        assertThrows(IllegalArgumentException.class, () -> SurfaceChannels.register(
                new SurfaceChannels.Channel("x.two", 96, SurfaceChannels.Group.PAINT, -1, true, look)));
        int before = SurfaceChannels.revision();
        var soot = SurfaceChannels.byId("legacy.soot");
        SurfaceChannels.register(soot);
        assertTrue(SurfaceChannels.revision() > before);
        assertEquals(soot, SurfaceChannels.byId("legacy.soot"));
        assertEquals(6, SurfaceChannels.channels().size());
    }
}
