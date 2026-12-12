package com.shiroha.mmdskin.render.shader;

import com.google.gson.JsonObject;
import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.scene.RenderScene;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class EyesOverHairTest {
    @Test void explicitMaterialsOnlyAndReloadResetsBothRoles() {
        var flags = ModelSidecar.parse("""
                {"materials":{"bangs":{"frontHair":true,"overHair":{"opacity":1}},
                  "3":{"overHair":{"opacity":0.42}},"eye":{"pupil":true},"hair":{"alphaHair":true}}}
                """.getBytes(StandardCharsets.UTF_8)).materials();
        ModelMaterial material = new ModelMaterial();
        material.applySidecar(flags.get("bangs"));
        assertTrue(material.frontHair);
        assertFalse(EyesOverHair.feature(material));
        material.applySidecar(flags.get("3"));
        assertFalse(material.frontHair);
        assertTrue(EyesOverHair.feature(material));
        assertEquals(.42f, material.overHairOpacity);
        for (var entry : java.util.List.of(flags.get("eye"), flags.get("hair"), ModelSidecar.Material.DEFAULT)) {
            material.applySidecar(entry);
            assertFalse(material.frontHair);
            assertFalse(EyesOverHair.feature(material));
        }
    }

    @Test void malformedValuesStayOffAndNumericOpacityIsClamped() {
        var flags = ModelSidecar.parse("""
                {"materials":{"bad":{"frontHair":"true","overHair":{"opacity":"1"}},
                  "low":{"overHair":{"opacity":-1}},"zero":{"overHair":{"opacity":0}},
                  "missing":{"overHair":{}},"invalid":{"overHair":true},
                  "infinite":{"overHair":{"opacity":1e100}},"high":{"overHair":{"opacity":2}}}}
                """.getBytes(StandardCharsets.UTF_8)).materials();
        assertFalse(flags.get("bad").frontHair());
        flags.forEach((key, value) -> {
            if (key.equals("high")) assertEquals(1f, value.overHair().opacity());
            else assertNull(value.overHair(), key);
        });
    }

    @Test void faceTransparencyRequiresFrontHairAndResetsOnReload() {
        var flags = ModelSidecar.parse("""
                {"materials":{"bangs":{"frontHair":true,"faceTransparency":0.42},
                  "other":{"faceTransparency":1},"plain":{"frontHair":true},
                  "bad":{"frontHair":true,"faceTransparency":"1"},
                  "infinite":{"frontHair":true,"faceTransparency":1e100},
                  "negative":{"frontHair":true,"faceTransparency":-1},
                  "high":{"frontHair":true,"faceTransparency":4}}}
                """.getBytes(StandardCharsets.UTF_8)).materials();
        var material = new ModelMaterial();
        material.applySidecar(flags.get("bangs"));
        assertTrue(EyesOverHair.softBangs(material));
        assertFalse(EyesOverHair.feature(material));
        assertEquals(.42f, material.faceTransparency);
        assertEquals(1f, flags.get("high").faceTransparency());
        for (String role : java.util.List.of("other", "plain", "bad", "infinite", "negative")) {
            material.applySidecar(flags.get(role));
            assertEquals(0f, material.faceTransparency, role);
            assertFalse(EyesOverHair.softBangs(material), role);
        }
        material.applySidecar(new ModelSidecar.Material(null, null, null, null, null, null, true, null));
        assertFalse(EyesOverHair.softBangs(material));
        material.applySidecar(flags.get("bangs"));
        material.applySidecar(ModelSidecar.Material.DEFAULT);
        assertFalse(EyesOverHair.softBangs(material));
    }

    @Test void respectsMaterialLimit() {
        JsonObject materials = new JsonObject();
        JsonObject root = new JsonObject();
        root.add("materials", materials);
        for (int i = 0; i <= 512; i++) {
            JsonObject entry = new JsonObject();
            entry.addProperty("frontHair", true);
            materials.add(Integer.toString(i), entry);
        }
        var flags = ModelSidecar.parse(root.toString().getBytes(StandardCharsets.UTF_8)).materials();
        assertEquals(512, flags.size());
        assertFalse(flags.containsKey("512"));
    }

    @Test void onlyNonMirroredWorldViews() {
        assertTrue(EyesOverHair.eligible(RenderScene.WORLD));
        assertFalse(EyesOverHair.eligible(RenderScene.FIRST_PERSON));
        assertFalse(EyesOverHair.eligible(RenderScene.ITEM));
        assertFalse(EyesOverHair.eligible(RenderScene.INVENTORY));
        assertFalse(EyesOverHair.eligible(new RenderScene.Builder().mirror(true).build()));
        assertFalse(EyesOverHair.eligible(null));
    }

    @Test void fadeUsesHeadRotationAndViewRayAtTheHead() {
        Matrix4f view = new Matrix4f().translation(0, -1.6f, -3).scale(.1f);
        Vector3f head = new Vector3f(0, 16, 0);
        Matrix3f rotation = new Matrix3f();
        assertEquals(1, EyesOverHair.facing(view, rotation, head));
        float side = EyesOverHair.facing(view, rotation.rotationY((float) Math.PI / 3), head);
        assertTrue(side > 0 && side < 1);
        assertEquals(0, EyesOverHair.facing(view, rotation.rotationY((float) Math.PI), head));
        assertEquals(0, EyesOverHair.facing(view, rotation.identity(), new Vector3f(200, 16, 0)));
        assertEquals(0, EyesOverHair.facing(new Matrix4f(), rotation, new Vector3f()));
    }
}
