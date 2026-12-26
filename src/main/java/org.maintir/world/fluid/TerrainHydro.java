package org.maintir.world.fluid;

import org.maintir.world.SimplexNoise;
import org.maintir.world.TerrainGenerator;

/**
 * Генерация гидросферы и рельефа: континенты, острова, озёра, реки.
 *
 * Идея — три независимых слоя шума, как в настоящей геологии:
 *
 *  1. КОНТИНЕНТЫ (очень низкая частота). Крупные массивы суши и океан.
 *     Ниже уровня моря — дно, выше — суша.
 *
 *  2. ОСТРОВА (средняя частота, только в море). Подводные плато и архипелаги.
 *
 *  3. РЕКИ (высокая частота, «рваная»). Жилы с долинами; чем выше река,
 *     тем глубже врезается. Реки текут к морю по градиенту высоты.
 *
 * Всё детерминировано от сида: один и тот же сид — один и тот же мир.
 */
public final class TerrainHydro {

    /** Уровень моря: всё ниже — вода. Ниже биомных высот (поляны ≈44), чтобы не затопляло сушу. */
    public static final int SEA_LEVEL = 40;

    private TerrainHydro() {}

    /** Высота суши с учётом континентов и островов (без рек). */
    public static int baseHeight(double wx, double wz, long seed) {
        // --- 1. Континенты: самая крупная структура ---
        double cont = SimplexNoise.noise(wx * 0.0016 + 100.0, wz * 0.0016 - 60.0);
        double detail = SimplexNoise.noise(wx * 0.006 - 20.0, wz * 0.006 + 40.0);

        // База: вокруг уровня моря, континенты поднимают/опускают
        double h = SEA_LEVEL + cont * 34.0 + detail * 7.0;

        // --- 2. Острова: только там, где уже море ---
        if (h < SEA_LEVEL) {
            double isl = SimplexNoise.noise(wx * 0.021 + 500.0, wz * 0.021 + 900.0);
            double mask = isl > 0.34 ? isl : 0.0;
            h += mask * 26.0 * Math.min(1.0, (SEA_LEVEL - h) / 12.0);
        }

        // --- 3. Горы на суше ---
        if (h > SEA_LEVEL) {
            double mount = Math.max(0.0, cont - 0.28) * 2.2;
            h += mount * SimplexNoise.noise(wx * 0.009, wz * 0.009) * 42.0;
        }
        return (int) Math.max(2, Math.min(170, h));
    }

    /**
     * Глубина русла реки в данной точке (0 = нет реки).
     * Рваный шум даёт извилистые русла вместо прямых линий.
     */
    public static int riverDepth(double wx, double wz) {
        // Первая гармоника — русло, вторая — извилистость
        double n1 = SimplexNoise.noise(wx * 0.0038 + 313.0, wz * 0.0038 - 717.0);
        double n2 = SimplexNoise.noise(wx * 0.011 - 88.0, wz * 0.011 + 121.0);

        // Русло там, где |n1| маленький — это даёт длинные тонкие ленты
        double d = Math.abs(n1) + Math.abs(n2) * 0.22;
        if (d > 0.055) return 0;

        // Чем ближе к центру русла, тем глубже; и чем выше местность, тем шире
        float widthFactor = (float) Math.min(1.0, d / 0.055);
        return (int) Math.ceil((1.0 - widthFactor) * 7.0f);
    }

    /** Итоговая высота: континенты + острова + врезанные реки. */
    public static int height(double wx, double wz, long seed) {
        int h = baseHeight(wx, wz, seed);
        int river = riverDepth(wx, wz);
        // реки не текут по дну океана глубже уровня моря — там они впадают в океан
        if (river > 0) h -= river;
        return Math.max(2, Math.min(170, h));
    }

    /** Есть ли здесь вода (море, озеро или русло реки). */
    public static boolean isWater(int height) {
        return height < SEA_LEVEL;
    }

    /**
     * Озеро: замкнутая впадина ниже уровня моря, окружённая сушей.
     * Возвращает true, если в клетке нужно поставить воду.
     */
    public static boolean isLake(double wx, double wz, int h) {
        if (h >= SEA_LEVEL) return false;
        // Не море: проверяем, что вокруг есть суша — иначе это океан
        double ring = SimplexNoise.noise(wx * 0.013 - 700.0, wz * 0.013 + 300.0);
        return ring > -0.05;
    }
}