package com.shiroha.mmdskin.render.material;

import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkinRampTest {
    private static ModelSidecar.Material parse(String ramp) {
        String json = "{\"materials\":{\"demo\":{\"skinRamp\":" + ramp + "}}}";
        return ModelSidecar.parse(json.getBytes(StandardCharsets.UTF_8)).materials().get("demo");
    }

    private static ModelSidecar.Material authored() {
        return parse("""
                {"body":[0.9,0.8,0.7,0.75],"face":[1,0.85,0.83,0.6]}
                """);
    }

    @Test
    void parsesTwoLinearBandsAndClearsOnReload() {
        var mat = new ModelMaterial();
        mat.pmx = new ModelMaterial.PmxParameters(new float[16]);
        assertNull(mat.skinRamp());
        mat.applySidecar(authored());
        assertEquals(0.75f, mat.skinRamp().body().step());
        assertEquals(0.6f, mat.skinRamp().face().step());
        assertEquals(0.85f, mat.skinRamp().face().green());
        mat.applySidecar(ModelSidecar.Material.DEFAULT);
        assertNull(mat.skinRamp());
    }

    @Test
    void ignoresMalformedPartialOrNonFiniteProfiles() {
        for (String invalid : new String[]{"null", "true", "[]", "{}", "{\"body\":[1,1,1,0.8]}"})
            assertNull(parse(invalid).skinRamp());
        for (String value : new String[]{"[1,2]", "[1,1,1,1]", "[1,1,1,0]", "[1e99,1,1,0.7]",
                "[1,1,1.1,0.7]", "[1,1,-1,0.7]", "[1,1,\"0.7\",0.7]", "[1,1,null,0.7]"})
            assertNull(parse("{\"body\":" + value + ",\"face\":[1,1,1,0.6]}").skinRamp());
    }

    @Test
    void preservesNonPmxFeaturesAndMaterialsWithAuthoredLighting() {
        var mat = new ModelMaterial();
        mat.applySidecar(authored());
        assertNull(mat.skinRamp());
        mat.pmx = new ModelMaterial.PmxParameters(new float[16]);
        assertNotNull(mat.skinRamp());
        mat.toonTexture = 2;
        assertNull(mat.skinRamp());
        mat.toonTexture = 0;
        mat.pbrPacked = 3;
        assertNull(mat.skinRamp());
        mat.pbrPacked = 0;
        mat.faceSdfTexture = 1;
        assertNull(mat.skinRamp());
        mat.faceSdfTexture = 0;
        mat.hairAnisoTexture = 1;
        assertNull(mat.skinRamp());
        mat.hairAnisoTexture = 0;
        mat.emissive = true;
        assertNull(mat.skinRamp());
        mat.name = "eyelash";
        mat.applySidecar(authored());
        assertEquals(2, mat.faceShading());
        assertNull(mat.skinRamp());
    }
}
