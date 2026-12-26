package org.maintir.world;

/**
 * Рецепты крафта на столе (блок TABLE, ПКМ по столу). Все результаты —
 * блоки обычного реестра, никаких отдельных предметов не нужно:
 * результат кладётся в инвентарь как обычная стопка.
 * Рецепт — до двух ингредиентов (in2 == 0 — второй отсутствует).
 *
 * Примечание: ступеньки крафтятся вариантом STAIRS_..._N, при постановке
 * World.placeStairs всё равно пересчитывает направление «спины» по игроку.
 */
public final class Crafting {

    /** Один рецепт: выход (id, количество) и до двух ингредиентов (id, количество). */
    public static final class Recipe {
        public final byte out;
        public final int outCount;
        public final byte in1;
        public final int in1Count;
        public final byte in2;
        public final int in2Count;
        /** Ручной: делается без стола (кнопка в инвентаре выживания). */
        public final boolean manual;

        public Recipe(byte out, int outCount, byte in1, int in1Count) {
            this(out, outCount, in1, in1Count, (byte) 0, 0, false);
        }

        public Recipe(byte out, int outCount, byte in1, int in1Count, byte in2, int in2Count) {
            this(out, outCount, in1, in1Count, in2, in2Count, false);
        }

        public Recipe(byte out, int outCount, byte in1, int in1Count, byte in2, int in2Count, boolean manual) {
            this.out = out;
            this.outCount = outCount;
            this.in1 = in1;
            this.in1Count = in1Count;
            this.in2 = in2;
            this.in2Count = in2Count;
            this.manual = manual;
        }

        /** Ручной рецепт (без стола). */
        public static Recipe hand(byte out, int outCount, byte in1, int in1Count) {
            return new Recipe(out, outCount, in1, in1Count, (byte) 0, 0, true);
        }

        /** Есть ли в рецепторе второй ингредиент. */
        public boolean hasSecond() {
            return in2 > 0;
        }

        /** Есть ли у игрока все ингредиенты для изготовления. */
        public boolean available(Inventory inv) {
            if (inv.countOf(in1) < in1Count) return false;
            if (hasSecond() && inv.countOf(in2) < in2Count) return false;
            return true;
        }

        /** Списывает ингредиенты и кладёт выход в инвентарь. @return успех. */
        public boolean doCraft(Inventory inv) {
            if (!available(inv)) return false;
            inv.consumeCount(in1, in1Count);
            if (hasSecond()) inv.consumeCount(in2, in2Count);
            for (int i = 0; i < outCount; i++) inv.add(out);
            return true;
        }
    }

    // Два ручных рецепта: старт выживания без стола (иначе замкнутый круг)
    public static final Recipe PLANKS_FROM_WOOD = Recipe.hand(Blocks.PLANKS, 4, Blocks.WOOD, 1);
    public static final Recipe TABLE_FROM_PLANKS = Recipe.hand(Blocks.TABLE, 1, Blocks.PLANKS, 4);
    public static final Recipe STICKS = Recipe.hand(Blocks.STICK, 4, Blocks.PLANKS, 2);

    /** Все рецепты игры; порядок = порядок строк в меню стола. */
    public static final Recipe[] RECIPES = {
            PLANKS_FROM_WOOD,                                                   // бревно → 4 доски
            TABLE_FROM_PLANKS,                                                  // стол
            STICKS,                                                             // доски → палки
            new Recipe(Blocks.PICKAXE, 1, Blocks.COPPER_INGOT, 3, Blocks.STICK, 2), // кирка
            new Recipe(Blocks.SWORD, 1, Blocks.COPPER_INGOT, 2, Blocks.STICK, 1),   // меч
            new Recipe(Blocks.COPPER_BLOCK, 1, Blocks.COPPER_INGOT, 4),         // слитки → медный блок
            new Recipe(Blocks.FURNACE, 1, Blocks.STONE, 4),                     // печка из камня
            new Recipe(Blocks.DOOR_BOTTOM, 1, Blocks.PLANKS, 2),                // дверь
            new Recipe(Blocks.CHAIR, 1, Blocks.PLANKS, 3),                      // стул
            new Recipe(Blocks.STAIRS_PLANKS_N, 4, Blocks.PLANKS, 2),            // ступеньки (доски)
            new Recipe(Blocks.STAIRS_STONE_N, 4, Blocks.STONE, 2),              // ступеньки (камень)
            new Recipe(Blocks.PLANKS_SLAB, 2, Blocks.PLANKS, 1),                // полублок (доски)
            new Recipe(Blocks.STONE_SLAB, 2, Blocks.STONE, 1),                  // полублок (камень)
            new Recipe(Blocks.GLASS, 1, Blocks.SAND, 2),                        // стекло из песка
            new Recipe(Blocks.LAMPA, 1, Blocks.COPPER_INGOT, 1, Blocks.PLANKS, 1),  // лампа: слиток + доски
            new Recipe(Blocks.DYNAMITE, 2, Blocks.SAND, 3, Blocks.COPPER_INGOT, 1), // динамит: песок + слиток
    };

    /** Рецепты, доступные руками без стола (открывается кнопкой в инвентаре). */
    public static final Recipe[] HAND_RECIPES = { PLANKS_FROM_WOOD, TABLE_FROM_PLANKS, STICKS };

    /** Плавка в печке (ПКМ по печке): сырая медь → слиток. */
    public static final Recipe[] SMELT_RECIPES = {
            new Recipe(Blocks.COPPER_INGOT, 1, Blocks.RAW_COPPER, 1),
    };

    private Crafting() {}
}
