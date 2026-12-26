package org.maintir.engine;

import org.maintir.world.Blocks;
import org.maintir.world.Crafting;
import org.maintir.world.Inventory;
import static org.lwjgl.opengl.GL11.glDisable;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;

/**
 * Экран крафта (ПКМ / кнопка СТАВ по столу — блок TABLE, либо «КРАФТ РУКАМИ»
 * из инвентаря выживания).
 *
 * Строка = один рецепт: что получится, из чего и кнопка. Доступные рецепты
 * подсвечены, у недоступных внизу строки написано, чего именно не хватает.
 * Размеры строк и шрифтов подстраиваются под экран и плотность
 * (см. {@link UiScale}) — на телефоне по кнопкам можно попасть пальцем.
 *
 * Перед вызовом нужно забиндить TextureArray (textures.bind()).
 */
public final class CraftingGui {

    /** Режимы экрана: ручной крафт, стол (верстак), плавка в печке. */
    public static final int MODE_HAND = 0;
    public static final int MODE_TABLE = 1;
    public static final int MODE_SMELT = 2;

    private static boolean closeRequest = false;

    /** Запрошено закрытие экрана (крестик). */
    public static boolean consumeCloseRequest() {
        boolean r = closeRequest;
        closeRequest = false;
        return r;
    }

    private CraftingGui() {}

    /**
     * Рисует экран и обрабатывает клики.
     * @param mode {@link #MODE_HAND} — без стола, {@link #MODE_TABLE} — верстак,
     *             {@link #MODE_SMELT} — печка (плавка).
     * @return имя hovered-рецепта или null.
     */
    public static String render(int w, int h, float mx, float my, boolean clicked,
                                Inventory inv, int mode) {
        MenuRenderer.init();

        Crafting.Recipe[] recipes = mode == MODE_SMELT ? Crafting.SMELT_RECIPES
                : mode == MODE_TABLE ? Crafting.RECIPES : Crafting.HAND_RECIPES;
        String action = mode == MODE_SMELT ? "СПЛАВИТЬ" : "СКРАФТИТЬ";

        Hotbar.drawScreenFade(w, h, 0f, 0f, 0f, 0.6f);
        glDisable(GL_DEPTH_TEST);

        float f = UiScale.get();
        float g = UiScale.geometry();
        float fTitle = 2.4f * f, fSmall = 1.25f * f, fBtn = 1.5f * f;
        float fCount = 1.35f * f, fName = 1.2f * f;

        int pad = Math.round(8 * g);
        int gap = Math.round(6 * g);
        int titleH = Math.round(textH(fTitle));
        int smallH = Math.round(textH(fSmall));
        int btnH = Math.round(textH(fBtn) + 10 * g);
        int headerH = pad + titleH + gap + smallH + gap;
        int footerH = smallH + Math.round(12 * g);

        int btnW = Math.round(FontRenderer.measureWidth(action, fBtn) + 20 * g);
        int closeS = btnH;

        // Минимально нужная высота строки
        int reqRow = Math.round(textH(fCount) + textH(fName) + textH(fSmall) + 18 * g);
        int avail = h - 2 * pad - headerH - footerH;
        int rowH = Math.max(reqRow, avail / Math.max(1, recipes.length));
        rowH = Math.min(rowH, Math.round(78 * g));
        int panelH = headerH + recipes.length * rowH + footerH;

        int icon = Math.max(Math.round(28 * g), rowH - Math.round(18 * g));

        // Ширина панели: под контент, но не шире экрана
        int nameW = 0;
        for (Crafting.Recipe r : recipes) {
            nameW = Math.max(nameW, Math.round(FontRenderer.measureWidth(Blocks.name(r.out), fName)));
        }
        int g8 = Math.round(8 * g), g30 = Math.round(30 * g), g34 = Math.round(34 * g),
                g14 = Math.round(14 * g);
        int need = 2 * pad + icon + g8 + nameW + g30 + 2 * (icon + g34) + btnW + g14;
        boolean showName = need <= w - 2 * pad;
        if (!showName) {
            need = 2 * pad + icon + g8 + g30 + 2 * (icon + g34) + btnW + g14;
        }
        int panelW = Math.min(w - 2 * pad, Math.max(need, Math.round(520 * g)));
        int panelX = Math.max(0, (w - panelW) / 2);
        int panelY = Math.max(pad, (h - panelH) / 2);

        MenuRenderer.drawFlatRect(w, h, panelX, panelY, panelW, panelH, 0.10f, 0.11f, 0.15f);
        MenuRenderer.drawFlatRect(w, h, panelX, panelY, panelW, 8, 0.55f, 0.60f, 0.65f);

        int gridX = panelX + pad;
        FontRenderer.drawString(mode == MODE_SMELT ? "ПЕЧКА — ПЛАВКА"
                        : mode == MODE_TABLE ? "ВЕРСТАК" : "РУЧНОЙ КРАФТ",
                gridX, panelY + pad, fTitle, w, h);

        int closeX = panelX + panelW - pad - closeS;
        int closeY = panelY + pad;
        boolean hovClose = MenuRenderer.isHovered(mx, my, closeX, closeY, closeS, closeS);
        MenuRenderer.drawFlatRect(w, h, closeX, closeY, closeS, closeS,
                hovClose ? 0.28f : 0.18f, hovClose ? 0.42f : 0.22f, hovClose ? 0.30f : 0.24f);
        FontRenderer.drawString("X", closeX + (closeS - FontRenderer.measureWidth("X", fBtn)) / 2f,
                closeY + (closeS - textH(fBtn)) / 2f, fBtn, w, h);
        if (hovClose && clicked) closeRequest = true;

        FontRenderer.drawString(
                mode == MODE_SMELT ? "СЫРАЯ МЕДЬ → МЕДНЫЙ СЛИТОК"
                        : mode == MODE_TABLE ? "ТАП ПО РЕЦЕПТУ — СКРАФТИТЬ"
                        : "БЕЗ СТОЛА — ПРОСТЫЕ РЕЦЕПТЫ",
                gridX, panelY + pad + titleH + gap, fSmall, w, h);

        String hover = null;
        int y0 = panelY + headerH;

        for (int i = 0; i < recipes.length; i++) {
            Crafting.Recipe r = recipes[i];
            int y = y0 + i * rowH;
            int rh = rowH - Math.round(6 * g);
            boolean available = r.available(inv);
            boolean hov = MenuRenderer.isHovered(mx, my, gridX, y, panelW - 2 * pad, rh);

            MenuRenderer.drawFlatRect(w, h, gridX, y, panelW - 2 * pad, rh,
                    available ? (hov ? 0.20f : 0.13f) : (hov ? 0.14f : 0.09f),
                    available ? (hov ? 0.26f : 0.17f) : (hov ? 0.14f : 0.10f),
                    available ? (hov ? 0.20f : 0.13f) : (hov ? 0.16f : 0.12f));
            MenuRenderer.drawFlatRect(w, h, gridX, y, panelW - 2 * pad, 2,
                    available ? 0.34f : 0.22f, available ? 0.38f : 0.24f, available ? 0.32f : 0.26f);

            int ix = gridX + Math.round(8 * g);
            int iy = y + (rh - icon) / 2;
            drawItem(w, h, ix, iy, icon, r.out);

            int tx = ix + icon + Math.round(6 * g);
            FontRenderer.drawString("×" + r.outCount, tx, iy, fCount, w, h);
            if (showName) {
                FontRenderer.drawString(Blocks.name(r.out), tx,
                        iy + Math.round(textH(fCount)) + Math.round(2 * g), fName, w, h);
            }

            int ingX = ix + icon + Math.round(8 * g) + (showName ? nameW + Math.round(30 * g)
                    : Math.round(24 * g));
            FontRenderer.drawString("=", ingX - Math.round(18 * g), iy + Math.round(4 * g),
                    2.0f * f, w, h);
            drawItem(w, h, ingX, iy, icon, r.in1);
            FontRenderer.drawString("×" + r.in1Count, ingX + icon + Math.round(4 * g),
                    iy + Math.round(4 * g), fCount, w, h);
            if (r.hasSecond()) {
                int ix2 = ingX + icon + Math.round(38 * g);
                FontRenderer.drawString("+", ix2 - Math.round(14 * g), iy + Math.round(4 * g),
                        1.8f * f, w, h);
                drawItem(w, h, ix2, iy, icon, r.in2);
                FontRenderer.drawString("×" + r.in2Count, ix2 + icon + Math.round(4 * g),
                        iy + Math.round(4 * g), fCount, w, h);
            }

            int bx = panelX + panelW - pad - btnW;
            int by = y + (rh - btnH) / 2;
            MenuRenderer.drawFlatRect(w, h, bx, by, btnW, btnH,
                    available ? (hov ? 0.30f : 0.22f) : 0.14f,
                    available ? (hov ? 0.60f : 0.50f) : 0.14f,
                    available ? (hov ? 0.34f : 0.25f) : 0.14f);
            String btn = available ? action : "НЕ ХВАТАЕТ";
            FontRenderer.drawString(btn, bx + (btnW - FontRenderer.measureWidth(btn, fBtn)) / 2f,
                    by + (btnH - textH(fBtn)) / 2f, fBtn, w, h);

            if (!available) {
                FontRenderer.drawString(missingText(r, inv), ingX,
                        y + rh - smallH - Math.round(4 * g), fSmall, w, h);
            }

            if (hov) {
                hover = describe(r);
                drawRing(w, h, gridX, y, panelW - 2 * pad, rh);
                if (clicked && available) r.doCraft(inv);
            }
        }

        if (hover != null) {
            FontRenderer.drawString(hover, panelX + pad, panelY + panelH - smallH - pad,
                    fSmall, w, h);
        }
        return hover;
    }

    /** Высота строки текста (как считает FontRenderer: ≈3.5× размер). */
    private static float textH(float px) {
        return 3.5f * px;
    }

    /** «не хватает: ДОСКИ ×2 (есть 1)» — первое, чего не хватает. */
    private static String missingText(Crafting.Recipe r, Inventory inv) {
        int have1 = inv.countOf(r.in1);
        if (have1 < r.in1Count) {
            return "не хватает: " + Blocks.name(r.in1) + " ×" + (r.in1Count - have1)
                    + " (есть " + have1 + ")";
        }
        if (r.hasSecond()) {
            int have2 = inv.countOf(r.in2);
            if (have2 < r.in2Count) {
                return "не хватает: " + Blocks.name(r.in2) + " ×" + (r.in2Count - have2)
                        + " (есть " + have2 + ")";
            }
        }
        return "";
    }

    private static void drawItem(int w, int h, int x, int y, int size, byte id) {
        if (id <= 0) return;
        MenuRenderer.drawFlatRect(w, h, x, y, size, size, 0.13f, 0.14f, 0.17f);
        Hotbar.drawSlotIcon(w, h, x + 2, y + 2, size - 4, id, 1.0f);
    }

    /** Текст «ДОСКИ ×4 = БРЁВНА ×1 + РУДА ×1» для подвала. */
    private static String describe(Crafting.Recipe r) {
        StringBuilder sb = new StringBuilder(Blocks.name(r.out));
        sb.append(" ×").append(r.outCount).append("  =  ");
        sb.append(Blocks.name(r.in1)).append(" ×").append(r.in1Count);
        if (r.hasSecond()) sb.append("  +  ").append(Blocks.name(r.in2)).append(" ×").append(r.in2Count);
        return sb.toString();
    }

    private static void drawRing(int w, int h, float x, float y, float rw, float rh) {
        MenuRenderer.drawFlatRect(w, h, x - 2, y - 2, rw + 4, 3, 1f, 1f, 1f);
        MenuRenderer.drawFlatRect(w, h, x - 2, y + rh - 1, rw + 4, 3, 1f, 1f, 1f);
        MenuRenderer.drawFlatRect(w, h, x - 2, y - 2, 3, rh + 4, 1f, 1f, 1f);
        MenuRenderer.drawFlatRect(w, h, x + rw - 1, y - 2, 3, rh + 4, 1f, 1f, 1f);
    }
}
