package org.maintir.engine;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Реалистичные мягкие облака: большой горизонтальный слой на фиксированной высоте,
 * следующий за игроком по XZ. Форма — fBm-шум в фрагментном шейдере, поэтому облака
 * плавные и «пушистые», а не пиксельные. Тинт подстраивается под время суток,
 * дальние облака растворяются в тумане. Рисовать после мира с тестом глубины:
 * горы, поднимающиеся выше слоя, облака перекрывают.
 */
public class CloudRenderer {

    private static final float CLOUD_Y = 170f;      // высота слоя облаков
    private static final float HALF_EXTENT = 1600f;  // размер квадрата облаков

    private static boolean initialized = false;
    private static Shader shader;
    private static int vao, vbo;

    public static void init() {
        if (initialized) return;

        String vert = """
            #version 330 core
            layout (location = 0) in vec2 aPos;      // локальные XZ от центра
            out vec3 worldPos;
            uniform mat4 projection;
            uniform mat4 view;
            uniform vec3 uCamPos;
            void main() {
                vec3 p = vec3(uCamPos.x + aPos.x, CLOUD_Y_LOC, uCamPos.z + aPos.y);
                worldPos = p;
                gl_Position = projection * view * vec4(p, 1.0);
            }
        """;
        String frag = """
            #version 330 core
            in vec3 worldPos;
            out vec4 FragColor;

            uniform vec3 uCamPos;
            uniform float uSunLevel;   // 0..1 (ночью ~0.12)
            uniform float uDayF;       // 0 ночь, 1 день
            uniform float uTime;       // для медленного дрейфа
            uniform vec3 uFogColor;
            uniform float uFogStart;
            uniform float uFogEnd;
            uniform float uWeatherIntensity;

            float hash(vec2 p) {
                return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
            }

            float noise(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                float a = hash(i);
                float b = hash(i + vec2(1.0, 0.0));
                float c = hash(i + vec2(0.0, 1.0));
                float d = hash(i + vec2(1.0, 1.0));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            float fbm(vec2 p) {
                float v = 0.0;
                float amp = 0.5;
                for (int o = 0; o < 5; o++) {
                    v += amp * noise(p);
                    p = p * 2.03 + vec2(11.7, 5.3);
                    amp *= 0.5;
                }
                return v;
            }

            void main() {
                // Медленный дрейф облаков по ветру
                vec2 uv = (worldPos.xz / 5.5) + vec2(uTime * 0.004, 0.0);

                // Крупная структура + мелкая «пушистость»
                float big   = fbm(uv * 0.35);
                float puffy = fbm(uv * 0.9 + fbm(uv * 0.35) * 2.0);
                float grain = fbm(uv * 2.3 + 17.0);

                // Пятна облаков: нижний шум задаёт покрытие, верхний — форму.
                float cover = smoothstep(0.38, 0.62, big);
                float shape = smoothstep(0.40, 0.74, puffy);
                float density = clamp((cover * shape * 1.5 - 0.15) * 1.25, 0.0, 1.0);

                // Погода увеличивает плотность облаков
                density = clamp(density + uWeatherIntensity * 0.3, 0.0, 1.0);

                // «Пушистые» края: мелкий шум дробит границу
                float edge = smoothstep(0.32, 0.62, grain);
                density = sqrt(density * mix(0.55, 1.0, edge));

                // Более плоская нижняя кромка: тень на «подбрюшье» облака
                float bottom = smoothstep(0.30, 0.52, big);
                density *= mix(0.45, 1.0, bottom);

                if (density < 0.02) discard;

                // Цвет облака: днём белый, к закату тёплый, ночью тёмный
                vec3 warm = vec3(1.0, 0.82, 0.62);
                vec3 day  = vec3(0.98, 0.98, 1.0);
                vec3 night= vec3(0.14, 0.17, 0.26);
                vec3 col = mix(night, day, uDayF);
                col = mix(col, warm, (1.0 - uDayF) * 0.85);

                float alpha = density * clamp(uSunLevel * 1.6, 0.0, 1.0);

                // Туман: дальние облака растворяются в цвете неба
                float dist = distance(worldPos.xz, uCamPos.xz);
                float fogF = clamp((dist - uFogStart) / max(uFogEnd - uFogStart, 0.001), 0.0, 1.0);
                col = mix(col, uFogColor, fogF * 0.95);
                alpha *= 1.0 - fogF * 0.85;

                FragColor = vec4(col, alpha);
            }
        """;
        // Фиксируем высоту слоя в шейдере (вершинный шейдер не знает константу Java)
        vert = vert.replace("CLOUD_Y_LOC", String.valueOf(CLOUD_Y));
        shader = new Shader(vert, frag, true);

        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        float h = HALF_EXTENT;
        float[] verts = { -h, -h,  h, -h,  h,  h,  -h, -h,  h,  h,  -h,  h };
        glBufferData(GL_ARRAY_BUFFER, verts, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 2 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);

        initialized = true;
    }

    public static void render(Matrix4f projection, Matrix4f view, Vector3f camPos,
                              float timeOfDay, Vector3f fogColor, float fogStart, float fogEnd) {
        render(projection, view, camPos, timeOfDay, fogColor, fogStart, fogEnd, 0.0f);
    }

    public static void render(Matrix4f projection, Matrix4f view, Vector3f camPos,
                              float timeOfDay, Vector3f fogColor, float fogStart, float fogEnd,
                              float weatherIntensity) {
        if (!initialized) return;

        double th = timeOfDay * Math.PI * 2.0;
        float elev = (float) Math.sin(th);
        float dayF = Math.max(0f, Math.min(1f, (elev + 0.10f) / 0.30f));
        dayF = dayF * dayF * (3 - 2 * dayF);
        float sunLevel = 0.12f + 0.88f * dayF;

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDepthMask(false);

        shader.use();
        shader.setUniform("projection", projection);
        shader.setUniform("view", view);
        shader.setUniform("uCamPos", camPos);
        shader.setUniform("uSunLevel", sunLevel);
        shader.setUniform("uDayF", dayF);
        shader.setUniform("uTime", (float) org.lwjgl.glfw.GLFW.glfwGetTime());
        shader.setUniform("uFogColor", fogColor);
        shader.setUniform("uFogStart", fogStart);
        shader.setUniform("uFogEnd", fogEnd);
        shader.setUniform("uWeatherIntensity", weatherIntensity);

        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        glBindVertexArray(0);

        glDepthMask(true);
        glDisable(GL_BLEND);
    }

    public static void cleanup() {
        if (!initialized) return;
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        initialized = false;
    }
}