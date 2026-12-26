package org.maintir.engine;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import static org.lwjgl.glfw.GLFW.*;

public class Camera {
    public Vector3f position = new Vector3f(16, 25, 16);
    /** Визуальное смещение камеры (тряска от взрывов). На прицел и физику не влияет. */
    public final Vector3f viewOffset = new Vector3f();
    public float yaw = -90.0f;
    public float pitch = 0.0f;
    private float sensitivity = 0.1f;

    private float lastX = 640, lastY = 360;
    private boolean firstMouse = true;

    private final Vector3f front = new Vector3f();
    private final Vector3f eye = new Vector3f();
    private final Vector3f viewTarget = new Vector3f();
    private static final Vector3f UP = new Vector3f(0, 1, 0);

    public void setSensitivity(float s) {
        this.sensitivity = Math.max(0.01f, Math.min(2.0f, s));
    }

    public void handleMouse(long window) {
        double[] xpos = new double[1], ypos = new double[1];
        glfwGetCursorPos(window, xpos, ypos);

        if (firstMouse) {
            lastX = (float) xpos[0];
            lastY = (float) ypos[0];
            firstMouse = false;
        }

        float xoffset = (float) xpos[0] - lastX;
        float yoffset = lastY - (float) ypos[0];
        lastX = (float) xpos[0];
        lastY = (float) ypos[0];

        yaw += xoffset * sensitivity;
        pitch += yoffset * sensitivity;

        if (pitch > 89.0f) pitch = 89.0f;
        if (pitch < -89.0f) pitch = -89.0f;
    }

    public Vector3f getFront() {
        front.x = (float) (Math.cos(Math.toRadians(yaw)) * Math.cos(Math.toRadians(pitch)));
        front.y = (float) Math.sin(Math.toRadians(pitch));
        front.z = (float) (Math.sin(Math.toRadians(yaw)) * Math.cos(Math.toRadians(pitch)));
        return front.normalize();
    }

    public Matrix4f getViewMatrix() {
        eye.set(position).add(viewOffset);
        viewTarget.set(eye).add(getFront());
        return new Matrix4f().lookAt(eye, viewTarget, UP);
    }
}