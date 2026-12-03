package com.shiroha.mmdskin.render.material;

import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PbrMaterialMapsTest {
    @Test
    void resolvesSeparateNormalAndRoughnessDirectoriesWithPackedMapPriority(@TempDir Path root) throws Exception {
        var textures = Files.createDirectory(root.resolve("textures"));
        var normalDir = Files.createDirectory(textures.resolve("Normal Maps"));
        var roughnessDir = Files.createDirectory(textures.resolve("Roughness Maps"));
        var diffuse = Files.createFile(textures.resolve("Body_D.png")).toRealPath();
        var normal = Files.createFile(normalDir.resolve("Body_Normal.png")).toRealPath();
        var roughness = Files.createFile(roughnessDir.resolve("Body_Roughness.png")).toRealPath();
        assertEquals(new PbrMaterialMaps(normal.toString(), roughness.toString(),
                PbrMaterialMaps.Layout.ROUGHNESS, false, ""),
                new PbrMaterialMaps.Resolver(root).resolve(diffuse.toString(), null));

        var packed = Files.createFile(textures.resolve("Body_ORM.png")).toRealPath();
        assertEquals(new PbrMaterialMaps(normal.toString(), packed.toString(),
                PbrMaterialMaps.Layout.ORM, false, ""),
                new PbrMaterialMaps.Resolver(root).resolve(diffuse.toString(), null));
    }

    @Test
    void resolvesEmissionIndependentlyForMaterialsSharingAnAtlas(@TempDir Path root) throws Exception {
        var diffuse = Files.createFile(root.resolve("cloth_da.png")).toString();
        var emission = Files.createFile(root.resolve("cloth_emissive.png")).toRealPath();
        var band = Files.createFile(root.resolve("band.png")).toRealPath();
        var resolver = new PbrMaterialMaps.Resolver(root);
        var flags = ModelSidecar.parse("""
                {"materials":{"Band":{"pbr":{"emission":"band.png"}}}}
                """.getBytes(StandardCharsets.UTF_8)).materials().get("Band");
        assertEquals(band.toString(), resolver.resolve(diffuse, flags.pbr()).emission());
        assertEquals(emission.toString(), resolver.resolve(diffuse, null).emission());
    }

    @Test
    void resolvesSharedDiffusePerMaterialAndHonorsOverrides(@TempDir Path root) throws Exception {
        var maps = Files.createDirectories(root.resolve("Textures/normalmap"));
        var diffuse = Files.createFile(maps.getParent().resolve("Cloth_DA.png")).toString();
        var n = Files.createFile(maps.resolve("Cloth_N.png")).toRealPath();
        var p = Files.createFile(maps.resolve("Cloth_RMO.png")).toRealPath();
        var custom = Files.createFile(root.resolve("custom.png")).toRealPath();
        var resolver = new PbrMaterialMaps.Resolver(root);
        var automatic = resolver.resolve(diffuse, null);
        assertEquals(n.toString(), automatic.normal());
        assertEquals(p.toString(), automatic.packed());
        assertEquals(PbrMaterialMaps.Layout.RMO, automatic.layout());
        var side = ModelSidecar.parse("""
                {"materials":{"A":{"pbr":{"packed":"custom.png","layout":"ORM","flipNormalY":true}},
                              "B":{"pbr":{"enabled":false}}}}
                """.getBytes(StandardCharsets.UTF_8));
        var override = resolver.resolve(diffuse, side.materials().get("A").pbr());
        assertEquals(new PbrMaterialMaps(n.toString(), custom.toString(), PbrMaterialMaps.Layout.ORM, true, ""), override);
        assertEquals(PbrMaterialMaps.EMPTY, resolver.resolve(diffuse, side.materials().get("B").pbr()));
        assertEquals(automatic, resolver.resolve(diffuse, null));
    }

    @Test
    void renamedDiffuseUsesTextureDefaultsAcrossMaterialVariants(@TempDir Path root) throws Exception {
        var diffuse = Files.createFile(root.resolve("衣服.png"));
        var dir = Files.createDirectory(root.resolve("法线贴图"));
        var normal = Files.createFile(dir.resolve("Body01_A_N.png")).toRealPath();
        var packed = Files.createFile(dir.resolve("channels.png")).toRealPath();
        var sidecar = ModelSidecar.parse("""
                {"texturePbr":{"衣服.png":{"normal":"法线贴图/Body01_A_N.png","packed":"法线贴图/channels.png",
                  "layout":"MRA","flipNormalY":true}},"materials":{"饰品":{},"关闭":{"pbr":{"enabled":false}}}}
                """.getBytes(StandardCharsets.UTF_8));
        var resolver = new PbrMaterialMaps.Resolver(root, sidecar.texturePbr());
        var expected = new PbrMaterialMaps(normal.toString(), packed.toString(), PbrMaterialMaps.Layout.MRA, true, "");
        assertEquals(expected, resolver.resolve(diffuse.toString(), null));
        assertEquals(expected, resolver.resolve(diffuse.toString(), sidecar.materials().get("饰品").pbr()));
        assertEquals(PbrMaterialMaps.EMPTY, resolver.resolve(diffuse.toString(), sidecar.materials().get("关闭").pbr()));
        var named = Files.createFile(root.resolve("Body01_A_D.png"));
        assertEquals(normal.toString(), resolver.resolve(named.toString(), null).normal());
    }

    @Test
    void ambiguousPackedMapsDoNotDisableIndependentNormal(@TempDir Path root) throws Exception {
        var diffuse = Files.createFile(root.resolve("coat_d.png"));
        Files.createFile(root.resolve("coat_mra.png"));
        Files.createFile(root.resolve("coat_orm.png"));
        var normal = Files.createFile(root.resolve("coat_normal.png")).toRealPath();
        var resolver = new PbrMaterialMaps.Resolver(root);
        var maps = resolver.resolve(diffuse.toString(), null);
        assertEquals("", maps.packed());
        assertEquals(normal.toString(), maps.normal());
        var bad = new ModelSidecar.Pbr(true, "../coat_normal.png", "", "", false, "");
        assertEquals("", resolver.resolve(diffuse.toString(), bad).normal());
    }

    @Test
    void resolvesMaterialBaseColorOverrideInsideTheModelFolder(@TempDir Path root) throws Exception {
        var original = Files.createFile(root.resolve("hair_white.png")).toRealPath();
        var replacement = Files.createFile(root.resolve("hair_gold.png")).toRealPath();
        var flags = ModelSidecar.parse("""
                {"materials":{"Hair":{"pbr":{"diffuse":"hair_gold.png"}}}}
                """.getBytes(StandardCharsets.UTF_8)).materials().get("Hair");
        var resolver = new PbrMaterialMaps.Resolver(root);

        assertEquals(replacement.toString(), resolver.resolveDiffuse(original.toString(), flags.pbr()));
        assertEquals(original.toString(), resolver.resolveDiffuse(original.toString(), null));
        var invalid = new ModelSidecar.Pbr(null, "", "", "", null, "", "", "", "../hair.png");
        assertEquals(original.toString(), resolver.resolveDiffuse(original.toString(), invalid));
    }
}
