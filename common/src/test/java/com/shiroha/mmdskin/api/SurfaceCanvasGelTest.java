package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SurfaceCanvasGelTest {
    @Test void gelSendsOneMaterialLocalFilmWithoutOpeningSavedData() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var level = mock(ServerLevel.class);
        when(level.getGameTime()).thenReturn(1234L);
        var target = mock(LivingEntity.class);
        when(target.level()).thenReturn(level);
        var updates = new ArrayList<SurfaceCanvasApi.Update>();
        SurfaceCanvasApi.bindTransport((entity, update) -> {
            assertSame(target, entity);
            updates.add(update);
        });
        try {
            assertFalse(SurfaceCanvasApi.stampGel(target, "m", "*", 0, 0, 0, 1, 0, 0, .3, 0, 1));
            assertFalse(SurfaceCanvasApi.stampGel(target, "m", "skin", 0, 0, 0, Double.NaN, 0, 0, .3, 0, 1));
            assertFalse(SurfaceCanvasApi.stampGel(target, "m", "skin", 0, 0, 0, 1, 0, 0, 0, 0, 1));
            assertTrue(SurfaceCanvasApi.stampGel(target, "m", "skin", 0, 1, 2, 3, 4, 5, .3, 0xabcdef, 42));
            assertEquals(1, updates.size());
            var update = updates.get(0);
            assertEquals(SurfaceCanvasApi.Update.STROKE, update.kind());
            assertEquals("m", update.model());
            assertEquals("skin", update.material());
            var data = update.snapshot();
            assertEquals("skin", data.getString("m"));
            assertEquals(5, data.getInt("op"));
            assertEquals(SurfaceCanvasApi.BRUSH_GEL, data.getInt("b"));
            assertEquals(1234L, data.getLong("tick"));
            assertEquals(.3, data.getDouble("r"));
            assertEquals(0xabcdef, data.getInt("rgb"));
            assertEquals(5, data.getDouble("bz"));
            assertEquals("minecraft:water", data.getString("fluid"), "fallback for older clients");
            verify(target, never()).getServer();
        } finally {
            SurfaceCanvasApi.bindTransport(null);
        }
    }
}
