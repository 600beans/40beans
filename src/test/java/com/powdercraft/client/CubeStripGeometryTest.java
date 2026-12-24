package com.powdercraft.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the 14-vertex cube triangle strip used by the instanced renderer: the 12 triangles
 * must tile all six faces of the [-1,1]^3 cube exactly once, with no gaps, overlaps or rogue
 * interior triangles. (A previous strip passed an area-only check while still leaving holes
 * because two triangles on one face overlapped and shared a face edge instead of a diagonal.)
 */
class CubeStripGeometryTest {

    private static final int[][] CORNERS = new int[8][3];
    static {
        int i = 0;
        for (int x = -1; x <= 1; x += 2)
            for (int y = -1; y <= 1; y += 2)
                for (int z = -1; z <= 1; z += 2) {
                    CORNERS[i][0] = x; CORNERS[i][1] = y; CORNERS[i][2] = z; i++;
                }
    }

    private static int cornerOf(float x, float y, float z) {
        for (int i = 0; i < 8; i++)
            if (CORNERS[i][0] == (int) x && CORNERS[i][1] == (int) y && CORNERS[i][2] == (int) z) return i;
        return -1;
    }

    /** Face index = axis * 2 + (positive ? 1 : 0), or -1 if the triangle is not a half-face of the cube. */
    private static int faceOf(int a, int b, int c) {
        int[] A = CORNERS[a], B = CORNERS[b], D = CORNERS[c];
        int ux = B[0] - A[0], uy = B[1] - A[1], uz = B[2] - A[2];
        int vx = D[0] - A[0], vy = D[1] - A[1], vz = D[2] - A[2];
        int nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        if (Math.abs(nx) + Math.abs(ny) + Math.abs(nz) != 4) return -1;
        int axis = Math.abs(nx) == 4 ? 0 : Math.abs(ny) == 4 ? 1 : Math.abs(nz) == 4 ? 2 : -1;
        if (axis < 0) return -1;
        if (A[axis] == B[axis] && B[axis] == D[axis]) return axis * 2 + (A[axis] > 0 ? 1 : 0);
        return -1;
    }

    private static boolean diagonalOnFace(int face, int a, int b) {
        int axis = face / 2;
        for (int i = 0; i < 3; i++)
            if (i != axis && CORNERS[a][i] == CORNERS[b][i]) return false;
        return true;
    }

    @Test
    void stripTilesEveryCubeFaceExactlyOnce() {
        float[] s = InstancedBillboards.CUBE_STRIP;
        assertEquals(42, s.length, "14 vertices x 3 floats");

        List<List<Integer>> byFace = new ArrayList<>();
        for (int f = 0; f < 6; f++) byFace.add(new ArrayList<>());
        for (int k = 0; k < 12; k++) {
            int a = cornerOf(s[k * 3], s[k * 3 + 1], s[k * 3 + 2]);
            int b = cornerOf(s[(k + 1) * 3], s[(k + 1) * 3 + 1], s[(k + 1) * 3 + 2]);
            int c = cornerOf(s[(k + 2) * 3], s[(k + 2) * 3 + 1], s[(k + 2) * 3 + 2]);
            assertTrue(a >= 0 && b >= 0 && c >= 0, "vertex is not a cube corner in triangle " + k);
            assertTrue(a != b && b != c && a != c, "degenerate triangle " + k);
            int f = faceOf(a, b, c);
            assertTrue(f >= 0, "triangle " + k + " is not a half-face of the cube (rogue/gap triangle)");
            byFace.get(f).add((1 << a) | (1 << b) | (1 << c));
        }

        for (int f = 0; f < 6; f++) {
            List<Integer> tris = byFace.get(f);
            assertEquals(2, tris.size(), "face " + f + " must be covered by exactly two triangles");
            int m1 = tris.get(0), m2 = tris.get(1);
            assertTrue(m1 != m2, "face " + f + " duplicates the same triangle");
            int shared = m1 & m2;
            assertEquals(2, Integer.bitCount(shared), "face " + f + " halves must share exactly one edge");
            int a = Integer.numberOfTrailingZeros(shared);
            int b = Integer.numberOfTrailingZeros(shared & (shared - 1));
            assertTrue(diagonalOnFace(f, a, b),
                    "face " + f + " halves share a face edge instead of a diagonal (leaves a hole)");
        }
    }
}
