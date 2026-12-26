package org.maintir.engine;

/**
 * Масштаб интерфейса. На компьютере всегда 1. На телефоне Android выставляет
 * значение по плотности экрана: игра рисует GUI в пикселях буфера, а буфер
 * меньше экрана, из-за чего текст и слоты оказываются крошечными и по ним
 * невозможно попасть пальцем.
 *
 * Значение — множитель размеров шрифта (высота строки ≈ 3.5 × размер),
 * поэтому 1 — как на ПК, ~2.5–3 — читаемо на телефоне.
 */
public final class UiScale {

    private static volatile float scale = 1.0f;

    private UiScale() {}

    /** Установить масштаб (Android вызывает при создании поверхности). */
    public static void set(float s) {
        if (Float.isNaN(s) || s <= 0f) return;
        scale = Math.max(1.0f, Math.min(3.2f, s));
    }

    /** Текущий масштаб интерфейса. */
    public static float get() {
        return scale;
    }

    /** Масштаб для геометрии (слоты, кнопки) — мягче, чем для текста. */
    public static float geometry() {
        return Math.min(scale, 2.2f);
    }
}
