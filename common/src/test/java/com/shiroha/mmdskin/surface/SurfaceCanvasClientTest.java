package com.shiroha.mmdskin.surface;

import static org.junit.jupiter.api.Assertions.*;
import com.shiroha.mmdskin.api.SurfaceCanvasApi;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasStamper;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SurfaceCanvasClientTest {
    private final UUID entity = UUID.randomUUID();
    @AfterEach void cleanup() { SurfaceCanvasClient.clear(); }

    @Test void tracksIncrementalStrokeDecalHeatAndRamAcrossDispose() {
        CompoundTag full = new CompoundTag(); ListTag strokes = new ListTag(); strokes.add(stroke("coat")); full.put("strokes", strokes);
        SurfaceCanvasClient.receiveFullSync(entity,"m",full);
        SurfaceCanvasClient.receiveStroke(entity,"m",stroke("coat"));
        assertEquals(1, SurfaceCanvasClient.state(entity,"m","coat").queuedStrokes());
        ListTag decals = new ListTag(); decals.add(new CompoundTag()); SurfaceCanvasClient.receiveSetDecals(entity,"m",decals);
        assertTrue(SurfaceCanvasClient.state(entity,"m","coat").decalsDirty());
        SurfaceCanvasClient.receiveHeat(entity,"m","coat",0,0,0,1,1);
        assertTrue(SurfaceCanvasClient.state(entity,"m","coat").heatActive());
        SurfaceCanvasClient.disposeTextures();
        assertTrue(SurfaceCanvasClient.hasCanvas(entity,"m"));
        assertTrue(SurfaceCanvasClient.state(entity,"m","coat").fullRebuild());
    }

    /** Placed scene models (e.g. a 夜雀堂 PMX scene) draw with a null entity and must not NPE. */
    @Test void sceneDrawsWithoutEntityHaveNoCanvas() {
        assertNull(SurfaceCanvasClient.owner(null));
        assertFalse(SurfaceCanvasClient.hasCanvas(null, "scene"));
        CompoundTag full = new CompoundTag(); ListTag strokes = new ListTag(); strokes.add(stroke("wall")); full.put("strokes", strokes);
        SurfaceCanvasClient.receiveFullSync(entity,"scene",full);
        assertFalse(SurfaceCanvasClient.hasCanvas(null, "scene"));
    }

    @Test void wildcardHeightBandsSkipFacialFeatureMaterials() {
        ModelMaterial face = new ModelMaterial(); face.name = "eyes";
        ModelMaterial body = new ModelMaterial(); body.name = "body";
        assertFalse(SurfaceCanvasStamper.includesMaterial("*",face,true));
        assertTrue(SurfaceCanvasStamper.includesMaterial("*",body,true));
        assertTrue(SurfaceCanvasStamper.includesMaterial("eyes",face,true));
    }

    /** surface_canvas.glsl draws decal layers only under flag 4; wounds were invisible while decals set flag 2. */
    @Test void woundDecalsUseTheShaderDecalFlag() throws Exception {
        CompoundTag full = new CompoundTag(); ListTag decals = new ListTag();
        CompoundTag cut = Decal.mark("skin", 1, 0, 0, 0, .2, .2, .2, 0x880000, 1, 0, 1).toTag(); decals.add(cut);
        full.put("decals", decals);
        SurfaceCanvasClient.receiveFullSync(entity, "m", full);
        assertEquals(4, SurfaceCanvasClient.flags(entity, "m", "skin"));
        String shader = new String(SurfaceCanvasClientTest.class.getResourceAsStream("/assets/mmdskin/shader/surface_canvas.glsl").readAllBytes());
        assertTrue(shader.contains("(mmdSurfaceCanvasFlags & 4) != 0"), "the shader still gates decals on flag 4");
    }

    @Test void wetFilmIsMaterialLocalAndStaysOutOfThePersistentSnapshot() {
        CompoundTag wet = stroke("coat");
        wet.putInt("op", 5);
        SurfaceCanvasClient.receiveStroke(entity, "m", wet);
        assertTrue(SurfaceCanvasClient.hasCanvas(entity, "m"));
        assertEquals(8, SurfaceCanvasClient.flags(entity, "m", "coat"));
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "skin"));
        SurfaceCanvasClient.receiveFullSync(entity, "m", new CompoundTag());
        assertFalse(SurfaceCanvasClient.hasCanvas(entity, "m"));
    }

    /** Flags are cached per snapshot; every snapshot change must refresh them. */
    @Test void cachedMaterialFlagsFollowStrokesDecalsAndClears() {
        CompoundTag full = new CompoundTag(); ListTag strokes = new ListTag();
        for (int i = 0; i < 1500; i++) strokes.add(stroke("coat"));
        full.put("strokes", strokes);
        SurfaceCanvasClient.receiveFullSync(entity, "m", full);
        assertEquals(1, SurfaceCanvasClient.flags(entity, "m", "coat"));
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "skin"));
        assertEquals(1, SurfaceCanvasClient.flags(entity, "m", "*"));
        CompoundTag paint = stroke("skin"); paint.putInt("c", 16);
        SurfaceCanvasClient.receiveStroke(entity, "m", paint);
        assertEquals(2, SurfaceCanvasClient.flags(entity, "m", "skin"));
        assertEquals(3, SurfaceCanvasClient.flags(entity, "m", "*"));
        SurfaceCanvasClient.receiveStroke(entity, "m", stroke("*"));
        assertEquals(3, SurfaceCanvasClient.flags(entity, "m", "skin"));
        assertEquals(1, SurfaceCanvasClient.flags(entity, "m", "hair"));
        ListTag decals = new ListTag(); CompoundTag decal = Decal.mark("hair", 2, 0, 0, 0, .2, .2, .2, 0x553366, 1, 0, 1).toTag(); decals.add(decal);
        SurfaceCanvasClient.receiveSetDecals(entity, "m", decals);
        assertEquals(1 | 4, SurfaceCanvasClient.flags(entity, "m", "hair"), "a wound decal sets the decal layer flag");
        assertEquals(3, SurfaceCanvasClient.flags(entity, "m", "skin"), "and never the paint flag of another material");
        SurfaceCanvasClient.receiveClear(entity, "m", 1 | 2 | 8 | 16 | 32);
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "coat"));
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "hair"));
        assertFalse(SurfaceCanvasClient.hasCanvas(entity, "m"));
        long start = System.nanoTime();
        SurfaceCanvasClient.receiveFullSync(entity, "m", full);
        for (int i = 0; i < 20000; i++) SurfaceCanvasClient.flags(entity, "m", "coat");
        assertTrue(System.nanoTime() - start < 500_000_000L, "per-draw flag lookups must not rescan 1500 strokes");
    }

    /** Whole-body dirt used to give every material, eyes included, its own 8 MiB canvas. */
    @Test void wholeBodyDirtSkipsFacialMaterialsUntilTheyHaveTheirOwnMarks() {
        ModelMaterial eyes = new ModelMaterial(); eyes.name = "eyes";
        ModelMaterial body = new ModelMaterial(); body.name = "body";
        CompoundTag full = new CompoundTag(); ListTag bands = new ListTag();
        bands.add(net.minecraft.nbt.FloatTag.valueOf(.4f)); full.put("bands", bands);
        SurfaceCanvasClient.receiveFullSync(entity, "m", full);
        SurfaceCanvasClient.useMaterials("m", new ModelMaterial[]{eyes, body});
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "eyes"));
        assertEquals(1, SurfaceCanvasClient.flags(entity, "m", "body"));
        assertTrue(SurfaceCanvasClient.hasCanvas(entity, "m"));
        SurfaceCanvasClient.receiveStroke(entity, "m", stroke("eyes"));
        assertEquals(1, SurfaceCanvasClient.flags(entity, "m", "eyes"), "a mark on the eyes themselves still draws");

        UUID other = UUID.randomUUID();
        SurfaceCanvasClient.receiveFullSync(other, "m", full);
        assertEquals(0, SurfaceCanvasClient.flags(other, "m", "eyes"));
        CompoundTag blood = stroke("*"); blood.putInt("c", 2);
        SurfaceCanvasClient.receiveStroke(other, "m", blood);
        assertEquals(1, SurfaceCanvasClient.flags(other, "m", "eyes"), "wildcard content other than dirt still reaches facial materials");
    }

    /** Groups: mask, paint, wet film. Decals take no layers (the material shaders draw them). */
    @Test void layersFollowContentGroupsAndTheMirrorLayout() {
        assertEquals(0, SurfaceCanvasClient.layersFor(4), "decals alone need no canvas");
        assertEquals(2, SurfaceCanvasClient.layersFor(1));
        assertEquals(2, SurfaceCanvasClient.layersFor(1 | 4));
        for (int flags : new int[]{2, 3, 8, 9, 15}) assertEquals(6, SurfaceCanvasClient.layersFor(flags), "flags " + flags);
        assertEquals(1, SurfaceCanvasClient.layersFor(1, false), "one layer per group without shared mirrored UVs");
        assertEquals(3, SurfaceCanvasClient.layersFor(15, false));
    }

    /** Only materials whose UV regions both body halves share keep a layer per half. */
    @Test void mirroredUvMaterialsAreDetectedFromRestAndUv() {
        // Two quads per material: left (x = -1) and right (x = +1) halves. "sleeve" maps both to the same UVs,
        // "coat" gives each half its own UV region.
        float[] rest = new float[16 * 3];
        float[] uv = new float[16 * 2];
        float[][] quad = {{0, 0}, {.4f, 0}, {.4f, .4f}, {0, .4f}};
        int v = 0;
        for (int m = 0; m < 2; m++) for (int side = 0; side < 2; side++) for (float[] corner : quad) {
            rest[v * 3] = side == 0 ? -1 : 1; rest[v * 3 + 1] = corner[1] * 5; rest[v * 3 + 2] = corner[0] * 5;
            float shift = m == 1 && side == 1 ? .5f : 0;
            uv[v * 2] = corner[0] + shift; uv[v * 2 + 1] = corner[1] + shift;
            v++;
        }
        int[] indices = new int[24];
        for (int q = 0; q < 4; q++) {
            int b = q * 4, i = q * 6;
            indices[i] = b; indices[i + 1] = b + 1; indices[i + 2] = b + 2; indices[i + 3] = b; indices[i + 4] = b + 2; indices[i + 5] = b + 3;
        }
        ModelMaterial sleeve = new ModelMaterial(); sleeve.name = "sleeve";
        ModelMaterial coat = new ModelMaterial(); coat.name = "coat";
        var spans = java.util.List.of(new com.shiroha.mmdskin.render.material.SubMeshSpan(0, 0, 12),
                new com.shiroha.mmdskin.render.material.SubMeshSpan(1, 12, 12));
        var shared = SurfaceCanvasClient.sharedUvMaterials(rest, uv, indices, spans, new ModelMaterial[]{sleeve, coat});
        assertEquals(java.util.Set.of("sleeve"), shared);
    }

    @Test void onlyWholeBodyDirtGetsTheSmallCanvas() {
        assertEquals(256, SurfaceCanvasClient.sizeFor(1, true, false));
        assertEquals(512, SurfaceCanvasClient.sizeFor(1, true, true), "own blood or dirt strokes keep full detail");
        assertEquals(512, SurfaceCanvasClient.sizeFor(1, false, false), "wildcard blood or soot keeps full detail");
        assertEquals(512, SurfaceCanvasClient.sizeFor(3, true, false));
    }

    @Test void wholeBodyDirtSkipsHair() {
        ModelMaterial hair = new ModelMaterial(); hair.name = "前髪1"; hair.hasAlpha = true;
        ModelMaterial body = new ModelMaterial(); body.name = "body";
        CompoundTag full = new CompoundTag(); ListTag bands = new ListTag();
        bands.add(net.minecraft.nbt.FloatTag.valueOf(.4f)); full.put("bands", bands);
        SurfaceCanvasClient.receiveFullSync(entity, "h", full);
        SurfaceCanvasClient.useMaterials("h", new ModelMaterial[]{hair, body});
        assertEquals(0, SurfaceCanvasClient.flags(entity, "h", "前髪1"));
        assertEquals(1, SurfaceCanvasClient.flags(entity, "h", "body"));
        assertFalse(SurfaceCanvasStamper.includesMaterial("*", hair, true), "bands never stamp hair either");
    }

    /** An erase over mask and paint channels stamps the paint layers, so the canvas must hold them. */
    @Test void eraseAcrossMaskAndPaintSetsBothFlags() {
        CompoundTag erase = stroke("coat"); erase.putInt("c", 1 | 2 | 16); erase.putInt("op", 4);
        SurfaceCanvasClient.receiveStroke(entity, "m", erase);
        assertEquals(3, SurfaceCanvasClient.flags(entity, "m", "coat"));
        assertEquals(6, SurfaceCanvasClient.layersFor(SurfaceCanvasClient.flags(entity, "m", "coat")));
    }

    @Test void statsCountNoTexturesBeforeAnyDraw() {
        SurfaceCanvasClient.receiveStroke(entity, "m", stroke("coat"));
        assertEquals(new SurfaceCanvasClient.CanvasStats(0, 0), SurfaceCanvasClient.stats());
    }

    @Test void gelIsTransientAndOnlyAddsLayersOnTheStampedMaterial() {
        CompoundTag film = stroke("skin");
        film.putInt("op", 5);
        film.putInt("c", SurfaceCanvasApi.CHANNEL_PAINT);
        film.putInt("b", SurfaceCanvasApi.BRUSH_GEL);
        SurfaceCanvasClient.receiveStroke(entity, "m", film);
        assertTrue(SurfaceCanvasClient.hasCanvas(entity, "m"));
        assertEquals(32, SurfaceCanvasClient.flags(entity, "m", "skin"));
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "coat"));
        assertEquals(0, SurfaceCanvasClient.flags(entity, "other", "skin"));
        assertEquals(8, SurfaceCanvasClient.layersFor(32));
        assertEquals(4, SurfaceCanvasClient.layersFor(32 | 8, false));
        assertEquals(0, SurfaceCanvasClient.state(entity, "m", "skin").queuedStrokes(), "not saved paint");
        film.putInt("b", 5);
        SurfaceCanvasClient.receiveStroke(entity, "m", film);
        assertEquals(32 | 8, SurfaceCanvasClient.flags(entity, "m", "skin"));
        SurfaceCanvasClient.receiveFullSync(entity, "m", new CompoundTag());
        assertFalse(SurfaceCanvasClient.hasCanvas(entity, "m"));
    }

    private static CompoundTag stroke(String material) {
        CompoundTag stroke = new CompoundTag(); stroke.putString("m",material); stroke.putInt("c",2);
        stroke.putDouble("r",.2); stroke.putDouble("s",1); return stroke;
    }
    /** 0.9.55: client-local preview decals draw after the synced ones and need no snapshot. */
    @Test void previewDecalsJoinTheSyncedOnesAndClear() {
        UUID entity = UUID.randomUUID();
        var band = new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, .5, 0, 3, null,
                new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1, 0, 0, 1}, .2, null, null, 0);
        assertFalse(SurfaceCanvasClient.hasCanvas(entity, "m"));
        SurfaceCanvasClient.setPreview(entity, "m", java.util.List.of(band));
        assertTrue(SurfaceCanvasClient.hasCanvas(entity, "m"), "a preview alone is drawn");
        assertEquals(4, SurfaceCanvasClient.flags(entity, "m", "skin") & 4);
        assertEquals(0, SurfaceCanvasClient.flags(entity, "m", "coat") & 4, "only on its own material");
        var first = SurfaceCanvasClient.decals(entity, "m", "skin");
        assertEquals(java.util.List.of(band), first.all());
        assertSame(first, SurfaceCanvasClient.decals(entity, "m", "skin"), "stable while nothing changes");
        ListTag synced = new ListTag(); synced.add(Decal.mark("skin", 1, 0, 1, 0, .2, .2, .2, 0x880000, 1, 0, 1).toTag());
        SurfaceCanvasClient.receiveSetDecals(entity, "m", synced);
        var both = SurfaceCanvasClient.decals(entity, "m", "skin").all();
        assertEquals(2, both.size());
        assertEquals(band, both.get(1), "the preview draws on top");
        SurfaceCanvasClient.setPreview(entity, "m", null);
        assertEquals(1, SurfaceCanvasClient.decals(entity, "m", "skin").all().size());
        SurfaceCanvasClient.remove(entity);
    }
}
