package org.maintir.engine;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.maintir.world.World;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

public class WeatherSystem {

    public enum WeatherType {
        CLEAR("Ясно"), RAIN("Дождь"), SNOW("Снег"), THUNDER("Гроза"), FOG("Туман");
        public final String displayName;
        WeatherType(String d) { displayName = d; }
    }

    private WeatherType currentWeather = WeatherType.CLEAR;
    private boolean autoChange = true;
    private float weatherIntensity = 0.0f;
    private float targetIntensity = 0.0f;
    private float weatherTimer = 0.0f;
    private float weatherDuration = 60.0f;
    private float lightningTimer = 0.0f;
    private float lightningFlash = 0.0f;
    private float fogDensity = 0.0f;
    private float targetFogDensity = 0.0f;

    private final Random random = new Random();
    private final List<WeatherParticle> particles = new ArrayList<>();
    private int particleVao, particleVbo;
    private Shader particleShader;
    private FloatBuffer particleBuffer;
    private boolean initialized = false;

    private static final int MAX_PARTICLES = 2000;
    private static final float PARTICLE_AREA = 60.0f;
    private static final float PARTICLE_HEIGHT = 40.0f;

    private static WeatherSystem instance;

    public static WeatherSystem getInstance() {
        if (instance == null) {
            instance = new WeatherSystem();
        }
        return instance;
    }

    /** Слушатель смены погоды (пишет строку в лог консоли). */
    public interface WeatherListener {
        void onWeatherChanged(WeatherType type);
    }

    private WeatherListener listener;

    public void setListener(WeatherListener l) {
        this.listener = l;
    }

    public void init() {
        if (initialized) return;

        String vertShader = """
            #version 330 core
            layout (location = 0) in vec3 aPos;
            layout (location = 1) in float aAlpha;
            uniform mat4 uProj;
            uniform mat4 uView;
            out float vAlpha;
            void main() {
                gl_Position = uProj * uView * vec4(aPos, 1.0);
                gl_PointSize = 3.0;
                vAlpha = aAlpha;
            }
        """;

        String fragShader = """
            #version 330 core
            in float vAlpha;
            out vec4 FragColor;
            uniform vec3 uColor;
            void main() {
                FragColor = vec4(uColor, vAlpha);
            }
        """;

        particleShader = new Shader(vertShader, fragShader, true);

        particleVao = glGenVertexArrays();
        particleVbo = glGenBuffers();
        glBindVertexArray(particleVao);
        glBindBuffer(GL_ARRAY_BUFFER, particleVbo);
        glBufferData(GL_ARRAY_BUFFER, MAX_PARTICLES * 4 * Float.BYTES, GL_DYNAMIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 4 * Float.BYTES, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 1, GL_FLOAT, false, 4 * Float.BYTES, 3 * Float.BYTES);
        glEnableVertexAttribArray(1);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);

        initialized = true;
    }

    public void setWeather(WeatherType type) {
        currentWeather = type;
        weatherTimer = 0.0f;
        // Ручная установка держит погоду дольше, чем автоматическая
        weatherDuration = 150.0f + random.nextFloat() * 180.0f;
        if (listener != null) listener.onWeatherChanged(type);

        switch (type) {
            case CLEAR -> {
                targetIntensity = 0.0f;
                targetFogDensity = 0.0f;
            }
            case RAIN -> {
                targetIntensity = 0.7f;
                targetFogDensity = 0.1f;
            }
            case SNOW -> {
                targetIntensity = 0.5f;
                targetFogDensity = 0.15f;
            }
            case THUNDER -> {
                targetIntensity = 1.0f;
                targetFogDensity = 0.2f;
            }
            case FOG -> {
                targetIntensity = 0.3f;
                targetFogDensity = 0.5f;
            }
        }
    }

    public void update(float dt, Vector3f playerPos, World world) {
        if (!initialized) init();

        weatherTimer += dt;
        if (autoChange && weatherTimer >= weatherDuration) {
            changeWeatherRandomly();
        }

        weatherIntensity += (targetIntensity - weatherIntensity) * Math.min(1.0f, dt * 0.5f);
        fogDensity += (targetFogDensity - fogDensity) * Math.min(1.0f, dt * 0.3f);

        if (currentWeather == WeatherType.THUNDER) {
            lightningTimer -= dt;
            if (lightningTimer <= 0.0f) {
                lightningTimer = 2.0f + random.nextFloat() * 8.0f;
                lightningFlash = 1.0f;
            }
            lightningFlash = Math.max(0.0f, lightningFlash - dt * 3.0f);
        } else {
            lightningFlash = 0.0f;
        }

        updateParticles(dt, playerPos, world);
    }

    private void changeWeatherRandomly() {
        // Гроза отключена (по просьбе): только ясно, дождь, снег и туман.
        // Enum THUNDER оставлен, чтобы не ломать switch'и и старые сохранения,
        // но автоматически погода его больше никогда не выбирает.
        WeatherType[] types = {
                WeatherType.CLEAR, WeatherType.RAIN, WeatherType.SNOW, WeatherType.FOG
        };
        WeatherType newType;
        do {
            newType = types[random.nextInt(types.length)];
        } while (newType == currentWeather);
        setWeather(newType);
    }

    private void updateParticles(float dt, Vector3f playerPos, World world) {
        particles.removeIf(p -> p.life <= 0 || p.y < playerPos.y - 10);

        // Осадки идут только в дождь/снег/грозу (в тумане — только плотность тумана)
        boolean precipitation = currentWeather == WeatherType.RAIN
                || currentWeather == WeatherType.SNOW
                || currentWeather == WeatherType.THUNDER;
        int targetCount = precipitation ? (int) (MAX_PARTICLES * weatherIntensity) : 0;
        while (particles.size() < targetCount) {
            spawnParticle(playerPos);
        }

        for (WeatherParticle p : particles) {
            p.life -= dt;
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.z += p.vz * dt;

            if (currentWeather == WeatherType.SNOW) {
                p.x += (float) Math.sin(p.life * 2.0) * dt * 0.5f;
            }

            if (p.y < playerPos.y - 5) {
                p.life = 0;
            }
        }
    }

    private void spawnParticle(Vector3f playerPos) {
        WeatherParticle p = new WeatherParticle();
        p.x = playerPos.x + (random.nextFloat() - 0.5f) * PARTICLE_AREA;
        p.y = playerPos.y + PARTICLE_HEIGHT * 0.5f + random.nextFloat() * 10;
        p.z = playerPos.z + (random.nextFloat() - 0.5f) * PARTICLE_AREA;

        switch (currentWeather) {
            case RAIN -> {
                p.vx = 0;
                p.vy = -20.0f - random.nextFloat() * 10.0f;
                p.vz = 0;
                p.life = 2.0f;
                p.alpha = 0.6f;
            }
            case SNOW -> {
                p.vx = (random.nextFloat() - 0.5f) * 2.0f;
                p.vy = -2.0f - random.nextFloat() * 2.0f;
                p.vz = (random.nextFloat() - 0.5f) * 2.0f;
                p.life = 8.0f;
                p.alpha = 0.8f;
            }
            case THUNDER -> {
                p.vx = (random.nextFloat() - 0.5f) * 5.0f;
                p.vy = -25.0f - random.nextFloat() * 15.0f;
                p.vz = (random.nextFloat() - 0.5f) * 5.0f;
                p.life = 1.5f;
                p.alpha = 0.7f;
            }
            default -> {
                p.life = 0;
            }
        }

        particles.add(p);
    }

    public void render(Matrix4f projection, Matrix4f view, Vector3f playerPos) {
        if (!initialized || particles.isEmpty()) return;

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDepthMask(false);

        particleShader.use();
        particleShader.setUniform("uProj", projection);
        particleShader.setUniform("uView", view);

        Vector3f color = getWeatherColor();
        particleShader.setUniform("uColor", color.x, color.y, color.z);

        glBindVertexArray(particleVao);
        glBindBuffer(GL_ARRAY_BUFFER, particleVbo);

        int n = particles.size();
        if (particleBuffer == null || particleBuffer.capacity() < n * 4) {
            particleBuffer = BufferUtils.createFloatBuffer(Math.max(n * 4, 4096));
        }
        particleBuffer.clear();
        for (int i = 0; i < n; i++) {
            WeatherParticle p = particles.get(i);
            particleBuffer.put(p.x).put(p.y).put(p.z)
                    .put(p.alpha * Math.min(1f, p.life / 1.5f));
        }
        particleBuffer.flip();
        glBufferSubData(GL_ARRAY_BUFFER, 0, particleBuffer);

        glDrawArrays(GL_POINTS, 0, n);
        glBindVertexArray(0);

        glDepthMask(true);
        glDisable(GL_BLEND);
    }

    private Vector3f getWeatherColor() {
        return switch (currentWeather) {
            case RAIN -> new Vector3f(0.6f, 0.7f, 0.9f);
            case SNOW -> new Vector3f(0.9f, 0.95f, 1.0f);
            case THUNDER -> new Vector3f(0.5f, 0.6f, 0.8f);
            default -> new Vector3f(1.0f, 1.0f, 1.0f);
        };
    }

    public float getLightningFlash() {
        return lightningFlash;
    }

    public float getFogDensity() {
        return fogDensity;
    }

    public WeatherType getCurrentWeather() {
        return currentWeather;
    }

    public boolean isAutoChange() {
        return autoChange;
    }

    public void setAutoChange(boolean on) {
        this.autoChange = on;
        this.weatherTimer = 0f;
        this.weatherDuration = 90f + random.nextFloat() * 150f;
    }

    public float getWeatherIntensity() {
        return weatherIntensity;
    }

    public void cleanup() {
        if (!initialized) return;
        glDeleteVertexArrays(particleVao);
        glDeleteBuffers(particleVbo);
        particleShader.cleanup();
        initialized = false;
    }

    private static class WeatherParticle {
        float x, y, z;
        float vx, vy, vz;
        float life;
        float alpha;
    }
}
