package com.shiroha.mmdskin.asset.catalog;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.player.sync.PresentationAssetPacket;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/** PMX bytes remain intact. Original paths are preserved inside the isolated cache directory. */
public final class RelayModelBundle {
    private static final int MAX_FILES = 128;
    private static final int MAX_UNPACKED = 64 * 1024 * 1024;
    private static final int TEXTURE_LIMIT = 1024;
    private static final int MAX_TEXTURE_PIXELS = 24 * 1024 * 1024;

    private RelayModelBundle() {}

    public static byte[] pack(ModelContent content) throws IOException {
        if (content.textures().size() >= MAX_FILES) throw new IOException("Too many model textures");
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.setLevel(6);
            zip.putNextEntry(reproducibleEntry("model.pmx"));
            if (Files.size(content.core()) > MAX_UNPACKED) throw new IOException("Model core exceeds unpacked limit");
            Files.copy(content.core(), zip);
            zip.closeEntry();
            var written = new HashMap<String, Path>();
            for (var entry : content.textures().entrySet()) {
                String folded = entry.getKey().toLowerCase(Locale.ROOT);
                Path prior = written.putIfAbsent(folded, entry.getValue());
                if (prior != null) {
                    if (!Files.isSameFile(prior, entry.getValue())) throw new IOException("Case-conflicting PMX textures");
                    continue;
                }
                if (!validTexture(entry.getKey().toLowerCase(Locale.ROOT))) continue;
                if (entry.getKey().equalsIgnoreCase("model.pmx")) throw new IOException("Reserved package path");
                zip.putNextEntry(reproducibleEntry(entry.getKey()));
                resizeTexture(entry.getValue(), zip);
                zip.closeEntry();
                if (bytes.size() > PresentationAssetPacket.Kind.MODEL.maximum) throw new IOException("Model package exceeds upload limit");
            }
        }
        if (bytes.size() > PresentationAssetPacket.Kind.MODEL.maximum) throw new IOException("Compressed model exceeds upload limit");
        return bytes.toByteArray();
    }

    private static ZipEntry reproducibleEntry(String name) {
        var entry = new ZipEntry(name);
        entry.setTime(315532800000L);
        return entry;
    }

    private static void resizeTexture(Path input, ZipOutputStream zip) throws IOException {
        try (var in = ImageIO.createImageInputStream(input.toFile())) {
            if (in == null) throw new IOException("Cannot open texture");
            var readers = ImageIO.getImageReaders(in);
            if (readers.hasNext()) {
                var reader = readers.next();
                try {
                    reader.setInput(in, true, true);
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (Math.max(width, height) > 8192 || (long) width * height > MAX_TEXTURE_PIXELS) {
                        throw new IOException("Texture exceeds source pixel budget");
                    }
                    if (Math.max(width, height) > TEXTURE_LIMIT || Files.size(input) > 512 * 1024 || !reader.getFormatName().equalsIgnoreCase("png")) {
                        BufferedImage source = reader.read(0);
                        double factor = Math.min(1, (double) TEXTURE_LIMIT / Math.max(width, height));
                        var scaled = new BufferedImage(Math.max(1, (int) (width * factor)),
                                Math.max(1, (int) (height * factor)),
                                source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                        Graphics2D painter = scaled.createGraphics();
                        try {
                            painter.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                            painter.drawImage(source, 0, 0, scaled.getWidth(), scaled.getHeight(), null);
                        } finally {
                            painter.dispose();
                        }
                        writeTexture(scaled, input, zip);
                        return;
                    }
                    Files.copy(input, zip);
                    return;
                } finally {
                    reader.dispose();
                }
            }
        }
        byte[] png = NativeFunc.GetInst().EncodeRelayTexture(input.toString(), TEXTURE_LIMIT);
        if (png == null) throw new IOException("Unsupported texture: " + input.getFileName());
        zip.write(png);
    }

    private static void writeTexture(BufferedImage image, Path original, ZipOutputStream zip) throws IOException {
        if (!ImageIO.write(image, "PNG", zip)) throw new IOException("PNG encoder unavailable: " + original.getFileName());
    }

    private static boolean validTexture(String path) {
        return path.matches(".+\\.(png|bmp|tga|jpg|jpeg|dds|spa|sph|webp|gif)");
    }

    private static int texturePixels(Path texture) throws IOException {
        byte[] signature = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        try (var in = Files.newInputStream(texture)) {
            byte[] header = in.readNBytes(24);
            if (header.length != 24 || !Arrays.equals(header, 0, 8, signature, 0, 8)) {
                throw new IOException("Relay texture is not normalized PNG");
            }
            var fields = ByteBuffer.wrap(header, 8, 16);
            int length = fields.getInt(), tag = fields.getInt();
            int width = fields.getInt(), height = fields.getInt();
            if (length != 13 || tag != 0x49484452 || width < 1 || height < 1
                    || width > TEXTURE_LIMIT || height > TEXTURE_LIMIT) {
                throw new IOException("Relay texture exceeds dimensions or has an invalid header");
            }
            return width * height;
        }
    }

    public static void unpack(byte[] data, Path directory) throws IOException {
        var seen = new HashSet<String>();
        int unpacked = 0, texturePixels = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            byte[] buffer = new byte[16384];
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                String name = entry.getName();
                String normalized = name.toLowerCase(Locale.ROOT);
                if (!ModelContent.validRelativePath(name) || entry.isDirectory() || seen.size() >= MAX_FILES
                        || !seen.add(normalized) || !normalized.equals("model.pmx")
                        && !validTexture(normalized)) {
                    throw new IOException("Invalid model package entry: " + name);
                }
                Path target = directory.resolve(name);
                Files.createDirectories(target.getParent());
                try (var out = Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                    for (int n; (n = zip.read(buffer)) != -1;) {
                        if ((unpacked += n) > MAX_UNPACKED) throw new IOException("Model package exceeds unpacked limit");
                        out.write(buffer, 0, n);
                    }
                }
                if (!normalized.equals("model.pmx")) {
                    texturePixels += texturePixels(target);
                    if (texturePixels > MAX_TEXTURE_PIXELS) throw new IOException("Model exceeds decoded texture budget");
                }
            }
        }
        Path core = directory.resolve("model.pmx");
        if (!Files.isRegularFile(core)) throw new IOException("Model package is missing its PMX");
        var dependencies = new HashSet<String>();
        for (String dependency : ModelContent.referencedTextures(core)) {
            String name = dependency.replace('\\', '/');
            if (ModelContent.validRelativePath(name)) dependencies.add(name.toLowerCase(Locale.ROOT));
        }
        seen.remove("model.pmx");
        if (!dependencies.containsAll(seen)) throw new IOException("Model package contains unreferenced textures");
    }
}
