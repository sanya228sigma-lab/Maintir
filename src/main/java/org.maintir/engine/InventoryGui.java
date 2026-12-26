package org.maintir.engine;

import org.maintir.world.Blocks;
import org.maintir.world.Inventory;
import static org.lwjgl.opengl.GL11.glDisable;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;

/**
 * Экран инвентаря (клавиша E / кнопка ИНВ).
 *
 * Управление специально сделано максимально простым, потому что на телефоне
 * «клик-клик» и перетаскивание путаются:
 * <ul>
 *   <li><b>Перетаскивание</b> — нажать на слот, вести палец, отпустить над другим
 *       слотом. Стопка всё это время висит под пальцем.</li>
 *   <li><b>Два тапа</b> — тапнуть по слоту (стопка «берётся в руку»), затем
 *       тапнуть по другому слоту.</li>
 *   <li>Если закрыть экран со стопкой «в руке», она вернётся в инвентарь.</li>
 * </ul>
 * Размер сетки и шрифта подстраивается под высоту экрана и плотность
 * (см. {@link UiScale}), чтобы по слотам можно было попадать пальцем.
 */
public final class InventoryGui {
    public static int tab = 0; // 0 — строительное, 1 — природная, 2 — медь/инструменты

    private static final byte[] CONSTRUCTION = {
            Blocks.DOOR_BOTTOM, Blocks.STAIRS_PLANKS_N, Blocks.STAIRS_STONE_N,
            Blocks.PLANKS, Blocks.PLANKS_SLAB, Blocks.LAMPA, Blocks.TABLE, Blocks.CHAIR,
            Blocks.GLASS, Blocks.DYNAMITE};
    private static final byte[] NATURE = {
            Blocks.WOOD, Blocks.STONE, Blocks.LEAVES, Blocks.GRASS, Blocks.DIRT,
            Blocks.SAND, Blocks.DIRT_SLAB, Blocks.STONE_SLAB,
            Blocks.FLOWER, Blocks.DRY_BUSH};
    /** Медь и инструменты: блоки, полуфабрикаты, кирка и меч. */
    private static final byte[] TOOLS = {
            Blocks.COPPER_BLOCK, Blocks.FURNACE, Blocks.RAW_COPPER, Blocks.COPPER_INGOT,
            Blocks.STICK, Blocks.PICKAXE, Blocks.SWORD, Blocks.IRON_ORE,
            Blocks.LAMPA, Blocks.DYNAMITE};
    /** Подписи вкладок (порядок = номер вкладки). */
    private static final String[] TAB_LABELS = {"СТРОИТЕЛЬНОЕ", "ПРИРОДНАЯ", "МЕДЬ"};
    private static final int TAB_COUNT = TAB_LABELS.length;

    /** Палитра текущей вкладки. */
    private static byte[] paletteOf(int t) {
        if (t == 0) return CONSTRUCTION;
        if (t == 1) return NATURE;
        return TOOLS;
    }

    private static final int GRID_COLS = 8;
    private static final int GRID_ROWS = Inventory.SIZE / GRID_COLS;

    // --- Стопка «в руке» ---
    private static byte heldId = 0;
    private static int heldCount = 0;
    /** Слот, на котором началось нажатие: нужно, чтобы отличить тап от перетаскивания. */
    private static int pressHit = 0;

    private static boolean craftRequest = false;
    private static boolean closeRequest = false;

    /** Запрошен ручной крафт (клик по кнопке в выживании). */
    public static boolean consumeCraftRequest() {
        boolean r = craftRequest;
        craftRequest = false;
        return r;
    }

    /** Запрошено закрытие экрана (крестик). */
    public static boolean consumeCloseRequest() {
        boolean r = closeRequest;
        closeRequest = false;
        return r;
    }

    /** Сброс перетаскивания (стопка не возвращается — используется при старте мира). */
    public static void resetDrag() {
        heldId = 0;
        heldCount = 0;
        pressHit = 0;
    }

    /** Возвращает «висящую» у курсора стопку в инвентарь. */
    public static void putBackDrag(Inventory inv) {
        if (inv != null && heldId > 0 && heldCount > 0) {
            for (int i = 0; i < Inventory.SIZE && heldCount > 0; i++) {
                if (inv.slotId(i) == heldId && inv.slotCount(i) < Inventory.MAX_STACK) {
                    int put = Math.min(Inventory.MAX_STACK - inv.slotCount(i), heldCount);
                    inv.setSlot(i, heldId, inv.slotCount(i) + put);
                    heldCount -= put;
                }
            }
            for (int i = 0; i < Inventory.SIZE && heldCount > 0; i++) {
                if (inv.slotId(i) == 0) {
                    int put = Math.min(Inventory.MAX_STACK, heldCount);
                    inv.setSlot(i, heldId, put);
                    heldCount -= put;
                }
            }
        }
        resetDrag();
    }

    private InventoryGui() {}

    /** Старый вариант без события «отпустил» — для совместимости. */
    public static int render(int w, int h, float mx, float my, boolean clicked,
                             boolean creative, Inventory inv, byte[] hotbar, int selectedSlot) {
        return render(w, h, mx, my, clicked, false, creative, inv, hotbar, selectedSlot);
    }

    /**
     * @param clicked  нажатие в этом кадре (edge down)
     * @param released отпускание в этом кадре (edge up) — для перетаскивания
     * @return новый выбранный слот хотбара
     */
    public static int render(int w, int h, float mx, float my, boolean clicked, boolean released,
                             boolean creative, Inventory inv, byte[] hotbar, int selectedSlot) {
        MenuRenderer.init();

        Hotbar.drawScreenFade(w, h, 0f, 0f, 0f, 0.6f);
        glDisable(GL_DEPTH_TEST);

        Layout L = computeLayout(w, h, creative);
        int hit = hitTest(L, mx, my, creative, hotbar.length);
        int hbCount = creative ? hotbar.length : Inventory.HOTBAR_SLOTS;

        if (clicked) {
            if (hit == HIT_CLOSE) {
                closeRequest = true;
            } else if (hit == HIT_SORT) {
                sortStorage(inv);
            } else if (hit == HIT_CRAFT) {
                craftRequest = true;
            } else if (hit == HIT_TAB0) {
                tab = 0;
            } else if (hit == HIT_TAB1) {
                tab = 1;
            } else if (hit == HIT_TAB2) {
                tab = 2;
            } else if (hit >= PALETTE_BASE) {
                if (creative) {
                    byte[] palette = paletteOf(tab);
                    int i = hit - PALETTE_BASE;
                    if (i >= 0 && i < palette.length) {
                        hotbar[Math.floorMod(selectedSlot, hotbar.length)] = palette[i];
                    }
                }
            } else if (hit >= HOTBAR_BASE && hit < HOTBAR_BASE + hbCount) {
                int i = hit - HOTBAR_BASE;
                selectedSlot = i;
                if (!creative) {
                    handleSlotClick(i, inv);
                    pressHit = (heldId > 0) ? hit : 0;
                }
            } else if (hit >= STORAGE_BASE && hit < STORAGE_BASE + Inventory.SIZE) {
                int i = hit - STORAGE_BASE;
                handleSlotClick(i, inv);
                pressHit = (heldId > 0) ? hit : 0;
            }
        }

        // Отпускание над ДРУГИМ слотом = перетаскивание. Отпускание над тем же
        // слотом оставляет стопку в руке (режим «двух тапов»).
        if (released && heldId > 0 && pressHit != 0) {
            if (hit >= STORAGE_BASE && hit < STORAGE_BASE + Inventory.SIZE) {
                if (hit != pressHit) placeInto(hit - STORAGE_BASE, inv);
            } else if (!creative && hit >= HOTBAR_BASE && hit < HOTBAR_BASE + hbCount) {
                if (hit != pressHit) placeInto(hit - HOTBAR_BASE, inv);
            }
            pressHit = 0;
        }

        draw(w, h, mx, my, L, creative, inv, hotbar, selectedSlot, hit);
        return selectedSlot;
    }

    // =====================================================================
    //  Ввод по слотам
    // =====================================================================

    private static void handleSlotClick(int slot, Inventory inv) {
        if (heldId > 0) {
            placeInto(slot, inv);
        } else {
            int n = inv.slotCount(slot);
            if (n > 0) {
                heldId = inv.slotId(slot);
                heldCount = n;
                inv.clearSlot(slot);
            }
        }
    }

    private static void placeInto(int slot, Inventory inv) {
        if (heldId <= 0 || heldCount <= 0) return;
        byte sid = inv.slotId(slot);

        if (sid == 0) {
            inv.setSlot(slot, heldId, heldCount);
            resetDrag();
        } else if (sid == heldId) {
            int space = Inventory.MAX_STACK - inv.slotCount(slot);
            if (space >= heldCount) {
                inv.setSlot(slot, heldId, inv.slotCount(slot) + heldCount);
                resetDrag();
            } else if (space > 0) {
                inv.setSlot(slot, heldId, Inventory.MAX_STACK);
                heldCount -= space;
            } else {
                swapHeld(slot, inv);
            }
        } else {
            swapHeld(slot, inv);
        }
    }

    /** Меняет стопку в руке со стопкой в слоте. */
    private static void swapHeld(int slot, Inventory inv) {
        byte sid = inv.slotId(slot);
        int sc = inv.slotCount(slot);
        inv.setSlot(slot, heldId, heldCount);
        heldId = sid;
        heldCount = sc;
    }

    /** Сортировка запаса (слоты 9..63) по типу, с объединением неполных стеков. */
    private static void sortStorage(Inventory inv) {
        int[] total = new int[256];
        for (int i = Inventory.HOTBAR_SLOTS; i < Inventory.SIZE; i++) {
            byte id = inv.slotId(i);
            if (id > 0) total[id & 0xFF] += inv.slotCount(i);
            inv.clearSlot(i);
        }
        int slot = Inventory.HOTBAR_SLOTS;
        for (int id = 1; id < 256 && slot < Inventory.SIZE; id++) {
            int n = total[id];
            while (n > 0 && slot < Inventory.SIZE) {
                int put = Math.min(n, Inventory.MAX_STACK);
                inv.setSlot(slot, (byte) id, put);
                n -= put;
                slot++;
            }
        }
    }

    // =====================================================================
    //  Отрисовка
    // =====================================================================

    private static void draw(int w, int h, float mx, float my, Layout L, boolean creative,
                             Inventory inv, byte[] hotbar, int selectedSlot, int hit) {
        MenuRenderer.drawFlatRect(w, h, L.panelX, L.panelY, L.panelW, L.panelH, 0.10f, 0.11f, 0.15f);
        MenuRenderer.drawFlatRect(w, h, L.panelX, L.panelY, L.panelW, 8, 0.55f, 0.60f, 0.65f);

        FontRenderer.drawString("ИНВЕНТАРЬ", L.panelX + L.pad + 2, L.panelY + L.pad,
                L.fTitle, w, h);
        drawButton(w, h, L.closeX, L.closeY, L.closeS, L.closeS, "X", L.fBtn,
                hit == HIT_CLOSE, false);

        String hoverName = null;

        if (creative) {
            for (int t = 0; t < TAB_COUNT; t++) {
                drawTab(w, h, L.tabX[t], L.tabY, L.tabW[t], L.tabH, TAB_LABELS[t],
                        L.fBtn, tab == t);
            }

            byte[] palette = paletteOf(tab);
            FontRenderer.drawString("ВЫБЕРИ БЛОК — ОН ПОПАДЁТ В СЛОТ",
                    L.palX + 2, L.palY - L.textH(L.fSmall) - L.gap, L.fSmall, w, h);
            for (int i = 0; i < palette.length; i++) {
                int x = L.palX + i * L.step;
                int y = L.palY;
                boolean hov = hit == PALETTE_BASE + i;
                drawSlotBase(w, h, x, y, L.cell, hov);
                Hotbar.drawSlotIcon(w, h, x + 3, y + 3, L.cell - 6, palette[i], 1.0f);
                if (hov) {
                    drawRing(w, h, x, y, L.cell);
                    hoverName = Blocks.name(palette[i]);
                }
            }
        } else {
            FontRenderer.drawString("ТАП — ВЗЯТЬ/ПОЛОЖИТЬ, ПЕРЕТАЩИ — ПЕРЕНЕСТИ",
                    L.panelX + L.pad + 2, L.panelY + L.pad + L.textH(L.fTitle) + L.gap,
                    L.fSmall, w, h);
            drawButton(w, h, L.craftX, L.craftY, L.craftW, L.craftH, "КРАФТ РУКАМИ",
                    L.fBtn, hit == HIT_CRAFT, false);
        }

        drawButton(w, h, L.sortX, L.sortY, L.sortW, L.sortH, "СОРТИРОВАТЬ",
                L.fBtn, hit == HIT_SORT, false);

        // --- Запас ---
        FontRenderer.drawString(creative ? "ЗАПАС" : "ИНВЕНТАРЬ — ТАП ПО СЛОТУ",
                L.gridX + 2, L.gridY - L.textH(L.fSmall) - L.gap, L.fSmall, w, h);
        for (int i = 0; i < Inventory.SIZE; i++) {
            int x = L.gridX + (i % GRID_COLS) * L.step;
            int y = L.gridY + (i / GRID_COLS) * L.step;
            boolean hov = hit == STORAGE_BASE + i;
            drawSlotBase(w, h, x, y, L.cell, hov);
            byte id = inv.slotId(i);
            if (id > 0) {
                Hotbar.drawSlotIcon(w, h, x + 3, y + 3, L.cell - 6, id, 1.0f);
                drawCount(w, h, inv.slotCount(i), x, y, L);
            }
            if (hov) {
                if (heldId > 0) drawRing(w, h, x, y, L.cell);
                if (id > 0) hoverName = Blocks.name(id) + "  ×" + inv.slotCount(i);
            }
        }

        // --- Хотбар ---
        int hbCount = creative ? hotbar.length : Inventory.HOTBAR_SLOTS;
        FontRenderer.drawString("ХОТБАР — 1.." + hbCount, L.hbX + 2,
                L.hbY - L.textH(L.fSmall) - L.gap, L.fSmall, w, h);
        for (int i = 0; i < hbCount; i++) {
            int x = L.hbX + i * L.step;
            boolean sel = i == selectedSlot;
            boolean hov = hit == HOTBAR_BASE + i;
            MenuRenderer.drawFlatRect(w, h, x, L.hbY, L.cell, L.cell,
                    sel ? 0.30f : 0.13f, sel ? 0.30f : 0.14f, 0.22f);
            byte id = creative ? hotbar[i] : inv.slotId(i);
            if (id > 0) {
                Hotbar.drawSlotIcon(w, h, x + 4, L.hbY + 4, L.cell - 8, id, 1.0f);
                if (!creative) drawCount(w, h, inv.slotCount(i), x, L.hbY, L);
            }
            FontRenderer.drawString(String.valueOf(i + 1), x + 3, L.hbY + 2, L.fSmall, w, h);
            if (sel) drawRing(w, h, x, L.hbY, L.cell);
            if (hov) {
                if (heldId > 0 && !creative) drawRing(w, h, x, L.hbY, L.cell);
                if (id > 0) hoverName = Blocks.name(id) + (creative ? "" : "  ×" + inv.slotCount(i));
            }
        }

        // --- Стопка в руке / подсказка ---
        if (heldId > 0) {
            FontRenderer.drawString("В РУКЕ: " + Blocks.name(heldId) + " ×" + heldCount,
                    L.panelX + L.pad + 2, L.panelY + L.panelH - L.textH(L.fSmall) - L.pad,
                    L.fSmall, w, h);

            float cx = mx - L.cell / 2f, cy = my - L.cell / 2f;
            MenuRenderer.drawFlatRect(w, h, cx - 3, cy - 3, L.cell + 6, L.cell + 6, 1f, 1f, 1f);
            Hotbar.drawSlotIcon(w, h, cx, cy, L.cell, heldId, 1.0f);
            drawCount(w, h, heldCount, (int) cx, (int) cy, L);
        } else if (hoverName != null) {
            FontRenderer.drawString(hoverName, L.panelX + L.pad + 2,
                    L.panelY + L.panelH - L.textH(L.fSmall) - L.pad, L.fSmall, w, h);
        }
    }

    private static void drawSlotBase(int w, int h, int x, int y, int cell, boolean hov) {
        MenuRenderer.drawFlatRect(w, h, x, y, cell, cell,
                hov ? 0.20f : 0.12f, hov ? 0.22f : 0.13f, hov ? 0.26f : 0.16f);
    }

    private static void drawCount(int w, int h, int count, int x, int y, Layout L) {
        if (count <= 1) return;
        String n = String.valueOf(count);
        FontRenderer.drawString(n, x + L.cell - FontRenderer.measureWidth(n, L.fCount) - 3,
                y + 2, L.fCount, w, h);
    }

    private static void drawButton(int w, int h, int x, int y, int bw, int bh, String label,
                                   float fs, boolean hov, boolean disabled) {
        MenuRenderer.drawFlatRect(w, h, x, y, bw, bh,
                hov && !disabled ? 0.28f : 0.18f,
                hov && !disabled ? 0.42f : 0.22f,
                hov && !disabled ? 0.30f : 0.24f);
        FontRenderer.drawString(label, x + (bw - FontRenderer.measureWidth(label, fs)) / 2f,
                y + (bh - textH(fs)) / 2f, fs, w, h);
    }

    private static void drawTab(int w, int h, int x, int y, int tw, int th, String label,
                                float fs, boolean active) {
        MenuRenderer.drawFlatRect(w, h, x, y, tw, th,
                active ? 0.35f : 0.18f, active ? 0.40f : 0.20f, active ? 0.28f : 0.22f);
        if (active) MenuRenderer.drawFlatRect(w, h, x, y + th - 3, tw, 3, 0.9f, 0.9f, 0.9f);
        FontRenderer.drawString(label, x + (tw - FontRenderer.measureWidth(label, fs)) / 2f,
                y + (th - textH(fs)) / 2f, fs, w, h);
    }

    private static void drawRing(int w, int h, float x, float y, int cell) {
        MenuRenderer.drawFlatRect(w, h, x - 2, y - 2, cell + 4, 3, 1f, 1f, 1f);
        MenuRenderer.drawFlatRect(w, h, x - 2, y + cell - 1, cell + 4, 3, 1f, 1f, 1f);
        MenuRenderer.drawFlatRect(w, h, x - 2, y - 2, 3, cell + 4, 1f, 1f, 1f);
        MenuRenderer.drawFlatRect(w, h, x + cell - 1, y - 2, 3, cell + 4, 1f, 1f, 1f);
    }

    /** Высота строки текста в пикселях (как считает FontRenderer: ≈3.5× размер). */
    static float textH(float px) {
        return 3.5f * px;
    }

    // =====================================================================
    //  Геометрия
    // =====================================================================

    private static final int STORAGE_BASE = 1;
    private static final int HOTBAR_BASE = 1000;
    private static final int PALETTE_BASE = 2000;
    private static final int HIT_CLOSE = -1;
    private static final int HIT_SORT = -2;
    private static final int HIT_CRAFT = -3;
    private static final int HIT_TAB0 = -4;
    private static final int HIT_TAB1 = -5;
    private static final int HIT_TAB2 = -6; // == HIT_TAB0 - 2 (см. hitTest)

    private static final class Layout {
        float fTitle, fSmall, fCount, fBtn;
        int pad, gap, cell, step;
        int panelX, panelY, panelW, panelH;
        int gridX, gridY;
        int hbX, hbY;
        int palX, palY;
        int tabY, tabH;
        int[] tabX = new int[0], tabW = new int[0];
        int craftX, craftY, craftW, craftH;
        int sortX, sortY, sortW, sortH;
        int closeX, closeY, closeS;

        float textH(float px) { return InventoryGui.textH(px); }
    }

    private static Layout computeLayout(int w, int h, boolean creative) {
        Layout L = new Layout();
        float f = UiScale.get();
        float g = UiScale.geometry();

        L.fTitle = 2.4f * f;
        L.fSmall = 1.3f * f;
        L.fCount = 1.15f * f;
        L.fBtn = 1.5f * f;

        L.pad = Math.round(8 * g);
        L.gap = Math.round(6 * g);

        // Высоты фиксированных элементов над сеткой (в пикселях)
        int titleH = Math.round(textH(L.fTitle));
        int smallH = Math.round(textH(L.fSmall));
        int btnH = Math.round(textH(L.fBtn) + 10 * g);
        int tabH = Math.round(textH(L.fBtn) + 10 * g);
        int footerH = Math.round(textH(L.fSmall) + 14 * g);

        int fixed; // сколько пикселей занимает всё, кроме строк сетки (и палитры)
        if (creative) {
            // заголовок + вкладки + подпись палитры + строка палитры(step) + подпись сетки
            fixed = L.pad + titleH + L.gap + tabH + L.gap + smallH + L.gap + L.gap + smallH;
        } else {
            // заголовок + подсказка + кнопки + подпись сетки
            fixed = L.pad + titleH + L.gap + smallH + L.gap + btnH + L.gap + smallH;
        }

        int avail = h - 2 * L.pad - footerH;
        int rowsForStep = GRID_ROWS + (creative ? 1 : 0);
        L.step = Math.max(Math.round(38 * g), (avail - fixed) / rowsForStep);
        L.step = Math.min(L.step, Math.round(78 * g));
        L.cell = L.step - Math.max(4, Math.round(3 * g));

        // Заголовок и кнопки
        L.closeS = btnH;
        L.sortW = Math.round(FontRenderer.measureWidth("СОРТИРОВАТЬ", L.fBtn) + 20 * g);
        L.sortH = btnH;
        L.craftW = Math.round(FontRenderer.measureWidth("КРАФТ РУКАМИ", L.fBtn) + 20 * g);
        L.craftH = btnH;

        // Вертикальная раскладка (пока относительно 0)
        int y = L.pad;
        if (creative) {
            L.tabY = y + titleH + L.gap;
            L.tabH = tabH;
            L.palY = L.tabY + tabH + L.gap + smallH + L.gap;
            L.gridY = L.palY + L.step + L.gap + smallH + L.gap;
            L.craftX = 0; L.craftY = 0; L.craftW = 0; L.craftH = 0;
        } else {
            L.craftX = L.pad;
            L.craftY = y + titleH + L.gap + smallH + L.gap;
            L.tabY = 0; L.tabH = 0; L.palY = 0;
            L.gridY = L.craftY + btnH + L.gap + smallH + L.gap;
        }

        L.hbY = L.gridY + GRID_ROWS * L.step + L.gap + smallH + L.gap;
        L.panelH = L.hbY + L.cell + footerH;

        int cols = creative ? Math.max(10, Inventory.HOTBAR_SLOTS) : Inventory.HOTBAR_SLOTS;
        L.panelW = cols * L.step + 2 * L.pad;
        L.panelX = Math.max(0, (w - L.panelW) / 2);
        L.panelY = Math.max(L.pad, (h - L.panelH) / 2);

        // Вкладки палитры: ширина под подпись, а если три не влезают в панель —
        // сжимаем их пропорционально (на телефоне подписи не должны наезжать).
        if (creative) {
            L.tabX = new int[TAB_COUNT];
            L.tabW = new int[TAB_COUNT];
            int[] need = new int[TAB_COUNT];
            int total = 0;
            for (int t = 0; t < TAB_COUNT; t++) {
                need[t] = Math.round(FontRenderer.measureWidth(TAB_LABELS[t], L.fBtn) + 24 * g);
                total += need[t];
            }
            int tabAvail = L.panelW - 2 * L.pad - (TAB_COUNT - 1) * L.gap;
            float shrink = (total > tabAvail && total > 0) ? (float) tabAvail / total : 1f;
            int tx = L.panelX + L.pad;
            for (int t = 0; t < TAB_COUNT; t++) {
                L.tabW[t] = Math.max(1, Math.round(need[t] * shrink));
                L.tabX[t] = tx;
                tx += L.tabW[t] + L.gap;
            }
        }

        // Сдвигаем всё, что зависит от panelY
        L.tabY += L.panelY;
        L.palY += L.panelY;
        L.gridY += L.panelY;
        L.hbY += L.panelY;
        L.craftY += L.panelY;

        L.gridX = L.panelX + (L.panelW - GRID_COLS * L.step) / 2;
        int hbCount = creative ? 10 : Inventory.HOTBAR_SLOTS;
        L.hbX = L.panelX + (L.panelW - hbCount * L.step) / 2;
        L.palX = L.panelX + (L.panelW - 10 * L.step) / 2;

        L.closeX = L.panelX + L.panelW - L.pad - L.closeS;
        L.closeY = L.panelY + L.pad;
        L.sortX = L.closeX - L.gap - L.sortW;
        L.sortY = L.panelY + L.pad;
        if (!creative) L.craftX = L.panelX + L.pad;
        return L;
    }

    private static int hitTest(Layout L, float mx, float my, boolean creative, int creativeHotbarCount) {
        if (MenuRenderer.isHovered(mx, my, L.closeX, L.closeY, L.closeS, L.closeS)) return HIT_CLOSE;
        if (MenuRenderer.isHovered(mx, my, L.sortX, L.sortY, L.sortW, L.sortH)) return HIT_SORT;

        if (creative) {
            for (int t = 0; t < TAB_COUNT; t++) {
                if (MenuRenderer.isHovered(mx, my, L.tabX[t], L.tabY, L.tabW[t], L.tabH)) {
                    return HIT_TAB0 - t;
                }
            }
            byte[] palette = paletteOf(tab);
            for (int i = 0; i < palette.length; i++) {
                if (MenuRenderer.isHovered(mx, my, L.palX + i * L.step, L.palY, L.cell, L.cell)) {
                    return PALETTE_BASE + i;
                }
            }
        } else {
            if (MenuRenderer.isHovered(mx, my, L.craftX, L.craftY, L.craftW, L.craftH)) return HIT_CRAFT;
        }

        for (int i = 0; i < Inventory.SIZE; i++) {
            int x = L.gridX + (i % GRID_COLS) * L.step;
            int y = L.gridY + (i / GRID_COLS) * L.step;
            if (MenuRenderer.isHovered(mx, my, x, y, L.cell, L.cell)) return STORAGE_BASE + i;
        }
        int hbCount = creative ? creativeHotbarCount : Inventory.HOTBAR_SLOTS;
        for (int i = 0; i < hbCount; i++) {
            if (MenuRenderer.isHovered(mx, my, L.hbX + i * L.step, L.hbY, L.cell, L.cell)) {
                return HOTBAR_BASE + i;
            }
        }
        return 0;
    }
}
