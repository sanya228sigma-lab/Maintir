package org.maintir.engine;

import org.maintir.world.TerrainGenerator.BiomeType;
import org.maintir.world.WorldSave;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;

import java.util.HashMap;
import java.util.Map;

public class MainMenu {

    public enum MenuAction {
        NONE, OPEN_WORLDS, OPEN_WORLD_SETUP, START_GAME, LOAD_WORLD,
        SETTINGS, EXIT, TOGGLE_FULLSCREEN, RES_1280, RES_1920, BACK,
        SET_RENDER_DISTANCE, SET_QUALITY, SET_FOV, SET_SENSITIVITY,
        SET_VSYNC, SET_RESOLUTION, SET_CLOUD_DENSITY, SET_BRIGHTNESS,
        SET_GAMMA, SET_SHADOWS, SET_FOG, SET_MSAA, SET_ANISOTROPIC,
        SET_DAY_CYCLE, SET_PIG_COUNT, SET_VOLUME, SET_SHOW_FPS,
        SET_AUTO_SAVE, SET_DIFFICULTY, SET_VIEW_BOB, SET_SMOOTH_LIGHTING,
        SET_SAVE, SET_DIFFICULTY_CYCLE
    }

    private static boolean mousePressedLastFrame = false;
    private static boolean rightPressedLastFrame = false;

    public static long worldSeed = 12345L;
    public static BiomeType selectedBiome = BiomeType.ALL;

    // --- Тонкая настройка мира ---
    public static int renderDistance = 8;        // чанки (3..16)
    // Плотность деревьев и поголовье свиней генерируются сами — настроек больше нет

    /** Выбранный в списке мир (индекс в savesCache). */
    public static int selectedWorld = -1;
    /** Кэш списка сохранений — обновляется при входе на экран выбора мира. */
    public static final java.util.List<WorldSave.Meta> savesCache = new java.util.ArrayList<>();

    public static void refreshSaves() {
        savesCache.clear();
        savesCache.addAll(WorldSave.listSaves());
        selectedWorld = -1;
    }

    // Режим ввода сида с клавиатуры
    private static boolean editingSeed = false;
    private static String seedBuffer = "";
    private static final Map<Integer, Boolean> keyPrev = new HashMap<>();

    private static void setup() {
        MenuRenderer.init();
    }

    public static MenuAction renderMain(long win, int w, int h) {
        setup();
        prepareGL();

        float[] mouse = getMousePos(win);
        boolean clicked = isJustClicked(win);
        MenuAction action = MenuAction.NONE;

        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w/2f - 140, h/2f - 80, 280, 55, 0.2f, 0.6f, 0.3f, "PLAY", clicked)) {
            refreshSaves();
            action = MenuAction.OPEN_WORLDS;
        }

        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w/2f - 140, h/2f - 10, 280, 55, 0.25f, 0.35f, 0.55f, "SETTINGS", clicked)) {
            action = MenuAction.SETTINGS;
        }

        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w/2f - 140, h/2f + 60, 280, 55, 0.7f, 0.2f, 0.2f, "EXIT", clicked)) {
            action = MenuAction.EXIT;
        }

        restoreGL();
        return action;
    }

    public static MenuAction renderWorldSetup(long win, int w, int h) {
        setup();
        prepareGL();

        float[] mouse = getMousePos(win);
        boolean clicked = isJustClicked(win);
        boolean rightClicked = isJustRightClicked(win);
        MenuAction action = MenuAction.NONE;

        float x = w/2f - 180;
        float bw = 360;
        float bh = 50;

        // --- Биом ---
        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], x, h/2f - 170, bw, bh, 0.2f, 0.5f, 0.8f, "БИОМ: " + selectedBiome.displayName(), clicked)) {
            selectedBiome = BiomeType.values()[(selectedBiome.ordinal() + 1) % BiomeType.values().length];
        }

        // --- Сид: клик начинает/завершает ввод, цифры набираются с клавиатуры ---
        String seedLabel = editingSeed ? "SEED: " + seedBuffer : "SEED: " + worldSeed;
        boolean seedHover = MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], x, h/2f - 115, bw, bh,
                editingSeed ? 0.15f : 0.3f, editingSeed ? 0.45f : 0.6f, editingSeed ? 0.2f : 0.4f, seedLabel, clicked);
        if (seedHover && clicked) {
            if (!editingSeed) {
                editingSeed = true;
                seedBuffer = String.valueOf(worldSeed);
            } else {
                applySeedBuffer();
            }
        } else if (editingSeed && clicked && !seedHover) {
            applySeedBuffer(); // клик мимо поля — подтвердить
        }
        if (editingSeed) {
            handleSeedKeyboard(win, w, h, x, h/2f - 115, bw, bh, seedLabel);
        }

        // --- Дальность прорисовки: ЛКМ +1, ПКМ -1 ---
        float dx = w/2f - 180;
        boolean distHover = MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], dx, h/2f - 60, bw, bh, 0.45f, 0.35f, 0.6f, "ДАЛЬНОСТЬ: " + renderDistance, false);
        if (distHover && clicked) renderDistance = Math.min(16, renderDistance + 1);
        if (distHover && rightClicked) renderDistance = Math.max(3, renderDistance - 1);

        // --- Старт / назад ---
        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w/2f - 140, h/2f + 30, 280, 55, 0.1f, 0.8f, 0.3f, "START GAME", clicked)) {
            applySeedBuffer();
            action = MenuAction.START_GAME;
        }

        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w/2f - 100, h/2f + 105, 200, 45, 0.5f, 0.2f, 0.2f, "BACK", clicked)) {
            applySeedBuffer();
            action = MenuAction.BACK;
        }

        restoreGL();
        return action;
    }

    /** Экран выбора сохранённого мира (после PLAY). Клик по миру открывает диалог «Войти/Удалить». */
    public static MenuAction renderWorlds(long win, int w, int h) {
        setup();
        prepareGL();

        float[] mouse = getMousePos(win);
        boolean clicked = isJustClicked(win);
        MenuAction action = MenuAction.NONE;

        FontRenderer.drawString("ВЫБОР МИРА", w / 2f - 90, h / 2f - 260, 4.0f, w, h);

        // Подложка диалога затемняет список
        if (selectedWorld >= 0 && selectedWorld < savesCache.size()) {
            MenuRenderer.drawFlatRect(w, h, 0, 0, w, h, 0, 0, 0);
            MenuRenderer.drawFlatRect(w, h, 0, 0, w, h, 0.05f, 0.06f, 0.10f);
        }

        float x = w / 2f - 220;
        float bw = 440;
        float bh = 46;
        float y = h / 2f - 200;

        if (savesCache.isEmpty()) {
            FontRenderer.drawString("ПОКА НЕТ СОХРАНЕНИЙ", w / 2f - 130, y + 20, 2.5f, w, h);
            y += 70;
        }

        int shown = Math.min(savesCache.size(), 6);
        for (int i = 0; i < shown; i++) {
            WorldSave.Meta m = savesCache.get(i);
            String label = m.name + "  [" + m.biome + "  SEED " + m.seed + "]";
            if (selectedWorld < 0 && MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], x, y + i * (bh + 8), bw, bh,
                    0.25f, 0.45f, 0.3f, label, clicked)) {
                selectedWorld = i;  // открыть диалог, не заходя сразу
            }
        }
        if (savesCache.size() > 6) {
            FontRenderer.drawString("И ЕЩЕ " + (savesCache.size() - 6) + "...", x, y + 6 * (bh + 8), 2.0f, w, h);
        }

        // Кнопка нового мира — под списком
        float ny = h / 2f + 150;
        if (selectedWorld < 0 && MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w / 2f - 140, ny, 280, 50,
                0.15f, 0.5f, 0.65f, "НОВЫЙ МИР", clicked)) {
            action = MenuAction.OPEN_WORLD_SETUP;
        }

        if (selectedWorld < 0 && MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w / 2f - 100, ny + 62, 200, 42,
                0.5f, 0.2f, 0.2f, "BACK", clicked)) {
            action = MenuAction.BACK;
        }

        // --- Диалог выбора действия с сохранением ---
        if (selectedWorld >= 0 && selectedWorld < savesCache.size()) {
            WorldSave.Meta m = savesCache.get(selectedWorld);
            FontRenderer.drawString(m.name, w / 2f - FontRenderer.measureWidth(m.name, 3.0f) / 2f,
                    h / 2f - 120, 3.0f, w, h);

            boolean enter = MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1],
                    w / 2f - 160, h / 2f - 60, 320, 52, 0.2f, 0.6f, 0.3f, "ВОЙТИ В МИР", clicked);
            boolean del = MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1],
                    w / 2f - 160, h / 2f + 10, 320, 52, 0.75f, 0.22f, 0.18f, "УДАЛИТЬ МИР", clicked);
            boolean back = MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1],
                    w / 2f - 100, h / 2f + 80, 200, 42, 0.4f, 0.4f, 0.5f, "НАЗАД", clicked);

            if (enter) {
                selectedWorld = selectedWorld; // остаётся как индекс для loadWorld
                action = MenuAction.LOAD_WORLD;
            } else if (del) {
                WorldSave.delete(savesCache.get(selectedWorld).folder);
                refreshSaves(); // список перестроится, диалог закроется
            } else if (back) {
                selectedWorld = -1;
            }
        }

        restoreGL();
        return action;
    }

    private static void handleSeedKeyboard(long win, int w, int h, float bx, float by, float bw, float bh, String label) {
        // Цифры (верхний ряд и нампад)
        for (int d = 0; d <= 9; d++) {
            if (justPressed(win, GLFW_KEY_0 + d) || justPressed(win, GLFW_KEY_KP_0 + d)) {
                if (seedBuffer.length() < 18) seedBuffer += (char) ('0' + d);
            }
        }
        if (justPressed(win, GLFW_KEY_BACKSPACE) && !seedBuffer.isEmpty()) {
            seedBuffer = seedBuffer.substring(0, seedBuffer.length() - 1);
        }
        if (justPressed(win, GLFW_KEY_MINUS) || justPressed(win, GLFW_KEY_KP_SUBTRACT)) {
            if (seedBuffer.startsWith("-")) seedBuffer = seedBuffer.substring(1);
            else seedBuffer = "-" + seedBuffer;
        }
        if (justPressed(win, GLFW_KEY_ENTER) || justPressed(win, GLFW_KEY_KP_ENTER)) {
            applySeedBuffer();
        }

        // Мигающий курсор после текста
        long t = (long) (glfwGetTime() * 2.0);
        if (t % 2 == 0) {
            float scale = 3.0f;
            float textW = FontRenderer.measureWidth(label, scale);
            float textX = bx + (bw - textW) / 2.0f;
            float textY = by + (bh - (5 * scale)) / 2.0f;
            MenuRenderer.drawFlatRect(w, h, textX + textW + 3, textY, 8, 15, 1f, 1f, 1f);
        }
    }

    private static void applySeedBuffer() {
        if (!editingSeed) return;
        editingSeed = false;
        try {
            worldSeed = Long.parseLong(seedBuffer.isEmpty() ? "0" : seedBuffer);
        } catch (NumberFormatException ignored) {
            // слишком длинное число — оставляем старый сид
        }
    }

    public static MenuAction renderSettings(long win, int w, int h) {
        setup();
        prepareGL();

        float[] mouse = getMousePos(win);
        boolean clicked = isJustClicked(win);
        boolean rightClicked = isJustRightClicked(win);
        MenuAction action = MenuAction.NONE;

        GameSettings s = GameSettings.getInstance();

        float x = w / 2f - 200;
        float bw = 400;
        float bh = 36;
        float y = h / 2f - 280;
        float gap = 42;

        // Column 1
        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "ДАЛЬНОСТЬ: " + s.renderDistance, clicked, rightClicked)) {
            s.renderDistance = s.renderDistance >= 16 ? 3 : s.renderDistance + 1;
            action = MenuAction.SET_RENDER_DISTANCE;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "КАЧЕСТВО: " + s.quality.displayName, clicked, false)) {
            s.quality = s.quality.next();
            action = MenuAction.SET_QUALITY;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "FOV: " + (int) s.fov, clicked, rightClicked)) {
            s.fov = s.fov >= 110 ? 50 : s.fov + 5;
            action = MenuAction.SET_FOV;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "ЧУВСТВИТЕЛЬНОСТЬ: " + String.format("%.1f", s.mouseSensitivity), clicked, rightClicked)) {
            s.mouseSensitivity = s.mouseSensitivity >= 2.0f ? 0.1f : s.mouseSensitivity + 0.1f;
            action = MenuAction.SET_SENSITIVITY;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "VSYNC: " + (s.vsync ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.vsync = !s.vsync;
            action = MenuAction.SET_VSYNC;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "ПОЛНЫЙ ЭКРАН: " + (s.fullscreen ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.fullscreen = !s.fullscreen;
            action = MenuAction.TOGGLE_FULLSCREEN;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "РАЗРЕШЕНИЕ: " + s.resolutionWidth + "x" + s.resolutionHeight, clicked, false)) {
            if (s.resolutionWidth == 1280) { s.resolutionWidth = 1920; s.resolutionHeight = 1080; }
            else if (s.resolutionWidth == 1920) { s.resolutionWidth = 2560; s.resolutionHeight = 1440; }
            else { s.resolutionWidth = 1280; s.resolutionHeight = 720; }
            action = MenuAction.SET_RESOLUTION;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "ОБЛАКА: " + (int) (s.cloudDensity * 100) + "%", clicked, rightClicked)) {
            s.cloudDensity = s.cloudDensity >= 1.0f ? 0.0f : s.cloudDensity + 0.1f;
            action = MenuAction.SET_CLOUD_DENSITY;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "ЯРКОСТЬ: " + String.format("%.1f", s.brightness), clicked, rightClicked)) {
            s.brightness = s.brightness >= 1.5f ? 0.5f : s.brightness + 0.1f;
            action = MenuAction.SET_BRIGHTNESS;
        }
        y += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x, y, bw, bh, "ГАММА: " + String.format("%.1f", s.gamma), clicked, rightClicked)) {
            s.gamma = s.gamma >= 2.0f ? 0.5f : s.gamma + 0.1f;
            action = MenuAction.SET_GAMMA;
        }
        y += gap;

        // Column 2
        float x2 = w / 2f + 220;
        float y2 = h / 2f - 280;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ТЕНИ: " + (s.shadows ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.shadows = !s.shadows;
            action = MenuAction.SET_SHADOWS;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ТУМАН: " + (s.fog ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.fog = !s.fog;
            action = MenuAction.SET_FOG;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "MSAA: " + s.msaaSamples + "x", clicked, rightClicked)) {
            s.msaaSamples = s.msaaSamples >= 8 ? 0 : (s.msaaSamples == 0 ? 2 : s.msaaSamples * 2);
            action = MenuAction.SET_MSAA;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "АНИЗОТРОПНАЯ: " + s.anisotropicFiltering + "x", clicked, rightClicked)) {
            s.anisotropicFiltering = s.anisotropicFiltering >= 16 ? 0 : (s.anisotropicFiltering == 0 ? 4 : s.anisotropicFiltering * 2);
            action = MenuAction.SET_ANISOTROPIC;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ЦИКЛ ДНЯ: " + String.format("%.1fx", s.dayCycleSpeed), clicked, rightClicked)) {
            s.dayCycleSpeed = s.dayCycleSpeed >= 5.0f ? 0.5f : s.dayCycleSpeed + 0.5f;
            action = MenuAction.SET_DAY_CYCLE;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "СВИНЬИ: " + s.pigCount, clicked, rightClicked)) {
            s.pigCount = s.pigCount >= 40 ? 0 : s.pigCount + 2;
            action = MenuAction.SET_PIG_COUNT;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ГРОМКОСТЬ: " + s.volume + "%", clicked, rightClicked)) {
            s.volume = s.volume >= 100 ? 0 : s.volume + 10;
            action = MenuAction.SET_VOLUME;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ПОКАЗ FPS: " + (s.showFps ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.showFps = !s.showFps;
            action = MenuAction.SET_SHOW_FPS;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "АВТОСОХРАНЕНИЕ: " + (s.autoSave ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.autoSave = !s.autoSave;
            action = MenuAction.SET_AUTO_SAVE;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "СЛОЖНОСТЬ: " + s.difficulty.displayName, clicked, false)) {
            s.difficulty = s.difficulty.next();
            action = MenuAction.SET_DIFFICULTY_CYCLE;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ПОКАЧКА КАМЕРЫ: " + (int) (s.viewBobStrength * 100) + "%", clicked, rightClicked)) {
            s.viewBobStrength = s.viewBobStrength >= 2.0f ? 0.0f : s.viewBobStrength + 0.25f;
            action = MenuAction.SET_VIEW_BOB;
        }
        y2 += gap;

        if (drawSettingButton(w, h, mouse[0], mouse[1], x2, y2, bw, bh, "ПЛАВНЫЙ СВЕТ: " + (s.smoothLighting ? "ВКЛ" : "ВЫКЛ"), clicked, false)) {
            s.smoothLighting = !s.smoothLighting;
            action = MenuAction.SET_SMOOTH_LIGHTING;
        }
        y2 += gap;

        // Bottom buttons
        float by = h / 2f + 220;
        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w / 2f - 200, by, 180, 45, 0.2f, 0.6f, 0.3f, "СОХРАНИТЬ", clicked)) {
            s.save();
            action = MenuAction.SET_SAVE;
        }
        if (MenuRenderer.drawColorButton(w, h, mouse[0], mouse[1], w / 2f + 20, by, 180, 45, 0.5f, 0.2f, 0.2f, "НАЗАД", clicked)) {
            action = MenuAction.BACK;
        }

        restoreGL();
        return action;
    }

    private static boolean drawSettingButton(int w, int h, float mx, float my, float x, float y, float bw, float bh,
                                            String label, boolean clicked, boolean rightClicked) {
        boolean hovered = MenuRenderer.isHovered(mx, my, x, y, bw, bh);
        if (hovered) {
            MenuRenderer.drawFlatRect(w, h, x - 2, y - 2, bw + 4, bh + 4, 0.3f, 0.3f, 0.4f);
        }
        MenuRenderer.drawFlatRect(w, h, x, y, bw, bh, 0.15f, 0.18f, 0.25f);
        FontRenderer.drawString(label, x + 10, y + 8, 2.5f, w, h);
        return hovered && clicked;
    }

    /** Однократное нажатие клавиши (грань PRESS). */
    private static boolean justPressed(long win, int key) {
        boolean now = glfwGetKey(win, key) == GLFW_PRESS;
        boolean prev = keyPrev.getOrDefault(key, false);
        keyPrev.put(key, now);
        return now && !prev;
    }

    private static void prepareGL() {
        glClearColor(0.08f, 0.09f, 0.12f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDisable(GL_DEPTH_TEST);
    }

    private static void restoreGL() {
        glEnable(GL_DEPTH_TEST);
        glDisable(GL_BLEND);
    }

    private static float[] getMousePos(long win) {
        double[] mx = new double[1], my = new double[1];
        glfwGetCursorPos(win, mx, my);
        return new float[]{(float) mx[0], (float) my[0]};
    }

    private static boolean isJustClicked(long win) {
        boolean click = glfwGetMouseButton(win, GLFW_MOUSE_BUTTON_LEFT) == GLFW_PRESS;
        boolean just = click && !mousePressedLastFrame;
        mousePressedLastFrame = click;
        return just;
    }

    private static boolean isJustRightClicked(long win) {
        boolean click = glfwGetMouseButton(win, GLFW_MOUSE_BUTTON_RIGHT) == GLFW_PRESS;
        boolean just = click && !rightPressedLastFrame;
        rightPressedLastFrame = click;
        return just;
    }
}
