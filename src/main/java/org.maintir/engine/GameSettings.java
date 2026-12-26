package org.maintir.engine;

import java.io.*;
import java.nio.file.*;
import java.util.Properties;

public class GameSettings {

    public enum QualityPreset {
        LOW("Низкое"), MEDIUM("Среднее"), HIGH("Высокое"), ULTRA("Ультра");
        public final String displayName;
        QualityPreset(String d) { displayName = d; }
        public QualityPreset next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    public enum Difficulty {
        PEACEFUL("Мирная"), EASY("Лёгкая"), NORMAL("Нормальная"), HARD("Сложная");
        public final String displayName;
        Difficulty(String d) { displayName = d; }
        public Difficulty next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    private static final String CONFIG_FILE = "maintir_settings.properties";

    public int renderDistance = 8;
    public QualityPreset quality = QualityPreset.HIGH;
    public float fov = 70.0f;
    public float mouseSensitivity = 0.1f;
    public boolean vsync = true;
    public boolean fullscreen = false;
    public int resolutionWidth = 1280;
    public int resolutionHeight = 720;
    public float cloudDensity = 0.5f;
    public float brightness = 1.0f;
    public float gamma = 1.0f;
    public boolean shadows = true;
    public boolean fog = true;
    public int msaaSamples = 4;
    public int anisotropicFiltering = 8;
    public float dayCycleSpeed = 1.0f;
    public int pigCount = 8;
    public int volume = 80;
    public boolean showFps = true;
    public boolean autoSave = true;
    public Difficulty difficulty = Difficulty.NORMAL;
    public float viewBobStrength = 1.0f;
    public boolean smoothLighting = true;

    private static GameSettings instance;

    public static GameSettings getInstance() {
        if (instance == null) {
            instance = new GameSettings();
            instance.load();
        }
        return instance;
    }

    public void load() {
        Properties props = new Properties();
        Path path = Paths.get(CONFIG_FILE);
        if (Files.exists(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                props.load(in);
                renderDistance = getInt(props, "renderDistance", 8);
                quality = QualityPreset.valueOf(getStr(props, "quality", "HIGH"));
                fov = getFloat(props, "fov", 70.0f);
                mouseSensitivity = getFloat(props, "mouseSensitivity", 0.1f);
                vsync = getBool(props, "vsync", true);
                fullscreen = getBool(props, "fullscreen", false);
                resolutionWidth = getInt(props, "resolutionWidth", 1280);
                resolutionHeight = getInt(props, "resolutionHeight", 720);
                cloudDensity = getFloat(props, "cloudDensity", 0.5f);
                brightness = getFloat(props, "brightness", 1.0f);
                gamma = getFloat(props, "gamma", 1.0f);
                shadows = getBool(props, "shadows", true);
                fog = getBool(props, "fog", true);
                msaaSamples = getInt(props, "msaaSamples", 4);
                anisotropicFiltering = getInt(props, "anisotropicFiltering", 8);
                dayCycleSpeed = getFloat(props, "dayCycleSpeed", 1.0f);
                pigCount = getInt(props, "pigCount", 8);
                volume = getInt(props, "volume", 80);
                showFps = getBool(props, "showFps", true);
                autoSave = getBool(props, "autoSave", true);
                difficulty = Difficulty.valueOf(getStr(props, "difficulty", "NORMAL"));
                viewBobStrength = getFloat(props, "viewBobStrength", 1.0f);
                smoothLighting = getBool(props, "smoothLighting", true);
            } catch (Exception e) {
                System.err.println("Не удалось загрузить настройки: " + e.getMessage());
            }
        }
    }

    public void save() {
        Properties props = new Properties();
        props.setProperty("renderDistance", String.valueOf(renderDistance));
        props.setProperty("quality", quality.name());
        props.setProperty("fov", String.valueOf(fov));
        props.setProperty("mouseSensitivity", String.valueOf(mouseSensitivity));
        props.setProperty("vsync", String.valueOf(vsync));
        props.setProperty("fullscreen", String.valueOf(fullscreen));
        props.setProperty("resolutionWidth", String.valueOf(resolutionWidth));
        props.setProperty("resolutionHeight", String.valueOf(resolutionHeight));
        props.setProperty("cloudDensity", String.valueOf(cloudDensity));
        props.setProperty("brightness", String.valueOf(brightness));
        props.setProperty("gamma", String.valueOf(gamma));
        props.setProperty("shadows", String.valueOf(shadows));
        props.setProperty("fog", String.valueOf(fog));
        props.setProperty("msaaSamples", String.valueOf(msaaSamples));
        props.setProperty("anisotropicFiltering", String.valueOf(anisotropicFiltering));
        props.setProperty("dayCycleSpeed", String.valueOf(dayCycleSpeed));
        props.setProperty("pigCount", String.valueOf(pigCount));
        props.setProperty("volume", String.valueOf(volume));
        props.setProperty("showFps", String.valueOf(showFps));
        props.setProperty("autoSave", String.valueOf(autoSave));
        props.setProperty("difficulty", difficulty.name());
        props.setProperty("viewBobStrength", String.valueOf(viewBobStrength));
        props.setProperty("smoothLighting", String.valueOf(smoothLighting));
        try (OutputStream out = Files.newOutputStream(Paths.get(CONFIG_FILE))) {
            props.store(out, "Maintir Game Settings");
        } catch (Exception e) {
            System.err.println("Не удалось сохранить настройки: " + e.getMessage());
        }
    }

    private static int getInt(Properties p, String key, int def) {
        try { return Integer.parseInt(p.getProperty(key, String.valueOf(def))); }
        catch (Exception e) { return def; }
    }

    private static float getFloat(Properties p, String key, float def) {
        try { return Float.parseFloat(p.getProperty(key, String.valueOf(def))); }
        catch (Exception e) { return def; }
    }

    private static boolean getBool(Properties p, String key, boolean def) {
        return Boolean.parseBoolean(p.getProperty(key, String.valueOf(def)));
    }

    private static String getStr(Properties p, String key, String def) {
        return p.getProperty(key, def);
    }
}
