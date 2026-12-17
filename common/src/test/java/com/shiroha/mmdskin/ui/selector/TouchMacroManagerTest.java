package com.shiroha.mmdskin.ui.selector;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class TouchMacroManagerTest {

    @Test
    void validatesNamesPersistsMacrosAndInterpolatesFrames(@TempDir Path tempDir) throws Exception {
        TouchMacroManager.setStorageDirForTest(tempDir);
        try {
            assertTrue(TouchMacroManager.isValidName("整理裙摆_01"));
            assertTrue(TouchMacroManager.isValidName("fix-skirt"));
            assertFalse(TouchMacroManager.isValidName("../escape"));
            assertFalse(TouchMacroManager.isValidName("a/b"));
            assertFalse(TouchMacroManager.isValidName(""));

            var data = new TouchMacroManager.MacroData();
            data.name = "整理裙摆_01";
            data.kind = TouchMacroManager.Kind.GRAB;
            data.targetName = "Reimu";
            data.modelName = "reimu_v1";
            data.boneName = "スカート_0";
            data.durationMs = 1000L;
            data.grabFrames.add(new TouchMacroManager.GrabFrame(0L, 0f, 0f, 0f, 6.0f));
            data.grabFrames.add(new TouchMacroManager.GrabFrame(1000L, 2.0f, 1.0f, 4.0f, 8.0f));
            TouchMacroManager.save(data);

            assertEquals(List.of("整理裙摆_01"), TouchMacroManager.listNames());
            var loaded = TouchMacroManager.load("整理裙摆_01");
            assertNotNull(loaded);
            assertEquals("スカート_0", loaded.boneName);
            assertEquals(2, loaded.grabFrames.size());

            var midGrab = TouchMacroManager.sampleGrab(loaded.grabFrames, 500L);
            assertEquals(1.0f, midGrab.dx, 1e-5f);
            assertEquals(0.5f, midGrab.dy, 1e-5f);
            assertEquals(2.0f, midGrab.dz, 1e-5f);
            assertEquals(7.0f, midGrab.radius, 1e-5f);

            var pinchFrames = List.of(
                    new TouchMacroManager.PinchFrame(0L, 0.0f, 0.0f, 0.5f),
                    new TouchMacroManager.PinchFrame(400L, 1.0f, 1.0f, 1.5f));
            var midPinch = TouchMacroManager.samplePinch(pinchFrames, 200L);
            assertEquals(0.5f, midPinch.squeeze, 1e-5f);
            assertEquals(0.5f, midPinch.twist, 1e-5f);
            assertEquals(1.0f, midPinch.maxSpan, 1e-5f);

            // Concurrent multi-macro playback on the same entity via public TouchMacroApi
            var data2 = new TouchMacroManager.MacroData();
            data2.name = "fix-right-skirt";
            data2.kind = TouchMacroManager.Kind.GRAB;
            data2.boneName = "スカート_1";
            data2.durationMs = 800L;
            data2.grabFrames.add(new TouchMacroManager.GrabFrame(0L, 0f, 0f, 0f, 6.0f));
            TouchMacroManager.save(data2);

            var targetId = java.util.UUID.randomUUID();
            assertTrue(com.shiroha.mmdskin.api.TouchMacroApi.play("整理裙摆_01", targetId, true));
            assertTrue(com.shiroha.mmdskin.api.TouchMacroApi.play("fix-right-skirt", targetId, true));
            assertTrue(com.shiroha.mmdskin.api.TouchMacroApi.isPlaying("整理裙摆_01", targetId));
            assertTrue(com.shiroha.mmdskin.api.TouchMacroApi.isPlaying("fix-right-skirt", targetId));

            // Stopping one macro leaves the concurrent macro on the same entity running
            assertTrue(com.shiroha.mmdskin.api.TouchMacroApi.stop("整理裙摆_01", targetId));
            assertFalse(com.shiroha.mmdskin.api.TouchMacroApi.isPlaying("整理裙摆_01", targetId));
            assertTrue(com.shiroha.mmdskin.api.TouchMacroApi.isPlaying("fix-right-skirt", targetId));
            assertEquals(1, com.shiroha.mmdskin.api.TouchMacroApi.stopTarget(targetId));
            assertFalse(com.shiroha.mmdskin.api.TouchMacroApi.isPlaying(null, targetId));

            TouchMacroManager.delete("整理裙摆_01");
            TouchMacroManager.delete("fix-right-skirt");
            assertTrue(TouchMacroManager.listNames().isEmpty());
        } finally {
            TouchMacroManager.setStorageDirForTest(null);
            TouchMacroManager.stopAll();
        }
    }
}
