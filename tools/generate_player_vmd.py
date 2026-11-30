"""Regenerate the fork's stock player VMDs without external motion assets."""
from collections import defaultdict
from math import cos, radians, sin
from pathlib import Path
import struct
import sys


ASSETS = Path(__file__).resolve().parents[1] / "common/src/main/resources/assets/mmdskin/default_anim"
CURVE = bytes([22] * 4 + [0] * 4 + [105] * 4 + [127] * 4 + [0] * 48)
ZERO = (0.0, 0.0, 0.0)
HANDS = (("右", 1), ("左", -1))


def quaternion(euler):
    x, y, z = (radians(angle) / 2 for angle in euler)
    a, b, c = (cos(angle) for angle in (x, y, z))
    d, e, f = (sin(angle) for angle in (x, y, z))
    return (d*b*c - a*e*f, a*e*c + d*b*f, a*b*f - d*e*c, a*b*c + d*e*f)


def key(bone, frame, rotation=ZERO, translation=ZERO):
    name = bone.encode("cp932")
    if len(name) > 15:
        raise ValueError(bone)
    return struct.pack("<15sI7f", name, frame, *translation, *quaternion(rotation)) + CURVE


def write_motion(path, keys, header=None, tail=None):
    header = header or struct.pack("<30s20s", b"Vocaloid Motion Data 0002", b"MMDSkin")
    tail = tail if tail is not None else bytes(20)
    path.write_bytes(header + struct.pack("<I", len(keys)) + b"".join(keys) + tail)


def hand_pose(side, direction, grip):
    for finger in ("人指", "中指", "薬指", "小指"):
        for joint, bend in zip("１２３", (grip, grip * 0.7, grip * 0.4)):
            yield side + finger + joint, (0, 0, direction * bend)
    yield side + "親指１", (0, -direction * grip * 0.6, 0)
    yield side + "親指２", (0, 0, direction * grip * 0.35)


def neutral_pose():
    yield "下半身", ZERO
    yield "上半身2", ZERO
    for side, direction in HANDS:
        yield side + "肩", ZERO
        yield side + "手首", ZERO
        yield from hand_pose(side, direction, 8)


def complete_tracks(path):
    data = path.read_bytes()
    count, = struct.unpack_from("<I", data, 50)
    end = 54 + count * 111
    keys = [data[offset:offset+111] for offset in range(54, end, 111)]
    names = {record[:15].rstrip(b"\0") for record in keys}
    for bone, rotation in neutral_pose():
        if bone.encode("cp932") not in names:
            keys.append(key(bone, 0, rotation))
    write_motion(path, keys, data[:50], data[end:])


# frame, pelvis lift, body lean, elbow bend, arm drop, right foot lift, left foot lift, foot spread
STAND = (0.0, 4, 16, 51, 0.0, 0.0, 0.05)
TOUCHDOWN = (0.08, 10, 23, 44, 0.0, 0.0, 0.10)
HOP = (
    (0, *STAND),
    (2, -0.16, 12, 23, 46, 0.04, 0.04, 0.16),
    (5, 0.16, 7, 29, 39, 0.72, 0.48, 0.35),
    (8, 0.24, 5, 33, 35, 1.10, 0.74, 0.45),
    (11, 0.18, 7, 29, 38, 0.70, 0.49, 0.33),
    (14, 0.10, 9, 25, 42, 0.24, 0.18, 0.19),
    (16, *TOUCHDOWN),
)
FALL = (
    (0, 0.14, 9, 28, 40, 0.43, 0.28, 0.25),
    (10, 0.18, 12, 31, 36, 0.53, 0.35, 0.38),
    (20, 0.14, 9, 28, 40, 0.43, 0.28, 0.25),
)
LAND = (
    (0, *TOUCHDOWN),
    (3, -0.50, 20, 33, 42, 0.0, 0.0, 0.10),
    (7, -0.14, 9, 23, 48, 0.0, 0.0, 0.08),
    (11, *STAND),
)


def air_motion(name, frames):
    tracks = defaultdict(list)
    for frame, lift, lean, bend, drop, right, left, spread in frames:
        tracks["センター"].append(key("センター", frame, translation=(0, lift, 0)))
        for bone, tilt in (("下半身", -lean * 0.3), ("上半身", lean),
                           ("上半身2", -lean * 0.18), ("首", -lean * 0.35)):
            tracks[bone].append(key(bone, frame, (tilt, 0, 0)))
        for (side, direction), foot in zip(HANDS, (right, left)):
            arm = side + "腕"
            elbow = side + "ひじ"
            ik = side + "足ＩＫ"
            tracks[arm].append(key(arm, frame, (-lean * 0.65, direction * 5, direction * drop)))
            tracks[elbow].append(key(elbow, frame, (0, -direction * bend, 0)))
            tracks[ik].append(key(ik, frame, translation=(0, foot, direction * spread)))
    for bone, rotation in neutral_pose():
        if bone not in tracks:
            tracks[bone].append(key(bone, 0, rotation))
    write_motion(ASSETS / (name + ".vmd"), [record for frames in tracks.values() for record in frames])


ARM_BONES = ("腕", "ひじ", "手首")
CARRY_ARM = ((-1, 1, 6), (2, -34, 53), (-43, -4, 14))
# Shoulder, elbow, wrist in VMD axes. Empty hands rest at different heights.
WEAPON_ARM = ((11, 7, 36), (5, -37, 2), (-10, 17, 28))
SHIELD_ARM = ((16, 10, 40), (3, -68, 9), (-5, 10, 8))
RANGED_CARRY_ARM = ((7, 6, 42), (3, -31, 3), (-5, 10, 15))
POLEARM_CARRY_ARM = ((8, 2, 39), (4, -50, 5), (-4, 10, -3))
EMPTY_GUARD = {
    "右": ((4, 5, 42), (2, -19, 3), (-4, 1, 5)),
    "左": ((-5, -2, 47), (-2, -9, 2), (1, -2, -3)),
}
OVERHEAD_THROW_ARM = ((-8, 1, -59), (-33, 13, -79), (34, -22, 15))

ITEM_SWING_PHASES = {
    "item": (
        (0, ((8, 2, 38), (3, -38, 5), (-8, 10, 17))),
        (4, ((14, -22, 53), (7, -58, 8), (-11, 15, 25))),
        (8, ((6, 21, 4), (5, -23, -4), (8, -7, -24))),
        (12, ((-4, 30, -23), (-7, -15, -8), (12, -14, -20))),
        (17, ((8, 2, 38), (3, -38, 5), (-8, 10, 17))),
    ),
    "sword": (
        (0, ((12, -5, 42), (3, -40, 5), (-8, 9, 16))),
        (4, ((14, -25, 56), (8, -56, 8), (-8, 18, 28))),
        (8, ((6, 18, 4), (4, -24, -4), (8, -8, -28))),
        (12, ((-4, 28, -27), (-8, -15, -8), (13, -18, -22))),
        (17, ((12, -5, 42), (3, -40, 5), (-8, 9, 16))),
    ),
    "axe": (
        (0, ((14, -8, 38), (4, -42, 6), (-9, 13, 18))),
        (5, ((30, -32, 28), (-4, -72, 10), (-12, 15, 18))),
        (8, ((12, 10, -8), (10, -20, -4), (12, -8, -16))),
        (12, ((-2, 22, -22), (-6, -18, -6), (10, -10, -14))),
        (17, ((14, -8, 38), (4, -42, 6), (-9, 13, 18))),
    ),
    "pickaxe": (
        (0, ((12, 2, 40), (6, -42, 8), (-9, 8, 15))),
        (5, ((26, -20, 52), (-2, -66, 10), (-14, 16, 25))),
        (8, ((10, 22, 2), (12, -27, -6), (8, -6, -23))),
        (12, ((-2, 30, -22), (-8, -14, -8), (12, -14, -16))),
        (17, ((12, 2, 40), (6, -42, 8), (-9, 8, 15))),
    ),
    "shovel": (
        (0, ((10, 4, 40), (5, -40, 5), (-8, 8, 14))),
        (5, ((27, -28, 45), (-4, -63, 7), (-12, 16, 22))),
        (8, ((8, 17, -4), (9, -22, -5), (10, -8, -18))),
        (12, ((-4, 26, -25), (-7, -16, -7), (12, -13, -18))),
        (17, ((10, 4, 40), (5, -40, 5), (-8, 8, 14))),
    ),
    "hoe": (
        (0, ((10, 1, 39), (4, -39, 4), (-8, 9, 15))),
        (4, ((13, -24, 54), (8, -56, 7), (-10, 15, 24))),
        (8, ((8, 17, 2), (5, -23, -3), (7, -6, -20))),
        (12, ((-3, 25, -23), (-7, -15, -7), (11, -12, -17))),
        (17, ((10, 1, 39), (4, -39, 4), (-8, 9, 15))),
    ),
    "shield": (
        (0, ((18, 8, 40), (4, -58, 8), (-5, 12, 8))),
        (4, ((12, -12, 36), (2, -75, 8), (-7, 8, 12))),
        (7, ((-12, 4, 16), (8, -68, 2), (4, 4, -4))),
        (11, ((4, 15, 28), (4, -60, 5), (-4, 9, 7))),
        (16, ((18, 8, 40), (4, -58, 8), (-5, 12, 8))),
    ),
}


def arm_pose(side, direction, rotations):
    for bone, (x, y, z) in zip(ARM_BONES, rotations):
        yield side + bone, (x, y * direction, z * direction)


def carry_motion(name, side, direction, rotations):
    pose = [*arm_pose(side, direction, rotations), *hand_pose(side, direction, 30)]
    keys = [key(bone, frame, rotation) for bone, rotation in pose for frame in (0, 30)]
    write_motion(ASSETS / (name + ".vmd"), keys)


def item_swing_motion(category, suffix, side, direction):
    keys = []
    for frame, rotations in ITEM_SWING_PHASES[category]:
        keys.extend(key(bone, frame, rotation) for bone, rotation in arm_pose(side, direction, rotations))
    grip = 30 if category != "item" else 24
    for bone, rotation in hand_pose(side, direction, grip):
        keys.extend(key(bone, frame, rotation) for frame in (0, 17))
    write_motion(ASSETS / (category + "Swing" + suffix + ".vmd"), keys)


def item_swing_motions():
    for (side, direction), suffix in zip(HANDS, ("Right", "Left")):
        for category in ITEM_SWING_PHASES:
            item_swing_motion(category, suffix, side, direction)


def battle_idle():
    # Retain the stock idle head and shoulders while authoring the guard.
    data = (ASSETS / "idle.vmd").read_bytes()
    count, = struct.unpack_from("<I", data, 50)
    end = 54 + count * 111
    rotations = {"下半身": (0, -5, -2), "上半身": (-3, 11, 2), "上半身2": (-2, -3, 0)}
    for side, direction in HANDS:
        rotations.update(arm_pose(side, direction, EMPTY_GUARD[side]))
        rotations.update(hand_pose(side, direction, 29 if direction == 1 else 23))
    foot_positions = {"右足ＩＫ": (-0.38, 0, 0.72), "左足ＩＫ": (0.43, 0, -0.84)}
    translations = {"センター": (0.18, -0.47, -0.14), **foot_positions}
    names = {bone.encode("cp932") for bone in rotations.keys() | translations.keys()}
    keys = [data[i:i+111] for i in range(54, end, 111)
            if data[i:i+15].rstrip(b"\0") not in names]
    frames = (0, 40, 80)
    keys.extend(key(bone, frame, rotation) for bone, rotation in rotations.items() for frame in frames)
    keys.extend(key(bone, frame, translation=position)
                for bone, position in foot_positions.items() for frame in frames)
    for frame, lift in zip(frames, (0, 0.065, 0)):
        x, y, z = translations["センター"]
        keys.append(key("センター", frame, translation=(x, y + lift, z)))
    # Preserve the torso and leg motion without copying expressions from idle.
    write_motion(ASSETS / "idle_battle.vmd", keys)


def trident_charge(side, direction, suffix):
    keys = [key(bone, 0, rotation) for bone, rotation in arm_pose(side, direction, POLEARM_CARRY_ARM)]
    keys.extend(key(bone, frame, rotation) for bone, rotation in arm_pose(side, direction, OVERHEAD_THROW_ARM)
                for frame in (11, 32))
    keys.extend(key(bone, 0, rotation) for bone, rotation in hand_pose(side, direction, 36))
    write_motion(ASSETS / ("itemActive_minecraft.trident_" + suffix + "_using.vmd"), keys)


# Both weapons use a mirrored pair of arm poses. The bow hand extends while the other
# hand draws back near the cheek. The crossbow keeps both hands closer to the chest.
RANGED_POSES = {
    "bow": (
        ((36, -30, -28), (20, -25, -11), (0, 0, -18)),
        ((66, 37, 51), (168, 32, 112), (0, -10, 6)),
    ),
    "crossbow": (
        ((15, -22, 12), (23, -85, 38), (0, 14, -8)),
        ((36, 61, -20), (9, 22, -18), (0, -8, -12)),
    ),
}


def ranged_motion(weapon, direction, suffix):
    keys = [key("上半身2", 0)]
    for side, pose in zip(("右", "左") if direction == 1 else ("左", "右"), RANGED_POSES[weapon]):
        hand_direction = 1 if side == "右" else -1
        for bone, (x, y, z), ready in zip(ARM_BONES, pose,
                                          CARRY_ARM):
            keys.append(key(side + bone, 0, (ready[0], hand_direction * ready[1], hand_direction * ready[2])))
            for frame in (12, 30):
                keys.append(key(side + bone, frame, (x, direction * y, direction * z)))
        keys.extend(key(bone, 0, rotation) for bone, rotation in hand_pose(side, hand_direction, 24))
    write_motion(ASSETS / (weapon + suffix + ".vmd"), keys)
    if weapon == "bow" and direction == -1:
        write_motion(ASSETS / "itemActive_minecraft.bow_Left_using.vmd", keys)


def wave_motion():
    keys = []
    for frame, bend in ((0, -8), (6, -20), (12, 17), (18, -20), (24, 17), (30, -20), (36, -8)):
        keys.append(key("右腕", frame, (-6, 14, -35)))
        keys.append(key("右ひじ", frame, (-8, -54, -25)))
        keys.append(key("右手首", frame, (bend, 8, -5)))
        keys.extend(key(bone, frame, rotation) for bone, rotation in hand_pose("右", 1, 6))
    write_motion(ASSETS / "wave.vmd", keys)


def main():
    wave_motion()
    for path in sorted(ASSETS.glob("gait*.vmd")):
        complete_tracks(path)
    for name, frames in (("jump", HOP), ("air", FALL), ("land", LAND)):
        air_motion(name, frames)
    battle_idle()
    for (side, direction), suffix in zip(HANDS, ("Right", "Left")):
        carry_motion("carry" + suffix, side, direction, CARRY_ARM)
        carry_motion("ready" + suffix, side, direction, WEAPON_ARM)
        carry_motion("shieldReady" + suffix, side, direction, SHIELD_ARM)
        carry_motion("rangedCarry" + suffix, side, direction, RANGED_CARRY_ARM)
        carry_motion("polearmCarry" + suffix, side, direction, POLEARM_CARRY_ARM)
        trident_charge(side, direction, suffix)
        for weapon in RANGED_POSES:
            ranged_motion(weapon, direction, suffix)


if __name__ == "__main__":
    if sys.argv[1:] == ["item-swings"]:
        item_swing_motions()
    else:
        main()
