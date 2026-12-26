# Model Sidecar and private relay

Add an optional UTF-8 file named `model.mmdskin.json` beside the selected model. MMDskin applies it in memory. The original PMX and texture files are read-only inputs.

```json
{
  "scale": { "multiplier": 0.9, "height": "short" },
  "sockets": {
    "rightHand": { "offset": [0, 0.15, 0], "rot": [0, 8, 0], "scale": 1 },
    "back": { "bone": "上半身2", "offset": [0, 0, -1.8] }
  },
  "materials": {
    "顔": { "face": true, "noRain": true },
    "1": { "pupil": true },
    "髪": { "alphaHair": true },
    "飾り": { "emissive": true }
  },
  "physics": {
    "collisionExclusions": [[12, 15]],
    "dampingMultiplier": 1.15,
    "inertiaMultiplier": 0.8
  },
  "sharingPolicy": "private"
}
```

Height tiers are `short`, `normal`, and `tall`. The pack can supply a PMX substitute per tier in `3d-skin/public-fallback/<tier>/`. Socket keys are `leftHand`, `rightHand`, `back`, and `waist`. Rotations use XYZ Euler degrees and offsets use model units. Collision exclusions use zero-based PMX rigid body indices. Material keys match the exact name or zero-based index. The Toon shader consumes the rain and emissive flags.

`private` is the default sharing policy for the model. `relay_allowed` permits a private server to relay the model to a tracking peer when the peer requests it. `public_manifest` is reserved for a future manifest provider. The lightweight Sidecar and active custom VMD use independent asset hashes and size limits.

Set `enablePrivateModelRelay=true` in `<world>/serverconfig/mmdskin-relay.properties` and restart the server to enable PMX relay. `maxModelUploadMiB` defaults to 12 and `perPlayerKiBPerSecond` caps each player’s upload and download bandwidth in increments of 480 KiB/s. The relay normalizes referenced textures to PNG with a 1024-pixel long-edge limit. Downloaded assets live under `3d-skin/net-cache/<sha256>/`, separate from installed models and global animations.

## Optional two-tone skin shading

To give PMX skin a light-driven color boundary, add the same `skinRamp` object to both the body and face material entries. Keep their existing texture settings. The following example uses placeholder material names.

```json
{
  "materials": {
    "Body": {
      "skinRamp": { "body": [0.94, 0.82, 0.79, 0.7], "face": [1, 0.89, 0.83, 0.55] }
    },
    "Face": {
      "face": true,
      "skinRamp": { "body": [0.94, 0.82, 0.79, 0.7], "face": [1, 0.89, 0.83, 0.55] }
    }
  }
}
```

Each array contains three linear RGB shadow multipliers in the range 0 to 1 and a threshold strictly between 0 and 1. A surface enters shadow when `0.5 * dot(normal, lightDirection) + 0.5` falls below the threshold. Higher thresholds expand the shadow. The renderer blends the two responses at the neck. This mode uses normal maps, skips dry skin specular and rim highlights, and keeps weather effects.

Both arrays are required. Omit `skinRamp` to keep the default Toon shading. Emissive materials, facial features, and materials with dedicated Toon textures, packed PBR maps, face SDFs or hair anisotropy maps retain their existing shading. Shader packs can add their own lighting after the Iris material stage.

Neck color matching works independently of this option. When three or more pairs of corresponding face and neck vertices supply usable colors, the renderer samples those pairs. Otherwise it uses the lower face and nearby neck samples.

## World light

Set `"toonWorldKeyLightEnabled": true` in `config/MmdSkin/config.json` to direct the native third-person Toon key toward the sun or moon. Sky exposure, elevation and rain control its influence. Face shading and face SDF share a softer light direction. The setting defaults to false. Fixed-time dimensions, special skies, mirrors, first person and shader packs keep their existing lighting.

## Face skin

The renderer recognizes prefixed numbered face materials such as `rig_m_face_00` and `rig.face01`. Facial feature tokens take precedence. Exporters can set `"face": true` on skin or `"face": false` on a non-skin material to override name detection. This classification also supplies the head bounds for smooth face lighting.

## Local bangs transparency and eyes over bangs

Both effects default to off. Merge the desired roles into the existing `materials` entries in `model.mmdskin.json`. An index takes priority over an exact material name. The sidecar limit is 32 KiB and the parser reads up to 512 material entries.

```json
{
  "materials": {
    "Bangs": { "frontHair": true, "faceTransparency": 0.42 },
    "Brows": { "overHair": { "opacity": 0.65 } },
    "Upper lashes": { "overHair": { "opacity": 0.58 } },
    "12": { "overHair": { "opacity": 0.48 } }
  }
}
```

- `frontHair` accepts boolean `true` on a dedicated bangs material. Split bangs from back hair and accessories before export if they share a material. This flag takes priority when both roles occur on one entry.
- `faceTransparency` on `frontHair` reduces the color opacity of bangs over visible facial pixels of the same model. It requires recognized face skin and fitted head bounds. Finite numbers clamp to 0–1. Zero, invalid or missing values disable it. The reduction is strongest near the tips and fades toward the roots and at side angles. Opaque bangs retain depth coverage. This works independently of `overHair`.
- `overHair.opacity` multiplies the visible feature's existing material and texture alpha. Finite numeric values clamp to 0–1. Zero, missing or invalid values disable that feature. Set each iris, eye white, lash or brow material separately. `pupil` and `alphaHair` are independent.

Native Toon draws features over visible bangs on the same model after the translucent pass. The overlay fades with the head's viewing angle from full strength at about 32 degrees to zero at about 78 degrees. Opaque surfaces use scene depth and transparent surfaces follow Toon draw order. A recognized head bone (`頭`, `head` or `Head`) is required.

Forge requests a shared stencil bit at the next client tick. Local transparency requests a second bit on demand. If unavailable, eyes and brows can still use the first bit. Both regular and multisampled Toon targets check for a usable stencil attachment. Both effects skip Fabric 1.20.1 (no shared bit allocator), active Iris/Oculus shader packs, targets with an active stencil test, first-person body draws, mirrored views, glowing models, shadow passes, picking and outlines.

## Equipment inventory icons

Bake a square PNG beside each equipment PMX with Python 3.9+, NumPy and Pillow.

```sh
python tools/bake_equipment_icon.py --size 64 --yaw 20 --pitch -10 path/to/coat.pmx
```

The result is `coat.pmx.icon.png`. Re-bake after editing the mesh, materials or textures, then run `/mmd reload`. The tool accepts multiple PMX paths and sizes 32, 64 or 128.

GUI slots resolve the displayed ItemStack using the current avatar's main-hand binding, then try the off-hand binding if absent. Each lookup uses the avatar's `equipment.json` first, then `3d-skin/Equipment/defaults.json` with matching keys overridden by `defaults.local.json`. The same `#variant` suffix derived from the stack's `rest_garment` tag selects the model in hand and its icon.

The GUI draws a cached PNG. The hand renderer loads the full model. The original item icon appears while loading and when the model or PNG is missing, the PNG predates the model, or decoding fails. PNGs must be square, at most 128 pixels per side and at most 128 KiB. The cache holds up to 256 entries with four pending reads at a time.

## Garment motion (PMX)

Enable **Sleeve and Skirt Anti-Clipping** in the client physics settings (`garmentContactEnabled`, off by default). Saving the setting reloads models. This option requires physics and works independently of Lightweight Anti-Clipping.

Set `physics.sleeveRoots` to one or two distinct PMX bone names, one per sleeve. For example, `"sleeveRoots": ["Sleeve.L", "Sleeve.R"]` enables smoothing of dynamic bones in those branches relative to their attachment. Each name can contain up to 96 characters. The default is an empty list. Reload the model after changing the roots.

For sleeve/skirt contact, also set `physics.skirtRoots` to 3–32 distinct bones around the waist, one per descending skirt chain. Each chain should have a single child at each level. The solver uses up to 16 shared levels and estimates the skirt radius from the animated rings. Missing, overlapping or degenerate rings disable skirt correction. The 96-character name limit also applies here. The solver rotates the dynamic sleeve branches about the sleeve roots in model space after Bullet simulation. With two sleeve roots and a valid skirt, nearby sleeves also separate along the line between the attachments. The waist radius sets the contact range. The combined rotation is capped at 0.85 radians. It assumes an upright Y axis. This is an approximate clearance constraint, so folds and the seams at the arms can still intersect.

## Local surface color

Server scripts can call `SurfaceCanvasApi.stampPaint(entity, model, material, brush, ax, ay, az, bx, by, bz, radius, strength, rgb, seed)`. Use the effective model ID and the PMX material name from the pick. Coordinates and radius use undeformed PMX units.

Each patch multiplies the sampled texture color inside a soft ellipsoid before lighting and weather shading. Opacity and grain range from 0 to 1. The seed fixes the grain pattern to the skin. A zero fade duration keeps the patch until cleared. Reusing the same key on the same entity and model updates it. `clear(entity, model, key)` removes one patch. The limit is 16 live patches per entity, ordered by ascending priority and then key. The call returns false when a new patch exceeds this limit or the input is invalid.

The Toon and patched Iris material passes draw overlays. Scripts own persistence and synchronization with other clients.

