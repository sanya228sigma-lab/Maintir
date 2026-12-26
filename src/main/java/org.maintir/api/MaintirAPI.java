package org.maintir.api;

import org.maintir.world.Blocks;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Точка входа для модов и мост к старому хардкоду.
 *
 * Сейчас игра живёт на байтовых ID (0..28) и 15 слоях текстур.
 * Реестры дают модам нормальные имена {@code mymod:copper_ore} и стабильные
 * числовые ID, которые уже можно писать в чанки и сохранения.
 * Старые константы Blocks.* живут как «встроенные» ресурсы с id {@code maintir:*}.
 */
public final class MaintirAPI {

    private static final MaintirAPI INSTANCE = new MaintirAPI();

    public static MaintirAPI get() {
        return INSTANCE;
    }

    /** Реестр блоков. */
    public final Registry<BlockDef> blocks = new Registry<>("block");

    /** Реестр предметов (пока = блоки, отдельные предметы добавятся позже). */
    public final Registry<BlockDef> items = new Registry<>("item");

    /** Шина событий. */
    public final EventBus events = new EventBus();

    /** Биомы (id → числовой код в TerrainGenerator.BiomeType). */
    public final Registry<BiomeDef> biomes = new Registry<>("biome");

    /** Сущности/мобы. */
    public final Registry<EntityDef> entities = new Registry<>("entity");

    private final Map<Integer, BlockDef> byLegacyId = new LinkedHashMap<>();

    private MaintirAPI() {}

    // ------------------------------------------------------------------ регистрация

    /**
     * Зарегистрировать блок мода. Текстура кладётся в TextureArray на лету,
     * числовой ID выдаётся автоматически и не конфликтует со встроенными.
     *
     * @param id   например {@code mymod:copper_ore}
     * @param spec описание блока
     */
    public BlockDef registerBlock(ResourceLocation id, BlockSpec spec) {
        BlockDef def = new BlockDef(id, spec);
        BlockDef prev = blocks.registerIfAbsent(id, () -> def);
        return prev;
    }

    public BiomeDef registerBiome(ResourceLocation id, int biomeTypeOrdinal) {
        return biomes.registerIfAbsent(id, () -> new BiomeDef(id, biomeTypeOrdinal));
    }

    public EntityDef registerEntity(ResourceLocation id, EntitySpec spec) {
        return entities.registerIfAbsent(id, () -> new EntityDef(id, spec));
    }

    // ------------------------------------------------------------------ мост в старый код

    /** Встроенные блоки: числовой код → namespaced id. */
    public void registerLegacyBlocks() {
        blocksIfNeeded(1, "grass", Blocks.GRASS);
        blocksIfNeeded(2, "stone", Blocks.STONE);
        blocksIfNeeded(3, "sand", Blocks.SAND);
        blocksIfNeeded(4, "maze_mix", Blocks.MAZE_MIX);
        blocksIfNeeded(5, "log", Blocks.WOOD);
        blocksIfNeeded(6, "leaves", Blocks.LEAVES);
        blocksIfNeeded(7, "planks", Blocks.PLANKS);
        blocksIfNeeded(8, "iron_ore", Blocks.IRON_ORE);
        blocksIfNeeded(9, "lamp", Blocks.LAMPA);
        blocksIfNeeded(10, "dirt", Blocks.DIRT);
        blocksIfNeeded(11, "stairs_planks_n", Blocks.STAIRS_PLANKS_N);
        blocksIfNeeded(12, "stairs_planks_s", Blocks.STAIRS_PLANKS_S);
        blocksIfNeeded(13, "stairs_planks_w", Blocks.STAIRS_PLANKS_W);
        blocksIfNeeded(14, "stairs_planks_e", Blocks.STAIRS_PLANKS_E);
        blocksIfNeeded(15, "stairs_stone_n", Blocks.STAIRS_STONE_N);
        blocksIfNeeded(16, "stairs_stone_s", Blocks.STAIRS_STONE_S);
        blocksIfNeeded(17, "stairs_stone_w", Blocks.STAIRS_STONE_W);
        blocksIfNeeded(18, "stairs_stone_e", Blocks.STAIRS_STONE_E);
        blocksIfNeeded(19, "door_bottom", Blocks.DOOR_BOTTOM);
        blocksIfNeeded(20, "door_top", Blocks.DOOR_TOP);
        blocksIfNeeded(21, "planks_slab", Blocks.PLANKS_SLAB);
        blocksIfNeeded(22, "stone_slab", Blocks.STONE_SLAB);
        blocksIfNeeded(23, "dirt_slab", Blocks.DIRT_SLAB);
        blocksIfNeeded(24, "grass_slab", Blocks.GRASS_SLAB);
        blocksIfNeeded(25, "table", Blocks.TABLE);
        blocksIfNeeded(26, "chair", Blocks.CHAIR);
        blocksIfNeeded(27, "glass", Blocks.GLASS);
        blocksIfNeeded(28, "flower", Blocks.FLOWER);
        blocksIfNeeded(29, "dry_bush", Blocks.DRY_BUSH);
    }

    private void blocksIfNeeded(int legacyId, String name, byte code) {
        ResourceLocation id = ResourceLocation.mine(name);
        BlockDef def = blocks.get(id).orElse(null);
        if (def == null) {
            BlockSpec spec = new BlockSpec();
            spec.legacyId = code;
            def = blocks.registerIfAbsent(id, () -> new BlockDef(id, spec));
        }
        byLegacyId.put(legacyId, def);
    }

    /** Namespaced id блока по старому числовому ID. */
    public ResourceLocation idOfLegacy(int legacyId) {
        BlockDef def = byLegacyId.get(legacyId);
        return def == null ? null : def.id();
    }

    /** Числовой код блока (для чанков/сохранений) по namespaced id. */
    public byte legacyId(ResourceLocation id) {
        return blocks.get(id).map(b -> b.spec().legacyId).orElse((byte) 0);
    }

    /** Заморозить все реестры: конец загрузки модов. */
    public void freeze() {
        blocks.freeze();
        items.freeze();
        biomes.freeze();
        entities.freeze();
        events.post(new Events.RegistriesChangedEvent());
    }

    // ------------------------------------------------------------------ описания

    /** Как выглядит блок (данные — вместо правки исходников). */
    public static final class BlockSpec {
        public String texture = "stone";      // имя текстуры без .png
        public String model = "cube";         // cube | cross | slab | none
        public boolean solid = true;
        public boolean opaque = true;
        public int lightLevel = 0;           // 0..15
        public float hardness = 1.0f;
        public boolean flammable = false;
        public byte legacyId;                 // для встроенных блоков
    }

    /** Зарегистрированный блок. */
    public record BlockDef(ResourceLocation id, BlockSpec spec) {
        @Override public String toString() { return "BlockDef[" + id + "]"; }
    }

    /** Описание биома. */
    public record BiomeDef(ResourceLocation id, int typeOrdinal) {}

    /** Описание моба. */
    public static final class EntitySpec {
        public String model = "pig";
        public float health = 10f;
        public boolean hostile = false;
        public int spawnWeight = 1;
    }

    /** Зарегистрированный моб. */
    public record EntityDef(ResourceLocation id, EntitySpec spec) {}
}