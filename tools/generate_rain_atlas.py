"""Bake the periodic, linear-data texture pair used by the rain material modifier.

Run with Python 3 and NumPy. PNG output uses the standard library and contains no
color-space chunks. Atlas +V points down, including when rows cross the repeat seam.
"""
from pathlib import Path
import struct
import zlib

import numpy as np


SIZE = 512
SS = 3
TRUNKS = 19
FEEDERS = 53
RNG_SEED = 20390521


def periodic_relief(rng):
    """Periodic correlated texture, with both broad deflection and fine pinning."""
    relief = np.zeros((SIZE, SIZE), dtype=np.float64)
    frequencies = np.fft.fftfreq(SIZE)
    radius = np.hypot(frequencies[:, None], frequencies[None, :])
    for scale, strength in ((30, 8.5), (10, 2.6), (3, 0.45)):
        field = np.fft.fft2(rng.normal(size=relief.shape))
        field *= np.exp(-0.5 * (radius * scale * 2.0) ** 2)
        field = np.fft.ifft2(field).real
        relief += field * (strength / field.std())
    return (np.roll(relief, -1, axis=1) - np.roll(relief, 1, axis=1)) * 0.5


def walk(rng, deflection, wet, start, length, closed):
    x, y0 = start
    velocity = jog = 0.0
    positions = [x]
    merged = None
    for step in range(1, length + 1):
        y = (y0 + step) % SIZE
        if rng.random() < 0.025:
            jog += rng.uniform(-0.55, 0.55)
        jog *= 0.72
        # Nearby wet tracks have lower resistance. Converge into one channel.
        row = wet[y]
        lookup = round(x) + np.arange(-12, 13)
        targets = row[lookup % SIZE]
        candidate = np.argmin(np.where(targets >= 0, abs(lookup - x), np.inf))
        distance = lookup[candidate] - x
        attraction = 0.0
        if not closed and targets[candidate] >= 0:
            if abs(distance) < 0.84 and step >= 10:
                merged = (y, lookup[candidate] % SIZE)
                positions.append(float(lookup[candidate]))
                break
            attraction = distance * 0.040
        surface = deflection[y, round(x) % SIZE]
        velocity = np.clip(0.76 * velocity + 0.09 * surface + jog
                           + attraction + rng.normal(0.0, 0.075), -1.05, 1.05)
        x += velocity
        positions.append(x)
    xs = np.array(positions)
    if closed:
        # Remove drift and smooth the first/last derivatives on the torus.
        xs = xs[:-1] - np.arange(length) * ((xs[-1] - xs[0]) / length)
        xs = sum(np.roll(xs, offset) * weight for offset, weight in
                 ((-2, 1), (-1, 4), (0, 6), (1, 4), (2, 1))) / 16.0
        xs = np.r_[xs, xs[0]]
    ys = y0 + np.arange(len(xs))
    return xs, ys, merged


def make_network(rng):
    wet = np.full((SIZE, SIZE), -1, dtype=int)
    phase_map = np.zeros_like(wet, dtype=np.float64)
    flux = np.zeros_like(phase_map)
    seed_map = np.zeros_like(phase_map)
    paths = []
    turns = []
    merges = 0
    deflection = periodic_relief(rng)
    for index in range(TRUNKS + FEEDERS):
        closed = index < TRUNKS
        x = (index + rng.uniform(0.12, 0.88)) * SIZE / TRUNKS if closed else rng.uniform(0.0, SIZE)
        y = 0 if closed else int(rng.integers(SIZE))
        xs, ys, merged = walk(rng, deflection, wet, (x, y),
                              SIZE if closed else int(rng.integers(72, 225)), closed)
        arc = np.r_[0.0, np.cumsum(np.hypot(np.diff(xs), np.diff(ys)))]
        seed = rng.uniform(0.013, 0.987)
        if closed:
            phase = arc / arc[-1] + rng.random()
        elif merged:
            phase = (arc - arc[-1]) / (SIZE * 1.12) + phase_map[merged]
            merges += 1
            # Use the downstream phase's clock at the junction. The upper branch retains
            # its own seed and crossfades its gate over its last few texels.
            downstream_seed = seed_map[merged]
            if not np.isclose(phase[-1], phase_map[merged]):
                raise ValueError("Tributary phase does not match its junction")
            # Increase width around the wet junction and along its downstream branch.
            for downstream in range(42):
                yy = (merged[0] + downstream) % SIZE
                around = (merged[1] + np.arange(-22, 23)) % SIZE
                hit = around[wet[yy, around] == wet[merged]]
                if len(hit):
                    flux[yy, hit] += 1.0 - downstream / 42.0
        else:
            phase = arc / (SIZE * 1.12) + rng.random()
        if not np.all(np.diff(phase) > 0):
            raise ValueError("Rain track must advance monotonically")
        width = rng.uniform(0.97, 2.55) * (1.0 if closed else 0.84)
        if len(xs) > 18:
            curvature = abs(np.diff(xs, n=2))
            for k in np.argsort(curvature)[-min(3, len(xs) // 32):] + 1:
                if rng.random() < 0.55:
                    turns.append((xs[k], float(ys[k])))
        seeds = np.full(len(xs), seed)
        if merged:
            blend = np.clip((arc[-1] - arc) / 14.0, 0.0, 1.0)
            seeds = downstream_seed + (seed - downstream_seed) * blend
        paths.append((xs, ys, phase, seeds, width, closed, merged))
        xi, yi = np.rint(xs).astype(int) % SIZE, ys % SIZE
        free = wet[yi, xi] < 0
        wet[yi[free], xi[free]] = index
        phase_map[yi[free], xi[free]] = phase[free]
        seed_map[yi[free], xi[free]] = seeds[free]
    if merges < 12:
        raise ValueError(f"Only {merges} tributaries reached an existing track")
    return paths, turns, flux, merges


def stamp(field, x, y, halfwidth, halfheight, angle, strength, owner=None, phase=0.0, seed=0.0):
    """Rasterize an ellipse using exact distances in a periodic supersampled tile."""
    spread = 1.65 * max(halfwidth, halfheight)
    ix = np.arange(int(np.floor((x - spread) * SS)), int(np.ceil((x + spread) * SS)) + 1)
    iy = np.arange(int(np.floor((y - spread) * SS)), int(np.ceil((y + spread) * SS)) + 1)
    dx = (ix[None, :] + 0.5) / SS - x
    dy = (iy[:, None] + 0.5) / SS - y
    c, s = np.cos(angle), np.sin(angle)
    radius = ((c * dx + s * dy) / halfwidth) ** 2 + ((c * dy - s * dx) / halfheight) ** 2
    cover = np.maximum(1.0 - radius, 0.0) ** 1.54 * strength
    ring = np.ix_(iy % (SIZE * SS), ix % (SIZE * SS))
    old = field[ring]
    take = cover > old
    field[ring] = np.maximum(old, cover)
    if owner is not None:
        owner[0][ring] = np.where(take, np.sin(phase * 2 * np.pi) * cover, owner[0][ring])
        owner[1][ring] = np.where(take, np.cos(phase * 2 * np.pi) * cover, owner[1][ring])
        owner[2][ring] = np.where(take, seed * cover, owner[2][ring])


def downsample(field):
    return field.reshape(SIZE, SS, SIZE, SS).mean(axis=(1, 3))


def bake():
    rng = np.random.default_rng(RNG_SEED)
    paths, turns, flux, merges = make_network(rng)
    def empty():
        return np.zeros((SIZE * SS, SIZE * SS), dtype=np.float32)

    flow, beads = empty(), empty()
    along = (empty(), empty(), empty())
    bead_seeds = (empty(), empty(), empty())
    for xs, ys, phase, seeds, width, closed, merged in paths:
        steps = np.hypot(np.diff(xs), 1.0)
        for k, speed in enumerate(steps):
            # Dense stamps form a continuous profile and leave room for AA at the thinnest sections.
            fractions = np.linspace(0.0, 1.0, int(np.ceil(speed * 2.15)), endpoint=False)
            dx = xs[k + 1] - xs[k]
            angle = -np.arctan(dx)
            t = k / (len(xs) - 1)
            taper = 1.0 if closed else min(1.0, t * 9.0) * (1.0 if merged else min(1.0, (1.0 - t) * 13.0))
            junction = flux[ys[k] % SIZE, round(xs[k]) % SIZE]
            radius = width * (0.76 + 0.35 / speed + 0.39 * junction)
            for f in fractions:
                stamp(flow, xs[k] + dx * f, ys[k] + f, radius, radius * 1.04,
                      angle, taper, along, phase[k] * (1 - f) + phase[k + 1] * f, seeds[k] * (1 - f) + seeds[k + 1] * f)

    for x, y in turns + list(rng.uniform(0.0, SIZE, (490, 2))):
        width = rng.uniform(0.9, 3.75)
        height = width * rng.uniform(0.62, 1.24)
        stamp(beads, x, y, width, height, rng.uniform(-np.pi, np.pi),
              rng.uniform(0.55, 1.0), bead_seeds, seed=rng.uniform(0.012, 0.988))

    r, b = downsample(flow), downsample(beads)
    period = np.mod(np.arctan2(downsample(along[0]), downsample(along[1])) / (2 * np.pi), 1.0)
    normal_weight = np.maximum(r, b)
    seeds = np.where(b > r, downsample(bead_seeds[2]), downsample(along[2]))
    seeds /= np.maximum(normal_weight, 1e-8)

    # Centered toroidal derivatives on the supersampled smooth relief.
    height = np.maximum(0.48 * flow, 0.73 * beads)
    du = downsample((np.roll(height, -1, axis=1) - np.roll(height, 1, axis=1)) * SS * 0.5)
    dv = downsample((np.roll(height, -1, axis=0) - np.roll(height, 1, axis=0)) * SS * 0.5)
    slopes = np.clip(np.stack((-du, -dv), axis=-1) * 2.25, -0.88, 0.88)
    thickness = np.clip(0.54 * b + 0.34 * r + np.maximum(-dv, 0.0) * 0.88, 0.0, 1.0)
    persistence = np.sqrt(r) * (0.31 + 0.51 * seeds)
    trail = np.stack((r, period, b, seeds), axis=-1)
    normal = np.dstack(((128.0 + 127.0 * slopes) / 255.0, thickness, persistence))
    verify_seams(trail, normal, paths)
    return trail, normal, merges


def verify_seams(trail, normal, paths):
    """Check actual repeat seams against interior neighbor gradients and track closure."""
    for image, channels, limit in ((trail, (0, 2), 0.18), (normal, (0, 1, 2, 3), 0.18)):
        for axis in (0, 1):
            pairs = np.abs(np.roll(image[..., channels], 1, axis=axis) - image[..., channels])
            seam = pairs.take(0, axis)
            if seam.mean() > limit or seam.mean() > pairs.mean() * 2.0 + 0.01:
                raise ValueError(f"Discontinuous atlas seam on axis {axis}")
    for xs, _, phase, _, _, closed, _ in paths:
        if closed and (xs[0] != xs[-1] or not np.isclose(phase[-1] - phase[0], 1.0)):
            raise ValueError("A periodic track does not close")
    # Validate phase on visible tracks that crosses the bottom-to-top seam.
    wraps = (trail[0, :, 0] > 0.24) & (trail[-1, :, 0] > 0.24)
    wraps &= (abs(trail[0, :, 3] - trail[-1, :, 3]) < 0.022)
    arc_step = abs((trail[0, wraps, 1] - trail[-1, wraps, 1] + 0.5) % 1.0 - 0.5)
    if len(arc_step) < 7 or np.median(arc_step) > 0.026:
        raise ValueError("Too few continuous flow phases across the vertical atlas period")


def write_png(path, image):
    pixels = np.clip(np.rint(image * 255), 0, 255).astype(np.uint8)

    def chunk(name, data):
        return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))

    # PNG rows are uploaded in order as GL +V, with no vertical flip.
    rows = b"".join(b"\x00" + row.tobytes() for row in pixels)
    header = struct.pack(">2I5B", SIZE, SIZE, 8, 6, 0, 0, 0)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
                     + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))


if __name__ == "__main__":
    textures = Path(__file__).resolve().parents[1] / "common/src/main/resources/assets/mmdskin/textures"
    textures.mkdir(parents=True, exist_ok=True)
    trail, normal, merges = bake()
    write_png(textures / "rain_trails.png", trail)
    write_png(textures / "rain_normal.png", normal)
    print(f"Baked {TRUNKS + FEEDERS} tracks with {merges} merges. Both {SIZE}x{SIZE} repeat seams passed.")
