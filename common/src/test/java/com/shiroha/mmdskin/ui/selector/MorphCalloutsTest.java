package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.render.shader.MorphCenterOverlay.Marker;
import com.shiroha.mmdskin.ui.selector.MorphCallouts.Box;
import com.shiroha.mmdskin.ui.selector.MorphCallouts.Label;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MorphCalloutsTest {
    @Test
    void overlappingAnchorsFanOutToTwoAlignedColumnsWithSpaceBetweenRows() {
        var labels = IntStream.range(0, 6)
                .mapToObj(index -> label(index, 210, 100 + index / 2, 80 + index))
                .toList();
        var boxes = MorphCallouts.layout(labels, 420, 230, 15, (x, y) -> y >= 32);
        assertEquals(6, boxes.size());
        for (boolean right : new boolean[]{true, false}) {
            List<Box> column = boxes.stream().filter(box -> box.rightColumn() == right).toList();
            assertEquals(3, column.size());
            assertEquals(1, column.stream().map(Box::edgeX).distinct().count());
            for (int i = 0; i < column.size(); i++) {
                var box = column.get(i);
                int distance = Math.abs(box.edgeX() - box.label().anchor().x());
                assertTrue(Math.abs(box.elbowX() - box.label().anchor().x()) < distance);
                assertTrue(Math.abs(box.elbowX() - box.edgeX()) >= 5);
                if (i > 0) assertTrue(column.get(i - 1).bottom() < box.top());
            }
        }
    }

    @Test
    void clipsLongLabelsToTheUsableViewportBetweenSidePanels() {
        var labels = List.of(label(0, 209, 80, 146), label(1, 211, 85, 146));
        var boxes = MorphCallouts.layout(labels, 420, 230, 15, (x, y) -> x >= 110 && x < 309 && y >= 32);
        assertEquals(2, boxes.size());
        assertTrue(boxes.stream().allMatch(box -> box.left() >= 110 && box.right() <= 309 && box.width() < 146));
        assertNotEquals(boxes.get(0).rightColumn(), boxes.get(1).rightColumn());
    }

    @Test
    void croppedAnchorUsesTheColumnWithRoomForItsLeader() {
        var boxes = MorphCallouts.layout(List.of(label(0, 5, 10, 70)), 320, 180, 15, (x, y) -> y >= 32);
        assertEquals(1, boxes.size());
        assertTrue(boxes.get(0).rightColumn());
        assertTrue(boxes.get(0).top() >= 32);
    }

    private static Label label(int index, int x, int y, int width) {
        return new Label(new Marker(1, index, x, y, 0), "Morph " + index, width);
    }
}
