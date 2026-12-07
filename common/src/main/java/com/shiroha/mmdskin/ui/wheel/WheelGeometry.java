package com.shiroha.mmdskin.ui.wheel;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

/** GUI annular wedges shared by the expression wheel and the surface morph wheel. */
public final class WheelGeometry {
    private WheelGeometry() {}

    public static void drawRing(GuiGraphics graphics, float x, float y, float inner, float outer,
                                float startDegrees, float sweepDegrees, int color) {
        int segments = Math.max(12, Math.round(Math.abs(sweepDegrees) / 5.5f));
        float start = (float) Math.toRadians(startDegrees);
        float step = (float) Math.toRadians(sweepDegrees / segments);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        Matrix4f matrix = graphics.pose().last().pose();
        BufferBuilder builder = Tesselator.getInstance().getBuilder();
        builder.begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i <= segments; i++) {
            float angle = start + step * i;
            float cos = Mth.cos(angle);
            float sin = Mth.sin(angle);
            vertex(builder, matrix, x + cos * outer, y + sin * outer, color);
            vertex(builder, matrix, x + cos * inner, y + sin * inner, color);
        }
        BufferUploader.drawWithShader(builder.end());
    }

    static void vertex(BufferBuilder builder, Matrix4f matrix, float x, float y, int color) {
        builder.vertex(matrix, x, y, 0).color(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24).endVertex();
    }
}
