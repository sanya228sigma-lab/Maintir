package org.maintir.engine;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.maintir.world.Chunk;
import org.maintir.world.fluid.FluidStore;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Рендер воды: своя геометрия (не кубики), полупрозрачность, анимация волн.
 *
 * В отличие от блоков вода рисуется НЕ полными кубами:
 *  - верхняя грань на уровне 7/8 блока (как в майне) — тоньше, когда уровень низкий;
 *  - боковые грани только там, где рядом воздух (нет внутренних стенок);
 *  - низ полностью прозрачный (видно дно).
 *
 * Волны — вершинный шейдер, без текстур анимации: дешёво и красиво.
 */
public final class WaterRenderer {

    /** Одна «поверхность» воды в мировых координатах. Буфер растёт под чанк. */
    private static final class Surface {
        float[] data = new float[4096 * 8]; // вершины × (pos3 + uv2 + light1 + wave1) = 8
        int count;   // сколько вершин
        int vao, vbo;

        /** Место под ещё одну вершину (растягивает буфер при необходимости). */
        void ensure(int extraVertices) {
            if ((count + extraVertices) * 8 <= data.length) return;
            int needed = (count + extraVertices) * 8;
            int cap = data.length;
            while (cap < needed) cap *= 2;
            float[] grown = new float[cap];
            System.arraycopy(data, 0, grown, 0, count * 8);
            data = grown;
        }

        void upload() {
            // VAO/VBO создаём один раз и переиспользуем: иначе каждая перестройка
            // меша (а вода перестраивается часто) утекала бы GL-объектами.
            if (vao == 0) {
                vao = glGenVertexArrays();
                vbo = glGenBuffers();
                glBindVertexArray(vao);
                glBindBuffer(GL_ARRAY_BUFFER, vbo);
                int stride = 8 * Float.BYTES;
                glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
                glEnableVertexAttribArray(0);
                glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 3 * Float.BYTES);
                glEnableVertexAttribArray(1);
                glVertexAttribPointer(2, 1, GL_FLOAT, false, stride, 5 * Float.BYTES);
                glEnableVertexAttribArray(2);
                glVertexAttribPointer(3, 1, GL_FLOAT, false, stride, 6 * Float.BYTES);
                glEnableVertexAttribArray(3);
            } else {
                glBindVertexArray(vao);
                glBindBuffer(GL_ARRAY_BUFFER, vbo);
            }
            if (count == 0) {
                glBindBuffer(GL_ARRAY_BUFFER, 0);
                glBindVertexArray(0);
                return;
            }
            FloatBuffer buf = BufferUtils.createFloatBuffer(count * 8);
            buf.put(data, 0, count * 8).flip();
            glBufferData(GL_ARRAY_BUFFER, buf, GL_DYNAMIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindVertexArray(0);
        }

        void free() {
            if (vbo != 0) glDeleteBuffers(vbo);
            if (vao != 0) glDeleteVertexArrays(vao);
            vbo = vao = 0;
        }
    }

    private static Shader shader;
    private static boolean initialized;

    private static final java.util.Map<Long, Surface> surfaces = new java.util.HashMap<>();
    private static int textureId = -1;
    private static int cachedLayers = -1;

    private WaterRenderer() {}

    public static void init() {
        if (initialized) return;
        String vert = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in vec2 aUV;
            layout (location = 2) in float aLight;
            layout (location = 3) in float aWave;

            uniform mat4 projection;
            uniform mat4 view;
            uniform float uTime;
            uniform vec2 uCamXZ;

            out vec2 uv;
            out float light;
            out float dist;

            void main() {
                vec3 p = aPos;
                // Волны: чем дальше от камеры, тем меньше рябь (нет «каши» вдали)
                float d = length(p.xz - uCamXZ);
                float fade = clamp(1.0 - d / 90.0, 0.25, 1.0);
                p.y += sin(uTime * 1.9 + aPos.x * 0.55 + aPos.z * 0.37) * 0.045 * aWave * fade;
                p.y += sin(uTime * 3.1 + aPos.x * 0.21 - aPos.z * 0.44) * 0.025 * aWave * fade;

                uv = aUV;
                light = aLight;
                dist = d;
                gl_Position = projection * view * vec4(p, 1.0);
            }
            """;

        String frag = """
            #version 330 core
            in vec2 uv;
            in float light;
            in float dist;
            out vec4 FragColor;
            uniform sampler2DArray uTex;
            uniform float uLayer;
            uniform float uTime;
            uniform vec3 uFogColor;
            uniform float uFogStart;
            uniform float uFogEnd;
            uniform float uAlpha;

            void main() {
                // Артефакты на воде были двух видов:
                //  1) две выборки текстуры с разным масштабом давали муар («крупу»);
                //  2) текстура-«шум» при минификации с GL_NEAREST давала искры вдали.
                // Теперь одна выборка, мелкий масштаб UV и затухание детализации
                // с расстоянием — вдали вода ровная, вблизи видна лёгкая рябь.
                vec2 uv1 = uv * 0.35 + vec2(uTime * 0.010, uTime * 0.006);
                vec3 t1 = texture(uTex, vec3(uv1, uLayer)).rgb;
                float detail = (t1.r + t1.g + t1.b) / 3.0;

                float nearFade = clamp(1.0 - dist / 30.0, 0.0, 1.0);
                float d = 0.60 + (detail - 0.5) * 0.22 * nearFade;

                vec3 deep    = vec3(0.05, 0.24, 0.44);   // глубина
                vec3 shallow = vec3(0.36, 0.68, 0.90);   // мелководье/пена
                vec3 c = mix(deep, shallow, clamp(d, 0.0, 1.0));

                c *= 0.45 + 0.55 * light;          // затемнение в тени

                float fog = clamp((dist - uFogStart) / max(uFogEnd - uFogStart, 0.001), 0.0, 1.0);
                fog = fog * fog * (3.0 - 2.0 * fog);
                c = mix(c, uFogColor, fog);

                FragColor = vec4(c, uAlpha);
            }
            """;
        shader = new Shader(vert, frag, true);
        initialized = true;
    }

    /** Загрузить текстуру воды в слой texture array (слой = layers-1, добавляемый). */
    public static void setWaterTexture(int texId) {
        textureId = texId;
    }

    public static void setWaterLayer(float layer) {
        waterLayer = layer;
    }

    private static float waterLayer = -1f;

    /**
     * Построить/обновить меши воды для набора чанков.
     * Вызывается редко (при изменении воды), не каждый кадр.
     */
    public static void rebuild(FluidStore store, java.util.List<long[]> chunkPos) {
        if (!initialized) init();
        for (long[] cp : chunkPos) {
            int cx = (int) cp[0], cz = (int) cp[1];
            long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
            byte[] levels = store.chunkLevels(cx, cz);
            if (levels == null) {
                Surface s = surfaces.remove(key);
                if (s != null) { s.free(); }
                continue;
            }
            Surface s = surfaces.computeIfAbsent(key, k -> new Surface());
            build(s, store, levels, cx, cz);
            s.upload();
        }
    }

    /** Сгенерировать геометрию воды одного чанка. */
    private static void build(Surface s, FluidStore store, byte[] levels, int cx, int cz) {
        s.count = 0;
        int ox = cx * Chunk.SIZE_X;
        int oz = cz * Chunk.SIZE_Z;

        for (int lx = 0; lx < Chunk.SIZE_X; lx++) {
            for (int lz = 0; lz < Chunk.SIZE_Z; lz++) {
                for (int y = 0; y < Chunk.SIZE_Y; y++) {
                    int level = levels[(lx * Chunk.SIZE_Y + y) * Chunk.SIZE_Z + lz] & 0xFF;
                    if (level <= 0) continue;

                    int wx = ox + lx, wz = oz + lz;
                    float x = wx, z = wz;
                    float top = y + FluidStore.levelFraction(level);
                    float light = skyLightAt(s, levels, lx, y, lz);

                    // Верхняя грань — только если сверху не вода.
                    // Соседей спрашиваем у хранилища: иначе на границе чанков
                    // появлялась бы вертикальная «стена» из воды.
                    if (store.get(wx, y + 1, wz) <= 0) {
                        quad(s, x, top, z, x + 1, z, x + 1, z + 1, x, z + 1,
                                1.0f, light, waveStrength(level));
                    }

                    // Боковые грани — там, где сосед ниже (или это блок/воздух).
                    // Нижняя кромка идёт от поверхности соседа, а не от пола ячейки:
                    // так видны ступеньки и переливы воды.
                    sideIfLower(s, store, wx + 1, y, wz, level, x + 1, z, x + 1, z + 1, top, light);
                    sideIfLower(s, store, wx - 1, y, wz, level, x, z + 1, x, z, top, light);
                    sideIfLower(s, store, wx, y, wz + 1, level, x, z + 1, x + 1, z + 1, top, light);
                    sideIfLower(s, store, wx, y, wz - 1, level, x + 1, z, x, z, top, light);
                }
            }
        }
    }

    /** Нарисовать боковую грань, если вода у соседа ниже нашей. */
    private static void sideIfLower(Surface s, FluidStore store,
                                    int nx, int y, int nz, int level,
                                    float x0, float z0, float x1, float z1,
                                    float top, float light) {
        int nLevel = store.get(nx, y, nz);
        if (nLevel >= level) return;
        float bottom = y + FluidStore.levelFraction(nLevel);
        if (top - bottom < 0.02f) return;
        sideQuad(s, x0, z0, x1, z1, bottom, top, light);
    }

    /** Сила волн: тонкая вода колышется сильнее. */
    private static float waveStrength(int level) {
        return 1.0f - level / (float) FluidStore.MAX_LEVEL * 0.6f;
    }

    private static int levelAt(byte[] levels, int lx, int y, int lz) {
        if (y < 0 || y >= Chunk.SIZE_Y) return 0;
        if (lx < 0 || lx >= Chunk.SIZE_X || lz < 0 || lz >= Chunk.SIZE_Z) return 0;
        return levels[(lx * Chunk.SIZE_Y + y) * Chunk.SIZE_Z + lz] & 0xFF;
    }

    /** Небесный свет: чем ближе к поверхности, тем светлее (простая аппроксимация). */
    private static float skyLightAt(Surface s, byte[] levels, int lx, int y, int lz) {
        for (int k = 0; k < 6; k++) {
            if (levelAt(levels, lx, y + k + 1, lz) <= 0) {
                return 1.0f - k / 7.0f;
            }
        }
        return 0.15f;
    }

    /** Горизонтальная грань (все 4 вершины на одной высоте y). */
    private static void quad(Surface s, float x0, float y, float z0, float x1, float z1,
                             float x2, float z2, float x3, float z3,
                             float ny, float light, float wave) {
        put(s, x0, y, z0, 0f, 0f, light, wave);
        put(s, x1, y, z1, 1f, 0f, light, wave);
        put(s, x2, y, z2, 1f, 1f, light, wave);
        put(s, x0, y, z0, 0f, 0f, light, wave);
        put(s, x2, y, z2, 1f, 1f, light, wave);
        put(s, x3, y, z3, 0f, 1f, light, wave);
    }

    /** Боковая (вертикальная) грань от (x0,z0) до (x1,z1). */
    private static void sideQuad(Surface s, float x0, float z0, float x1, float z1,
                                 float yb, float yt, float light) {
        if (yt - yb < 0.02f) return;
        float w = 0.55f;
        put(s, x0, yb, z0, 0f, 0f, light * w, 0f);
        put(s, x1, yb, z1, 1f, 0f, light * w, 0f);
        put(s, x1, yt, z1, 1f, 0.35f, light, 0.2f);
        put(s, x0, yb, z0, 0f, 0f, light * w, 0f);
        put(s, x1, yt, z1, 1f, 0.35f, light, 0.2f);
        put(s, x0, yt, z0, 0f, 0.35f, light, 0.2f);
    }

    private static void put(Surface s, float x, float y, float z, float u, float v, float light, float wave) {
        s.ensure(1);
        int i = s.count * 8;
        s.count++;
        s.data[i] = x; s.data[i + 1] = y; s.data[i + 2] = z;
        s.data[i + 3] = u; s.data[i + 4] = v;
        s.data[i + 5] = light; s.data[i + 6] = wave;
        s.data[i + 7] = 0f;
    }

    /** Нарисовать всю видимую воду. */
    public static void render(Matrix4f projection, Matrix4f view, Vector3f camPos,
                             Vector3f fogColor, float fogStart, float fogEnd,
                             float sunLevel, int totalChunks) {
        if (!initialized || waterLayer < 0 || textureId == 0) return;

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDepthMask(false);

        shader.use();
        shader.setUniform("projection", projection);
        shader.setUniform("view", view);
        shader.setUniform("uTex", 0);
        shader.setUniform("uLayer", waterLayer);
        shader.setUniform("uTime", (float) org.lwjgl.glfw.GLFW.glfwGetTime());
        shader.setUniform("uCamXZ", camPos.x, camPos.z);
        shader.setUniform("uFogColor", fogColor);
        shader.setUniform("uFogStart", fogStart);
        shader.setUniform("uFogEnd", fogEnd);
        shader.setUniform("uAlpha", 0.72f);

        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, textureId);
        // Мягкая мип-фильтрация только на время воды: NEAREST на большой
        // водной глади даёт «искры» (aliasing при минификации). Блокам она не
        // нужна, поэтому после отрисовки воды возвращаем пиксельный режим.
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);

        for (Surface s : surfaces.values()) {
            if (s.count == 0 || s.vao == 0) continue;
            glBindVertexArray(s.vao);
            glDrawArrays(GL_TRIANGLES, 0, s.count);
        }
        glBindVertexArray(0);
        // Возвращаем пиксельную фильтрацию блоков
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);

        glDepthMask(true);
        glDisable(GL_BLEND);
    }

    public static void cleanup() {
        for (Surface s : surfaces.values()) s.free();
        surfaces.clear();
        if (shader != null) shader.cleanup();
        initialized = false;
    }
}
