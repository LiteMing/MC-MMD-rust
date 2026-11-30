package com.shiroha.mmdskin.render.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldClothTerrainSortTest {
    @Test
    void sortsTerrainBoxesAscendingByDistanceWhilePreservingStrideData() {
        int count = 4;
        float[] boxes = new float[count * 10];
        double[] distances = new double[]{4.5, 0.25, 2.0, 0.05};
        for (int i = 0; i < count; i++) {
            for (int k = 0; k < 10; k++) {
                boxes[i * 10 + k] = i * 100 + k;
            }
        }
        float[] scratch = new float[10];
        WorldClothTerrain.sortBoxesByDistance(boxes, distances, count, scratch);

        assertEquals(0.05, distances[0], 1e-9);
        assertEquals(0.25, distances[1], 1e-9);
        assertEquals(2.0, distances[2], 1e-9);
        assertEquals(4.5, distances[3], 1e-9);

        // Original index order after sort: 3, 1, 2, 0
        int[] expectedOrig = {3, 1, 2, 0};
        for (int i = 0; i < count; i++) {
            for (int k = 0; k < 10; k++) {
                assertEquals(expectedOrig[i] * 100 + k, boxes[i * 10 + k], 1e-6f);
            }
        }
    }
}
