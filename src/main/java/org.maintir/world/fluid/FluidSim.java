package org.maintir.world.fluid;

import org.maintir.world.Blocks;
import org.maintir.world.Chunk;
import org.maintir.world.World;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Физика воды. Клеточный автомат с ЗАКОНОМ СОХРАНЕНИЯ МАССЫ.
 *
 * Главное отличие от Minecraft: воды нельзя «накликать» бесконечно.
 * Ведро = 24 единицы = ровно 3 полные ячейки. Дальше вода только перетекает,
 * но не размножается.
 *
 * Правила одного шага:
 *  1. Вниз — всегда в приоритете. Падающая вода не растекается в стороны,
 *     пока не встретит дно/другую воду. Это убивает «веер» на каждой ступеньке.
 *  2. Если вниз некуда — вода выравнивается с соседями по уровню:
 *     отдаёт половину разницы, поэтому уровни сходятся и не дёргаются вечно.
 *  3. Тонкая плёнка (уровень 1) по ровному полу не ползёт — иначе лужа
 *     расползалась бы бесконечно. Но с края она всё равно падает вниз.
 *
 * Анти-исчезание: если поставить блок в ячейку с водой — вода НЕ удаляется,
 * а выдавливается в соседние ячейки (см. displace).
 *
 * Симуляция вызывается из главного потока (World.tickFluids), поэтому
 * блоки и вода читаются без блокировок. Обрабатываются только «активные»
 * ячейки: спокойный океан не стоит ни одного такта.
 */
public final class FluidSim {

    private final World world;
    private final FluidStore store;

    /** Активные ячейки (упакованные координаты). */
    private final ArrayDeque<Long> active = new ArrayDeque<>();
    private final Set<Long> queued = new HashSet<>();

    /** Сколько ячеек обрабатывать за один тик (ограничение FPS). */
    private int budgetPerTick = 2000;

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    public FluidSim(World world, FluidStore store) {
        this.world = world;
        this.store = store;
    }

    /**
     * Тик симуляции. Вызывать каждый кадр из главного потока.
     * Обрабатывается только «активная» вода, поэтому простаивающая вода стоит 0.
     */
    public void tick() {
        int n = Math.min(budgetPerTick, active.size());
        for (int i = 0; i < n; i++) {
            Long boxed = active.poll();
            if (boxed == null) break;
            long key = boxed;
            queued.remove(key);
            step(keyX(key), keyY(key), keyZ(key));
        }
    }

    // ------------------------------------------------------------------ правила

    /**
     * Один шаг автомата для ячейки.
     *
     * Порядок:
     *  1. стечь вниз (вся вода, если есть место)
     *  2. если уперлась — выровняться с соседями
     *  3. уровень 1 по ровной поверхности остаётся на месте
     */
    private void step(int x, int y, int z) {
        int level = store.get(x, y, z);
        if (level <= 0) return;

        // --- 1. Вниз. Падающая вода не растекается ---
        if (y > 0 && canFlowInto(x, y - 1, z)) {
            int below = store.get(x, y - 1, z);
            int room = FluidStore.MAX_LEVEL - below;
            if (room > 0) {
                int moved = Math.min(level, room);
                store.set(x, y - 1, z, below + moved);
                store.set(x, y, z, level - moved);
                wakeChanged(x, y - 1, z);
                if (level - moved > 0) wake(x, y, z);
                return;
            }
        }

        // --- 2. Выравнивание по горизонтали ---
        // Отдаём половину разницы: после перелива уровни отличаются максимум на 1,
        // поэтому вода не «качается» туда-сюда бесконечно.
        int remaining = level;
        int offset = Math.floorMod((x * 73856093) ^ (z * 19349663) ^ (y * 83492791), 4);
        for (int i = 0; i < 4 && remaining >= 2; i++) {
            int[] d = DIRS[(i + offset) & 3];
            int nx = x + d[0], nz = z + d[1];
            if (!canFlowInto(nx, y, nz)) continue;

            int nLevel = store.get(nx, y, nz);
            int diff = remaining - nLevel;
            if (diff < 2) continue;             // уровень 1 не растекается по полу

            int give = diff / 2;
            int room = FluidStore.MAX_LEVEL - nLevel;
            if (give > room) give = room;
            if (give > remaining) give = remaining;
            if (give <= 0) continue;

            store.set(nx, y, nz, nLevel + give);
            remaining -= give;
            wakeChanged(nx, y, nz);
        }

        if (remaining != level) {
            store.set(x, y, z, remaining);
            wakeChanged(x, y, z);
        }
    }

    /** Может ли вода войти в ячейку: там воздух, чанк загружен, границы мира не пробиты. */
    private boolean canFlowInto(int x, int y, int z) {
        if (y < 0 || y >= Chunk.SIZE_Y) return false;
        if (!world.isChunkLoaded(x, z)) return false;   // не выливаемся в незагруженный мир
        return world.getBlockAt(x, y, z) == Blocks.AIR;
    }

    // ------------------------------------------------------------------ API для игры

    /** Разбудить ячейку (вода в ней может двинуться). */
    public void wake(int x, int y, int z) {
        if (y < 0 || y >= Chunk.SIZE_Y) return;
        long k = posKey(x, y, z);
        if (queued.add(k)) active.addLast(k);
    }

    /** Разбудить ячейку и всех её соседей: изменение уровня влияет на всю округу. */
    private void wakeChanged(int x, int y, int z) {
        wake(x, y, z);
        wake(x, y + 1, z);
        wake(x, y - 1, z);
        wake(x + 1, y, z);
        wake(x - 1, y, z);
        wake(x, y, z + 1);
        wake(x, y, z - 1);
    }

    /**
     * Поставить воду игроком (ведро). Конечная порция — источник не бесконечный.
     * Ведро заполняет целевую ячейку и разливается в соседние, пока не кончатся 24 единицы.
     *
     * @return сколько единиц воды поставлено
     */
    public int placeBucket(int x, int y, int z) {
        if (!canFlowInto(x, y, z)) return 0;

        int remaining = FluidStore.BUCKET_UNITS;
        remaining = pour(x, y, z, remaining);

        // Сначала по горизонтали, потом вниз/вверх — так ведро красиво
        // заполняет площадку, а не пытается всё сразу уронить в одну ячейку.
        for (int[] d : DIRS) {
            if (remaining <= 0) break;
            remaining = pour(x + d[0], y, z + d[1], remaining);
        }
        if (remaining > 0) remaining = pour(x, y - 1, z, remaining);
        if (remaining > 0) remaining = pour(x, y + 1, z, remaining);

        return FluidStore.BUCKET_UNITS - remaining;
    }

    /** Долить до amount единиц в ячейку. Возвращает остаток, который не влез. */
    private int pour(int x, int y, int z, int amount) {
        if (amount <= 0) return 0;
        if (!canFlowInto(x, y, z)) return amount;

        int cur = store.get(x, y, z);
        int room = FluidStore.MAX_LEVEL - cur;
        int add = Math.min(amount, room);
        if (add <= 0) return amount;

        store.set(x, y, z, cur + add);
        wakeChanged(x, y, z);
        return amount - add;
    }

    /**
     * Блок поставлен поверх воды: вода не исчезает, а выдавливается вбок.
     * Это то, чего нет в майне (там вода просто пропадает).
     */
    public void displace(int bx, int by, int bz) {
        int level = store.get(bx, by, bz);
        if (level <= 0) return;
        store.set(bx, by, bz, 0);

        int remaining = level;
        for (int[] d : DIRS) {
            if (remaining <= 0) break;
            remaining = pour(bx + d[0], by, bz + d[1], remaining);
        }
        if (remaining > 0) remaining = pour(bx, by - 1, bz, remaining);
        if (remaining > 0) remaining = pour(bx, by + 1, bz, remaining);

        // Если вода была замурована со всех сторон — она действительно исчезает:
        // физически её некуда выдавить. Это единственная допустимая потеря массы.
        wakeChanged(bx, by, bz);
    }

    /** Блок сломан — вода вокруг (и сверху) просыпается и начинает течь. */
    public void onBlockRemoved(int x, int y, int z) {
        wakeChanged(x, y, z);
    }

    public FluidStore store() {
        return store;
    }

    /** Сколько ячеек ещё ждёт обработки (0 — вода полностью успокоилась). */
    public int activeCount() {
        return active.size();
    }

    public void setBudget(int n) {
        budgetPerTick = Math.max(100, Math.min(20000, n));
    }

    /** Совместимость со старым API: симуляция тикает из главного цикла. */
    public void start() {
    }

    public void stop() {
    }

    // ------------------------------------------------------------------ упаковка координат

    private static long posKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private static int keyX(long k) {
        int v = (int) ((k >> 38) & 0x3FFFFFF);
        return (v & 0x2000000) != 0 ? v | 0xFC000000 : v;
    }

    private static int keyZ(long k) {
        int v = (int) ((k >> 12) & 0x3FFFFFF);
        return (v & 0x2000000) != 0 ? v | 0xFC000000 : v;
    }

    private static int keyY(long k) {
        return (int) (k & 0xFFF);
    }
}
