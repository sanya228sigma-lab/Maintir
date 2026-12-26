package org.maintir.engine;

import org.joml.Matrix4f;

/**
 * Отсечение по усечённой пирамиде (Gribb–Hartmann): из матрицы projection*view
 * извлекаются 6 плоскостей, чанк рисуется только если его AABB пересекает пирамиду.
 *
 * JOML: геттеры именуются m{столбец}{строка}. Строка матрицы R (0..3) =
 * (m0R, m1R, m2R, m3R), поэтому «4-я строка» для Gribb–Hartmann — это m0З..m3З.
 */
public class Frustum {

    private final float[] planes = new float[6 * 4];
    private boolean ready = false;

    /** Извлекает плоскости из мировой матрицы отсечения (projection * view). */
    public void extract(Matrix4f c) {
        float m00 = c.m00(), m01 = c.m01(), m02 = c.m02(), m03 = c.m03();
        float m10 = c.m10(), m11 = c.m11(), m12 = c.m12(), m13 = c.m13();
        float m20 = c.m20(), m21 = c.m21(), m22 = c.m22(), m23 = c.m23();
        float m30 = c.m30(), m31 = c.m31(), m32 = c.m32(), m33 = c.m33();

        float[] p = planes;
        set(p, 0, m03 + m00, m13 + m10, m23 + m20, m33 + m30); // left
        set(p, 1, m03 - m00, m13 - m10, m23 - m20, m33 - m30); // right
        set(p, 2, m03 + m01, m13 + m11, m23 + m21, m33 + m31); // bottom
        set(p, 3, m03 - m01, m13 - m11, m23 - m21, m33 - m31); // top
        set(p, 4, m03 + m02, m13 + m12, m23 + m22, m33 + m32); // near
        set(p, 5, m03 - m02, m13 - m12, m23 - m22, m33 - m32); // far
        ready = true;
    }

    private static void set(float[] p, int i, float a, float b, float c, float d) {
        p[i * 4] = a;
        p[i * 4 + 1] = b;
        p[i * 4 + 2] = c;
        p[i * 4 + 3] = d;
    }

    /** Видима ли коробка (AABB). Не нормализованные плоскости ведут себя честно. */
    public boolean boxVisible(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        if (!ready) return true;
        for (int i = 0; i < 6; i++) {
            float a = planes[i * 4], b = planes[i * 4 + 1], c = planes[i * 4 + 2], d = planes[i * 4 + 3];
            // положительная вершина по нормали
            float px = a >= 0 ? maxX : minX;
            float py = b >= 0 ? maxY : minY;
            float pz = c >= 0 ? maxZ : minZ;
            if (a * px + b * py + c * pz + d < 0) return false;
        }
        return true;
    }
}