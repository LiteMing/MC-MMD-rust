package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.client.Minecraft;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL33C.*;

/** Per-model hair coverage and optional face coverage, scoped to native Toon passes. */
public final class EyesOverHair implements AutoCloseable {
    private static final int[] ZERO = new int[4];
    // Vanilla/Fabric has no shared stencil allocator. Never claim a bit from another mod.
    private static boolean requested;
    private static boolean allocationFinished;
    private static int reservedBit = -1;
    private static boolean faceRequested;
    private static int faceBit = -1;
    private static boolean faceAllocationFinished;

    public static boolean faceStencilRequested() { return faceRequested && reservedBit >= 0; }

    public static void setFaceBit(int bit) {
        faceBit = bit;
        faceAllocationFinished = true;
        faceRequested = false;
    }

    public static boolean stencilRequested() { return requested; }

    public static void setReservedBit(int bit) {
        reservedBit = bit;
        allocationFinished = true;
        requested = false;
    }

    static boolean eligible(RenderScene scene) {
        return scene != null && scene.isWorldScene() && !scene.isFirstPerson() && !scene.isMirror();
    }

    // Iris owns the pack's depth attachments and G-buffer outputs. Only native Toon calls this.
    public static EyesOverHair begin(RenderScene scene, boolean msaa, long model, long revision, FloatBuffer view) {
        return begin(scene, msaa, model, revision, view, false);
    }

    public static EyesOverHair begin(RenderScene scene, boolean msaa, long model, long revision, FloatBuffer view,
                                     boolean translucentBangs) {
        if (requested || (allocationFinished && reservedBit < 0)) return null;
        if (!eligible(scene) || IrisCompat.isRenderingShadows() || glIsEnabled(GL_STENCIL_TEST)) return null;
        int target = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        if (target <= 0 || (!msaa && target != Minecraft.getInstance().getMainRenderTarget().frameBufferId)) return null;
        float fade = ToonRenderHelper.headFacing(model, revision, view);
        if (!(fade > 0)) return null;
        if (translucentBangs && !faceAllocationFinished) faceRequested = true;
        if (reservedBit < 0) {
            requested = true;
            return null;
        }
        if (glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_STENCIL_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL_NONE) return null;
        int bits = glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_STENCIL_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE);
        if (reservedBit >= bits) return null;
        int faceMask = translucentBangs && faceBit >= 0 && faceBit < bits ? 1 << faceBit : 0;
        return new EyesOverHair(1 << reservedBit, faceMask, fade);
    }

    static float facing(Matrix4f view, Matrix3f rotation, Vector3f head) {
        // The native PMX loader reflects Z, so local +Z faces the viewer in the front pose.
        Vector3f forward = rotation.transform(new Vector3f(0, 0, 1));
        view.transformDirection(forward).normalize();
        Vector3f toCamera = view.transformPosition(head, new Vector3f()).negate().normalize();
        float dot = forward.dot(toCamera);
        if (!Float.isFinite(dot)) return 0;
        float t = Math.max(0, Math.min(1, (dot - 0.2f) / 0.65f));
        return t * t * (3 - 2 * t);
    }

    static boolean feature(ModelMaterial material) {
        return material.overHairOpacity > 0 && !material.frontHair && !material.isFaceShadowOverlay();
    }

    private final int mask;
    private final float fade;
    private final State front = new State(false);
    private final State back = new State(true);
    private final int faceMask;
    private int marking;
    private ModelMaterial skin;
    private boolean sawHair;
    private boolean sawFeature;
    private boolean pendingBangs;
    private boolean shadowDecal;

    private EyesOverHair(int mask, int faceMask, float fade) {
        this.mask = mask;
        this.faceMask = faceMask;
        this.fade = fade;
        glEnable(GL_STENCIL_TEST);
        glStencilMask(mask | faceMask);
        glClearBufferiv(GL_STENCIL, 0, ZERO);
        glStencilOp(GL_KEEP, GL_KEEP, GL_REPLACE);
        glStencilFunc(GL_ALWAYS, 0, mask);
    }

    // Only fragments that survive both shader discard and scene depth can replace the bit.
    // Opaque occluders block hair via depth or erase its bit. Blended fragments follow Toon draw order.
    void mark(ModelMaterial material) {
        // Shadow sheets can extend beyond the actual face. Preserve the underlying mask.
        boolean decal = faceMask != 0 && material != null && material.isFaceShadowOverlay();
        if (decal != shadowDecal) {
            glStencilMask(decal ? 0 : mask | faceMask);
            shadowDecal = decal;
        }
        if (decal) return;
        boolean hair = material != null && material.frontHair;
        boolean facialFeature = material != null && feature(material);
        sawFeature |= facialFeature;
        int next = hair ? mask : 0;
        if (faceMask != 0 && material != null && !hair) {
            if (material.faceShading() == 1 && material.hasFaceEllipsoid()) skin = material;
            if (material.faceShading() != 0 || facialFeature) next = faceMask;
        }
        if (next != marking) glStencilFunc(GL_ALWAYS, next, mask | faceMask);
        marking = next;
        sawHair |= hair;
    }

    static boolean softBangs(ModelMaterial material) {
        return material.frontHair && material.faceTransparency > 0 && !material.isFaceShadowOverlay();
    }

    boolean defer(ModelMaterial material) {
        if (faceMask == 0 || !softBangs(material)) return false;
        pendingBangs = true;
        return true;
    }

    // Wait for opaque occluders before testing the visible skin bit. Write only the hair
    // bit here so overlapping hair cards see the same underlying face on both passes.
    void drawBangs(ToonShaderBase shader, ModelMaterial[] materials, ByteBuffer meshes, int count,
                   int indexSize, int indexType, SubMeshDrawHelper.AlphaResolver alpha, boolean translucent) {
        if (!pendingBangs) return;
        pendingBangs = false;
        shadowDecal = false;
        glStencilMask(mask);
        shader.setTranslucentPass(translucent);
        SubMeshDrawHelper.MaterialFilter include = (id, opacity) -> softBangs(materials[id])
                && (translucent ? opacity < 0.99f || materials[id].hasAlpha : opacity >= 0.99f);
        try {
            glStencilFunc(skin == null ? GL_ALWAYS : GL_EQUAL, mask, faceMask);
            SubMeshDrawHelper.draw(meshes, count, indexSize, indexType, id -> materials[id].tex, alpha,
                    (id, opacity) -> shader.bindMaterial(materials[id], opacity), include);
            if (skin != null) {
                glStencilFunc(GL_EQUAL, mask | faceMask, faceMask);
                SubMeshDrawHelper.draw(meshes, count, indexSize, indexType, id -> materials[id].tex, alpha,
                        (id, opacity) -> {
                            shader.setBangsFade(skin.faceEllipsoidCenterY(), skin.faceEllipsoidInvRadiusY(),
                                    materials[id].faceTransparency * fade);
                            shader.bindMaterial(materials[id], opacity);
                        }, include);
            }
            sawHair = true;
        } finally {
            shader.setBangsFade(0, 0, 0);
            glStencilMask(mask | faceMask);
            glStencilFunc(GL_ALWAYS, 0, mask | faceMask);
            marking = 0;
        }
    }

    void composite(ToonShaderBase shader, ModelMaterial[] materials, ByteBuffer meshes, int count,
                   int indexSize, int indexType, SubMeshDrawHelper.AlphaResolver alpha) {
        if (!sawHair || !sawFeature) return;
        glStencilMask(0);
        glStencilFunc(GL_EQUAL, mask, mask);
        // The translucent Toon pass already has SRC_ALPHA blending and depth writes off.
        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean depth = glIsEnabled(GL_DEPTH_TEST);
        glDisable(GL_DEPTH_TEST);
        try {
            shader.setFaceDecalPass();
            SubMeshDrawHelper.draw(meshes, count, indexSize, indexType, id -> materials[id].tex,
                    (id, base) -> feature(materials[id]) ? alpha.resolve(id, base) * materials[id].overHairOpacity * fade : 0,
                    (id, opacity) -> shader.bindMaterial(materials[id], opacity));
        } finally {
            if (depth) glEnable(GL_DEPTH_TEST);
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            shader.setTranslucentPass(true);
        }
    }

    @Override public void close() {
        glStencilMask(mask | faceMask);
        glClearBufferiv(GL_STENCIL, 0, ZERO);
        front.restore(GL_FRONT);
        back.restore(GL_BACK);
        glDisable(GL_STENCIL_TEST);
    }

    private record State(int func, int ref, int valueMask, int writeMask, int fail, int depthFail, int pass) {
        State(boolean back) {
            this(glGetInteger(back ? GL_STENCIL_BACK_FUNC : GL_STENCIL_FUNC),
                    glGetInteger(back ? GL_STENCIL_BACK_REF : GL_STENCIL_REF),
                    glGetInteger(back ? GL_STENCIL_BACK_VALUE_MASK : GL_STENCIL_VALUE_MASK),
                    glGetInteger(back ? GL_STENCIL_BACK_WRITEMASK : GL_STENCIL_WRITEMASK),
                    glGetInteger(back ? GL_STENCIL_BACK_FAIL : GL_STENCIL_FAIL),
                    glGetInteger(back ? GL_STENCIL_BACK_PASS_DEPTH_FAIL : GL_STENCIL_PASS_DEPTH_FAIL),
                    glGetInteger(back ? GL_STENCIL_BACK_PASS_DEPTH_PASS : GL_STENCIL_PASS_DEPTH_PASS));
        }

        void restore(int face) {
            glStencilMaskSeparate(face, writeMask);
            glStencilFuncSeparate(face, func, ref, valueMask);
            glStencilOpSeparate(face, fail, depthFail, pass);
        }
    }
}
