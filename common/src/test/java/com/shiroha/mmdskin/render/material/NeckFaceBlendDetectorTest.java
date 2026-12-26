package com.shiroha.mmdskin.render.material;

import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class NeckFaceBlendDetectorTest {
    @Test
    void numberedFaceNamesRespectFeatureTokensAndExplicitOverrides() {
        ModelMaterial skin = new ModelMaterial();
        skin.name = "rig_m_FACE_00";
        assertEquals(1, skin.faceShading());
        skin.setFaceEllipsoid(1, 2, 3, 1, 1, 1);
        skin.setFaceBlendRange(8, 10);
        skin.setFaceColorMatch(.5f, .5f, .5f);
        skin.faceShadowOverlay = true;
        skin.applySidecar(new ModelSidecar.Material(false, null, null, null, null, null));
        assertEquals(0, skin.faceShading());
        assertFalse(skin.hasFaceEllipsoid());
        assertFalse(skin.isFaceShadowOverlay());
        assertEquals(skin.faceBlendLowerY(), skin.faceBlendUpperY());
        assertEquals(1f, skin.faceColorMatchR());
        skin.applySidecar(ModelSidecar.Material.DEFAULT);
        assertEquals(1, skin.faceShading());
        for (String name : new String[]{"rig_face_00_mask", "surface_12", "rig_face_shadow", "rig_interface_0"}) {
            ModelMaterial other = new ModelMaterial();
            other.name = name;
            assertEquals(0, other.faceShading(), name);
        }
        ModelMaterial eye = new ModelMaterial();
        eye.name = "eye_face_01";
        assertEquals(2, eye.faceShading());
    }

    @Test
    void detectsTexturedHeadShadowWithFullMaterialOpacityButExcludesOtherHair() {
        ModelMaterial face = new ModelMaterial(), shadow = new ModelMaterial(), hair = new ModelMaterial();
        face.name = "face01";
        shadow.name = "Hairshadow";
        hair.name = "Hair1";
        shadow.hasAlpha = hair.hasAlpha = true;
        shadow.tex = hair.tex = 4;
        ByteBuffer positions = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN);
        positions.putFloat(-1).putFloat(17).putFloat(-1);
        positions.putFloat(1).putFloat(17).putFloat(-1);
        positions.putFloat(0).putFloat(19).putFloat(0);
        ByteBuffer indices = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        indices.putInt(0).putInt(1).putInt(2);
        ByteBuffer meshes = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 3; i++) {
            meshes.putInt(i * 20, i).putInt(i * 20 + 8, 3).putFloat(i * 20 + 12, 1f);
        }
        NeckFaceBlendDetector.apply(new ModelMaterial[]{face, shadow, hair}, meshes, 3, positions, indices, 4, 3, 0.42f);
        assertTrue(shadow.isFaceShadowOverlay());
        assertFalse(hair.isFaceShadowOverlay());
    }

    @Test
    void distinguishesFaceSkinFromOtherMaterialsSharingTheFaceAtlas() {
        String[] names = {"面", "眉睫", "口舌", "前发", "面饰"};
        int[] expected = {1, 2, 2, 0, 0};
        for (int i = 0; i < names.length; i++) {
            ModelMaterial material = new ModelMaterial();
            material.name = names[i];
            material.texturePath = "textures/model_face_d.png";
            assertEquals(expected[i], material.faceShading(), names[i]);
        }
    }

    @Test
    void computesClampedSkinColorMatchForKitbashedFaceAndNeck() {
        float[] face = {251.6f / 255f, 190.3f / 255f, 182.6f / 255f};
        float[] neck = {255.0f / 255f, 206.6f / 255f, 192.7f / 255f};

        float[] match = NeckFaceBlendDetector.computeColorMatch(face, neck);

        assertEquals(face[0] / neck[0], match[0], 0.002f);
        assertEquals(face[1] / neck[1], match[1], 0.002f);
        assertEquals(face[2] / neck[2], match[2], 0.002f);
        assertTrue(match[1] < 0.95f && match[1] > 0.85f);
    }

    @Test
    void skipsColorMatchWhenAdjacentSurfaceIsHighContrastClothing() {
        float[] face = {0.98f, 0.78f, 0.72f};
        float[] darkCollar = {0.15f, 0.16f, 0.25f};

        float[] match = NeckFaceBlendDetector.computeColorMatch(face, darkCollar);

        assertArrayEquals(new float[]{1.0f, 1.0f, 1.0f}, match, 1e-5f);
        assertFalse(NeckFaceBlendDetector.isColorCompatibleForNeckBlend(face, darkCollar));
    }

    @Test
    void excludesClothingAndAccessoriesContainingNeckOrBodyTokens() {
        String[][] nonSkinCases = {
                {"首リボン", "Texture\\ふく.png"},
                {"身体インナー", ""},
                {"身体白", "Texture\\靴.png"},
                {"neck_ribbon", "cloth.png"},
                {"body_collar", "dress.png"},
                {"首飾り", "acc.png"},
                {"首フリル", "frill.png"}
        };
        for (String[] c : nonSkinCases) {
            ModelMaterial mat = new ModelMaterial();
            mat.name = c[0];
            mat.texturePath = c[1];
            assertFalse(NeckFaceBlendDetector.looksLikeSkin(mat),
                    "Should not classify clothing/accessory as skin: " + c[0] + " / " + c[1]);
        }

        String[][] skinCases = {
                {"身体", "Texture\\F00_001_01_Body_00_SKIN.png"},
                {"肌1", "skin.png"},
                {"体", "Body3a.png"},
                {"neck", "body_skin.png"}
        };
        for (String[] c : skinCases) {
            ModelMaterial mat = new ModelMaterial();
            mat.name = c[0];
            mat.texturePath = c[1];
            assertTrue(NeckFaceBlendDetector.looksLikeSkin(mat),
                    "Should classify skin material as skin: " + c[0] + " / " + c[1]);
        }
    }

    @Test
    void appliesTightCylindricalSeamBlendAndFitsFaceEllipsoidWithoutTouchingRibbon() {
        ModelMaterial face = new ModelMaterial();
        face.name = "面";
        face.tex = 1;
        ModelMaterial neck = new ModelMaterial();
        neck.name = "肌1";
        neck.tex = 2;
        ModelMaterial ribbon = new ModelMaterial();
        ribbon.name = "首リボン";
        ribbon.texturePath = "Texture\\ふく.png";
        ribbon.tex = 3;
        ModelMaterial[] mats = {face, neck, ribbon};

        // Face box x=[-1, 1], y=[17.5, 20.0], z=[-1.1, 0.3] with chin vertices near x=0; neck touching at y=17.45; ribbon nearby
        ByteBuffer positions = ByteBuffer.allocate(12 * 12).order(ByteOrder.LITTLE_ENDIAN);
        float[][] pts = {
                {-1.0f, 18.6f, 0.3f}, {1.0f, 18.6f, 0.3f}, {0.0f, 20.0f, -1.1f},
                {-0.2f, 17.5f, -0.4f}, {0.2f, 17.5f, -0.4f}, {0.0f, 17.5f, -0.5f},
                {-0.2f, 17.45f, -0.4f}, {0.2f, 17.45f, -0.4f}, {0.0f, 17.1f, -0.4f},
                {-0.3f, 17.40f, -0.5f}, {0.3f, 17.40f, -0.5f}, {0.0f, 17.0f, -0.5f}
        };
        for (float[] pt : pts) {
            positions.putFloat(pt[0]).putFloat(pt[1]).putFloat(pt[2]);
        }
        positions.flip();

        ByteBuffer uvs = ByteBuffer.allocate(12 * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 12; i++) {
            uvs.putFloat(0.5f).putFloat(0.5f);
        }
        uvs.flip();

        ByteBuffer indices = ByteBuffer.allocate(12 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 12; i++) indices.putInt(i);
        indices.flip();

        ByteBuffer submeshes = ByteBuffer.allocate(3 * 20).order(ByteOrder.LITTLE_ENDIAN);
        submeshes.putInt(0).putInt(0).putInt(6).putFloat(1.0f).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0);
        submeshes.putInt(1).putInt(6).putInt(3).putFloat(1.0f).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0);
        submeshes.putInt(2).putInt(9).putInt(3).putFloat(1.0f).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0);
        submeshes.flip();

        NeckFaceBlendDetector.TextureSampler sampler = (mat, u, v, out) -> {
            if (mat.tex == 1) {
                out[0] = 0.96f; out[1] = 0.74f; out[2] = 0.71f; out[3] = 1.0f;
            } else if (mat.tex == 2) {
                out[0] = 1.00f; out[1] = 0.82f; out[2] = 0.76f; out[3] = 1.0f;
            } else {
                out[0] = 0.65f; out[1] = 0.10f; out[2] = 0.15f; out[3] = 1.0f;
            }
            return true;
        };

        NeckFaceBlendDetector.apply(mats, submeshes, 3, positions, indices, 4, 12, 1.2f, uvs, sampler);

        // Neck skin receives a tight vertical blend band (<= 0.58) + XZ cylinder bounds + color match
        assertTrue(neck.faceBlendLowerY() < neck.faceBlendUpperY());
        float band = neck.faceBlendUpperY() - neck.faceBlendLowerY();
        assertTrue(band >= 0.22f && band <= 0.58f, "Band height should stay tightly clamped: " + band);
        assertTrue(neck.neckBlendOuterRadius() > neck.neckBlendInnerRadius() && neck.neckBlendInnerRadius() > 0f);
        assertEquals(0.96f, neck.faceColorMatchR(), 0.01f);
        assertEquals(0.74f / 0.82f, neck.faceColorMatchG(), 0.01f);
        assertEquals(0.71f / 0.76f, neck.faceColorMatchB(), 0.01f);

        // Ribbon must remain completely untouched
        assertEquals(1.0e9f, ribbon.faceBlendLowerY(), 1e-3f);
        assertEquals(0.0f, ribbon.neckBlendOuterRadius(), 1e-5f);
        assertEquals(1.0f, ribbon.faceColorMatchR(), 1e-5f);

        // Face and blended neck receive valid smooth head ellipsoid parameters
        assertTrue(face.hasFaceEllipsoid());
        assertTrue(neck.hasFaceEllipsoid());
        assertFalse(ribbon.hasFaceEllipsoid());
        assertEquals(0.0f, face.faceEllipsoidCenterX(), 0.01f);
        assertTrue(face.faceEllipsoidCenterY() > 18.0f && face.faceEllipsoidCenterY() < 19.5f);
        assertTrue(face.faceEllipsoidCenterZ() > -0.5f && face.faceEllipsoidCenterZ() < 0.5f);
    }

    @Test
    void rejectsSeamBlendWhenSkinNamedMaterialHasClothingColor() {
        ModelMaterial face = new ModelMaterial();
        face.name = "顔";
        face.tex = 1;
        ModelMaterial misnamedCollar = new ModelMaterial();
        misnamedCollar.name = "首1";
        misnamedCollar.tex = 2;
        ModelMaterial[] mats = {face, misnamedCollar};

        ByteBuffer positions = ByteBuffer.allocate(6 * 12).order(ByteOrder.LITTLE_ENDIAN);
        float[][] pts = {
                {0.0f, 19.0f, 0.0f}, {0.3f, 19.0f, 0.0f}, {0.15f, 19.4f, 0.0f},
                {0.0f, 18.9f, 0.0f}, {0.3f, 18.9f, 0.0f}, {0.15f, 18.6f, 0.0f}
        };
        for (float[] p : pts) positions.putFloat(p[0]).putFloat(p[1]).putFloat(p[2]);
        positions.flip();

        ByteBuffer uvs = ByteBuffer.allocate(6 * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 6; i++) uvs.putFloat(0.5f).putFloat(0.5f);
        uvs.flip();

        ByteBuffer indices = ByteBuffer.allocate(6 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 6; i++) indices.putInt(i);
        indices.flip();

        ByteBuffer submeshes = ByteBuffer.allocate(2 * 20).order(ByteOrder.LITTLE_ENDIAN);
        submeshes.putInt(0).putInt(0).putInt(3).putFloat(1.0f).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0);
        submeshes.putInt(1).putInt(3).putInt(3).putFloat(1.0f).put((byte) 1).put((byte) 0).put((byte) 0).put((byte) 0);
        submeshes.flip();

        NeckFaceBlendDetector.TextureSampler sampler = (mat, u, v, out) -> {
            if (mat.tex == 1) {
                out[0] = 0.96f; out[1] = 0.78f; out[2] = 0.73f; out[3] = 1.0f;
            } else {
                // Dark crimson collar
                out[0] = 0.55f; out[1] = 0.08f; out[2] = 0.12f; out[3] = 1.0f;
            }
            return true;
        };

        NeckFaceBlendDetector.apply(mats, submeshes, 2, positions, indices, 4, 6, 0.45f, uvs, sampler);

        assertEquals(1.0e9f, misnamedCollar.faceBlendLowerY(), 1e-3f);
        assertEquals(1.0f, misnamedCollar.faceColorMatchR(), 1e-5f);
    }

    @Test
    void samplesPairedSkinVerticesInsteadOfDenseTintedMouthGeometry() {
        ModelMaterial neck = skinWithTintedMouth(false, false);
        assertTrue(neck.hasFaceEllipsoid());
        assertEquals(1.0f, neck.faceColorMatchR(), 1e-5f);
        assertEquals(0.82f / 0.80f, neck.faceColorMatchG(), 1e-5f);
        assertEquals(0.77f / 0.75f, neck.faceColorMatchB(), 1e-5f);
    }

    @Test
    void keepsLegacyColorFallbackForTooFewSharedSamples() {
        ModelMaterial neck = skinWithTintedMouth(true, false);
        assertTrue(neck.hasFaceEllipsoid());
        assertEquals(0.71f / 0.80f, neck.faceColorMatchG(), 1e-5f);
        assertEquals(0.66f / 0.75f, neck.faceColorMatchB(), 1e-5f);
    }

    @Test
    void stillRejectsDarkCollarAtCoincidentVertices() {
        ModelMaterial neck = skinWithTintedMouth(false, true);
        assertFalse(neck.hasFaceEllipsoid());
        assertEquals(1.0f, neck.faceColorMatchG(), 1e-5f);
    }

    private static ModelMaterial skinWithTintedMouth(boolean sparse, boolean collar) {
        ModelMaterial face = new ModelMaterial(), neck = new ModelMaterial();
        face.name = "face_00";
        neck.name = "body";
        face.tex = 1;
        neck.tex = 2;
        ByteBuffer positions = ByteBuffer.allocate(9 * 12).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer uvs = ByteBuffer.allocate(9 * 8).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer indices = ByteBuffer.allocate(9 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 9; i++) {
            boolean mouth = i >= 3 && i < 6;
            float y = mouth ? 17.32f : i == 8 && sparse ? 16.9f : i >= 6 ? 17.00001f : 17.0f;
            positions.putFloat((i % 3 - 1) * 0.2f).putFloat(y).putFloat(i % 3 == 1 ? 0.2f : 0.0f);
            uvs.putFloat(mouth ? 0.1f : 0.8f).putFloat(0.5f);
            indices.putInt(i);
        }
        ByteBuffer meshes = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        meshes.putInt(0).putInt(0).putInt(6).putFloat(1.0f).putInt(1);
        meshes.putInt(1).putInt(6).putInt(3).putFloat(1.0f).putInt(1);
        NeckFaceBlendDetector.apply(new ModelMaterial[]{face, neck}, meshes.flip(), 2,
                positions.flip(), indices.flip(), 4, 9, 0.42f, uvs.flip(), (mat, u, v, out) -> {
                    out[0] = 1.0f;
                    out[1] = mat == face ? (u < 0.5f ? 0.60f : 0.82f) : collar ? 0.12f : 0.80f;
                    out[2] = mat == face ? (u < 0.5f ? 0.55f : 0.77f) : collar ? 0.10f : 0.75f;
                    out[3] = 1.0f;
                    return true;
                });
        return neck;
    }
}
