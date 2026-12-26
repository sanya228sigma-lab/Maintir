package org.maintir.engine;

import org.joml.Matrix4f;
import org.maintir.world.SpecialModel;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL11.glDrawArrays;
import static org.lwjgl.opengl.GL11.GL_TRIANGLES;
import static org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.GL_DYNAMIC_DRAW;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL15.glBufferData;
import static org.lwjgl.opengl.GL15.glGenBuffers;
import static org.lwjgl.opengl.GL20.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL20.glVertexAttribPointer;
import static org.lwjgl.opengl.GL20.GL_FLOAT;
import static org.lwjgl.opengl.GL30.glBindVertexArray;
import static org.lwjgl.opengl.GL30.glGenVertexArrays;

/**
 * Модель инструмента в руке от первого лица: Blockbench
 * {@code 3D Models/Kirka_V_ryke.json} (держак из бревна + голова из меди,
 * наклон головы -15° вокруг Z).
 *
 * Геометрия собирается один раз в VBO в формате блочного шейдера
 * (позиция, UV, нормаль, слой текстуры, небесный/блоковый свет, солнце),
 * рисуется уже активным блочным шейдером с матрицей
 * {@code model = view⁻¹ · перенос · поворот · масштаб}: рука «прибита» к
 * камере, поэтому покачивается и при беге, и при уроне вместе с взглядом.
 */
public final class HandRenderer {

    private static final String MODEL = "/3D Models/Kirka_V_ryke.json";
    /** Индексы текстур модели → слои TextureArray: 0 — dyb (дерево), 1 — Blok medi (медь). */
    private static final float[] LAYERS = {4.0f, 16.0f};

    // Положение и поворот руки в системе координат камеры (камера смотрит в -Z)
    private static final float POS_X = 0.34f, POS_Y = -0.44f, POS_Z = -0.72f;
    private static final float ROT_Z = 0.62f, ROT_Y = -0.55f, ROT_X = 0.18f;
    private static final float SCALE = 0.62f;

    private static int vao, vbo, verts;
    private static boolean initialized = false;
    private static boolean available = false;
    /** Центр модели (для отцентровки перед масштабом). */
    private static float cx, cy, cz;

    private HandRenderer() {}

    private static void init() {
        if (initialized) return;
        initialized = true;

        SpecialModel m = SpecialModel.load(MODEL);
        if (m == null || m.boxes().isEmpty()) return;

        // Центр bounding box модели
        float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
        float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
        for (SpecialModel.Box b : m.boxes()) {
            minX = Math.min(minX, b.x0); minY = Math.min(minY, b.y0); minZ = Math.min(minZ, b.z0);
            maxX = Math.max(maxX, b.x1); maxY = Math.max(maxY, b.y1); maxZ = Math.max(maxZ, b.z1);
        }
        cx = (minX + maxX) / 2f;
        cy = (minY + maxY) / 2f;
        cz = (minZ + maxZ) / 2f;

        FloatBuffer buf = BufferUtils.createFloatBuffer(m.boxes().size() * 6 * 6 * 12);
        for (SpecialModel.Box b : m.boxes()) {
            for (int axis = 0; axis < 3; axis++) {
                emitFace(buf, b, axis, 1);
                emitFace(buf, b, axis, -1);
            }
        }
        buf.flip();
        verts = buf.remaining() / 12;
        if (verts == 0) return;

        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, buf, GL_DYNAMIC_DRAW);
        int stride = 12 * Float.BYTES;
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);               // Pos
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 3 * Float.BYTES); // UV
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 3, GL_FLOAT, false, stride, 5 * Float.BYTES); // Normal
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(3, 1, GL_FLOAT, false, stride, 8 * Float.BYTES); // TexIndex
        glEnableVertexAttribArray(3);
        glVertexAttribPointer(4, 1, GL_FLOAT, false, stride, 9 * Float.BYTES); // SkyLight
        glEnableVertexAttribArray(4);
        glVertexAttribPointer(5, 1, GL_FLOAT, false, stride, 10 * Float.BYTES);// BlockLight
        glEnableVertexAttribArray(5);
        glVertexAttribPointer(6, 1, GL_FLOAT, false, stride, 11 * Float.BYTES);// Sun
        glEnableVertexAttribArray(6);
        glBindVertexArray(0);
        available = true;
    }

    /**
     * Рисует инструмент в руке. Вызывать с активным блочным шейдером и
     * привязанным TextureArray; после вызова верните model = identity.
     */
    public static void render(Shader shader, org.joml.Matrix4f view) {
        init();
        if (!available) return;

        Matrix4f model = new Matrix4f(view).invert();
        model.translate(POS_X, POS_Y, POS_Z);
        model.rotateZ(ROT_Z);
        model.rotateY(ROT_Y);
        model.rotateX(ROT_X);
        model.scale(SCALE);
        model.translate(-cx, -cy, -cz);
        shader.setUniform("model", model);

        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, verts);
        glBindVertexArray(0);
    }

    /** Есть ли модель в руке (вызывать до render, чтобы не грузить зря). */
    public static boolean isAvailable() {
        init();
        return available;
    }

    // ------------------------------------------------------------- геометрия

    /** Одна грань бокса: 4 угла + 2 треугольника (12 вершин × 12 чисел). */
    private static void emitFace(FloatBuffer buf, SpecialModel.Box b, int axis, int sign) {
        float[][] pts = faceCorners(b, axis, sign);
        float[][] uvs = new float[4][2];
        for (int i = 0; i < 4; i++) uvs[i] = uvOf(b, axis, pts[i]);

        float nx = 0f, ny = 0f, nz = 0f;
        if (axis == 0) nx = sign;
        else if (axis == 1) ny = sign;
        else nz = sign;

        if (b.rotAngle != 0f) {
            for (float[] p : pts) rotate(p, b);
            float[] n = {nx, ny, nz};
            rotate(n, b);
            nx = n[0]; ny = n[1]; nz = n[2];
        }

        float layer = b.texIndex >= 0 && b.texIndex < LAYERS.length ? LAYERS[b.texIndex] : LAYERS[0];
        // Свет рукой постоянный: инструмент в руке не зависит от тени мира
        float sky = 1.0f, blk = 0.12f, sun = 1.0f;

        int[] idx = {0, 1, 2, 0, 2, 3};
        for (int i : idx) {
            buf.put(pts[i][0]).put(pts[i][1]).put(pts[i][2]);
            buf.put(uvs[i][0]).put(uvs[i][1]);
            buf.put(nx).put(ny).put(nz);
            buf.put(layer).put(sky).put(blk).put(sun);
        }
    }

    /** Четыре угла грани по оси axis (sign = +1 — «плюсовая» грань). */
    private static float[][] faceCorners(SpecialModel.Box b, int axis, int sign) {
        float[] lo = {b.x0, b.y0, b.z0};
        float[] hi = {b.x1, b.y1, b.z1};
        int a1 = (axis + 1) % 3, a2 = (axis + 2) % 3;
        float fixed = sign > 0 ? hi[axis] : lo[axis];

        float[][] c = new float[4][3];
        float[] t1 = {lo[a1], lo[a1], hi[a1], hi[a1]};
        float[] t2 = {lo[a2], hi[a2], hi[a2], lo[a2]};
        for (int i = 0; i < 4; i++) {
            c[i][axis] = fixed;
            c[i][a1] = t1[i];
            c[i][a2] = t2[i];
        }
        return c;
    }

    /** UV угла: нормировка по касательным осям бокса (0..1 на всю грань). */
    private static float[] uvOf(SpecialModel.Box b, int axis, float[] p) {
        float[] lo = {b.x0, b.y0, b.z0};
        float[] hi = {b.x1, b.y1, b.z1};
        int a1 = (axis + 1) % 3, a2 = (axis + 2) % 3;
        float w1 = Math.max(1e-5f, hi[a1] - lo[a1]);
        float w2 = Math.max(1e-5f, hi[a2] - lo[a2]);
        return new float[]{(p[a1] - lo[a1]) / w1, (p[a2] - lo[a2]) / w2};
    }

    /** Поворот точки/вектора вокруг origin бокса (та же математика, что в SpecialModel). */
    private static void rotate(float[] p, SpecialModel.Box b) {
        double a = Math.toRadians(b.rotAngle);
        double c = Math.cos(a), s = Math.sin(a);
        double x = p[0] - b.rotX, y = p[1] - b.rotY, z = p[2] - b.rotZ;
        double rx, ry, rz;
        if (b.rotAxis == 0) {
            ry = y * c - z * s; rz = y * s + z * c; rx = x;
        } else if (b.rotAxis == 1) {
            rx = x * c + z * s; rz = -x * s + z * c; ry = y;
        } else {
            rx = x * c - y * s; ry = x * s + y * c; rz = z;
        }
        p[0] = (float) (rx + b.rotX);
        p[1] = (float) (ry + b.rotY);
        p[2] = (float) (rz + b.rotZ);
    }
}
