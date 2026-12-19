package com.shiroha.mmdskin.player.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.api.BattlePoseApi;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.player.render.EquipmentAttachments.Attachment;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.TimeUnit;
import net.minecraft.SharedConstants;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

class EquipmentAttachmentsTest {
    @TempDir
    Path temporaryDirectory;

    private Path defaultsFile;
    private Path avatarDirectory;
    private MockedStatic<PathConstants> paths;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() throws Exception {
        var equipmentDirectory = Files.createDirectory(temporaryDirectory.resolve("Equipment"));
        defaultsFile = equipmentDirectory.resolve("defaults.json");
        avatarDirectory = Files.createDirectory(temporaryDirectory.resolve("Avatar"));
        EquipmentAttachments.clearCache();
        paths = mockStatic(PathConstants.class);
        paths.when(PathConstants::getEquipmentDir).thenReturn(equipmentDirectory.toFile());
        paths.when(() -> PathConstants.getModelDir("Avatar")).thenReturn(avatarDirectory.toFile());
    }

    @AfterEach
    void tearDown() {
        if (paths != null) paths.close();
        EquipmentAttachments.clearCache();
    }

    @Test
    void usesAvatarThenExactSlotThenSharedHandThenBareItem() throws Exception {
        Files.writeString(avatarDirectory.resolve("equipment.json"), """
                {"mainhand/example:coat":{"asset":"avatar"}, "head/example:hat":{"asset":"avatar hat"}}
                """);
        Files.writeString(defaultsFile, """
                {
                  "mainhand/example:coat":{"asset":"@parts:Clothes/Coat"},
                  "hand/example:coat":{"asset":"shared hand"},
                  "example:coat":{"asset":"bare coat"},
                  "example:fan":{"asset":"bare fan"},
                  "head/example:hat":{"asset":"default hat"}
                }
                """);

        assertEquals("avatar", EquipmentAttachments.get("Avatar", "mainhand/example:coat").asset());
        assertEquals("avatar hat", EquipmentAttachments.get("Avatar", "head/example:hat").asset());
        assertEquals("@parts:Clothes/Coat", EquipmentAttachments.get(null, "mainhand/example:coat").asset());
        assertEquals("@parts:Clothes/Coat", EquipmentAttachments.get(" \t", "mainhand/example:coat").asset());
        assertEquals("shared hand", EquipmentAttachments.get("Avatar", "offhand/example:coat").asset());
        assertEquals("bare fan", EquipmentAttachments.get("", "mainhand/example:fan").asset());
        assertEquals("bare fan", EquipmentAttachments.get(null, "offhand/example:fan").asset());
        assertEquals("default hat", EquipmentAttachments.get(null, "head/example:hat").asset());
        assertNull(EquipmentAttachments.get(null, "head/example:fan"));
        assertNull(EquipmentAttachments.get("Avatar", null));
        assertNull(EquipmentAttachments.get(null, ""));
    }

    @Test
    void genericClothingNbtSelectsVariantSpecificEquipmentAndFallsBackToSharedBinding() throws Exception {
        Files.writeString(defaultsFile, """
                {
                  "minecraft:stick#red_skirt":{"asset":"red skirt"},
                  "minecraft:stick":{"asset":"generic clothing"}
                }
                """);
        var stack = new ItemStack(Items.STICK);
        var tag = new CompoundTag();
        tag.putString("rest_garment", "red_skirt");
        stack.setTag(tag);
        var player = mock(AbstractClientPlayer.class);
        when(player.getItemBySlot(EquipmentSlot.MAINHAND)).thenReturn(stack);

        String variantKey = EquipmentAttachments.key(player, EquipmentSlot.MAINHAND);
        assertEquals("mainhand/minecraft:stick#red_skirt", variantKey);
        assertEquals("red skirt", EquipmentAttachments.get(null, variantKey).asset());

        Files.writeString(defaultsFile, """
                {"minecraft:stick":{"asset":"generic clothing"}}
                """);
        var previousTime = Files.getLastModifiedTime(defaultsFile);
        Files.setLastModifiedTime(defaultsFile, FileTime.fromMillis(previousTime.toMillis() + 2_000));
        assertEquals("generic clothing", waitForBinding(variantKey, "generic clothing").asset());
        assertEquals("generic clothing", EquipmentAttachments.get(null, variantKey).asset());
    }

    @Test
    void inventoryUsesTheSuppliedStackAndLocalDefaultsWithAvatarOverrides() throws Exception {
        Files.writeString(defaultsFile, """
                {"minecraft:stick#first":{"asset":"shared"}}
                """);
        Files.writeString(defaultsFile.resolveSibling("defaults.local.json"), """
                {"minecraft:stick#first":{"asset":"local"},
                 "offhand/minecraft:stick#second":{"asset":"spare"}}
                """);
        Files.writeString(avatarDirectory.resolve("equipment.json"), """
                {"mainhand/minecraft:stick#first":{"asset":"avatar"}}
                """);
        var stack = new ItemStack(Items.STICK);
        var tag = stack.getOrCreateTag();
        EquipmentIcons.selectAvatar(null);
        EquipmentAttachments.refreshDefaults();
        assertNull(EquipmentIcons.assetFor(ItemStack.EMPTY));
        assertNull(EquipmentIcons.assetFor(stack));
        tag.putString("rest_garment", "first");
        assertEquals("local", EquipmentIcons.assetFor(stack));
        tag.putString("rest_garment", "second");
        assertEquals("spare", EquipmentIcons.assetFor(stack));
        tag.putString("rest_garment", "first");
        EquipmentIcons.selectAvatar("Avatar");
        assertEquals("avatar", EquipmentIcons.assetFor(stack));
        assertEquals("avatar", EquipmentAttachments.get("Avatar",
                EquipmentAttachments.key(stack, EquipmentSlot.MAINHAND)).asset());
        Files.delete(defaultsFile.resolveSibling("defaults.local.json"));
        EquipmentAttachments.clearCache();
        EquipmentIcons.selectAvatar(null);
        assertEquals("shared", EquipmentIcons.assetFor(stack));
    }

    @Test
    void equipmentWithoutModelOrWithBrokenOrOutdatedThumbnailFallsBack() throws Exception {
        Path folder = Files.createDirectory(defaultsFile.getParent().resolve("example"));
        Path pmx = folder.resolve("example.pmx");
        Path icon = folder.resolve("example.pmx.icon.png");
        Files.writeString(icon, "broken");
        assertNull(EquipmentIcons.readIcon("example"));
        Files.writeString(pmx, "PMX ");
        assertNull(EquipmentIcons.readIcon("example"));
        Files.delete(icon);
        assertNull(EquipmentIcons.readIcon("example"));
        var image = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        javax.imageio.ImageIO.write(image, "png", icon.toFile());
        Files.setLastModifiedTime(icon, FileTime.fromMillis(0));
        assertNull(EquipmentIcons.readIcon("example"));
    }

    @Test
    void picksUpDefaultsCreationEditingAndRemovalAfterTheCheckInterval() throws Exception {
        assertNull(EquipmentAttachments.get(null, "mainhand/example:fan"));
        Files.writeString(defaultsFile, """
                {"example:fan":{"asset":"first"}}
                """);
        assertEquals("first", waitForDefault("first").asset());

        var previousTime = Files.getLastModifiedTime(defaultsFile);
        Files.writeString(defaultsFile, """
                {"example:fan":{"asset":"second"}}
                """);
        Files.setLastModifiedTime(defaultsFile, FileTime.fromMillis(previousTime.toMillis() + 2_000));
        assertEquals("second", waitForDefault("second").asset());

        Files.delete(defaultsFile);
        assertNull(waitForDefault(null));
    }

    private Attachment waitForDefault(String asset) throws InterruptedException {
        return waitForBinding("mainhand/example:fan", asset);
    }

    private Attachment waitForBinding(String key, String asset) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Attachment binding;
        do {
            binding = EquipmentAttachments.get(null, key);
            if (asset == null ? binding == null : binding != null && asset.equals(binding.asset())) return binding;
            Thread.sleep(50);
        } while (System.nanoTime() - deadline < 0);
        throw new AssertionError("Defaults did not refresh to " + asset + ", last binding was " + binding);
    }

    @Test
    void clearCacheRefreshesDefaultsAndPerAvatarBindingsImmediately() throws Exception {
        var avatarFile = avatarDirectory.resolve("equipment.json");
        Files.writeString(avatarFile, """
                {"mainhand/example:fan":{"asset":"avatar"}}
                """);
        assertEquals("avatar", EquipmentAttachments.get("Avatar", "mainhand/example:fan").asset());
        assertNull(EquipmentAttachments.get(null, "mainhand/example:fan"));
        Files.delete(avatarFile);
        Files.writeString(defaultsFile, """
                {"hand/example:fan":{"asset":"default"}}
                """);

        EquipmentAttachments.clearCache();

        assertEquals("default", EquipmentAttachments.get("Avatar", "mainhand/example:fan").asset());
    }

    @Test
    void stowingUsesGlobalHandBindingsAndHonorsItemUseAndBattle() throws Exception {
        Files.writeString(defaultsFile, """
                {"hand/minecraft:stick":{"asset":"Stick","stow":true}}
                """);
        AbstractClientPlayer player = mock(AbstractClientPlayer.class);
        when(player.getItemBySlot(EquipmentSlot.MAINHAND)).thenReturn(new ItemStack(Items.STICK));
        when(player.getItemBySlot(EquipmentSlot.OFFHAND)).thenReturn(new ItemStack(Items.STICK));
        try (var battle = mockStatic(BattlePoseApi.class)) {
            assertTrue(EquipmentAttachments.isStowed(player, "Avatar", EquipmentSlot.MAINHAND));
            assertTrue(EquipmentAttachments.isStowed(player, null, EquipmentSlot.OFFHAND));
            when(player.isUsingItem()).thenReturn(true);
            assertFalse(EquipmentAttachments.isStowed(player, "Avatar", EquipmentSlot.MAINHAND));
            when(player.isUsingItem()).thenReturn(false);
            battle.when(() -> BattlePoseApi.isInBattle(player)).thenReturn(true);
            assertFalse(EquipmentAttachments.isStowed(player, "Avatar", EquipmentSlot.MAINHAND));
        }
    }

    @Test
    void legacyConstructorAndGsonDefaultToOriginPivotAndNormalScale() {
        var legacy = new Attachment(" fan ", " hand ", true, 1, 2, 3, 4, 5, 6, 7);
        var fromJson = new Gson().fromJson("""
                {"asset":"fan","bone":"hand","stow":true,"x":1,"y":2,"z":3,
                 "pitch":4,"yaw":5,"roll":6,"scale":7}
                """, Attachment.class);

        assertEquals(legacy, fromJson);
        assertFalse(legacy.centerPivot());
        assertEquals(0f, legacy.handScale());
        assertEquals(7f, legacy.scale());
        assertEquals(0.01f, new Attachment("fan", "", false, 0, 0, 0, 0, 0, 0, -1).scale());
    }

    @Test
    void clampsHandScaleInBothConstructorAndGson() {
        Gson gson = new Gson();
        var high = new Attachment("fan", "", false, 0, 0, 0, 0, 0, 0, 30, true, 22);
        var low = new Attachment("fan", "", false, 0, 0, 0, 0, 0, 0, 2, true, -1);
        var invalid = new Attachment("fan", "", false, 0, 0, 0, 0, 0, 0, Float.NaN, false, Float.POSITIVE_INFINITY);
        var fromJson = gson.fromJson("""
                {"asset":"fan","scale":30,"centerPivot":true,"handScale":22}
                """, Attachment.class);

        assertEquals(20f, high.handScale());
        assertEquals(20f, high.scale());
        assertTrue(high.centerPivot());
        assertEquals(0f, low.handScale());
        assertEquals(0f, invalid.handScale());
        assertEquals(1f, invalid.scale());
        assertEquals(high, fromJson);
        assertEquals(high, gson.fromJson(gson.toJson(high), Attachment.class));
    }

    @Test
    void centersAndRotatesTheScaledRestMeshAtTheAttachmentOrigin() {
        var positions = FloatBuffer.wrap(new float[]{-4, 10, -2, 2, 6, 8, -4, 10, -2});
        Vector3f center = EquipmentAttachments.restMeshCenter(positions);
        assertEquals(new Vector3f(-1, 8, 3), center);
        var offset = new Vector3f(2, -3, 4);
        var rotation = new Quaternionf().rotationXYZ((float) Math.toRadians(20), (float) Math.toRadians(-35),
                (float) Math.toRadians(60));

        for (float equipSpace : new float[]{0.08f, 1, 4}) {
            for (float handScale : new float[]{0, 2.5f}) {
                var binding = new Attachment("fan", "", false, 0, 0, 0, 20, -35, 60, 1.25f, true, handScale);
                var pose = new PoseStack();
                EquipmentAttachments.applyAssetTransform(pose, binding, equipSpace, center);
                var transform = pose.last().pose().scale(equipSpace);
                var expectedOffset = rotation.transform(new Vector3f(offset).mul(handScale > 0 ? handScale : 1.25f));

                assertTrue(transform.transformPosition(new Vector3f(center)).equals(new Vector3f(), 1e-5f));
                assertTrue(transform.transformPosition(new Vector3f(center).add(offset)).equals(expectedOffset, 1e-5f));
            }
        }
    }

    @Test
    void preservesOriginalPivotAndScaleForLegacyAttachments() {
        var pose = new PoseStack();
        var binding = new Attachment("fan", "", false, 0, 0, 0, 0, 0, 0, 3);
        EquipmentAttachments.applyAssetTransform(pose, binding, 0.08f, null);
        var transform = pose.last().pose().scale(0.08f);

        assertTrue(transform.transformPosition(new Vector3f(1, 2, 3)).equals(new Vector3f(3, 6, 9), 1e-5f));
    }
}
