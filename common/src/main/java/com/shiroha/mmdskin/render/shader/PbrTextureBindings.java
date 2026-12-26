package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.render.material.ModelMaterial;
import static org.lwjgl.opengl.GL46C.*;

/** Optional material maps, scoped to this program's model draw. */
final class PbrTextureBindings {
    final int normalSampler, packedSampler, emissionSampler, styleSampler;
    private final int styleMode;
    private final int skinBody, skinFace;
    private boolean skinActive;
    private final int flags, suppressPackNormal, emissionMode;
    private final int[] units = {-1, -1, -1, -1}, previousTextures = new int[4], previousSamplers = new int[4];
    private final int[] bound = {-1, -1, -1, -1};

    PbrTextureBindings(int program) {
        normalSampler = glGetUniformLocation(program, "mmdNormalMap");
        packedSampler = glGetUniformLocation(program, "mmdPackedMap");
        emissionSampler = glGetUniformLocation(program, "mmdEmissionMap");
        emissionMode = glGetUniformLocation(program, "mmdEmissionMode");
        styleSampler = glGetUniformLocation(program, "mmdStyleMap");
        styleMode = glGetUniformLocation(program, "mmdStyleMapMode");
        skinBody = glGetUniformLocation(program, "mmdSkinBody");
        skinFace = glGetUniformLocation(program, "mmdSkinFace");
        flags = glGetUniformLocation(program, "mmdPbrMaps");
        suppressPackNormal = glGetUniformLocation(program, "mmdSuppressPackNormal");
    }

    void setUnits(int normal, int packed, int emission, int style) {
        units[3] = style;
        glUniform1i(styleSampler, Math.max(0, style));
        units[0] = normal;
        units[1] = packed;
        units[2] = emission;
        glUniform1i(normalSampler, Math.max(0, normal));
        glUniform1i(packedSampler, Math.max(0, packed));
        glUniform1i(emissionSampler, Math.max(0, emission));
    }

    void bind(ModelMaterial material) {
        // Upload before the texture cache shortcut, including the first ordinary draw after skin.
        var ramp = material.skinRamp();
        if (ramp != null) {
            var body = ramp.body();
            var face = ramp.face();
            glUniform4f(skinBody, body.red(), body.green(), body.blue(), body.step());
            glUniform4f(skinFace, face.red(), face.green(), face.blue(), face.step());
            skinActive = true;
        } else if (skinActive) {
            glUniform4f(skinBody, 0f, 0f, 0f, 0f);
            glUniform4f(skinFace, 0f, 0f, 0f, 0f);
            skinActive = false;
        }
        boolean normal = units[0] >= 0 && material.pbrNormal != 0;
        boolean packed = units[1] >= 0 && material.pbrPacked != 0;
        boolean mapped = units[2] >= 0 && material.emissionTexture != 0 && !material.emissionDisabled;
        int fallback = material.emissive && material.pbrMaps.emission().isEmpty() ? 1 : 0;
        glUniform1i(emissionMode, mapped ? 2 : fallback);
        glUniform1i(suppressPackNormal, material.suppressPackNormal ? 1 : 0);
        glUniform2i(flags, normal ? (material.pbrMaps.flipNormalY() ? -1 : 1) : 0,
                packed ? material.pbrMaps.layout().ordinal() : 0);
        int mode = 0, style = 0;
        if (units[3] >= 0 && material.faceShading() == 1 && material.faceSdfTexture != 0) {
            mode = 1;
            style = material.faceSdfTexture;
        } else if (units[3] >= 0 && material.faceShading() == 0 && material.hairAnisoTexture != 0) {
            mode = 2;
            style = material.hairAnisoTexture;
        }
        glUniform1i(styleMode, mode);
        if ((style == 0 || bound[3] == style) && (!normal || bound[0] == material.pbrNormal) && (!packed || bound[1] == material.pbrPacked)
                && (!mapped || bound[2] == material.emissionTexture)) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        if (normal) bindMap(0, material.pbrNormal);
        if (packed) bindMap(1, material.pbrPacked);
        if (mapped) bindMap(2, material.emissionTexture);
        if (style != 0) bindMap(3, style);
        glActiveTexture(active);
    }

    private void bindMap(int slot, int id) {
        if (bound[slot] == id) return;
        glActiveTexture(GL_TEXTURE0 + units[slot]);
        if (bound[slot] < 0) {
            previousTextures[slot] = glGetInteger(GL_TEXTURE_BINDING_2D);
            previousSamplers[slot] = glGetInteger(GL_SAMPLER_BINDING);
            glBindSampler(units[slot], 0);
        }
        glBindTexture(GL_TEXTURE_2D, id);
        bound[slot] = id;
    }

    void restore() {
        if (bound[0] < 0 && bound[1] < 0 && bound[2] < 0 && bound[3] < 0) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        for (int i = 0; i < bound.length; i++) {
            if (bound[i] < 0) continue;
            glActiveTexture(GL_TEXTURE0 + units[i]);
            glBindTexture(GL_TEXTURE_2D, previousTextures[i]);
            glBindSampler(units[i], previousSamplers[i]);
            bound[i] = -1;
        }
        glActiveTexture(active);
    }
}
