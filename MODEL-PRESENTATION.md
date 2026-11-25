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
