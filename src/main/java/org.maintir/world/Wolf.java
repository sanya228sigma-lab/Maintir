package org.maintir.world;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.maintir.engine.MenuRenderer;
import org.maintir.engine.Shader;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Второй моб — волк.
 * ИИ: бродит как свинья, но замечает игрока с 9 блоков и преследует его
 * (в творческом режиме игрок «не пахнет» — волк не охотится). Укус отнимает HP.
 * После удара игроком волк в ярости: преследует, пока не умрёт или игрок не уйдёт далеко.
 * 3 удара ЛКМ убивают волка.
 * Модель: тёмные коробки с кожей koza_svini.png, затемнённой шейдером (uTint),
 * глаза-угольки светятся в темноте. Своя текстура — позже (MenuRenderer.loadTexture).
 */
public class Wolf {

    // --- Габариты модели (локальные координаты, морда смотрит в +Z) ---
    private static final float BODY_HX = 0.30f, BODY_HY = 0.24f, BODY_HZ = 0.58f, BODY_CY = 0.62f;
    private static final float HEAD_S = 0.22f, HEAD_CY = 0.78f, HEAD_CZ = 0.64f;
    private static final float MUZZLE_HX = 0.09f, MUZZLE_HY = 0.07f, MUZZLE_HZ = 0.10f;
    private static final float EAR_X = 0.11f, EAR_CY = 1.04f, EAR_HX = 0.05f, EAR_HY = 0.09f, EAR_HZ = 0.04f;
    private static final float LEG_H = 0.44f, LEG_HX = 0.07f, LEG_HZ = 0.07f;
    private static final float LEG_FZ = 0.40f, LEG_X = 0.18f;
    private static final float TAIL_CY = 0.70f, TAIL_CZ = -0.62f, TAIL_HX = 0.07f, TAIL_HY = 0.07f, TAIL_HZ = 0.24f;
    private static final float EYE_Y = 0.83f, EYE_X = 0.09f, EYE_S = 0.055f;

    private static final int FLOATS_PER_WOLF = 14000;

    // Замечает игрока с 9 блоков; кусает с 1.5; укус 800 HP (макс 10000)
    public static final float AGGRO_RANGE = 9.0f;
    public static final float ATTACK_RANGE = 1.5f;
    public static final float BITE_DAMAGE = 800f;

    private static boolean assetsReady = false;
    private static int skinTexture;
    private static int vao, vbo;       // тело: pos3 + uv2 + shade1
    private static int eyeVao, eyeVbo; // глаза: pos3 + color3
    private static Shader bodyShader;
    private static Shader colorShader;
    private static final FloatBuffer staging = BufferUtils.createFloatBuffer(FLOATS_PER_WOLF);

    /** Общая яркость (день/ночь) — задаётся миром перед отрисовкой. */
    private static volatile float dayBrightness = 1.0f;

    public static void setDayBrightness(float b) {
        dayBrightness = b;
    }

    public float x, y, z;
    private float yaw;
    private float targetYaw;
    private float stateTimer;
    private boolean walking;
    private float legPhase;
    private float fallSpeed;

    private int hp = 3;                 // 3 удара ЛКМ
    private boolean enraged = false;    // после удара игроком — преследует вечно
    private float attackCooldown = 0f;

    // Кэш тела: пересобираем вершины только когда волк реально движется/поворачивается
    private FloatBuffer bodyCache;
    private long bodyKey = Long.MIN_VALUE;

    public Wolf(float x, float surfaceY, float z) {
        this.x = x;
        this.y = surfaceY;
        this.z = z;
        this.yaw = (float) (Math.random() * Math.PI * 2);
        this.targetYaw = yaw;
        this.stateTimer = 1.0f;
    }

    public boolean alive() {
        return hp > 0;
    }

    /** Разъярён (после удара игрока гонится, пока не умрёт или не убежит далеко). */
    public boolean isEnraged() {
        return enraged;
    }

    /** Удар игроком (ЛКМ). @return жив ли волк после удара. */
    public boolean hurt(int damage) {
        if (hp <= 0) return false;
        hp -= Math.max(1, damage);
        enraged = hp > 0; // умирающий предпоследний удар всё равно бушует
        return hp > 0;
    }

    /** Удар без урона по умолчанию (1). */
    public boolean hurt() {
        return hurt(1);
    }

    // ---------- Ресурсы ----------

    public static void initAssets() {
        if (assetsReady) return;

        skinTexture = MenuRenderer.loadTexture("/koza_svini.png");

        String bodyVert = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in vec2 aUV;
            layout (location = 2) in float aShade;
            out vec2 uv;
            out float shade;
            uniform mat4 view;
            uniform mat4 projection;
            void main() {
                uv = aUV;
                shade = aShade;
                gl_Position = projection * view * vec4(aPos, 1.0);
            }
        """;
        String bodyFrag = """
            #version 330 core
            in vec2 uv;
            in float shade;
            out vec4 FragColor;
            uniform sampler2D uSkin;
            uniform float uBright;
            uniform vec3 uTint;
            void main() {
                vec4 c = texture(uSkin, uv);
                FragColor = vec4(c.rgb * uTint * shade * uBright, c.a);
            }
        """;
        bodyShader = new Shader(bodyVert, bodyFrag, true);

        String colVert = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in vec3 aColor;
            out vec3 color;
            uniform mat4 view;
            uniform mat4 projection;
            void main() {
                color = aColor;
                gl_Position = projection * view * vec4(aPos, 1.0);
            }
        """;
        String colFrag = """
            #version 330 core
            in vec3 color;
            out vec4 FragColor;
            uniform float uBright;
            void main() { FragColor = vec4(color * max(0.45, uBright), 1.0); }
        """;
        colorShader = new Shader(colVert, colFrag, true);

        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, (long) FLOATS_PER_WOLF * Float.BYTES, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 6 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, 6 * Float.BYTES, 3 * Float.BYTES);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 1, GL_FLOAT, false, 6 * Float.BYTES, 5 * Float.BYTES);
        glEnableVertexAttribArray(2);
        glBindVertexArray(0);

        // Отдельный VAO для глаз: pos3 + color3
        eyeVao = glGenVertexArrays();
        eyeVbo = glGenBuffers();
        glBindVertexArray(eyeVao);
        glBindBuffer(GL_ARRAY_BUFFER, eyeVbo);
        glBufferData(GL_ARRAY_BUFFER, 256 * Float.BYTES, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 6 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 3, GL_FLOAT, false, 6 * Float.BYTES, 3 * Float.BYTES);
        glEnableVertexAttribArray(1);
        glBindVertexArray(0);

        assetsReady = true;
    }

    public static void cleanupAssets() {
        if (!assetsReady) return;
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        glDeleteBuffers(eyeVbo);
        glDeleteVertexArrays(eyeVao);
        assetsReady = false;
    }

    // ---------- Логика ----------

    /**
     * @param player null в творческом режиме — волк охотится только на живых.
     */
    public void update(float dt, World world, Vector3f playerPos, Player player) {
        if (hp <= 0) return;
        // Не обновлять в невычисленных чанках (иначе телепорт на «потолок мира»)
        if (world.topBlockId((int) Math.floor(x), (int) Math.floor(z)) == 0) return;

        float dxp = playerPos.x - x;
        float dzp = playerPos.z - z;
        float distSq = dxp * dxp + dzp * dzp;
        boolean playerTargetable = player != null && player.getMode() == GameMode.SURVIVAL;
        boolean seesPlayer = playerTargetable && distSq < AGGRO_RANGE * AGGRO_RANGE;
        boolean chasing = enraged || seesPlayer;

        // --- ИИ ---
        stateTimer -= dt;
        if (chasing) {
            // Целься в игрока
            targetYaw = (float) Math.atan2(dxp, dzp);
        } else if (stateTimer <= 0) {
            walking = Math.random() < 0.7;
            if (walking) {
                targetYaw = (float) (Math.random() * Math.PI * 2);
                stateTimer = 2.0f + (float) Math.random() * 3.0f;
            } else {
                stateTimer = 1.0f + (float) Math.random() * 2.5f;
            }
        }

        // Плавный поворот: в погоне быстрее, чем при брожении
        double diff = Math.atan2(Math.sin(targetYaw - yaw), Math.cos(targetYaw - yaw));
        yaw += diff * Math.min(1.0f, dt * (chasing ? 8.0f : 4.0f));

        walking = chasing || walking;
        if (walking) {
            float speed = chasing ? 2.6f : 1.5f;
            float nx = x + (float) Math.sin(yaw) * speed * dt;
            float nz = z + (float) Math.cos(yaw) * speed * dt;

            // Стена впереди (блок на уровне тела) — разворот
            int ax = (int) Math.floor(x + Math.sin(yaw) * 0.7);
            int az = (int) Math.floor(z + Math.cos(yaw) * 0.7);
            if (world.isSolidForPhysics(ax, (int) Math.floor(y) + 1, az)) {
                targetYaw = yaw + (float) Math.PI + (float) (Math.random() - 0.5);
                stateTimer = Math.max(stateTimer, 1.2f);
                if (!chasing) walking = false;
            } else {
                x = nx;
                z = nz;
                legPhase += dt * (chasing ? 14.0f : 10.0f);
            }
        }

        // --- Укус ---
        if (chasing) {
            attackCooldown -= dt;
            if (distSq < ATTACK_RANGE * ATTACK_RANGE && attackCooldown <= 0) {
                if (playerTargetable) {
                    player.damage(BITE_DAMAGE);
                    attackCooldown = 1.5f;
                }
            }
        } else {
            attackCooldown = 0.5f; // первый укус не мгновенный
        }

        // --- Рельеф: мягкое следование поверхности ---
        int surface = world.surfaceHeight((int) Math.floor(x), (int) Math.floor(z));
        if (y < surface - 0.01f) {
            fallSpeed += 22.0f * dt;
            y += fallSpeed * dt;
            if (y >= surface) { y = surface; fallSpeed = 0; }
        } else {
            y += (surface - y) * Math.min(1.0f, dt * 10.0f);
            fallSpeed = 0;
        }
    }

    // ---------- Рендер ----------

    public void render(Matrix4f view, Matrix4f projection, Vector3f playerPos) {
        long key = bodyKey();
        FloatBuffer body;
        if (key != bodyKey || bodyCache == null) {
            staging.clear();
            buildBody(staging);
            staging.flip();
            if (bodyCache == null) bodyCache = BufferUtils.createFloatBuffer(FLOATS_PER_WOLF);
            bodyCache.clear();
            bodyCache.put(staging);
            bodyCache.flip();
            bodyKey = key;
        }
        body = bodyCache;

        bodyShader.use();
        bodyShader.setUniform("view", view);
        bodyShader.setUniform("projection", projection);
        bodyShader.setUniform("uSkin", 0);
        bodyShader.setUniform("uBright", dayBrightness);
        bodyShader.setUniform("uTint", 0.45f, 0.42f, 0.40f);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, skinTexture);

        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, body);
        glDrawArrays(GL_TRIANGLES, 0, body.remaining() / 6);

        renderEyes(view, projection, (float) Math.cos(yaw), (float) Math.sin(yaw),
                walking ? (float) Math.abs(Math.sin(legPhase)) * 0.03f : 0.0f);
    }

    /** Вершины тела строятся в staging: всё, что зависит от анимации движения. */
    private void buildBody(FloatBuffer staging) {
        float cos = (float) Math.cos(yaw);
        float sin = (float) Math.sin(yaw);
        float bob = walking ? (float) Math.abs(Math.sin(legPhase)) * 0.03f : 0.0f;

        // UV-области кожи (та же текстура, что у свиньи — области чуть иначе разбиты)
        float[][] uvBody   = {{0.05f, 0.05f, 0.55f, 0.55f}};
        float[][] uvHead   = {{0.55f, 0.05f, 0.95f, 0.45f}};
        float[][] uvMuzzle = {{0.30f, 0.62f, 0.70f, 0.86f}};
        float[][] uvLeg    = {{0.05f, 0.62f, 0.30f, 0.88f}};
        float[][] uvTail   = {{0.70f, 0.62f, 0.95f, 0.85f}};

        // Тело, голова, морда
        addBox(staging, 0, BODY_CY + bob, 0, BODY_HX, BODY_HY, BODY_HZ, uvBody[0], cos, sin, 1.0f);
        addBox(staging, 0, HEAD_CY + bob, HEAD_CZ, HEAD_S, HEAD_S, HEAD_S, uvHead[0], cos, sin, 1.0f);
        addBox(staging, 0, HEAD_CY + bob - 0.03f, HEAD_CZ + HEAD_S + MUZZLE_HZ - 0.02f,
                MUZZLE_HX, MUZZLE_HY, MUZZLE_HZ, uvMuzzle[0], cos, sin, 0.95f);

        // Уши (стоячие)
        addBox(staging, -EAR_X, EAR_CY + bob, HEAD_CZ - 0.02f, EAR_HX, EAR_HY, EAR_HZ, uvHead[0], cos, sin, 0.85f);
        addBox(staging, EAR_X, EAR_CY + bob, HEAD_CZ - 0.02f, EAR_HX, EAR_HY, EAR_HZ, uvHead[0], cos, sin, 0.85f);

        // Хвост сзади (в локальных -Z)
        addBox(staging, 0, TAIL_CY + bob, TAIL_CZ, TAIL_HX, TAIL_HY, TAIL_HZ, uvTail[0], cos, sin, 0.80f);

        // Ноги: диагональные пары качаются в противофазе
        float swing = walking ? (float) Math.sin(legPhase) * 0.14f : 0.0f;
        addLeg(staging, -LEG_X, LEG_FZ, swing, uvLeg[0], cos, sin);
        addLeg(staging, LEG_X, -LEG_FZ, swing, uvLeg[0], cos, sin);
        addLeg(staging, LEG_X, LEG_FZ, -swing, uvLeg[0], cos, sin);
        addLeg(staging, -LEG_X, -LEG_FZ, -swing, uvLeg[0], cos, sin);
    }

    /** Ключ состояния тела: при неизменном — вершины не пересобираются. */
    private long bodyKey() {
        long key = walking ? 1 : 0;
        key = key * 31 + (int) (yaw * 114.591559f);         // ~0.5° точность поворота
        key = key * 31 + (int) (legPhase * 10.0f);          // фаза шага
        key = key * 31 + (int) (x * 8.0f);
        key = key * 31 + (int) (y * 8.0f);
        key = key * 31 + (int) (z * 8.0f);
        return key;
    }

    private void renderEyes(Matrix4f view, Matrix4f projection, float cos, float sin, float bob) {
        float zf = HEAD_CZ + HEAD_S + 0.012f; // чуть перед мордой

        staging.clear();
        // Уголки светятся в темноте (цвет уже ярко-жёлтый, шейдер умножает на max(0.45, uBright))
        eyeQuad(staging, -EYE_X, EYE_Y + bob, zf, EYE_S, EYE_S, 1f, 0.72f, 0.15f, cos, sin);
        eyeQuad(staging, EYE_X, EYE_Y + bob, zf, EYE_S, EYE_S, 1f, 0.72f, 0.15f, cos, sin);
        staging.flip();

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

        colorShader.use();
        colorShader.setUniform("view", view);
        colorShader.setUniform("projection", projection);
        colorShader.setUniform("uBright", dayBrightness);

        glBindVertexArray(eyeVao);
        glBindBuffer(GL_ARRAY_BUFFER, eyeVbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, staging);
        glDrawArrays(GL_TRIANGLES, 0, staging.remaining() / 6);
        glBindVertexArray(0);

        glDisable(GL_BLEND);
    }

    /** Квад глаза, стоящий вертикально на передней грани головы. */
    private void eyeQuad(FloatBuffer buf, float lx, float ly, float lz,
                         float hw, float hh, float r, float g, float b, float cos, float sin) {
        // 4 угла в локальных координатах (плоскость XY, нормаль +Z)
        float[][] c = {
                {lx - hw, ly - hh, lz},
                {lx + hw, ly - hh, lz},
                {lx + hw, ly + hh, lz},
                {lx - hw, ly + hh, lz},
        };
        int[][] idx = {{0, 1, 2}, {0, 2, 3}};
        for (int[] tri : idx) {
            for (int i : tri) {
                buf.put(transformX(c[i][0], c[i][2], cos, sin) + x);
                buf.put(c[i][1] + y);
                buf.put(transformZ(c[i][0], c[i][2], cos, sin) + z);
                buf.put(r); buf.put(g); buf.put(b);
            }
        }
    }

    private void addLeg(FloatBuffer buf, float lx, float lz, float swing,
                        float[] uv, float cos, float sin) {
        float lzz = lz + swing;
        addBox(buf, lx, LEG_H, lzz, LEG_HX, LEG_H, LEG_HZ, uv, cos, sin, 0.85f);
    }

    /**
     * Коробка: 6 граней с затенением и UV. Центр (cx,cy,cz), полуразмеры (hx,hy,hz).
     * Локальные координаты поворачиваются вокруг Y и переносятся в мир.
     */
    private void addBox(FloatBuffer buf, float cx, float cy, float cz,
                        float hx, float hy, float hz, float[] uv,
                        float cos, float sin, float shadeMul) {
        float x0 = cx - hx, x1 = cx + hx;
        float y0 = cy - hy, y1 = cy + hy;
        float z0 = cz - hz, z1 = cz + hz;
        float u0 = uv[0], v0 = uv[1], u1 = uv[2], v1 = uv[3];

        // shade: верх 1.0, низ 0.55, перед/зад 0.88, бока 0.74
        // Верх (+Y)
        face(buf, x0,y1,z0, x1,y1,z0, x1,y1,z1, x0,y1,z1, u0,v0,u1,v1, 1.00f*shadeMul, cos, sin);
        // Низ (-Y)
        face(buf, x0,y0,z0, x0,y0,z1, x1,y0,z1, x1,y0,z0, u0,v0,u1,v1, 0.55f*shadeMul, cos, sin);
        // Перед (+Z)
        face(buf, x0,y0,z1, x0,y1,z1, x1,y1,z1, x1,y0,z1, u0,v0,u1,v1, 0.88f*shadeMul, cos, sin);
        // Зад (-Z)
        face(buf, x1,y0,z0, x1,y1,z0, x0,y1,z0, x0,y0,z0, u0,v0,u1,v1, 0.88f*shadeMul, cos, sin);
        // Право (+X)
        face(buf, x1,y0,z1, x1,y1,z1, x1,y1,z0, x1,y0,z0, u0,v0,u1,v1, 0.74f*shadeMul, cos, sin);
        // Лево (-X)
        face(buf, x0,y0,z0, x0,y1,z0, x0,y1,z1, x0,y0,z1, u0,v0,u1,v1, 0.74f*shadeMul, cos, sin);
    }

    /** Одна грань: 4 угла (локальные) + UV, развёрнута в 6 вершин (уже в мировых координатах). */
    private void face(FloatBuffer buf,
                      float ax, float ay, float az,
                      float bx, float by, float bz,
                      float cx2, float cy2, float cz2,
                      float dx, float dy, float dz,
                      float u0, float v0, float u1, float v1,
                      float shade, float cos, float sin) {
        float[][] p = {
                {ax, ay, az, u0, v0},
                {bx, by, bz, u1, v0},
                {cx2, cy2, cz2, u1, v1},
                {dx, dy, dz, u0, v1},
        };
        int[][] idx = {{0, 1, 2}, {0, 2, 3}};
        for (int[] tri : idx) {
            for (int i : tri) {
                buf.put(transformX(p[i][0], p[i][2], cos, sin) + x);
                buf.put(p[i][1] + y);
                buf.put(transformZ(p[i][0], p[i][2], cos, sin) + z);
                buf.put(p[i][3]);
                buf.put(p[i][4]);
                buf.put(shade);
            }
        }
    }

    private static float transformX(float lx, float lz, float cos, float sin) {
        return lx * cos + lz * sin;
    }

    private static float transformZ(float lx, float lz, float cos, float sin) {
        return -lx * sin + lz * cos;
    }
}
