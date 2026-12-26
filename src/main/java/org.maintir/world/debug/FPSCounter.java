package org.maintir.debug;

import org.lwjgl.glfw.GLFW;

public class FPSCounter {
    private double lastTime;
    private int frames;
    private int currentFPS;
    private static volatile int lastFPS;

    public FPSCounter() {
        this.lastTime = GLFW.glfwGetTime();
    }

    public void update(long windowHandle, String baseTitle) {
        double currentTime = GLFW.glfwGetTime();
        frames++;
        if (currentTime - lastTime >= 1.0) {
            currentFPS = frames;
            lastFPS = currentFPS;
            GLFW.glfwSetWindowTitle(windowHandle, baseTitle + " | FPS: " + currentFPS);
            frames = 0;
            lastTime = currentTime;
        }
    }

    public int getFPS() { return currentFPS; }

    /** Текущий FPS, измеренный последним экземпляром счётчика (для консоли). */
    public static int getCurrentFps() { return lastFPS; }
}