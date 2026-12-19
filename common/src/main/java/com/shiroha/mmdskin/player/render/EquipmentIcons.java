package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.apache.logging.log4j.LogManager;

/** Render-thread cache of pre-baked equipment icons. Only PNG lookup and decoding run on workers. */
public final class EquipmentIcons {
    private static final int MAX_ENTRIES = 256;
    private static final int MAX_SIZE = 128;
    private static final int MAX_PENDING = 4;
    private static final Map<Item, Map<String, String>> BINDINGS = new IdentityHashMap<>();
    private static final Map<String, Icon> ICONS = new LinkedHashMap<>(32, 0.75f, true);
    private static String avatar;
    private static long checkedAt;
    private static int pending;

    private static final class Icon {
        ResourceLocation texture;
        boolean drawn;
    }

    private EquipmentIcons() {}

    public static boolean render(GuiGraphics graphics, ItemStack stack, int x, int y, int offset) {
        if (stack.isEmpty()) return false;
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return false;
        long now = System.nanoTime();
        if (checkedAt == 0 || now - checkedAt >= 50_000_000L) {
            checkedAt = now;
            String selected = NearbyMmdEntities.resolveModelName(client.player, true);
            selectAvatar(selected);
            EquipmentAttachments.refreshDefaults();
        }
        String asset = assetFor(stack);
        if (asset == null) return false;
        Icon icon = ICONS.get(asset);
        if (icon == null) {
            if (pending < MAX_PENDING) request(client, asset);
            return false;
        }
        if (icon.texture == null) return false;
        graphics.blit(icon.texture, x, y, 150 + offset, 0, 0, 16, 16, 16, 16);
        if (!icon.drawn) {
            icon.drawn = true;
            LogManager.getLogger().debug("Drew cached equipment icon for {}", asset);
        }
        return true;
    }

    static void selectAvatar(String selected) {
        if (!Objects.equals(selected, avatar)) {
            avatar = selected;
            invalidateBindings();
        }
    }

    static String assetFor(ItemStack stack) {
        if (stack.isEmpty()) return null;
        String variant = EquipmentAttachments.rawVariant(stack);
        var variants = BINDINGS.computeIfAbsent(stack.getItem(), item -> new HashMap<>());
        if (variants.containsKey(variant)) return variants.get(variant);
        var binding = EquipmentAttachments.get(avatar, EquipmentAttachments.key(stack, EquipmentSlot.MAINHAND));
        if (binding == null) {
            binding = EquipmentAttachments.get(avatar, EquipmentAttachments.key(stack, EquipmentSlot.OFFHAND));
        }
        String asset = binding == null || binding.asset().isEmpty() ? null : binding.asset();
        if (variants.size() < MAX_ENTRIES && variant.length() <= 64) variants.put(variant, asset);
        return asset;
    }

    private static void request(Minecraft client, String asset) {
        if (ICONS.size() >= MAX_ENTRIES) {
            var oldest = ICONS.keySet().iterator().next();
            release(ICONS.remove(oldest));
        }
        Icon icon = new Icon();
        ICONS.put(asset, icon);
        pending++;
        CompletableFuture.supplyAsync(() -> readIcon(asset), Util.ioPool()).whenCompleteAsync((image, failure) -> {
            pending--;
            if (failure != null) LogManager.getLogger().warn("Could not load equipment icon for {}", asset, failure);
            if (image == null) return;
            if (ICONS.get(asset) != icon) {
                image.close();
                return;
            }
            try {
                icon.texture = client.getTextureManager().register("mmdskin/equipment", new DynamicTexture(image));
            } catch (RuntimeException error) {
                image.close();
                LogManager.getLogger().warn("Could not upload equipment icon for {}", asset, error);
            }
        }, client);
    }

    static NativeImage readIcon(String asset) {
        try {
            var entry = ModelCatalogEntry.findEquipment(asset);
            if (entry == null || entry.getFileSize() <= 0) return null;
            Path pmx = Path.of(entry.getModelFilePath());
            Path png = pmx.resolveSibling(pmx.getFileName() + ".icon.png");
            if (!Files.isRegularFile(png) || Files.size(png) > 131072
                    || Files.getLastModifiedTime(png).compareTo(Files.getLastModifiedTime(pmx)) < 0) return null;
            byte[] bytes = Files.readAllBytes(png);
            if (bytes.length < 24) return null;
            var header = ByteBuffer.wrap(bytes);
            if (header.getLong() != 0x89504E470D0A1A0AL || header.getInt() != 13
                    || header.getInt() != 0x49484452) return null;
            int size = header.getInt();
            if (size < 1 || size > MAX_SIZE || size != header.getInt()) return null;
            return NativeImage.read(bytes);
        } catch (IOException | RuntimeException error) {
            LogManager.getLogger().warn("Could not read equipment icon for {}", asset, error);
            return null;
        }
    }

    private static void release(Icon icon) {
        if (icon.texture != null) Minecraft.getInstance().getTextureManager().release(icon.texture);
    }

    static void invalidateBindings() {
        BINDINGS.clear();
    }

    public static void clear() {
        ICONS.values().forEach(EquipmentIcons::release);
        ICONS.clear();
        invalidateBindings();
        checkedAt = 0;
    }
}
