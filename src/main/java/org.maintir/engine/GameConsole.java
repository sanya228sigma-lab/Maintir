package org.maintir.engine;

import org.maintir.world.Blocks;
import org.maintir.world.GameMode;
import org.maintir.world.Player;
import org.maintir.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL11.*;

public class GameConsole {

    private boolean open = false;
    private boolean wasOpenLastFrame = false;
    private String inputBuffer = "";
    private int cursorPos = 0;
    private final List<String> logLines = new ArrayList<>();
    private final List<String> commandHistory = new ArrayList<>();
    private int historyIndex = -1;
    private int scrollOffset = 0;
    private static final int MAX_LOG_LINES = 200;
    private static final int MAX_HISTORY = 50;
    private static final int VISIBLE_LINES = 12;
    
    // «Страшный» режим: вместо логов — огромная дрожащая надпись
    private String scareText = null;
    private double scareUntil = 0.0;
    
    /** Показать страшную надпись вместо логов (пасхалка на help). */
    public void showScare(String text) {
        scareText = text;
        scareUntil = glfwGetTime() + 7.0;
        logLines.clear();
    }

    private Consumer<String> commandHandler;

    private static GameConsole instance;

    public static GameConsole getInstance() {
        if (instance == null) {
            instance = new GameConsole();
        }
        return instance;
    }

    public void setCommandHandler(Consumer<String> handler) {
        this.commandHandler = handler;
    }

    public boolean isOpen() {
        return open;
    }

    public void toggle() {
        open = !open;
        if (open) {
            inputBuffer = "";
            cursorPos = 0;
            scrollOffset = 0;
            historyIndex = -1;
        }
    }

    public void close() {
        open = false;
    }

    public void log(String message) {
        logLines.add(message);
        if (logLines.size() > MAX_LOG_LINES) {
            logLines.remove(0);
        }
        if (scrollOffset > 0) {
            scrollOffset = Math.max(0, logLines.size() - VISIBLE_LINES);
        }
    }

    public void log(String message, float r, float g, float b) {
        log(message);
    }

    public void clear() {
        logLines.clear();
        scrollOffset = 0;
    }

    public void render(long window, int screenW, int screenH, float dt) {
        if (!open) {
            wasOpenLastFrame = false;
            return;
        }

        if (!wasOpenLastFrame) {
            glfwSetInputMode(window, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
            wasOpenLastFrame = true;
        }

        handleInput(window);

        glDisable(GL_DEPTH_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

        float panelTop = 0;
        float panelHeight = screenH * 0.55f;
        float inputHeight = 56;
        float logTop = inputHeight;
        float logHeight = panelHeight - inputHeight;

        MenuRenderer.drawFlatRect(screenW, screenH, 0, panelTop, screenW, panelHeight, 0.02f, 0.02f, 0.04f);
        MenuRenderer.drawFlatRect(screenW, screenH, 0, panelTop, screenW, 2, 0.15f, 0.15f, 0.2f);

        float lineHeight = logHeight / VISIBLE_LINES;
        int startLine = Math.max(0, logLines.size() - VISIBLE_LINES - scrollOffset);
        int endLine = Math.min(logLines.size(), startLine + VISIBLE_LINES);

        for (int i = startLine; i < endLine; i++) {
            String line = logLines.get(i);
            float y = logTop + (i - startLine) * lineHeight;
            FontRenderer.drawString(line, 10, y + 2, 2.5f, screenW, screenH);
        }

        if (logLines.size() > VISIBLE_LINES) {
            float scrollBarHeight = logHeight * 0.1f;
            float scrollBarY = logTop + (logHeight - scrollBarHeight) *
                    (1.0f - (float) scrollOffset / (logLines.size() - VISIBLE_LINES));
            MenuRenderer.drawFlatRect(screenW, screenH, screenW - 8, scrollBarY, 6, scrollBarHeight, 0.3f, 0.3f, 0.4f);
        }

        MenuRenderer.drawFlatRect(screenW, screenH, 0, 0, screenW, inputHeight, 0.08f, 0.08f, 0.12f);
        MenuRenderer.drawFlatRect(screenW, screenH, 0, inputHeight - 2, screenW, 2, 0.2f, 0.2f, 0.3f);

        String prompt = "> " + inputBuffer;
        FontRenderer.drawString(prompt, 10, 16, 3.0f, screenW, screenH);

        // Подсказка по закрытию — справа от поля ввода
        String hint = "ESC или Ё - закрыть | PageUp/PageDown - лог";
        float hintScale = 2.0f;
        float hintW = FontRenderer.measureWidth(hint, hintScale);
        if (hintW < screenW - 40) {
            FontRenderer.drawString(hint, screenW - hintW - 16, 22, hintScale, screenW, screenH);
        }

        long time = (long) (glfwGetTime() * 2.0);
        if (time % 2 == 0) {
            float cursorX = 10 + FontRenderer.measureWidth("> " + inputBuffer.substring(0, cursorPos), 3.0f);
            MenuRenderer.drawFlatRect(screenW, screenH, cursorX, 14, 3, 28, 1f, 1f, 1f);
        }

        drawScare(screenW, screenH);

        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
    }

    /** Огромная багровая дрожащая надпись поверх всей консоли. */
    private void drawScare(int screenW, int screenH) {
        if (scareText == null) return;
        if ((float) glfwGetTime() > scareUntil) { scareText = null; return; }

        double t = glfwGetTime();
        float jx = (float) Math.sin(t * 37.0) * 3.0f;
        float jy = (float) Math.cos(t * 29.0) * 3.0f;
        float pulse = 0.75f + 0.25f * (float) Math.sin(t * 6.0);

        MenuRenderer.drawFlatRect(screenW, screenH, 0, 0, screenW, screenH * 0.55f,
                0.03f, 0.0f, 0.0f);

        float scale = 6.0f;
        float maxW = screenW - 60;
        while (scale > 1.5f && FontRenderer.measureWidth(scareText, scale) > maxW) {
            scale -= 0.25f;
        }
        float tw = FontRenderer.measureWidth(scareText, scale);
        float tx = (screenW - tw) / 2f + jx;
        float ty = screenH * 0.26f + jy;

        FontRenderer.setColor(0f, 0f, 0f, 1f);
        FontRenderer.drawString(scareText, tx + 5, ty + 5, scale, screenW, screenH);
        FontRenderer.drawString(scareText, tx - 5, ty - 5, scale, screenW, screenH);
        FontRenderer.drawString(scareText, tx + 11, ty, scale, screenW, screenH);

        FontRenderer.setColor(0.75f * pulse, 0.04f, 0.04f, 1f);
        FontRenderer.drawString(scareText, tx, ty, scale, screenW, screenH);
        FontRenderer.resetColor();

        String sub = "ты один";
        FontRenderer.drawString(sub,
                (screenW - FontRenderer.measureWidth(sub, 3.0f)) / 2f,
                ty + 70, 3.0f, screenW, screenH);
    }

    private void handleInput(long window) {
        for (int key = GLFW_KEY_SPACE; key <= GLFW_KEY_Z; key++) {
            if (glfwGetKey(window, key) == GLFW_PRESS) {
                if (!isKeyPressedLastFrame(key)) {
                    char c = keyToChar(key);
                    if (c != 0) {
                        inputBuffer = inputBuffer.substring(0, cursorPos) + c + inputBuffer.substring(cursorPos);
                        cursorPos++;
                    }
                }
            }
        }

        for (int d = 0; d <= 9; d++) {
            int key = GLFW_KEY_0 + d;
            if (glfwGetKey(window, key) == GLFW_PRESS && !isKeyPressedLastFrame(key)) {
                inputBuffer = inputBuffer.substring(0, cursorPos) + (char) ('0' + d) + inputBuffer.substring(cursorPos);
                cursorPos++;
            }
        }

        if (glfwGetKey(window, GLFW_KEY_BACKSPACE) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_BACKSPACE)) {
            if (cursorPos > 0) {
                inputBuffer = inputBuffer.substring(0, cursorPos - 1) + inputBuffer.substring(cursorPos);
                cursorPos--;
            }
        }

        if (glfwGetKey(window, GLFW_KEY_DELETE) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_DELETE)) {
            if (cursorPos < inputBuffer.length()) {
                inputBuffer = inputBuffer.substring(0, cursorPos) + inputBuffer.substring(cursorPos + 1);
            }
        }

        if (glfwGetKey(window, GLFW_KEY_LEFT) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_LEFT)) {
            if (cursorPos > 0) cursorPos--;
        }

        if (glfwGetKey(window, GLFW_KEY_RIGHT) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_RIGHT)) {
            if (cursorPos < inputBuffer.length()) cursorPos++;
        }

        if (glfwGetKey(window, GLFW_KEY_HOME) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_HOME)) {
            cursorPos = 0;
        }

        if (glfwGetKey(window, GLFW_KEY_END) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_END)) {
            cursorPos = inputBuffer.length();
        }

        if (glfwGetKey(window, GLFW_KEY_ENTER) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_ENTER)) {
            executeCommand();
        }

        if (glfwGetKey(window, GLFW_KEY_UP) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_UP)) {
            if (!commandHistory.isEmpty()) {
                if (historyIndex < commandHistory.size() - 1) {
                    historyIndex++;
                    inputBuffer = commandHistory.get(commandHistory.size() - 1 - historyIndex);
                    cursorPos = inputBuffer.length();
                }
            }
        }

        if (glfwGetKey(window, GLFW_KEY_DOWN) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_DOWN)) {
            if (historyIndex > 0) {
                historyIndex--;
                inputBuffer = commandHistory.get(commandHistory.size() - 1 - historyIndex);
                cursorPos = inputBuffer.length();
            } else if (historyIndex == 0) {
                historyIndex = -1;
                inputBuffer = "";
                cursorPos = 0;
            }
        }

        if (glfwGetKey(window, GLFW_KEY_PAGE_UP) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_PAGE_UP)) {
            scrollOffset = Math.min(Math.max(0, logLines.size() - VISIBLE_LINES), scrollOffset + 3);
        }

        if (glfwGetKey(window, GLFW_KEY_PAGE_DOWN) == GLFW_PRESS && !isKeyPressedLastFrame(GLFW_KEY_PAGE_DOWN)) {
            scrollOffset = Math.max(0, scrollOffset - 3);
        }

        updateKeyStates(window);
    }

    private void executeCommand() {
        String cmd = inputBuffer.trim();
        if (cmd.isEmpty()) return;

        log("> " + cmd);
        commandHistory.add(cmd);
        if (commandHistory.size() > MAX_HISTORY) {
            commandHistory.remove(0);
        }
        historyIndex = -1;

        if (commandHandler != null) {
            commandHandler.accept(cmd);
        }

        inputBuffer = "";
        cursorPos = 0;
    }

    private char keyToChar(int key) {
        if (key >= GLFW_KEY_A && key <= GLFW_KEY_Z) {
            return (char) ('a' + (key - GLFW_KEY_A));
        }
        if (key == GLFW_KEY_SPACE) return ' ';
        if (key == GLFW_KEY_MINUS) return '-';
        if (key == GLFW_KEY_PERIOD) return '.';
        if (key == GLFW_KEY_SLASH) return '/';
        if (key == GLFW_KEY_BACKSLASH) return '\\';
        return 0;
    }

    private final java.util.Map<Integer, Boolean> keyStates = new java.util.HashMap<>();

    private boolean isKeyPressedLastFrame(int key) {
        return keyStates.getOrDefault(key, false);
    }

    private void updateKeyStates(long window) {
        for (int key = GLFW_KEY_SPACE; key <= GLFW_KEY_Z; key++) {
            keyStates.put(key, glfwGetKey(window, key) == GLFW_PRESS);
        }
        for (int d = 0; d <= 9; d++) {
            int key = GLFW_KEY_0 + d;
            keyStates.put(key, glfwGetKey(window, key) == GLFW_PRESS);
        }
        int[] extraKeys = {
            GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE, GLFW_KEY_LEFT, GLFW_KEY_RIGHT,
            GLFW_KEY_HOME, GLFW_KEY_END, GLFW_KEY_ENTER, GLFW_KEY_UP, GLFW_KEY_DOWN,
            GLFW_KEY_PAGE_UP, GLFW_KEY_PAGE_DOWN, GLFW_KEY_MINUS, GLFW_KEY_PERIOD,
            GLFW_KEY_SLASH, GLFW_KEY_BACKSLASH
        };
        for (int key : extraKeys) {
            keyStates.put(key, glfwGetKey(window, key) == GLFW_PRESS);
        }
    }
}
