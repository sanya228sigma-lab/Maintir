package org.maintir.api;

import java.util.function.Consumer;

/**
 * События ядра — контракт между игрой и модами.
 * Мод подписывается на событие и решает сам: отменить, изменить значение или просто отреагировать.
 *
 * Пример:
 * <pre>
 *   bus.subscribe(BlockBreakEvent.class, e -&gt; {
 *       if (e.blockId().getPath().equals("stone")) e.setDropCount(0);
 *   });
 * </pre>
 */
public final class Events {

    private Events() {}

    // ------------------------------------------------------------------ блоки

    /** Игрок сломал блок. Отмена = блок остаётся. */
    public static final class BlockBreakEvent implements EventBus.Cancellable {
        private final Object player;
        private final ResourceLocation blockId;
        private final int x, y, z;
        private boolean cancelled;
        private int dropCount = -1; // -1 = как обычно

        public BlockBreakEvent(Object player, ResourceLocation blockId, int x, int y, int z) {
            this.player = player;
            this.blockId = blockId;
            this.x = x; this.y = y; this.z = z;
        }

        public Object player() { return player; }
        public ResourceLocation blockId() { return blockId; }
        public int x() { return x; }
        public int y() { return y; }
        public int z() { return z; }

        /** Сколько предметов выпадет; -1 — стандартное поведение. */
        public int dropCount() { return dropCount; }

        public void setDropCount(int n) { this.dropCount = Math.max(-1, n); }

        @Override public boolean isCancelled() { return cancelled; }
        @Override public void setCancelled(boolean c) { this.cancelled = c; }
    }

    /** Игрок поставил блок. Отмена = блок не ставится. */
    public static final class BlockPlaceEvent implements EventBus.Cancellable {
        private final Object player;
        private final ResourceLocation blockId;
        private final int x, y, z;
        private boolean cancelled;

        public BlockPlaceEvent(Object player, ResourceLocation blockId, int x, int y, int z) {
            this.player = player;
            this.blockId = blockId;
            this.x = x; this.y = y; this.z = z;
        }

        public Object player() { return player; }
        public ResourceLocation blockId() { return blockId; }
        public int x() { return x; }
        public int y() { return y; }
        public int z() { return z; }

        @Override public boolean isCancelled() { return cancelled; }
        @Override public void setCancelled(boolean c) { this.cancelled = c; }
    }

    /** Клик по блоку (ПКМ/ЛКМ) — сюда моды вешают «открыл сундук», «телепорт» и т.п. */
    public static final class PlayerInteractEvent implements EventBus.Cancellable {
        public enum Action { LEFT_CLICK, RIGHT_CLICK, HELD }

        private final Object player;
        private final ResourceLocation blockId;
        private final int x, y, z;
        private final Action action;
        private boolean cancelled;

        public PlayerInteractEvent(Object player, ResourceLocation blockId,
                                   int x, int y, int z, Action action) {
            this.player = player;
            this.blockId = blockId;
            this.x = x; this.y = y; this.z = z;
            this.action = action;
        }

        public Object player() { return player; }
        public ResourceLocation blockId() { return blockId; }
        public int x() { return x; }
        public int y() { return y; }
        public int z() { return z; }
        public Action action() { return action; }

        @Override public boolean isCancelled() { return cancelled; }
        @Override public void setCancelled(boolean c) { this.cancelled = c; }
    }

    // ------------------------------------------------------------------ мир

    /** Чанк сгенерирован: моды могут подмешать руды, растения, структуры. */
    public static final class WorldGenEvent {
        private final int chunkX, chunkZ;
        private final Consumer<int[]> voxelEditor; // ставит блок: {x,y,z,id}

        public WorldGenEvent(int chunkX, int chunkZ, Consumer<int[]> voxelEditor) {
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.voxelEditor = voxelEditor;
        }

        public int chunkX() { return chunkX; }
        public int chunkZ() { return chunkZ; }

        /** Поставить блок в чанк (локальные координаты). */
        public void setBlock(int x, int y, int z, int numericId) {
            voxelEditor.accept(new int[]{x, y, z, numericId});
        }
    }

    /** Чанк загружен в память. */
    public static final class ChunkLoadEvent {
        private final int chunkX, chunkZ;

        public ChunkLoadEvent(int chunkX, int chunkZ) {
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
        }

        public int chunkX() { return chunkX; }
        public int chunkZ() { return chunkZ; }
    }

    /** Тик игры: dt в секундах (уже ограничен 0.05). */
    public static final class TickEvent {
        private final float dt;
        private int counter;

        public TickEvent(float dt) {
            this.dt = dt;
        }

        public float dt() { return dt; }
        public long tickCount() { return counter; }

        public void tick() { counter++; }
    }

    /** Мир сохраняется — удобно для модов с собственными данными. */
    public static final class SaveEvent {
        private final Object world;
        private boolean cancelled;

        public SaveEvent(Object world) {
            this.world = world;
        }

        public Object world() { return world; }

        /** Отмена — мод сам хочет записать файл (осторожно: мир не сохранится). */
        public boolean isCancelled() { return cancelled; }
        public void setCancelled(boolean c) { this.cancelled = c; }
    }

    // ------------------------------------------------------------------ моды

    /** Изменения в реестрах (после загрузки модов). */
    public static final class RegistriesChangedEvent {
        @Override public String toString() { return "RegistriesChangedEvent"; }
    }
}