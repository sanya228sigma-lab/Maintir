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
 * Солнце и луна: билборды на небесной сфере, вращаются вокруг игрока
 * по оси восток-запад. Текстуры с прозрачностью рисуются с блендингом
 * до основного мира (мир их перекрывает — «заходят за горы»).
 */
public class SkyRenderer {
    private static boolean initialized = false;
    private static Shader shader;
    private static int sunTex, moonTex, vao, vbo;

    // Градиентное небо: fullscreen-треугольник с двухцветной заливкой и мягким сиянием солнца
    private static Shader skyShader;
    private static int skyVao, skyVbo;

    public static void init() {
        if (initialized) return;

        String vert = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in vec2 aUV;
            out vec2 uv;
            uniform mat4 model;
            uniform mat4 view;
            uniform mat4 projection;
            void main() {
                uv = aUV;
                gl_Position = projection * view * model * vec4(aPos, 1.0);
            }
        """;
        String frag = """
            #version 330 core
            in vec2 uv;
            out vec4 FragColor;
            uniform sampler2D tex;
uniform float uAlpha;
            uniform vec3 uTint;
            void main() {
                vec4 c = texture(tex, uv);
                if (c.a < 0.05) discard; // полностью прозрачные пиксели
                FragColor = vec4(c.rgb * uTint, c.a * uAlpha);
            }
        """;
        shader = new Shader(vert, frag, true);

        sunTex = MenuRenderer.loadTexture("/suner.png");
        moonTex = MenuRenderer.loadTexture("/lyna.png");

        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, 6 * 5 * Float.BYTES, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 5 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 5 * Float.BYTES, 3 * Float.BYTES);
        glEnableVertexAttribArray(1);
        glBindVertexArray(0);

        initialized = true;

        // --- Градиентное небо: один fullscreen-треугольник ---
        String skyVert = """
            #version 330 core
            layout (location = 0) in vec2 aPos;
            out vec2 ndc;
            void main() {
                ndc = aPos;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """;
        String skyFrag = """
            #version 330 core
            in vec2 ndc;
            out vec4 FragColor;
            uniform vec3 uHorizon;
            uniform vec3 uZenith;
            uniform vec3 uSunView;
            uniform float uAspect;
            uniform float uScaleY;
            uniform float uDayF;
            uniform float uCursed;   // 1 = пасхалка сида 666: небо красное
            void main() {
                vec3 dir = normalize(vec3(ndc.x * uScaleY * uAspect, ndc.y * uScaleY, -1.0));
                float up = smoothstep(0.02, 0.55, dir.y);
                vec3 col = mix(uHorizon, uZenith, up);
                // Пасхалка: небо уходит в багрово-красный
                vec3 blood = vec3(0.34, 0.02, 0.03) + vec3(0.10, 0.0, 0.0) * up;
                col = mix(col, blood, uCursed);
                vec3 sun = normalize(uSunView);
                float sg = pow(max(dot(dir, sun), 0.0), 32.0);
                float h  = pow(max(dot(dir, sun), 0.0), 5.0);
                vec3 glow = mix(vec3(1.0, 0.87, 0.62), vec3(1.0, 0.12, 0.10), uCursed);
                col += glow * sg * 0.16 * uDayF;
                col += glow * h  * 0.06 * uDayF;
                FragColor = vec4(max(col, 0.0), 1.0);
            }
        """;
        skyShader = new Shader(skyVert, skyFrag, true);
        skyVao = glGenVertexArrays();
        skyVbo = glGenBuffers();
        glBindVertexArray(skyVao);
        glBindBuffer(GL_ARRAY_BUFFER, skyVbo);
        glBufferData(GL_ARRAY_BUFFER, 3 * 2 * Float.BYTES, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 2 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glBindVertexArray(0);
    }

    /** Пасхалка: сид 666 — красное небо и красные светила. */
    private static boolean cursed = false;

    public static void setCursed(boolean on) {
        cursed = on;
    }

    public static void render(Matrix4f projection, Matrix4f view, Vector3f camPos, float timeOfDay) {
        render(projection, view, camPos, timeOfDay, 1.0f);
    }

    public static void render(Matrix4f projection, Matrix4f view, Vector3f camPos, float timeOfDay, float sunVisibility) {
        if (!initialized) return;
        final float tr = 1.0f;
        final float tg = cursed ? 0.30f : 1.0f;
        final float tb = cursed ? 0.26f : 1.0f;

        double th = timeOfDay * Math.PI * 2.0;
        Vector3f sunDir = new Vector3f((float) Math.cos(th), (float) Math.sin(th), 0.22f).normalize();

        // --- Градиентное небо (до солнца, без записи глубины) ---
        glDepthMask(false);
        glDisable(GL_DEPTH_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

        skyShader.use();
        float elev = (float) Math.sin(th);
        float dayF = Math.max(0f, Math.min(1f, (elev + 0.10f) / 0.30f));
        dayF = dayF * dayF * (3 - 2 * dayF);
        float dusk = Math.max(0f, 1f - Math.abs(elev) / 0.16f);

        // Горизонтальный цвет совпадает с fog (World.getSkyColor), чтобы туман сливался
        float hr = 0.02f + (0.50f - 0.02f) * dayF;
        float hg = 0.03f + (0.80f - 0.03f) * dayF;
        float hb = 0.09f + (1.00f - 0.09f) * dayF;
        hr += (0.85f - hr) * dusk * 0.55f;
        hg += (0.38f - hg) * dusk * 0.55f;
        hb += (0.20f - hb) * dusk * 0.35f;

        // Зенит: мягкий переход от ночного глубокого к дневному голубому, с тёплым закатным акцентом
        float znr = 0.018f + (0.36f - 0.018f) * dayF;
        float zng = 0.028f + (0.56f - 0.028f) * dayF;
        float znb = 0.065f + (0.86f - 0.065f) * dayF;
        znr += (0.42f - znr) * dusk * 0.45f;
        zng += (0.28f - zng) * dusk * 0.45f;
        znb += (0.22f - znb) * dusk * 0.45f;

        skyShader.setUniform("uHorizon", hr, hg, hb);
        skyShader.setUniform("uZenith", znr, zng, znb);
        skyShader.setUniform("uAspect",
                projection.m11() / projection.m00());
        skyShader.setUniform("uScaleY", 1f / projection.m11());
        Vector3f sunView = new Vector3f(sunDir);
        new org.joml.Matrix3f().set(view).transform(sunView);
        skyShader.setUniform("uSunView", sunView.x, sunView.y, sunView.z);
        skyShader.setUniform("uDayF", dayF);
        skyShader.setUniform("uCursed", cursed ? 1.0f : 0.0f);

        // fullscreen-треугольник ((-1,-1) → (3,-1) → (-1,3) покрывает экран)
        float[] tri = { -1f, -1f, 3f, -1f, -1f, 3f };
        FloatBuffer triBuf = BufferUtils.createFloatBuffer(tri.length);
        triBuf.put(tri).flip();
        glBindVertexArray(skyVao);
        glBindBuffer(GL_ARRAY_BUFFER, skyVbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, triBuf);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindVertexArray(0);
        glDepthMask(true);

        // --- Солнце и луна: билборды (тот же порядок, что был) ---
        glDisable(GL_DEPTH_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

        shader.use();
        shader.setUniform("projection", projection);
        shader.setUniform("view", view);
        shader.setUniform("tex", 0);
        shader.setUniform("uTint", tr, tg, tb);

        if (sunTex != 0) drawBillboard(camPos, sunDir, 420f, 64f, sunTex, sunVisibility);
        if (moonTex != 0) drawBillboard(camPos, new Vector3f(sunDir).negate(), 420f, 44f, moonTex, sunVisibility);

        // Мягкий ореол (аддитивный блюм) вокруг светил
        glBlendFunc(GL_ONE, GL_ONE);
        if (sunTex != 0) drawBillboard(camPos, sunDir, 420f, 170f, sunTex, 0.35f * sunVisibility);
        if (moonTex != 0) drawBillboard(camPos, new Vector3f(sunDir).negate(), 420f, 110f, moonTex, 0.30f * sunVisibility);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
    }

    /** Квад, повёрнутый к камере, в направлении dir на расстоянии dist. */
    private static void drawBillboard(Vector3f camPos, Vector3f dir, float dist, float size, int texId, float alpha) {
        Vector3f center = new Vector3f(dir).mul(dist).add(camPos);

        Vector3f fwd = new Vector3f(dir).negate(); // к камере
        Vector3f worldUp = new Vector3f(0, 1, 0);
        Vector3f right = new Vector3f(fwd).cross(worldUp);
        if (right.lengthSquared() < 1e-6f) right.set(1, 0, 0);
        right.normalize();
        Vector3f up = new Vector3f(right).cross(fwd).normalize();

        float s = size * 0.5f;
        Vector3f c00 = new Vector3f(center).sub(new Vector3f(right).mul(s)).sub(new Vector3f(up).mul(s));
        Vector3f c10 = new Vector3f(center).add(new Vector3f(right).mul(s)).sub(new Vector3f(up).mul(s));
        Vector3f c11 = new Vector3f(center).add(new Vector3f(right).mul(s)).add(new Vector3f(up).mul(s));
        Vector3f c01 = new Vector3f(center).sub(new Vector3f(right).mul(s)).add(new Vector3f(up).mul(s));

        float[] v = {
                c00.x, c00.y, c00.z, 0, 1,
                c10.x, c10.y, c10.z, 1, 1,
                c11.x, c11.y, c11.z, 1, 0,
                c00.x, c00.y, c00.z, 0, 1,
                c11.x, c11.y, c11.z, 1, 0,
                c01.x, c01.y, c01.z, 0, 0,
        };
        FloatBuffer buf = BufferUtils.createFloatBuffer(v.length);
        buf.put(v).flip();

        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, texId);
        Matrix4f model = new Matrix4f();
        shader.setUniform("model", model);
        shader.setUniform("uAlpha", alpha);

        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, buf);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        glBindVertexArray(0);
    }

    public static void cleanup() {
        if (!initialized) return;
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        if (sunTex != 0) glDeleteTextures(sunTex);
        if (moonTex != 0) glDeleteTextures(moonTex);
        if (skyVao != 0) glDeleteVertexArrays(skyVao);
        if (skyVbo != 0) glDeleteBuffers(skyVbo);
        initialized = false;
    }
}
