package org.maintir.engine;

import org.lwjgl.BufferUtils;
import org.lwjgl.stb.STBTTBakedChar;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Рендер текста через STBTrueType: загружает реальный TTF-шрифт из resources,
 * запекает атлас (ASCII + кириллица) и рисует пропорциональные глифы.
 * Полная поддержка кириллицы, включая Ё/ё.
 */
public class FontRenderer {

    private static final int ATLAS_W = 2048;
    private static final int ATLAS_H = 2048;
    private static final int BASE_PX = 64;                   // высота шага при запекании атласа (чтобы влезла вся кириллица)
    private static final int START_CHAR = 32;                // ' ' — первый запекаемый кодпоинт
    private static final int CHAR_COUNT = 0x460 - START_CHAR; // 32..0x45F (латиница + кириллица)

    private static int vao, vbo;
    private static Shader textShader;
    private static boolean initialized = false;

    private static ByteBuffer fontData;                 // живёт всё время, native держит указатель
    private static STBTTBakedChar.Buffer chars;         // метрики всех запечённых глифов
    private static int atlasTex;
    private static int charIndexOffset = 0;             // 0 = абсолютный индекс, -START_CHAR = относительный
    private static float ascentPx = 0f;                 // высота шрифта над базовой линией (в пикселях BASE_PX)
    private static FloatBuffer textBuffer;

    // Цвет следующих вызовов drawString (по умолчанию белый)
    private static float colorR = 1f, colorG = 1f, colorB = 1f, colorA = 1f;

    /** Задать цвет последующих вызовов drawString. */
    public static void setColor(float r, float g, float b, float a) {
        colorR = r; colorG = g; colorB = b; colorA = a;
    }

    public static void resetColor() {
        colorR = colorG = colorB = colorA = 1f;
    }              // переиспользуемый прямой буфер (без аллокаций каждый кадр)

    private FontRenderer() {}

    private static void init() {
        if (initialized) return;

        try (InputStream in = FontRenderer.class.getResourceAsStream("/fonts/arial.ttf")) {
            if (in == null) throw new RuntimeException("Не найден шрифт: /fonts/arial.ttf");
            byte[] bytes = in.readAllBytes();
            fontData = BufferUtils.createByteBuffer(bytes.length).put(bytes).flip();
        } catch (Exception e) {
            throw new RuntimeException("Ошибка чтения шрифта", e);
        }

        STBTTFontinfo info = STBTTFontinfo.create();
        if (!STBTruetype.stbtt_InitFont(info, fontData)) {
            throw new RuntimeException("stbtt_InitFont не сработал для arial.ttf");
        }

        chars = STBTTBakedChar.create(START_CHAR + CHAR_COUNT);
        ByteBuffer pixels = BufferUtils.createByteBuffer(ATLAS_W * ATLAS_H);
        STBTruetype.stbtt_BakeFontBitmap(fontData, BASE_PX, pixels, ATLAS_W, ATLAS_H,
                START_CHAR, chars);

        // Конвенция индексации стб: абсолютная (chardata[first+i]) или относительная (chardata[i]).
        // Индекс 32: при относительной — глиф '@', при абсолютной — пробел (без чернил).
        boolean rel = (chars.get(32).x1() - chars.get(32).x0()) > 0;
        charIndexOffset = rel ? -START_CHAR : 0;

        // Проверяем, что ключевые запечённые глифы получили ненулевые xadvance.
        // Комбинирующие знаки (U+0300..U+036F) и некоторые спецсимволы могут иметь xadvance=0 — это нормально.
        int missing = 0;
        for (int c = START_CHAR; c < START_CHAR + CHAR_COUNT; c++) {
            float adv = chars.get(c + charIndexOffset).xadvance();
            if (adv <= 0 && !(c >= 0x0300 && c <= 0x036F)) missing++;
        }
        if (missing > 0) {
            throw new RuntimeException(
                missing + " не-комбинирующих глифов не запечены. Атлас переполнен?");
        }

        IntBuffer ascent = BufferUtils.createIntBuffer(1);
        IntBuffer descent = BufferUtils.createIntBuffer(1);
        IntBuffer lineGap = BufferUtils.createIntBuffer(1);
        STBTruetype.stbtt_GetFontVMetrics(info, ascent, descent, lineGap);
        float scale = STBTruetype.stbtt_ScaleForPixelHeight(info, BASE_PX);
        ascentPx = ascent.get(0) * scale;
        if (chars.get('A' + charIndexOffset).x1() - chars.get('A' + charIndexOffset).x0() <= 0) {
            throw new RuntimeException("Атлас шрифта пуст (нет глифа A)");
        }

        atlasTex = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, atlasTex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RED, ATLAS_W, ATLAS_H, 0, GL_RED, GL_UNSIGNED_BYTE, pixels);
        glBindTexture(GL_TEXTURE_2D, 0);

        textShader = new Shader("/shaders/text.vert", "/shaders/text.frag");

        vao = glGenVertexArrays();
        vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, 64 * Float.BYTES, GL_DYNAMIC_DRAW);
        int stride = 4 * Float.BYTES;
        glVertexAttribPointer(0, 2, GL_FLOAT, false, stride, 0);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 2 * Float.BYTES);
        glEnableVertexAttribArray(1);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);

        initialized = true;
    }

    /** Нормализация символов, которых нет в запечённом диапазоне. */
    private static String normalize(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toUpperCase(text.charAt(i));
            if (c == '\u2014' || c == '\u2013') c = '-';
            if (c >= START_CHAR && c < START_CHAR + CHAR_COUNT) sb.append(c);
        }
        return sb.toString();
    }

    private static float scaleK(float pixelSize) {
        return (pixelSize * 5f) / BASE_PX; // pixelSize — высота строки (как 5x5 сетка раньше)
    }

    /** Ширина текста в пикселях при заданном pixelSize (для центрирования). */
    public static float measureWidth(String text, float pixelSize) {
        if (text == null || text.isEmpty()) return 0f;
        init();
        float k = scaleK(pixelSize);
        float pen = 0f;
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toUpperCase(text.charAt(i));
            if (c == '\u2014' || c == '\u2013') c = '-';
            if (c < START_CHAR || c >= START_CHAR + CHAR_COUNT) continue;
            pen += chars.get(c + charIndexOffset).xadvance();
        }
        return pen * k;
    }

    public static void drawString(String text, float startX, float startY, float pixelSize, int screenW, int screenH) {
        init();
        if (text == null || text.isEmpty()) return;

        String t = normalize(text);
        int n = t.length();
        int need = n * 6 * 4;
        if (textBuffer == null || textBuffer.capacity() < need) {
            textBuffer = BufferUtils.createFloatBuffer(Math.max(need, 1024));
        }
        textBuffer.clear();
        FloatBuffer buffer = textBuffer;
        float k = scaleK(pixelSize);
        float pen = 0f;
        long count = 0;
        float baseline = startY + ascentPx * k;

        for (int i = 0; i < n; i++) {
            char c = t.charAt(i);
            STBTTBakedChar g = chars.get(c + charIndexOffset);

            float w = (g.x1() - g.x0()) * k;
            float h = (g.y1() - g.y0()) * k;
            if (w > 0.01f && h > 0.01f) {
                float l = startX + (pen + g.xoff()) * k;
                float top = baseline + g.yoff() * k;
                float r = l + w;
                float b = top + h;

                float ndcL = (l / screenW) * 2.0f - 1.0f;
                float ndcT = 1.0f - (top / screenH) * 2.0f;
                float ndcR = (r / screenW) * 2.0f - 1.0f;
                float ndcB = 1.0f - (b / screenH) * 2.0f;

                float u0 = (g.x0() + 1f) / ATLAS_W;
                float v0 = (g.y0() + 1f) / ATLAS_H;
                float u1 = (g.x1() - 1f) / ATLAS_W;
                float v1 = (g.y1() - 1f) / ATLAS_H;

                buffer.put(ndcL).put(ndcT).put(u0).put(v0);
                buffer.put(ndcR).put(ndcT).put(u1).put(v0);
                buffer.put(ndcR).put(ndcB).put(u1).put(v1);
                buffer.put(ndcL).put(ndcT).put(u0).put(v0);
                buffer.put(ndcR).put(ndcB).put(u1).put(v1);
                buffer.put(ndcL).put(ndcB).put(u0).put(v1);
                count += 6;
            }
            pen += g.xadvance();
        }

        buffer.flip();
        if (count == 0) return;

        boolean depthWas = glIsEnabled(GL_DEPTH_TEST);
        boolean blendWas = glIsEnabled(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

        textShader.use();
        textShader.setUniform("uProj", new org.joml.Matrix4f());
        textShader.setUniform("uTexture", 0);
        textShader.setUniform("uColor", colorR, colorG, colorB, colorA);

        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, atlasTex);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, count * 16L, GL_DYNAMIC_DRAW);
        glBufferSubData(GL_ARRAY_BUFFER, 0, buffer);
        glDrawArrays(GL_TRIANGLES, 0, (int) count);
        glBindVertexArray(0);

        if (depthWas) glEnable(GL_DEPTH_TEST);
        if (!blendWas) glDisable(GL_BLEND);
    }
}