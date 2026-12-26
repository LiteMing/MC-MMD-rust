package com.shiroha.mmdskin.render.material;

import com.shiroha.mmdskin.asset.catalog.ModelSidecar;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import java.util.List;
import java.util.Locale;

/** MMD 模型材质定义。 */
public class ModelMaterial {
    // Exporters often prefix the skin material with a rig or material namespace.
    private static final java.util.regex.Pattern NUMBERED_FACE =
            java.util.regex.Pattern.compile(".*[_. -]face[_. -]?[0-9]+(?:[.][0-9]+)?");
    private static final String[] FACIAL_TOKENS = {
            "eye", "eyes", "eyeline", "eyelash", "eyelid", "iris", "pupil", "brow", "eyebrow",
            "mouth", "lip", "teeth", "tooth", "tongue", "gum", "lash", "highlight", "eyeshadow",
            "瞳", "目", "眉", "睫", "口", "唇", "牙", "舌", "ハイライト", "まつげ", "くち",
            "くちびる", "アイ", "アイライン", "アイラッシュ",
            "歯", "涙", "照れ", "青ざめ", "blush", "tear"
    };

    public int tex = 0;
    public boolean hasAlpha = false;
    public int materialIndex = -1;
    public String name = "";
    public String texturePath = "";
    private String diffuseTexturePath = "";
    public boolean ownsTexture = false;
    public int sphereTexture;
    public int sphereMode;
    public int toonTexture;
    public int pbrNormal, pbrPacked, emissionTexture, faceSdfTexture, hairAnisoTexture;
    public PbrMaterialMaps pbrMaps = PbrMaterialMaps.EMPTY;
    private float generatedToonWarmth;
    public boolean pupilParallax;
    private boolean authoredPupilParallax;
    public PmxParameters pmx;
    public boolean noRain;
    public boolean frontHair;
    public float overHairOpacity;
    public float faceTransparency;
    public boolean suppressPackNormal;
    public boolean emissive;
    public boolean emissionDisabled;
    boolean faceShadowOverlay;

    public boolean isFaceShadowOverlay() { return faceShadowOverlay; }
    private Boolean explicitFace;
    private ModelSidecar.SkinRamp skinRamp;

    public ModelSidecar.SkinRamp skinRamp() {
        // An authored Toon, SDF, hair or packed material keeps its original lighting.
        return skinRamp != null && pmx != null && !emissive && faceShading() != 2
                && toonTexture == 0 && pbrPacked == 0 && faceSdfTexture == 0 && hairAnisoTexture == 0
                ? skinRamp : null;
    }
    private float faceBlendLowerY = 1.0e9f;
    private float faceBlendUpperY = 1.0e9f;
    private float faceColorMatchR = 1.0f;
    private float faceColorMatchG = 1.0f;
    private float faceColorMatchB = 1.0f;
    private float neckBlendCenterX = 0.0f;
    private float neckBlendCenterZ = 0.0f;
    private float neckBlendInnerRadius = 0.0f;
    private float neckBlendOuterRadius = 0.0f;
    private float faceEllipsoidCenterX = 0.0f;
    private float faceEllipsoidCenterY = 0.0f;
    private float faceEllipsoidCenterZ = 0.0f;
    private float faceEllipsoidInvRadiusX = 0.0f;
    private float faceEllipsoidInvRadiusY = 0.0f;
    private float faceEllipsoidInvRadiusZ = 0.0f;

    public void applySidecar(com.shiroha.mmdskin.asset.catalog.ModelSidecar.Material flags) {
        faceShading = -1;
        // A new classification invalidates geometry derived from the previous face selection.
        faceShadowOverlay = false;
        faceBlendLowerY = faceBlendUpperY = 1.0e9f;
        faceColorMatchR = faceColorMatchG = faceColorMatchB = 1.0f;
        neckBlendCenterX = neckBlendCenterZ = neckBlendInnerRadius = neckBlendOuterRadius = 0.0f;
        faceEllipsoidCenterX = faceEllipsoidCenterY = faceEllipsoidCenterZ = 0.0f;
        faceEllipsoidInvRadiusX = faceEllipsoidInvRadiusY = faceEllipsoidInvRadiusZ = 0.0f;
        cachedIsAlphaHair = null;
        explicitFace = flags.face();
        skinRamp = flags.skinRamp();
        if (explicitFace != null) faceShading = explicitFace ? 1 : 0;
        if (Boolean.TRUE.equals(flags.pupil()) && !Boolean.FALSE.equals(explicitFace)) faceShading = 2;
        pupilParallax = flags.pupil() != null ? flags.pupil() && tex != 0 : authoredPupilParallax;
        if (flags.alphaHair() != null) cachedIsAlphaHair = flags.alphaHair();
        cachedIsFacialFeature = explicitFace;
        noRain = Boolean.TRUE.equals(flags.noRain());
        frontHair = flags.frontHair();
        faceTransparency = frontHair ? flags.faceTransparency() : 0;
        overHairOpacity = flags.overHair() == null ? 0 : flags.overHair().opacity();
        suppressPackNormal = flags.pbr() != null && (Boolean.FALSE.equals(flags.pbr().enabled())
                || !flags.pbr().normal().isEmpty());
        emissive = Boolean.TRUE.equals(flags.emissive());
        emissionDisabled = Boolean.FALSE.equals(flags.emissive());
    }

    public record PmxParameters(float[] values) {
        public float edgeScale() { return values[14]; }
        public boolean hasEdge() { return values[15] != 0.0f; }
    }

    public void bindPbrMaps(PbrMaterialMaps maps, List<String> textureKeys) {
        if (maps.equals(pbrMaps)) return;
        pbrNormal = replaceMap(pbrMaps.normal(), pbrNormal, maps.normal(), textureKeys);
        pbrPacked = replaceMap(pbrMaps.packed(), pbrPacked, maps.packed(), textureKeys);
        emissionTexture = replaceMap(pbrMaps.emission(), emissionTexture, maps.emission(), textureKeys);
        faceSdfTexture = replaceMap(pbrMaps.faceSdf(), faceSdfTexture, maps.faceSdf(), textureKeys);
        hairAnisoTexture = replaceMap(pbrMaps.hairAniso(), hairAnisoTexture, maps.hairAniso(), textureKeys);
        pbrMaps = maps;
    }

    public void bindDiffuseTexture(String path, List<String> textureKeys) {
        String next = path == null ? "" : path;
        if (diffuseTexturePath.equals(next)) return;
        var texture = acquire(next, textureKeys, true);
        if (tex != 0 && !diffuseTexturePath.isEmpty()) {
            TextureRepository.release(diffuseTexturePath);
            textureKeys.remove(diffuseTexturePath);
        }
        diffuseTexturePath = next;
        tex = texture == null ? 0 : texture.tex;
        hasAlpha = texture != null && texture.hasAlpha;
        cachedIsAlphaHair = null;
        cachedIsFacialFeature = explicitFace;
        updateGeneratedToonWarmth(texture);
    }

    public String diffuseTexturePath() {
        return diffuseTexturePath;
    }

    private static int replaceMap(String previous, int id, String next, List<String> keys) {
        if (previous.equals(next)) return id;
        var texture = acquire(next, keys, false);
        if (id != 0) {
            TextureRepository.release(previous);
            keys.remove(previous);
        }
        return texture == null ? 0 : texture.tex;
    }

    public static ModelMaterial load(NativeRenderBackendPort backend, long model, int index, List<String> keys) {
        ModelMaterial material = new ModelMaterial();
        material.materialIndex = index;
        float[] parameters = new float[16];
        if (backend.getPmxRenderMaterial(model, index, parameters)) {
            material.pmx = new PmxParameters(parameters);
        }
        material.name = backend.getMaterialName(model, index);
        String path = backend.getMaterialTexturePath(model, index);
        material.texturePath = path == null ? "" : path;
        var base = acquire(path, keys, true);
        material.diffuseTexturePath = material.texturePath;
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
        material.updateGeneratedToonWarmth(base);
        String label = (material.name + " " + material.texturePath).toLowerCase(Locale.ROOT);
        material.pupilParallax = base != null && (label.contains("pupil") || label.contains("iris") || label.contains("瞳"))
                && !label.contains("highlight") && !label.contains("ハイライト");
        material.authoredPupilParallax = material.pupilParallax;
        return material;
    }

    private void updateGeneratedToonWarmth(TextureRepository.Texture texture) {
        if (pmx == null || toonTexture != 0) return;
        int rgb = texture != null ? texture.representativeRgb : 0xFFFFFF;
        float red = pmx.values()[0] * ((rgb >>> 16) & 255);
        float blue = pmx.values()[2] * (rgb & 255);
        generatedToonWarmth = Math.max(0f, Math.min(1f, 3f * (red - blue) / Math.max(32f, Math.max(red, blue))));
    }

    /** A negative value selects the original material shading. Sidecar flags may change after load. */
    public float autoToonWarmth() {
        return pmx != null && toonTexture == 0 && !emissive && faceShading() == 0 ? generatedToonWarmth : -1f;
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
            String materialName = name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
            boolean face = materialName.contains("顔") || materialName.contains("脸") || materialName.contains("臉")
                    || materialName.equals("面") || materialName.equals("face")
                    || materialName.matches("face[0-9]+") || NUMBERED_FACE.matcher(materialName).matches()
                    || materialName.startsWith("face_") || materialName.startsWith("face ");
            faceShading = containsFacialToken(materialName) || materialName.equals("face-expression") ? 2 : face ? 1 : 0;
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

    public void setFaceColorMatch(float r, float g, float b) {
        if (Float.isFinite(r) && Float.isFinite(g) && Float.isFinite(b)) {
            faceColorMatchR = r;
            faceColorMatchG = g;
            faceColorMatchB = b;
        }
    }

    public float faceColorMatchR() { return faceColorMatchR; }
    public float faceColorMatchG() { return faceColorMatchG; }
    public float faceColorMatchB() { return faceColorMatchB; }

    public void setNeckBlendBounds(float centerX, float centerZ, float innerRadius, float outerRadius) {
        if (Float.isFinite(centerX) && Float.isFinite(centerZ)
                && Float.isFinite(innerRadius) && Float.isFinite(outerRadius)
                && innerRadius > 0.0f && outerRadius > innerRadius) {
            neckBlendCenterX = centerX;
            neckBlendCenterZ = centerZ;
            neckBlendInnerRadius = innerRadius;
            neckBlendOuterRadius = outerRadius;
        }
    }

    public float neckBlendCenterX() { return neckBlendCenterX; }
    public float neckBlendCenterZ() { return neckBlendCenterZ; }
    public float neckBlendInnerRadius() { return neckBlendInnerRadius; }
    public float neckBlendOuterRadius() { return neckBlendOuterRadius; }

    public void setFaceEllipsoid(float centerX, float centerY, float centerZ,
                                 float invRadiusX, float invRadiusY, float invRadiusZ) {
        if (Float.isFinite(centerX) && Float.isFinite(centerY) && Float.isFinite(centerZ)
                && Float.isFinite(invRadiusX) && Float.isFinite(invRadiusY) && Float.isFinite(invRadiusZ)
                && invRadiusX > 0.0f && invRadiusY > 0.0f && invRadiusZ > 0.0f) {
            faceEllipsoidCenterX = centerX;
            faceEllipsoidCenterY = centerY;
            faceEllipsoidCenterZ = centerZ;
            faceEllipsoidInvRadiusX = invRadiusX;
            faceEllipsoidInvRadiusY = invRadiusY;
            faceEllipsoidInvRadiusZ = invRadiusZ;
        }
    }

    public boolean hasFaceEllipsoid() {
        return faceEllipsoidInvRadiusX > 0.0f && faceEllipsoidInvRadiusY > 0.0f && faceEllipsoidInvRadiusZ > 0.0f;
    }

    public float faceEllipsoidCenterX() { return faceEllipsoidCenterX; }
    public float faceEllipsoidCenterY() { return faceEllipsoidCenterY; }
    public float faceEllipsoidCenterZ() { return faceEllipsoidCenterZ; }
    public float faceEllipsoidInvRadiusX() { return faceEllipsoidInvRadiusX; }
    public float faceEllipsoidInvRadiusY() { return faceEllipsoidInvRadiusY; }
    public float faceEllipsoidInvRadiusZ() { return faceEllipsoidInvRadiusZ; }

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
