package org.maintir.engine;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Визуальная часть взрывов: огненный шар, искры, дым, ударная волна и
 * грибовидное облако для ядерного заряда.
 *
 * Частицы — камерные билборды: каждый кадр CPU собирает из них два буфера
 * (аддитивный огонь и обычный дым) и рисует одним шейдером. Тяжёлой
 * текстуры нет — мягкий круг считается в фрагментном шейдере. Сцена
 * остаётся видимой за дымом, потому что глубина пишется только миром.
 */
public final class ExplosionRenderer {

    private static final ExplosionRenderer INSTANCE = new ExplosionRenderer();

    public static ExplosionRenderer get() {
        return INSTANCE;
    }

    private static final int MAX_PARTICLES = 2600;
    private static final int FLOATS_PER_VERTEX = 9;   // pos(3) + uv(2) + rgba(4)
    private static final int VERTS_PER_QUAD = 6;

    private static final int T_FIRE = 0;
    private static final int T_SMOKE = 1;
    private static final int T_SPARK = 2;
    private static final int T_DEBRIS = 3;

    private static final class Particle {
        float x, y, z;
        float vx, vy, vz;
        float size, sizeVel;
        float life, maxLife;
        float r, g, b, a;
        float gravity, drag;
        int type;
    }

    private static final class Blast {
        float x, y, z;
        float radius;
        float age;
        boolean nuclear;
        float smokeTimer, stemTimer, capTimer, dustTimer, fireTimer;
    }

    private static final class Ring {
        float x, y, z;
        float maxRadius;
        float age, life;
        float alpha;
    }

    private final List<Particle> particles = new ArrayList<>();
    private final List<Blast> blasts = new ArrayList<>();
    private final List<Ring> rings = new ArrayList<>();
    private final Random rnd = new Random();

    private Shader particleShader;
    private Shader ringShader;
    private int particleVao, particleVbo;
    private int ringVao, ringVbo;
    private FloatBuffer vertexBuffer;
    private FloatBuffer ringBuffer;
    private boolean initialized = false;

    private float time = 0f;
    private float flash = 0f;
    private float shake = 0f;
    private final Vector3f shakeOffset = new Vector3f();

    private ExplosionRenderer() {}

    // ------------------------------------------------------------------ запуск

    /** Создаёт эффект взрыва в точке (радиус — в блоках, как у разрушения). */
    public void spawn(float x, float y, float z, float radius, boolean nuclear) {
        init();
        Blast b = new Blast();
        b.x = x;
        b.y = y;
        b.z = z;
        b.radius = radius;
        b.nuclear = nuclear;
        blasts.add(b);

        if (nuclear) {
            addRing(x, y - 0.35f, z, radius * 1.35f, 2.4f, 0.72f);
            addRing(x, y, z, radius * 2.4f, 3.4f, 0.34f);
        } else {
            addRing(x, y - 0.35f, z, radius * 1.7f, 0.85f, 0.5f);
        }

        // Яркое ядро — один большой билборд, который быстро раздувается и гаснет.
        Particle core = particle(x, y, z, 0, 0, 0,
                radius * (nuclear ? 0.9f : 0.85f), radius * (nuclear ? 0.55f : 0.9f),
                nuclear ? 1.9f : 0.65f, T_FIRE);
        core.a = nuclear ? 0.85f : 0.7f;
        disablePhysics(core);

        int fireCount = nuclear ? 240 : 60;
        for (int i = 0; i < fireCount; i++) {
            Vector3f dir = randomDir();
            float speed = radius * (nuclear ? 0.55f : 0.95f) * (0.18f + rnd.nextFloat() * 0.82f);
            Particle p = particle(x + dir.x * radius * 0.08f,
                    y + dir.y * radius * 0.08f,
                    z + dir.z * radius * 0.08f,
                    dir.x * speed, dir.y * speed + (nuclear ? 2f : 0f), dir.z * speed,
                    radius * (nuclear ? 0.1f : 0.13f) * (0.55f + rnd.nextFloat()),
                    radius * (nuclear ? 0.07f : 0.09f),
                    (nuclear ? 2.4f : 1.1f) * (0.55f + rnd.nextFloat() * 0.9f), T_FIRE);
            p.a = 0.5f + rnd.nextFloat() * 0.35f;
            p.gravity = -2.0f;
            p.drag = 1.6f;
        }

        int sparkCount = nuclear ? 220 : 70;
        for (int i = 0; i < sparkCount; i++) {
            Vector3f dir = randomDir();
            float speed = radius * (nuclear ? 2.2f : 2.8f) * (0.25f + rnd.nextFloat());
            Particle p = particle(x, y + 0.4f, z,
                    dir.x * speed, Math.abs(dir.y) * speed + 3f, dir.z * speed,
                    0.16f + rnd.nextFloat() * 0.3f, 0.15f,
                    0.7f + rnd.nextFloat() * 1.6f, T_SPARK);
            p.gravity = 20f;
            p.drag = 0.35f;
            p.a = 0.9f;
        }

        int debrisCount = nuclear ? 160 : 45;
        for (int i = 0; i < debrisCount; i++) {
            Vector3f dir = randomDir();
            float speed = radius * (nuclear ? 1.25f : 1.5f) * (0.2f + rnd.nextFloat() * 0.9f);
            float[] col = debrisColor();
            Particle p = particle(x, y + 0.5f, z,
                    dir.x * speed, Math.abs(dir.y) * speed * 0.6f + 4f, dir.z * speed,
                    0.3f + rnd.nextFloat() * 0.7f, 0.05f,
                    1.6f + rnd.nextFloat() * 2.4f, T_DEBRIS);
            p.r = col[0];
            p.g = col[1];
            p.b = col[2];
            p.a = 0.9f;
            p.gravity = 24f;
            p.drag = 0.2f;
        }

        flash = Math.max(flash, nuclear ? 1.0f : 0.45f);
    }

    /** Искры на фитиле подожжённого динамита. Вызывается каждый кадр. */
    public void spawnFuse(float x, float y, float z) {
        init();
        Particle p = particle(x + (rnd.nextFloat() - 0.5f) * 0.5f, y,
                z + (rnd.nextFloat() - 0.5f) * 0.5f,
                (rnd.nextFloat() - 0.5f) * 0.8f, 1.6f + rnd.nextFloat() * 1.8f,
                (rnd.nextFloat() - 0.5f) * 0.8f,
                0.1f + rnd.nextFloat() * 0.12f, 0.0f,
                0.35f + rnd.nextFloat() * 0.35f, T_SPARK);
        p.gravity = 12f;
        p.drag = 0.4f;
        p.a = 1.0f;
    }

    // ------------------------------------------------------------------ симуляция

    public void update(float dt, Vector3f cameraPos) {
        if (!initialized) return;
        time += dt;

        for (int i = blasts.size() - 1; i >= 0; i--) {
            Blast b = blasts.get(i);
            b.age += dt;
            emit(b, dt);
            float maxAge = b.nuclear ? 26f : 8f;
            if (b.age > maxAge) blasts.remove(i);
        }

        for (int i = rings.size() - 1; i >= 0; i--) {
            Ring r = rings.get(i);
            r.age += dt;
            if (r.age >= r.life) rings.remove(i);
        }

        for (int i = particles.size() - 1; i >= 0; i--) {
            Particle p = particles.get(i);
            p.life -= dt;
            if (p.life <= 0f) {
                particles.remove(i);
                continue;
            }
            p.vy -= p.gravity * dt;
            float damp = Math.max(0f, 1f - p.drag * dt);
            p.vx *= damp;
            p.vy *= damp;
            p.vz *= damp;
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.z += p.vz * dt;
            p.size = Math.max(0.02f, p.size + p.sizeVel * dt);
        }

        // Вспышка и тряска: чем ближе взрыв, тем сильнее кадр ходит.
        flash = 0f;
        shake = 0f;
        for (Blast b : blasts) {
            float dist = distance(b.x, b.y, b.z, cameraPos);
            float near = 1f / (1f + dist / (b.radius * 1.6f + 8f));
            if (b.nuclear) {
                float f = 1f - b.age * 1.4f;
                if (f > 0f) flash = Math.max(flash, f * f);
                float s = (1f - b.age / 5.5f) * near * 0.75f;
                if (s > 0f) shake = Math.max(shake, s);
            } else {
                float f = 1f - b.age * 5.5f;
                if (f > 0f) flash = Math.max(flash, f * 0.3f * near);
                float s = (1f - b.age / 1.4f) * near * 0.3f;
                if (s > 0f) shake = Math.max(shake, s);
            }
        }
        shake = Math.min(0.85f, shake);
        shakeOffset.set(
                (float) (Math.sin(time * 47.0) * 0.65 + Math.sin(time * 91.0) * 0.35),
                (float) (Math.cos(time * 53.0) * 0.65 + Math.cos(time * 103.0) * 0.35),
                (float) (Math.sin(time * 67.0) * 0.65 + Math.cos(time * 83.0) * 0.35)
        ).mul(shake);
    }

    private void emit(Blast b, float dt) {
        if (b.nuclear) emitNuclear(b, dt);
        else emitSmall(b, dt);
    }

    /** Обычный динамит: невысокий столб чёрного дыма и немного пыли. */
    private void emitSmall(Blast b, float dt) {
        if (b.age > 2.4f) return;
        b.smokeTimer += dt;
        while (b.smokeTimer >= 0.045f) {
            b.smokeTimer -= 0.045f;
            float ang = rnd.nextFloat() * 6.283f;
            float rad = rnd.nextFloat() * b.radius * 0.75f;
            Particle p = particle(b.x + (float) Math.cos(ang) * rad,
                    b.y + rnd.nextFloat() * b.radius * 0.5f,
                    b.z + (float) Math.sin(ang) * rad,
                    (rnd.nextFloat() - 0.5f) * 1.5f, 2.2f + rnd.nextFloat() * 3.2f,
                    (rnd.nextFloat() - 0.5f) * 1.5f,
                    1.0f + rnd.nextFloat() * 2.0f, 1.4f + rnd.nextFloat() * 1.8f,
                    2.6f + rnd.nextFloat() * 3.2f, T_SMOKE);
            float shade = 0.18f + rnd.nextFloat() * 0.16f;
            p.r = shade;
            p.g = shade * 0.95f;
            p.b = shade * 0.9f;
            p.a = 0.5f;
            p.gravity = -0.9f;
            p.drag = 0.7f;
        }
    }

    /** Ядерный заряд: огненный шар, растущий столб, шапка гриба и пылевая волна. */
    private void emitNuclear(Blast b, float dt) {
        float r = b.radius;

        // Огненный шар продолжает бурлить первые секунды.
        if (b.age < 3.2f) {
            b.fireTimer += dt;
            while (b.fireTimer >= 0.025f) {
                b.fireTimer -= 0.025f;
                Vector3f dir = randomDir();
                float speed = r * 0.28f * (0.2f + rnd.nextFloat());
                Particle p = particle(b.x + dir.x * r * 0.3f,
                        b.y + Math.abs(dir.y) * r * 0.25f + b.age * 3.0f,
                        b.z + dir.z * r * 0.3f,
                        dir.x * speed, Math.abs(dir.y) * speed + 5f, dir.z * speed,
                        r * 0.12f * (0.6f + rnd.nextFloat()), r * 0.06f,
                        1.4f + rnd.nextFloat() * 1.8f, T_FIRE);
                p.a = 0.45f + rnd.nextFloat() * 0.35f;
                p.gravity = -2.5f;
                p.drag = 1.1f;
            }
        }

        // Столб: поднимается от эпицентра, слегка вихляя.
        if (b.age > 0.35f && b.age < 9.5f) {
            b.stemTimer += dt;
            while (b.stemTimer >= 0.022f) {
                b.stemTimer -= 0.022f;
                float ang = rnd.nextFloat() * 6.283f;
                float rad = 1.5f + rnd.nextFloat() * (2.5f + b.age * 0.6f);
                float y = b.y + Math.min(r * 1.05f, 2f + (b.age - 0.35f) * 7.5f);
                Particle p = particle(b.x + (float) Math.cos(ang) * rad,
                        y + (rnd.nextFloat() - 0.5f) * 3f,
                        b.z + (float) Math.sin(ang) * rad,
                        (rnd.nextFloat() - 0.5f) * 2.0f, 5f + rnd.nextFloat() * 7f,
                        (rnd.nextFloat() - 0.5f) * 2.0f,
                        r * 0.1f * (0.6f + rnd.nextFloat() * 0.8f), r * 0.045f,
                        5f + rnd.nextFloat() * 6f, T_SMOKE);
                float shade = 0.22f + rnd.nextFloat() * 0.18f;
                p.r = shade * 1.1f;
                p.g = shade;
                p.b = shade * 0.88f;
                p.a = 0.55f;
                p.gravity = -1.8f;
                p.drag = 0.45f;
            }
        }

        // Шапка: расходится в стороны на высоте, образуя «шляпку» гриба.
        if (b.age > 1.5f && b.age < 15f) {
            b.capTimer += dt;
            while (b.capTimer >= 0.018f) {
                b.capTimer -= 0.018f;
                float ang = rnd.nextFloat() * 6.283f;
                float rad = rnd.nextFloat() * (r * 0.22f + 1f);
                float rise = Math.min(1f, (b.age - 1.5f) / 6f);
                float h = b.y + r * (0.95f + 0.4f * rise)
                        + (rnd.nextFloat() - 0.5f) * r * 0.18f;
                float out = r * (0.14f + rnd.nextFloat() * 0.22f);
                Particle p = particle(b.x + (float) Math.cos(ang) * rad, h,
                        b.z + (float) Math.sin(ang) * rad,
                        (float) Math.cos(ang) * out, 1.0f + rnd.nextFloat() * 2.5f,
                        (float) Math.sin(ang) * out,
                        r * 0.12f * (0.7f + rnd.nextFloat() * 0.8f), r * 0.04f,
                        9f + rnd.nextFloat() * 8f, T_SMOKE);
                float shade = 0.26f + rnd.nextFloat() * 0.2f;
                p.r = shade * 1.08f;
                p.g = shade * 0.98f;
                p.b = shade * 0.9f;
                p.a = 0.5f;
                p.gravity = -0.3f;
                p.drag = 0.5f;
            }
        }

        // Пылевая волна по земле: расходится кольцом и оседает.
        if (b.age > 0.8f && b.age < 8f) {
            b.dustTimer += dt;
            while (b.dustTimer >= 0.016f) {
                b.dustTimer -= 0.016f;
                float ang = rnd.nextFloat() * 6.283f;
                float rad = 2f + rnd.nextFloat() * 4f;
                float out = r * (0.25f + rnd.nextFloat() * 0.3f);
                Particle p = particle(b.x + (float) Math.cos(ang) * rad, b.y - 0.3f,
                        b.z + (float) Math.sin(ang) * rad,
                        (float) Math.cos(ang) * out, 1.5f + rnd.nextFloat() * 2.5f,
                        (float) Math.sin(ang) * out,
                        r * 0.07f * (0.7f + rnd.nextFloat()), r * 0.035f,
                        3.5f + rnd.nextFloat() * 4f, T_SMOKE);
                float shade = 0.3f + rnd.nextFloat() * 0.16f;
                p.r = shade * 1.15f;
                p.g = shade * 0.98f;
                p.b = shade * 0.8f;
                p.a = 0.45f;
                p.gravity = 0.4f;
                p.drag = 0.9f;
            }
        }
    }

    // ------------------------------------------------------------------ рисование

    /**
     * @param front направление взгляда — из него строятся правый и верхний векторы билбордов
     */
    public void render(Matrix4f projection, Matrix4f view, Vector3f cameraPos, Vector3f front) {
        if (!initialized) return;
        if (particles.isEmpty() && rings.isEmpty()) return;

        Vector3f right = new Vector3f(front).cross(0f, 1f, 0f);
        if (right.lengthSquared() < 1e-5f) right.set(1f, 0f, 0f);
        right.normalize();
        Vector3f up = new Vector3f(right).cross(front).normalize();

        glEnable(GL_BLEND);
        glDepthMask(false);

        // Дым и обломки — обычная прозрачность, огонь и искры — аддитивно.
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        drawParticles(projection, view, right, up, cameraPos, false);

        glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        drawParticles(projection, view, right, up, cameraPos, true);
        drawRings(projection, view);

        glDepthMask(true);
        glDisable(GL_BLEND);
    }

    private void drawParticles(Matrix4f projection, Matrix4f view, Vector3f right, Vector3f up,
                               Vector3f cameraPos, boolean additive) {
        if (vertexBuffer == null || vertexBuffer.capacity() < MAX_PARTICLES * VERTS_PER_QUAD * FLOATS_PER_VERTEX) {
            vertexBuffer = BufferUtils.createFloatBuffer(MAX_PARTICLES * VERTS_PER_QUAD * FLOATS_PER_VERTEX);
        }
        vertexBuffer.clear();

        int quads = 0;
        for (Particle p : particles) {
            boolean hot = p.type == T_FIRE || p.type == T_SPARK;
            if (hot != additive) continue;
            if (quads >= MAX_PARTICLES) break;

            float cr, cg, cb, ca;
            float t = Math.max(0f, Math.min(1f, p.life / p.maxLife));
            if (p.type == T_FIRE) {
                cr = 1.0f;
                cg = 0.22f + 0.75f * t;
                cb = 0.04f + 0.45f * t * t;
                ca = p.a * Math.min(1f, t * 2.4f);
            } else if (p.type == T_SPARK) {
                cr = 1.0f;
                cg = 0.65f + 0.3f * t;
                cb = 0.25f + 0.55f * t;
                ca = p.a * t;
            } else {
                cr = p.r;
                cg = p.g;
                cb = p.b;
                float age = 1f - t;
                ca = p.a * Math.min(1f, age * 10f) * Math.min(1f, t * 2.2f);
            }

            float s = p.size;
            float x0 = p.x - right.x * s - up.x * s;
            float y0 = p.y - right.y * s - up.y * s;
            float z0 = p.z - right.z * s - up.z * s;
            float rx = right.x * 2f * s, ry = right.y * 2f * s, rz = right.z * 2f * s;
            float ux = up.x * 2f * s, uy = up.y * 2f * s, uz = up.z * 2f * s;

            putVertex(x0, y0, z0, 0f, 0f, cr, cg, cb, ca);
            putVertex(x0 + rx, y0 + ry, z0 + rz, 1f, 0f, cr, cg, cb, ca);
            putVertex(x0 + rx + ux, y0 + ry + uy, z0 + rz + uz, 1f, 1f, cr, cg, cb, ca);
            putVertex(x0, y0, z0, 0f, 0f, cr, cg, cb, ca);
            putVertex(x0 + rx + ux, y0 + ry + uy, z0 + rz + uz, 1f, 1f, cr, cg, cb, ca);
            putVertex(x0 + ux, y0 + uy, z0 + uz, 0f, 1f, cr, cg, cb, ca);
            quads++;
        }
        if (quads == 0) return;

        vertexBuffer.flip();
        particleShader.use();
        particleShader.setUniform("uProj", projection);
        particleShader.setUniform("uView", view);

        glBindVertexArray(particleVao);
        glBindBuffer(GL_ARRAY_BUFFER, particleVbo);
        glBufferSubData(GL_ARRAY_BUFFER, 0, vertexBuffer);
        glDrawArrays(GL_TRIANGLES, 0, quads * VERTS_PER_QUAD);
        glBindVertexArray(0);
    }

    private void drawRings(Matrix4f projection, Matrix4f view) {
        if (rings.isEmpty()) return;
        ringShader.use();
        ringShader.setUniform("uProj", projection);
        ringShader.setUniform("uView", view);
        glBindVertexArray(ringVao);
        glBindBuffer(GL_ARRAY_BUFFER, ringVbo);
        for (Ring r : rings) {
            float progress = Math.min(1f, r.age / r.life);
            float radius = r.maxRadius * (0.08f + 0.92f * (float) Math.sqrt(progress));
            float alpha = r.alpha * (1f - progress) * (1f - progress);
            if (alpha <= 0.002f) continue;
            ringShader.setUniform("uCenter", r.x, r.y, r.z);
            ringShader.setUniform("uRadius", radius);
            ringShader.setUniform("uWidth", Math.max(1.2f, r.maxRadius * 0.13f));
            ringShader.setUniform("uAlpha", alpha);
            ringShader.setUniform("uColor", 0.95f, 0.86f, 0.7f);
            glDrawArrays(GL_TRIANGLES, 0, 6);
        }
        glBindVertexArray(0);
    }

    private void putVertex(float x, float y, float z, float u, float v,
                           float r, float g, float b, float a) {
        vertexBuffer.put(x).put(y).put(z).put(u).put(v).put(r).put(g).put(b).put(a);
    }

    // ------------------------------------------------------------------ доступ

    /** Смещение камеры от ударной волны (в блоках). */
    public Vector3f shakeOffset() {
        return shakeOffset;
    }

    /** Яркость белой вспышки 0..1 для экранного наложения. */
    public float getFlash() {
        return flash;
    }

    // ------------------------------------------------------------------ создание ресурсов

    private Particle particle(float x, float y, float z,
                              float vx, float vy, float vz,
                              float size, float sizeVel, float life, int type) {
        Particle p = new Particle();
        p.x = x; p.y = y; p.z = z;
        p.vx = vx; p.vy = vy; p.vz = vz;
        p.size = size;
        p.sizeVel = sizeVel;
        p.life = life;
        p.maxLife = life;
        p.type = type;
        p.a = 1f;
        p.r = p.g = p.b = 1f;
        if (particles.size() < MAX_PARTICLES) particles.add(p);
        return p;
    }

    private static void disablePhysics(Particle p) {
        p.gravity = 0f;
        p.drag = 0f;
    }

    private Vector3f randomDir() {
        // Равномерно по сфере, без «полюсов» из обычного random.
        float z = rnd.nextFloat() * 2f - 1f;
        float ang = rnd.nextFloat() * 6.2831855f;
        float s = (float) Math.sqrt(Math.max(0f, 1f - z * z));
        return new Vector3f(s * (float) Math.cos(ang), z, s * (float) Math.sin(ang));
    }

    private float[] debrisColor() {
        switch (rnd.nextInt(4)) {
            case 0: return new float[]{0.28f, 0.24f, 0.19f}; // земля
            case 1: return new float[]{0.33f, 0.33f, 0.34f}; // камень
            case 2: return new float[]{0.22f, 0.18f, 0.13f}; // грязь
            default: return new float[]{0.38f, 0.31f, 0.2f};  // песок
        }
    }

    private void addRing(float x, float y, float z, float maxRadius, float life, float alpha) {
        Ring r = new Ring();
        r.x = x; r.y = y; r.z = z;
        r.maxRadius = maxRadius;
        r.life = life;
        r.alpha = alpha;
        rings.add(r);
    }

    private static float distance(float x, float y, float z, Vector3f p) {
        float dx = p.x - x, dy = p.y - y, dz = p.z - z;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void init() {
        if (initialized) return;

        String particleVert = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in vec2 aUV;
            layout (location = 2) in vec4 aColor;
            uniform mat4 uProj;
            uniform mat4 uView;
            out vec2 vUV;
            out vec4 vColor;
            void main() {
                gl_Position = uProj * uView * vec4(aPos, 1.0);
                vUV = aUV;
                vColor = aColor;
            }
        """;

        String particleFrag = """
            #version 330 core
            in vec2 vUV;
            in vec4 vColor;
            out vec4 FragColor;
            void main() {
                vec2 d = vUV - vec2(0.5);
                float r = length(d) * 2.0;
                float soft = smoothstep(1.0, 0.18, r);
                if (soft <= 0.003) discard;
                FragColor = vec4(vColor.rgb, vColor.a * soft);
            }
        """;

        String ringVert = """
            #version 330 core
            layout (location = 0) in vec2 aCorner;
            uniform mat4 uProj;
            uniform mat4 uView;
            uniform vec3 uCenter;
            uniform float uRadius;
            out vec2 vXZ;
            void main() {
                vec3 p = vec3(uCenter.x + aCorner.x * uRadius,
                              uCenter.y,
                              uCenter.z + aCorner.y * uRadius);
                vXZ = p.xz;
                gl_Position = uProj * uView * vec4(p, 1.0);
            }
        """;

        String ringFrag = """
            #version 330 core
            in vec2 vXZ;
            out vec4 FragColor;
            uniform vec3 uCenter;
            uniform float uRadius;
            uniform float uWidth;
            uniform float uAlpha;
            uniform vec3 uColor;
            void main() {
                float d = distance(vXZ, uCenter.xz);
                float band = 1.0 - smoothstep(0.0, uWidth, abs(d - uRadius));
                if (band <= 0.002) discard;
                FragColor = vec4(uColor, band * uAlpha);
            }
        """;

        particleShader = new Shader(particleVert, particleFrag, true);
        ringShader = new Shader(ringVert, ringFrag, true);

        particleVao = glGenVertexArrays();
        particleVbo = glGenBuffers();
        glBindVertexArray(particleVao);
        glBindBuffer(GL_ARRAY_BUFFER, particleVbo);
        glBufferData(GL_ARRAY_BUFFER,
                (long) MAX_PARTICLES * VERTS_PER_QUAD * FLOATS_PER_VERTEX * Float.BYTES,
                GL_DYNAMIC_DRAW);
        int stride = FLOATS_PER_VERTEX * Float.BYTES;
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 3 * Float.BYTES);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 5 * Float.BYTES);
        glEnableVertexAttribArray(2);

        // Квад ударной волны: два треугольника в плоскости XZ.
        ringBuffer = BufferUtils.createFloatBuffer(12);
        ringBuffer.put(new float[]{
                -1f, -1f, 1f, -1f, 1f, 1f,
                -1f, -1f, 1f, 1f, -1f, 1f
        }).flip();
        ringVao = glGenVertexArrays();
        ringVbo = glGenBuffers();
        glBindVertexArray(ringVao);
        glBindBuffer(GL_ARRAY_BUFFER, ringVbo);
        glBufferData(GL_ARRAY_BUFFER, ringBuffer, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 2 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);

        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);

        initialized = true;
    }

    public void cleanup() {
        if (!initialized) return;
        glDeleteVertexArrays(particleVao);
        glDeleteBuffers(particleVbo);
        glDeleteVertexArrays(ringVao);
        glDeleteBuffers(ringVbo);
        particleShader.cleanup();
        ringShader.cleanup();
        particles.clear();
        blasts.clear();
        rings.clear();
        initialized = false;
    }
}
