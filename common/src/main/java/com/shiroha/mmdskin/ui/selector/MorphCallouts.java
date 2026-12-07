package com.shiroha.mmdskin.ui.selector;

import com.mojang.math.Axis;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay.Marker;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiPredicate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;

/** Screen-space callouts for the morphs on the hovered surface. */
final class MorphCallouts {
    private static final int MARGIN = 4;
    private static final int PADDING = 5;
    private static final int GAP = 4;
    private static final int LEADER_GAP = 20;
    private static final int MIN_WIDTH = 36;
    private static final int MAX_WIDTH = 150;
    private static final int LEADER_COLOR = 0xffa7deee;

    record Label(Marker anchor, String name, int textWidth) {}

    record Box(Label label, int left, int top, int width, int height, boolean rightColumn) {
        int right() { return left + width; }
        int bottom() { return top + height; }
        int edgeX() { return rightColumn ? left : right(); }
        int centerY() { return top + height / 2; }

        int elbowX() {
            int anchorX = label.anchor.x();
            int distance = Math.abs(edgeX() - anchorX);
            int diagonal = Mth.clamp(Math.abs(centerY() - label.anchor.y()), 2, distance - 5);
            return anchorX + Integer.signum(edgeX() - anchorX) * diagonal;
        }
    }

    static List<Box> layout(List<Label> labels, int width, int height, int boxHeight,
                            BiPredicate<Integer, Integer> inViewport) {
        if (labels.isEmpty() || height < boxHeight + 2 * MARGIN) return List.of();
        var sorted = labels.stream().sorted(Comparator.comparingInt((Label label) -> label.anchor.x())
                .thenComparingInt(label -> label.anchor.y()).thenComparingInt(label -> label.anchor.morph())).toList();
        int minX = sorted.get(0).anchor.x(), maxX = sorted.get(sorted.size() - 1).anchor.x();
        int railInset = Math.min(MARGIN + MIN_WIDTH, width / 3);
        int leftRail = Mth.clamp(minX - LEADER_GAP, railInset, width - railInset);
        int rightRail = Mth.clamp(maxX + LEADER_GAP, railInset, width - railInset);
        var left = new ArrayList<Label>();
        var right = new ArrayList<Label>();
        for (Label label : sorted) {
            boolean roomLeft = label.anchor.x() - leftRail >= 8;
            boolean roomRight = rightRail - label.anchor.x() >= 8;
            boolean preferLeft = roomLeft != roomRight ? roomLeft
                    : left.size() < sorted.size() / 2 || sorted.size() == 1 && minX > width / 2;
            (preferLeft ? left : right).add(label);
        }
        var boxes = new ArrayList<Box>();
        placeColumn(left, leftRail, false, width, height, boxHeight, inViewport, boxes);
        placeColumn(right, rightRail, true, width, height, boxHeight, inViewport, boxes);
        // A sidebar or a cropped model can leave one rail with no room.
        placeColumn(left.stream().filter(label -> !placed(boxes, label)).toList(),
                rightRail, true, width, height, boxHeight, inViewport, boxes);
        placeColumn(right.stream().filter(label -> !placed(boxes, label)).toList(),
                leftRail, false, width, height, boxHeight, inViewport, boxes);
        return boxes;
    }

    private static boolean placed(List<Box> boxes, Label label) {
        return boxes.stream().anyMatch(box -> box.label == label);
    }

    private static void placeColumn(List<Label> labels, int rail, boolean right, int width, int height, int boxHeight,
                                    BiPredicate<Integer, Integer> inViewport, List<Box> boxes) {
        int room = right ? width - MARGIN - rail : rail - MARGIN;
        if (labels.isEmpty() || room <= 2 * PADDING) return;
        int row = boxHeight + GAP;
        int nextTop = MARGIN;
        var sorted = labels.stream().sorted(Comparator.comparingInt((Label label) -> label.anchor.y())
                .thenComparingInt(label -> label.anchor.morph())).toList();
        for (int i = 0; i < sorted.size(); i++) {
            Label label = sorted.get(i);
            if ((right ? rail - label.anchor.x() : label.anchor.x() - rail) < 8) continue;
            int boxWidth = Math.min(room, Math.min(MAX_WIDTH, label.textWidth + 2 * PADDING));
            int latestTop = height - MARGIN - boxHeight;
            int desired = label.anchor.y() - boxHeight / 2 - 6 - (sorted.size() - 1) * row / 2;
            int lastReserved = latestTop - (sorted.size() - i - 1) * row;
            int top = Mth.clamp(desired, nextTop, Math.max(nextTop, lastReserved));
            Box placed = null;
            for (int offset = 0; offset <= latestTop - nextTop; offset++) {
                int above = top - offset, below = top + offset;
                placed = candidate(label, rail, above, boxWidth, boxHeight, right, nextTop, latestTop, inViewport, boxes);
                if (placed == null && offset != 0) {
                    placed = candidate(label, rail, below, boxWidth, boxHeight, right, nextTop, latestTop, inViewport, boxes);
                }
                if (placed != null) break;
            }
            if (placed != null) {
                boxes.add(placed);
                nextTop = placed.bottom() + GAP;
            }
        }
    }

    private static Box candidate(Label label, int rail, int top, int width, int height, boolean right,
                                 int minTop, int maxTop, BiPredicate<Integer, Integer> inViewport, List<Box> boxes) {
        if (top < minTop || top > maxTop) return null;
        int available = 0;
        for (; available < width; available++) {
            int x = right ? rail + available : rail - 1 - available;
            if (!inViewport.test(x, top) || !inViewport.test(x, top + height / 2)
                    || !inViewport.test(x, top + height - 1)) break;
        }
        if (available < Math.min(MIN_WIDTH, label.textWidth + 2 * PADDING)) return null;
        var box = new Box(label, right ? rail : rail - available, top, available, height, right);
        if (boxes.stream().anyMatch(other -> box.left < other.right() && box.right() > other.left
                        && box.top < other.bottom() + GAP && box.bottom() + GAP > other.top)) return null;
        return box;
    }

    static void draw(GuiGraphics graphics, Font font, List<Box> boxes) {
        for (Box box : boxes) {
            Marker anchor = box.label.anchor;
            int elbow = box.elbowX(), center = box.centerY();
            drawDiagonal(graphics, anchor.x(), anchor.y(), elbow, center);
            graphics.hLine(elbow, box.edgeX(), center, LEADER_COLOR);
            graphics.fill(anchor.x() - 1, anchor.y() - 1, anchor.x() + 2, anchor.y() + 2, LEADER_COLOR);
        }
        for (Box box : boxes) {
            String name = box.label.name;
            int textWidth = box.width - 2 * PADDING;
            if (box.label.textWidth > textWidth) {
                name = font.plainSubstrByWidth(name, Math.max(0, textWidth - font.width("…"))) + "…";
            }
            graphics.fill(box.left, box.top, box.right(), box.bottom(), 0xec111c26);
            int edge = box.rightColumn ? box.left : box.right() - 1;
            graphics.fill(edge, box.top, edge + 1, box.bottom(), LEADER_COLOR);
            graphics.drawString(font, name, box.left + PADDING, box.top + PADDING - 2, 0xffeff8fb, false);
        }
    }

    private static void drawDiagonal(GuiGraphics graphics, int x, int y, int endX, int endY) {
        int dx = endX - x, dy = endY - y;
        float length = (float) Math.hypot(dx, dy);
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(x + 0.5f, y + 0.5f, 0);
        pose.mulPose(Axis.ZP.rotation((float) Math.atan2(dy, dx)));
        pose.translate(0, -0.5f, 0);
        pose.scale(length, 1, 1);
        graphics.fill(0, 0, 1, 1, LEADER_COLOR);
        pose.popPose();
    }
}
