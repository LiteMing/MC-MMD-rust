package com.shiroha.mmdskin.render.material;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import java.util.List;
import java.util.Locale;

/** MMD 模型材质定义。 */
public class ModelMaterial {
    private static final String[] FACIAL_TOKENS = {
            "eye", "eyes", "eyeline", "eyelash", "eyelid", "iris", "pupil", "brow", "eyebrow",
            "mouth", "lip", "teeth", "tooth", "tongue", "gum", "lash", "highlight", "eyeshadow",
            "瞳", "目", "眉", "睫", "口", "唇", "牙", "舌", "ハイライト", "まつげ", "くち",
            "くちびる", "アイ", "アイライン", "アイラッシュ",
            "歯", "涙", "照れ", "青ざめ", "blush", "tear"
    };

    public int tex = 0;
    public boolean hasAlpha = false;
    public String name = "";
    public String texturePath = "";
    public boolean ownsTexture = false;
    public int sphereTexture;
    public int sphereMode;
    public int toonTexture;
    public boolean pupilParallax;
    public PmxParameters pmx;
    public boolean noRain;
    public boolean emissive;
    private Boolean explicitFace;
    private float faceBlendLowerY = 1.0e9f;
    private float faceBlendUpperY = 1.0e9f;

    public void applySidecar(com.shiroha.mmdskin.asset.catalog.ModelSidecar.Material flags) {
        explicitFace = flags.face();
        if (explicitFace != null) faceShading = explicitFace ? 1 : 0;
        if (Boolean.TRUE.equals(flags.pupil()) && !Boolean.FALSE.equals(explicitFace)) faceShading = 2;
        if (flags.pupil() != null) pupilParallax = flags.pupil() && tex != 0;
        if (flags.alphaHair() != null) cachedIsAlphaHair = flags.alphaHair();
        cachedIsFacialFeature = explicitFace;
        noRain = Boolean.TRUE.equals(flags.noRain());
        emissive = Boolean.TRUE.equals(flags.emissive());
    }

    public record PmxParameters(float[] values) {
        public float edgeScale() { return values[14]; }
        public boolean hasEdge() { return values[15] != 0.0f; }
    }

    public static ModelMaterial load(NativeRenderBackendPort backend, long model, int index, List<String> keys) {
        ModelMaterial material = new ModelMaterial();
        float[] parameters = new float[16];
        if (backend.getPmxRenderMaterial(model, index, parameters)) {
            material.pmx = new PmxParameters(parameters);
        }
        material.name = backend.getMaterialName(model, index);
        String path = backend.getMaterialTexturePath(model, index);
        material.texturePath = path == null ? "" : path;
        var base = acquire(path, keys, true);
        if (base != null) {
            material.tex = base.tex;
            material.hasAlpha = base.hasAlpha;
        }
        material.sphereMode = backend.getMaterialSphereMode(model, index);
        if (material.sphereMode != 0) {
            var sphere = acquire(backend.getMaterialSphereTexturePath(model, index), keys, false);
            if (sphere != null) {
                material.sphereTexture = sphere.tex;
            } else {
                material.sphereMode = 0;
            }
        }
        int sharedToon = backend.getMaterialSharedToon(model, index);
        String toonPath = sharedToon >= 0 ? "mmdskin:toon/" + sharedToon
                : backend.getMaterialToonTexturePath(model, index);
        var toon = acquire(toonPath, keys, false);
        if (toon != null) {
            material.toonTexture = toon.tex;
        }
        String label = (material.name + " " + material.texturePath).toLowerCase(Locale.ROOT);
        material.pupilParallax = base != null && (label.contains("pupil") || label.contains("iris") || label.contains("瞳"))
                && !label.contains("highlight") && !label.contains("ハイライト");
        return material;
    }

    private static TextureRepository.Texture acquire(String path, List<String> keys, boolean diffuse) {
        if (path == null || path.isEmpty()) return null;
        var texture = diffuse ? TextureRepository.getDiffuseTexture(path) : TextureRepository.GetTexture(path);
        if (texture != null) {
            TextureRepository.addRef(path);
            keys.add(path);
        }
        return texture;
    }

    private Boolean cachedIsFacialFeature;
    private int faceShading = -1;
    private Boolean cachedIsAlphaHair;

    public int faceShading() {
        if (faceShading < 0) {
            String materialName = name == null ? "" : name.toLowerCase(Locale.ROOT);
            boolean face = materialName.contains("顔") || materialName.contains("脸") || materialName.contains("臉")
                    || materialName.equals("face") || materialName.startsWith("face_") || materialName.startsWith("face ");
            faceShading = containsFacialToken(materialName) ? 2 : face ? 1 : 0;
        }
        return faceShading;
    }

    public void setFaceBlendRange(float lowerY, float upperY) {
        if (Float.isFinite(lowerY) && Float.isFinite(upperY) && lowerY < upperY) {
            faceBlendLowerY = lowerY;
            faceBlendUpperY = upperY;
        }
    }

    public float faceBlendLowerY() {
        return faceBlendLowerY;
    }

    public float faceBlendUpperY() {
        return faceBlendUpperY;
    }

    public boolean isFacialFeature() {
        if (cachedIsFacialFeature == null) {
            cachedIsFacialFeature = faceShading() != 0 || containsFacialToken(texturePath);
        }
        return cachedIsFacialFeature;
    }

    public boolean isAlphaHair() {
        if (cachedIsAlphaHair == null) {
            String materialName = name == null ? "" : name.toLowerCase(Locale.ROOT);
            cachedIsAlphaHair = hasAlpha && (materialName.contains("髪") || materialName.contains("髮")
                    || materialName.contains("发") || materialName.contains("hair") || materialName.contains("bangs"));
        }
        return cachedIsAlphaHair;
    }

    private static boolean containsFacialToken(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        String normalized = value.toLowerCase(Locale.ROOT);
        for (String token : FACIAL_TOKENS) {
            if (normalized.contains(token)) {
                return true;
            }
        }
        return false;
    }
}
