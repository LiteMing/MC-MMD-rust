"""Bake a static PMX equipment thumbnail. Requires NumPy and Pillow."""

import argparse
import json
import math
from pathlib import Path
import struct

import numpy as np
from PIL import Image, ImageFilter


def read_mesh(path):
    """Read the rest mesh and material ranges, stopping before the skeleton."""
    with path.open("rb") as stream:
        def unpack(fmt):
            return struct.unpack("<" + fmt, stream.read(struct.calcsize("<" + fmt)))

        def count():
            size, = unpack("i")
            if size < 0 or size > path.stat().st_size:
                raise ValueError("Invalid PMX array length")
            return size

        def text():
            return stream.read(count()).decode(encoding)

        if stream.read(4) != b"PMX ":
            raise ValueError("Expected PMX")
        version, header_size = unpack("fB")
        if not 2.0 <= version <= 2.11 or header_size < 8:
            raise ValueError("Unsupported PMX version")
        codec, extra_uv, index_width, texture_width, _, bone_width, _, _ = stream.read(header_size)[:8]
        encoding = ("utf-16-le", "utf-8")[codec]
        for _ in range(4):
            text()
        vertices = np.empty((count(), 8), dtype=np.float32)
        weights = (bone_width, 2 * bone_width + 4, 4 * bone_width + 16,
                   2 * bone_width + 40, 4 * bone_width + 16)
        for vertex in vertices:
            vertex[:] = unpack("8f")
            stream.seek(extra_uv * 16, 1)
            kind, = unpack("B")
            stream.seek(weights[kind] + 4, 1)
        faces = np.fromfile(stream, dtype=f"<u{index_width}", count=count()).reshape(-1, 3)
        textures = [text() for _ in range(count())]
        ranges = []
        start = 0
        for index in range(count()):
            name = text()
            text()
            color = unpack("4f")
            stream.seek(12 + 4 + 12 + 1 + 16 + 4, 1)
            texture, = unpack({1: "b", 2: "h", 4: "i"}[texture_width])
            stream.seek(texture_width + 1, 1)
            shared, = unpack("B")
            stream.seek(1 if shared else texture_width, 1)
            text()
            end = start + count() // 3
            ranges.append((index, name, color, textures[texture] if texture >= 0 else "", faces[start:end]))
            start = end
        if start != len(faces) or not len(faces) or faces.max() >= len(vertices):
            raise ValueError("Invalid PMX triangles")
        return vertices, ranges


def diffuse_texture(folder, relative):
    if not relative:
        return np.full((1, 1, 4), 255, dtype=np.uint8)
    image_path = (folder / relative.replace("\\", "/")).resolve()
    if not image_path.is_relative_to(folder.resolve()):
        raise ValueError("Texture is outside the model directory")
    with Image.open(image_path) as image:
        return np.asarray(image.convert("RGBA"))


def draw_triangle(pixels, depth, triangle, texture, color):
    size = len(depth)
    a, b, c = triangle
    left, top = np.maximum(0, np.ceil(triangle[:, :2].min(axis=0)).astype(int))
    right, bottom = np.minimum(size - 1, np.floor(triangle[:, :2].max(axis=0)).astype(int))
    if left > right or top > bottom:
        return
    ab, ac = b - a, c - a
    det = ab[0] * ac[1] - ab[1] * ac[0]
    if abs(det) < 1e-6:
        return
    y, x = np.ogrid[top:bottom + 1, left:right + 1]
    u = ((x - a[0]) * ac[1] - (y - a[1]) * ac[0]) / det
    v = ((y - a[1]) * ab[0] - (x - a[0]) * ab[1]) / det
    z = a[2] + u * ab[2] + v * ac[2]
    rows, cols = np.where((u >= 0) & (v >= 0) & (u + v <= 1) & (z < depth[y, x]))
    if not len(rows):
        return
    attributes = a[3:] + u[rows, cols, None] * ab[3:] + v[rows, cols, None] * ac[3:]
    height, width = texture.shape[:2]
    tx = (attributes[:, 3] % 1 * width).astype(int) % width
    ty = (attributes[:, 4] % 1 * height).astype(int) % height
    rgba = texture[ty, tx] * color
    rgba[:, :3] *= (0.74 + 0.36 * np.maximum(0, attributes[:, :3] @ [-0.4, 0.6, -0.7]))[:, None]
    keep = rgba[:, 3] >= 64
    py, px = rows[keep] + top, cols[keep] + left
    pixels[py, px] = rgba[keep].clip(0, 255)
    depth[py, px] = z[rows[keep], cols[keep]]


def bake(path, yaw, pitch, size):
    vertices, ranges = read_mesh(path)
    sidecar = path.with_name("model.mmdskin.json")
    materials = json.loads(sidecar.read_text("utf-8-sig")).get("materials", {}) if sidecar.exists() else {}
    sy, cy = math.sin(math.radians(yaw)), math.cos(math.radians(yaw))
    sp, cp = math.sin(math.radians(pitch)), math.cos(math.radians(pitch))
    rotation = np.array([[cy, 0, sy], [sp * sy, cp, -sp * cy], [-cp * sy, sp, cp * cy]])
    vertices[:, :3] = vertices[:, :3] @ rotation.T
    vertices[:, 3:6] = vertices[:, 3:6] @ rotation.T
    extent = size * 4
    xy = vertices[:, :2]
    span = np.ptp(xy, axis=0).max()
    if not np.isfinite(span) or span <= 0:
        raise ValueError("Empty model bounds")
    xy -= (xy.min(axis=0) + xy.max(axis=0)) / 2
    xy *= [0.90 * extent / span, -0.90 * extent / span]
    xy += (extent - 1) / 2
    pixels = np.zeros((extent, extent, 4), dtype=np.uint8)
    depth = np.full((extent, extent), np.inf)
    for index, name, color, relative, faces in ranges:
        if color[3] <= 0 or not len(faces):
            continue
        override = materials.get(str(index), materials.get(name, {}))
        texture = diffuse_texture(path.parent, override.get("pbr", {}).get("diffuse") or relative)
        for triangle in vertices[faces]:
            draw_triangle(pixels, depth, triangle, texture, color)
    image = Image.fromarray(pixels)
    bounds = image.getbbox()
    if not bounds:
        raise ValueError("No visible triangles")
    visible = image.crop(bounds)
    visible.thumbnail((size - 4, size - 4), Image.Resampling.LANCZOS)
    image = Image.new("RGBA", (size, size))
    image.paste(visible, ((size - visible.width) // 2, (size - visible.height) // 2))
    edge = Image.new("RGBA", image.size, (33, 28, 42, 255))
    edge.putalpha(image.getchannel("A").filter(ImageFilter.MaxFilter(3)))
    icon = Image.alpha_composite(edge, image)
    icon.putalpha(icon.getchannel("A").point(lambda a: 255 if a >= 100 else 0))
    output = path.with_name(path.name + ".icon.png")
    icon.save(output)
    print(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("models", nargs="+", type=Path)
    parser.add_argument("--yaw", type=float, default=20)
    parser.add_argument("--pitch", type=float, default=-10)
    parser.add_argument("--size", type=int, choices=(32, 64, 128), default=64)
    args = parser.parse_args()
    for model in args.models:
        bake(model, args.yaw, args.pitch, args.size)
