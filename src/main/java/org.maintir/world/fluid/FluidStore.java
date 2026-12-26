package org.maintir.world.fluid;

import org.maintir.world.Chunk;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Хранилище воды. Уровень воды лежит ОТДЕЛЬНО от блоков: блок «вода» не занимает
 * ячейку, вода — это слой поверх рельефа (как в симуляторах, а не как блок).
 *
 * Ячейка: 0 = сухо, 1..{@link #MAX_LEVEL} = количество воды.
 * Уровень 8 = полная ячейка (источник). Меньше — тонкий слой.
 *
 * Почему не в byte[] блоков: чтобы не трогать формат чанков и старые миры.
 * Вода лежит в отдельной карте и просто не рисуется, где её нет.
 *
 * Все методы рассчитаны на главный поток игры (симуляция и рендер).
 * Карта чанков конкурентная — генерация чанков в фоне тоже может наливать воду.
 */
public final class FluidStore {

    /** Максимум воды в ячейке (полный блок). */
    public static final int MAX_LEVEL = 8;

    /** Сколько воды даёт ведро при установке. Ровно столько, чтобы заполнить 3 ячейки. */
    public static final int BUCKET_UNITS = 24;

    /** Ключ чанка → уровни (null если воды в чанке нет). */
    private final Map<Long, byte[]> chunks = new ConcurrentHashMap<>();

    /** Чанки, где вода менялась — рендер перестраивает только их меши. */
    private final Set<Long> dirty = ConcurrentHashMap.newKeySet();

    // ------------------------------------------------------------------ ключи

    public static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public static int chunkX(long key) {
        return (int) (key >> 32);
    }

    public static int chunkZ(long key) {
        return (int) key;
    }

    private static int index(int wx, int wy, int wz) {
        int lx = Math.floorMod(wx, Chunk.SIZE_X);
        int lz = Math.floorMod(wz, Chunk.SIZE_Z);
        return (lx * Chunk.SIZE_Y + wy) * Chunk.SIZE_Z + lz;
    }

    // ------------------------------------------------------------------ доступ

    public int get(int wx, int wy, int wz) {
        if (wy < 0 || wy >= Chunk.SIZE_Y) return 0;
        long k = chunkKey(Math.floorDiv(wx, Chunk.SIZE_X), Math.floorDiv(wz, Chunk.SIZE_Z));
        byte[] a = chunks.get(k);
        if (a == null) return 0;
        return a[index(wx, wy, wz)] & 0xFF;
    }

    /**
     * Ставит уровень воды. Если уровень не изменился — ничего не делает
     * (важно: иначе симуляция каждый тик помечала бы чанк «грязным»).
     */
    public void set(int wx, int wy, int wz, int level) {
        if (wy < 0 || wy >= Chunk.SIZE_Y) return;
        int v = Math.max(0, Math.min(MAX_LEVEL, level));
        int cx = Math.floorDiv(wx, Chunk.SIZE_X);
        int cz = Math.floorDiv(wz, Chunk.SIZE_Z);
        long k = chunkKey(cx, cz);

        byte[] a = chunks.get(k);
        if (a == null) {
            if (v == 0) return;                 // сухую ячейку не создаём
            a = chunks.computeIfAbsent(k, x -> new byte[Chunk.SIZE_X * Chunk.SIZE_Y * Chunk.SIZE_Z]);
        }
        int i = index(wx, wy, wz);
        if ((a[i] & 0xFF) == v) return;
        a[i] = (byte) v;
        dirty.add(k);
    }

    public int add(int wx, int wy, int wz, int delta) {
        int cur = get(wx, wy, wz);
        int next = Math.max(0, Math.min(MAX_LEVEL, cur + delta));
        set(wx, wy, wz, next);
        return next;
    }

    /** Сколько ещё влезет в ячейку (0..MAX_LEVEL). */
    public int room(int wx, int wy, int wz) {
        return MAX_LEVEL - get(wx, wy, wz);
    }

    // ------------------------------------------------------------------ формы воды

    /**
     * Высота поверхности внутри блока: 0 — сухо, 1 — полный блок.
     * Уровень 1 — тонкая плёнка ~1/8 блока, уровень 8 — ровно блок.
     */
    public static float levelFraction(int level) {
        if (level <= 0) return 0f;
        return 0.125f + 0.875f * Math.min(level, MAX_LEVEL) / (float) MAX_LEVEL;
    }

    /** Мировая высота поверхности воды в ячейке (или y, если воды нет). */
    public float surfaceY(int wx, int wy, int wz) {
        int level = get(wx, wy, wz);
        return level <= 0 ? wy : wy + levelFraction(level);
    }

    /** Есть ли вода в точке с дробными координатами (с учётом высоты поверхности). */
    public boolean isWaterAt(double wx, double wy, double wz) {
        int x = (int) Math.floor(wx);
        int y = (int) Math.floor(wy);
        int z = (int) Math.floor(wz);
        int level = get(x, y, z);
        if (level <= 0) return false;
        return wy < y + levelFraction(level);
    }

    // ------------------------------------------------------------------ операции

    /** Поставить ведро в одну ячейку: возвращает, сколько воды реально принято. */
    public int placeBucket(int wx, int wy, int wz) {
        int cur = get(wx, wy, wz);
        int space = MAX_LEVEL - cur;
        int put = Math.min(space, BUCKET_UNITS);
        set(wx, wy, wz, cur + put);
        return put;
    }

    /** Есть ли вода в радиусе (для физики игрока и рендера). */
    public boolean hasWaterNear(int wx, int wy, int wz, int radius) {
        int r2 = radius * radius;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx * dx + dy * dy + dz * dz > r2) continue;
                    if (get(wx + dx, wy + dy, wz + dz) > 0) return true;
                }
            }
        }
        return false;
    }

    /** Убрать всю воду из чанка (при выгрузке/смене мира). */
    public void dropChunk(int cx, int cz) {
        long k = chunkKey(cx, cz);
        chunks.remove(k);
        dirty.remove(k);
    }

    public void clear() {
        chunks.clear();
        dirty.clear();
    }

    /** Есть ли вода в этом чанке (для быстрой проверки рендера). */
    public boolean chunkHasWater(int cx, int cz) {
        return chunks.containsKey(chunkKey(cx, cz));
    }

    /** Прямой доступ к массиву чанка для рендера (null = воды нет). */
    public byte[] chunkLevels(int cx, int cz) {
        return chunks.get(chunkKey(cx, cz));
    }

    /** Все чанки, в которых есть вода (ключи — {@link #chunkKey}). */
    public Set<Long> chunkKeys() {
        return chunks.keySet();
    }

    /** Копия всех уровней воды — для сохранения мира. */
    public Map<Long, byte[]> snapshot() {
        Map<Long, byte[]> out = new java.util.HashMap<>(chunks.size() * 2);
        for (Map.Entry<Long, byte[]> e : chunks.entrySet()) {
            out.put(e.getKey(), e.getValue().clone());
        }
        return out;
    }

    // ------------------------------------------------------------------ dirty-очередь

    /** Забрать и очистить список изменённых чанков (для перестройки меша воды). */
    public List<long[]> takeDirty(int maxChunks) {
        List<long[]> out = new ArrayList<>(Math.min(maxChunks, dirty.size()));
        Iterator<Long> it = dirty.iterator();
        while (it.hasNext() && out.size() < maxChunks) {
            long packed = it.next();
            it.remove();
            out.add(new long[]{chunkX(packed), chunkZ(packed)});
        }
        return out;
    }
}
