package org.maintir.world;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.maintir.engine.Frustum;

import static org.lwjgl.opengl.GL11.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

public class World {

    /** Доступ к карте чанков для фонового расчёта света. */
    public interface ChunkMapView {
        Chunk get(int cx, int cz);
    }

    /** Ключ чанка без аллокации объекта (упаковка координат в long). */
    private static long key(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    private int renderDistance = 8;
    public static final float DAY_LENGTH_SEC = 600f;
    private float timeOfDay = 0.06f;
    private float dayCycleSpeed = 1.0f;

    // Сколько чанков одновременно считается в фоне.
    // Больше -> мир грузится быстрее, но выше просадка FPS. 3-4 держит FPS >= 30-60.
    private static final int GEN_THREADS = 2;
    private static final int MAX_IN_FLIGHT = 6;
    // Сколько чанков за один кадр заливается в видеопамять (иначе все разом -> фриз)
    private static final int MAX_GPU_UPLOADS_PER_FRAME = 6;

    // Запас отсечения: чанки, чей AABB ближе этого расстояния к границе пирамиды,
    // тоже рисуются. Камера не «съедает» мир при лёгком повороте.
    private static final int CULL_MARGIN = 4;

    private final Map<Long, Chunk> chunks = new ConcurrentHashMap<>();
    private final Set<Long> loadingChunks = ConcurrentHashMap.newKeySet();
    // Переиспользуемые объекты кадрового отсечения (без аллокаций каждый кадр)
    private final Frustum frustum = new Frustum();
    private final List<Chunk> visible = new ArrayList<>();
    private final ExecutorService generatorPool = Executors.newFixedThreadPool(GEN_THREADS, r -> {
        Thread t = new Thread(r, "chunk-gen");
        t.setDaemon(true);
        return t;
    });
    // Номер поколения мира: смена сида/биома отменяет устаревшие задачи
    private final AtomicLong epoch = new AtomicLong();

    // Фоновый пересчёт света после правок блоков (отдельный пул — не блокирует генерацию чанков)
    private final ExecutorService editPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "edit-relight");
        t.setDaemon(true);
        return t;
    });
    private final Set<ChunkPos> relightPending = ConcurrentHashMap.newKeySet();
    private final Set<ChunkPos> relightDirty = ConcurrentHashMap.newKeySet();

    // Периодический remesh под текущее солнце (тени следуют за солнцем)
    private final Set<ChunkPos> sunRemeshPending = ConcurrentHashMap.newKeySet();
    private int sunTick = 0;

    // Свиньи
    private final List<Pig> pigs = new ArrayList<>();
    private int desiredPigCount = 8;

    // Волки: агрессивные мобы, сами спавнятся/деспавнятся вокруг игрока
    private final List<Wolf> wolves = new ArrayList<>();
    private int desiredWolves = 4;

    // Изменения игрока поверх сгенерированного рельефа (для сохранений)
    private final Map<ChunkPos, Map<Integer, Byte>> overrides = new ConcurrentHashMap<>();

    // Состояние дверей (ключ — нижняя ячейка; двери анимируются и рендерятся динамически)
    private final Map<Long, Door> doors = new ConcurrentHashMap<>();

    /**
     * Накопленный урон блоков при добыче (World.blockDamage).
     * Ключ — координаты ячейки. Урон НЕ стирается, если игрок отпустил ЛКМ:
     * прочность блока сохраняется до полного сломания или замены блока.
     */
    private final Map<Long, Float> blockDamage = new ConcurrentHashMap<>();

    private long currentSeed = 12345L;

    // Пасхалка: мир, созданный с сидом 666.
    private boolean cursed = false;

    public boolean isCursed() {
        return cursed;
    }
    private TerrainGenerator.BiomeType currentBiome = TerrainGenerator.BiomeType.ALL;

    /** Создаёт чанк с применением сохранённых изменений (меш считать после). */
    private Chunk createChunk(ChunkPos pos) {
        Chunk chunk = new Chunk(pos, currentSeed, currentBiome);
        chunk.applyOverrides(overrides.get(pos));
        fillGeneratedWater(chunk);
        return chunk;
    }

    public ChunkMapView chunkMapView() {
        return (cx, cz) -> chunks.get(key(cx, cz));
    }

    // ---------- Цикл дня и ночи ----------

    public void advanceTime(float dt) {
        CursedWorld.Kind k = kind();
        Float fixed = CursedWorld.fixedTimeOfDay(k);
        if (fixed != null) { timeOfDay = fixed; return; }   // вечная ночь
        timeOfDay = (timeOfDay + dt * dayCycleSpeed / DAY_LENGTH_SEC) % 1f;
    }

    public void setDayCycleSpeed(float speed) {
        this.dayCycleSpeed = Math.max(0.1f, Math.min(10.0f, speed));
    }

    /** Вид аномалии мира по его сиду. */
    public CursedWorld.Kind kind() {
        return CursedWorld.kindOf(currentSeed);
    }

    public float getTimeOfDay() {
        return timeOfDay;
    }

    public void setTimeOfDay(float t) {
        timeOfDay = ((t % 1f) + 1f) % 1f;
    }

    /** Направление на солнце: t=0 рассвет (восток), 0.25 полдень, 0.75 полночь. */
    public Vector3f getSunDir() {
        double th = timeOfDay * Math.PI * 2.0;
        Vector3f d = new Vector3f((float) Math.cos(th), (float) Math.sin(th), 0.22f);
        return d.normalize();
    }

    /** Уровень солнечного света 0..1 (ночью лунные ~0.12). */
    public float getSunLevel() {
        float elev = (float) Math.sin(timeOfDay * Math.PI * 2.0);
        float f = Math.max(0f, Math.min(1f, (elev + 0.10f) / 0.30f));
        f = f * f * (3 - 2 * f); // smoothstep
        return 0.12f + 0.88f * f;
    }

    /** Цвет неба/тумана с закатным оттенком. */
    public Vector3f getSkyColor() {
        double th = timeOfDay * Math.PI * 2.0;
        float elev = (float) Math.sin(th);
        float dayF = Math.max(0f, Math.min(1f, (elev + 0.10f) / 0.30f));
        dayF = dayF * dayF * (3 - 2 * dayF);

        float r = 0.02f + (0.50f - 0.02f) * dayF;
        float g = 0.03f + (0.80f - 0.03f) * dayF;
        float b = 0.09f + (1.00f - 0.09f) * dayF;

        // Закат/рассвет: тёплый оттенок у горизонта
        float dusk = Math.max(0f, 1f - Math.abs(elev) / 0.16f);
        r += (0.85f - r) * dusk * 0.55f;
        g += (0.38f - g) * dusk * 0.55f;
        b += (0.20f - b) * dusk * 0.35f;
        return new Vector3f(r, g, b);
    }

    public void clearOverrides() {
        overrides.clear();
    }

    /** Подменяет все изменения блоков данными из сохранения. */
    public void importOverrides(Map<ChunkPos, Map<Integer, Byte>> data) {
        overrides.clear();
        if (data != null) overrides.putAll(data);
    }

    public Map<ChunkPos, Map<Integer, Byte>> exportOverrides() {
        return overrides;
    }

    /** Запоминает изменение блока игроком. */
    private void recordOverride(int wx, int wy, int wz, byte id) {
        int cx = Math.floorDiv(wx, Chunk.SIZE_X);
        int cz = Math.floorDiv(wz, Chunk.SIZE_Z);
        int lx = Math.floorMod(wx, Chunk.SIZE_X);
        int lz = Math.floorMod(wz, Chunk.SIZE_Z);
        overrides.computeIfAbsent(new ChunkPos(cx, cz), k -> new java.util.HashMap<>())
                .put(Chunk.packIndex(lx, wy, lz), id);
    }

    public int getRenderDistance() {
        return renderDistance;
    }

    public long getSeed() {
        return currentSeed;
    }

    public TerrainGenerator.BiomeType getBiome() {
        return currentBiome;
    }

    public int getDesiredPigs() {
        return desiredPigCount;
    }

    public void setRenderDistance(int rd) {
        renderDistance = Math.max(3, Math.min(16, rd));
    }

    public void setDesiredPigs(int count) {
        desiredPigCount = Math.max(0, Math.min(40, count));
    }

    public float getDayCycleSpeed() {
        return dayCycleSpeed;
    }

    /** Первичное заселение свиньями по всей загруженной области. */
    public void spawnInitialPigs(float cx, float cz) {
        pigs.clear();
        float maxR = renderDistance * 30.0f;
        for (int i = 0; i < desiredPigCount; i++) {
            trySpawnPigNear(cx, cz, 8, maxR);
        }
    }

    /** Попытка подсадить одну свинью на траву в кольце радиусов. */
    private void trySpawnPigNear(float cx, float cz, float minR, float maxR) {
        for (int attempt = 0; attempt < 20; attempt++) {
            double ang = Math.random() * Math.PI * 2;
            float r = minR + (float) Math.random() * (maxR - minR);
            int wx = (int) (cx + Math.cos(ang) * r);
            int wz = (int) (cz + Math.sin(ang) * r);
            // Свиньи живут только на траве в уже готовых чанках
            if (topBlockId(wx, wz) == 1) {
                pigs.add(new Pig(wx + 0.5f, surfaceHeight(wx, wz), wz + 0.5f));
                return;
            }
        }
    }

    public void updatePigs(float dt, Vector3f playerPos) {
        // Далёких — убираем
        float despawnDist = renderDistance * 30.0f + 40.0f;
        pigs.removeIf(p -> {
            float dx = p.x - playerPos.x, dz = p.z - playerPos.z;
            return dx * dx + dz * dz > despawnDist * despawnDist;
        });
        // Подсаживаем недостающих по всей загруженной области
        while (pigs.size() < desiredPigCount) {
            int before = pigs.size();
            trySpawnPigNear(playerPos.x, playerPos.z, 20, despawnDist * 0.8f);
            if (pigs.size() == before) break; // травы рядом нет — не зацикливаемся
        }
        for (Pig p : pigs) p.update(dt, this, playerPos);
    }

    public void renderPigs(Matrix4f view, Matrix4f projection, Vector3f playerPos) {
        if (pigs.isEmpty()) return;
        Pig.initAssets();
        for (Pig p : pigs) p.render(view, projection, playerPos);
    }

    // ---------- Волки ----------

    /** @return сколько волков должно жить рядом с игроком. */
    public int getDesiredWolves() {
        return desiredWolves;
    }

    public void setDesiredWolves(int count) {
        desiredWolves = Math.max(0, Math.min(12, count));
    }

    /** Волк заметил игрока и охотится? (урон игроку наносит сам Wolv в update) */
    public boolean anyWolfChasing() {
        for (Wolf w : wolves) if (w.alive() && w.isEnraged()) return true;
        return false;
    }

    /** Попытка подсадить одного волка на твёрдую землю в кольце радиусов. */
    private void trySpawnWolfNear(float cx, float cz, float minR, float maxR) {
        for (int attempt = 0; attempt < 20; attempt++) {
            double ang = Math.random() * Math.PI * 2;
            float r = minR + (float) Math.random() * (maxR - minR);
            int wx = (int) (cx + Math.cos(ang) * r);
            int wz = (int) (cz + Math.sin(ang) * r);
            // Волки охотнее на камнях/песке, но не в воздухе и не в воду
            int top = topBlockId(wx, wz);
            if (top != 0 && top != Blocks.LEAVES && top != Blocks.LAMPA) {
                wolves.add(new Wolf(wx + 0.5f, surfaceHeight(wx, wz), wz + 0.5f));
                return;
            }
        }
    }

    public void updateWolves(float dt, Vector3f playerPos, Player player) {
        // Далёких и мёртвых — убираем
        float despawnDist = renderDistance * 30.0f + 40.0f;
        wolves.removeIf(w -> {
            if (!w.alive()) return true;
            float dx = w.x - playerPos.x, dz = w.z - playerPos.z;
            return dx * dx + dz * dz > despawnDist * despawnDist;
        });
        // Подсаживаем недостающих
        while (wolves.size() < desiredWolves) {
            int before = wolves.size();
            trySpawnWolfNear(playerPos.x, playerPos.z, 24, despawnDist * 0.8f);
            if (wolves.size() == before) break; // земли рядом нет — не зацикливаемся
        }
        for (Wolf w : wolves) w.update(dt, this, playerPos, player);
    }

    public void renderWolves(Matrix4f view, Matrix4f projection, Vector3f playerPos) {
        if (wolves.isEmpty()) return;
        Wolf.initAssets();
        for (Wolf w : wolves) w.render(view, projection, playerPos);
    }

    /** Волк в прицеле игрока (для удара ЛКМ): близко и в конусе взгляда. */
    public Wolf wolfInAim(Vector3f camPos, Vector3f front, float maxDist) {
        Wolf best = null;
        float bestDist = maxDist;
        for (Wolf w : wolves) {
            if (!w.alive()) continue;
            float dx = w.x - camPos.x, dy = (w.y + 0.6f) - camPos.y, dz = w.z - camPos.z;
            float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > maxDist || dist < 1e-4f) continue;
            float dot = (dx * front.x + dy * front.y + dz * front.z) / dist;
            if (dot < 0.80f) continue;
            if (dist < bestDist) { bestDist = dist; best = w; }
        }
        return best;
    }

    public void setWorldSettings(long seed, TerrainGenerator.BiomeType biome) {
        this.currentSeed = seed;
        this.cursed = CursedWorld.isSpecial(seed); // особый сид: аномалии мира
        this.currentBiome = biome;
        cleanup();
        clearOverrides(); // новый мир — без чужих правок (загрузка импортирует их следом)
    }

    public void preloadArea(Vector3f playerPos, BiConsumer<String, Float> progressCallback) {
        int playerChunkX = (int) Math.floor(playerPos.x / Chunk.SIZE_X);
        int playerChunkZ = (int) Math.floor(playerPos.z / Chunk.SIZE_Z);

        int totalChunks = (renderDistance * 2 + 1) * (renderDistance * 2 + 1);
        int loadedChunks = 0;

        for (int x = -renderDistance; x <= renderDistance; x++) {
            for (int z = -renderDistance; z <= renderDistance; z++) {
                int cx = playerChunkX + x, cz = playerChunkZ + z;
                long k = key(cx, cz);
                if (!chunks.containsKey(k)) {
                    ChunkPos pos = new ChunkPos(cx, cz);
                    Chunk chunk = createChunk(pos);
                    Lighting.Pad pad = Lighting.compute(this, pos, chunk);
                    chunk.installGenerated(pad);
                    chunks.put(k, chunk);
                    // Сразу в GPU: CPU-массив меша освобождается, иначе все чанки
                    // области (до 289 штук) висели бы в памяти до первого кадра
                    chunk.uploadToGPU();
                }
                loadedChunks++;
                if (progressCallback != null) {
                    float frac = 0.9f * loadedChunks / totalChunks;
                    progressCallback.accept("Генерация мира: " + loadedChunks + " / " + totalChunks, frac);
                }
            }
        }

        // Второй проход: досветить чанки, считавшиеся без части соседей
        List<Chunk> toRelight = new ArrayList<>();
        for (Chunk ch : chunks.values()) {
            if (!ch.isFullyLit()) toRelight.add(ch);
        }
        int done = 0;
        for (Chunk c : toRelight) {
            ChunkPos pos = c.position();
            if (c == null) continue;
            c.installGenerated(Lighting.compute(this, pos, c));
            c.reuploadToGPU(); // пересчитанный меш сразу в GPU
            done++;
            if (progressCallback != null) {
                progressCallback.accept("Освещение мира: " + done + " / " + toRelight.size(),
                        0.9f + 0.1f * done / Math.max(1, toRelight.size()));
            }
        }
    }

    public void update(Vector3f playerPos) {
        int playerChunkX = (int) Math.floor(playerPos.x / Chunk.SIZE_X);
        int playerChunkZ = (int) Math.floor(playerPos.z / Chunk.SIZE_Z);

        // Собираем недостающие чанки и сначала генерируем ближайшие
        List<ChunkPos> missing = new ArrayList<>();
        for (int x = -renderDistance; x <= renderDistance; x++) {
            for (int z = -renderDistance; z <= renderDistance; z++) {
                int cx = playerChunkX + x, cz = playerChunkZ + z;
                long k = key(cx, cz);
                if (!chunks.containsKey(k) && !loadingChunks.contains(k)) {
                    missing.add(new ChunkPos(cx, cz));
                }
            }
        }

        if (!missing.isEmpty() && loadingChunks.size() < MAX_IN_FLIGHT) {
            missing.sort(Comparator.comparingDouble(p -> {
                double dx = p.x() - playerChunkX;
                double dz = p.z() - playerChunkZ;
                return dx * dx + dz * dz;
            }));

            long e = epoch.get();
            for (ChunkPos pos : missing) {
                if (loadingChunks.size() >= MAX_IN_FLIGHT) break;
                long k = pos.key();
                loadingChunks.add(k);

                generatorPool.submit(() -> {
                    if (epoch.get() != e) { // мир уже сменился — выбрасываем мусор
                        loadingChunks.remove(k);
                        return;
                    }
                    Chunk newChunk = createChunk(pos);
                    newChunk.installGenerated(Lighting.compute(World.this, pos, newChunk));
                    if (epoch.get() != e) {
                        loadingChunks.remove(k);
                        return;
                    }
                    chunks.put(k, newChunk);
                    loadingChunks.remove(k);

                    // Соседи могли считаться без наших блоков — досветить их
                    relightNeighborsOf(pos, e);
                });
            }
        }

        // Выгрузка чанков
        chunks.entrySet().removeIf(entry -> {
            ChunkPos pos = entry.getValue().position();
            boolean far = Math.abs(pos.x() - playerChunkX) > renderDistance + 2 ||
                    Math.abs(pos.z() - playerChunkZ) > renderDistance + 2;
            if (far) entry.getValue().cleanup();
            return far;
        });

        // Периодический remesh меша (тени следуют за солнцем): ~1 раз в 50 кадров
        if (++sunTick >= 50) {
            sunTick = 0;
            sunRemeshNear(playerPos.x, playerPos.z);
        }
    }

    /** Если все 4 соседа чанка загружены — пересчитать его свет в фоне. */
    private void relightNeighborsOf(ChunkPos center, long e) {
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            ChunkPos p = new ChunkPos(center.x() + d[0], center.z() + d[1]);
            Chunk n = chunks.get(p.key());
            if (n != null && !n.isFullyLit()) submitRelight(p, e);
        }
        // И сам центральный, если он ждал соседей
        Chunk c = chunks.get(center.key());
        if (c != null && !c.isFullyLit()) submitRelight(center, e);
    }

    private void submitRelight(ChunkPos pos, long e) {
        if (!allNeighborsLoaded(pos)) return;
        generatorPool.submit(() -> {
            if (epoch.get() != e) return;
            Chunk c = chunks.get(pos.key());
            if (c == null) return;
            c.relightData(Lighting.compute(World.this, pos, c));
        });
    }

    private boolean allNeighborsLoaded(ChunkPos pos) {
        return chunks.containsKey(key(pos.x() + 1, pos.z()))
                && chunks.containsKey(key(pos.x() - 1, pos.z()))
                && chunks.containsKey(key(pos.x(), pos.z() + 1))
                && chunks.containsKey(key(pos.x(), pos.z() - 1));
    }

    public void render() {
        render(null);
    }

    public void render(Matrix4f viewProj) {
        // Лимит загрузок в GPU на кадр: новые чанки появляются плавно, без фриза
        int uploads = MAX_GPU_UPLOADS_PER_FRAME;
        boolean cull = viewProj != null;
        if (cull) frustum.extract(viewProj);

        // ВАЖНО: в первую очередь заливаем и рисуем видимые чанки.
        // Иначе новый чанк перед камерой может ждать загрузки несколько кадров
        // и мир «мигает»/разваливается на куски.
        visible.clear();
        boolean anyTrans = false;
        for (Chunk chunk : chunks.values()) {
            chunk.refreshGpu(); // перезаливка после фоновой пересветки
            if (cull) {
                ChunkPos p = chunk.position();
                int ox = p.x() * Chunk.SIZE_X;
                int oz = p.z() * Chunk.SIZE_Z;
                if (!frustum.boxVisible(ox - CULL_MARGIN, -CULL_MARGIN, oz - CULL_MARGIN,
                        ox + Chunk.SIZE_X + CULL_MARGIN, Chunk.SIZE_Y + CULL_MARGIN,
                        oz + Chunk.SIZE_Z + CULL_MARGIN)) {
                    continue; // за кадром — можно не грузить прямо сейчас
                }
            }
            if (!chunk.isUploadedToGPU()) {
                if (uploads <= 0) continue; // попадёт в следующий кадр (но уже не мыльется)
                chunk.uploadToGPU();
                uploads--;
            }
            chunk.render();
            visible.add(chunk);
            if (chunk.hasTrans()) anyTrans = true;
        }

        // Полупрозрачные грани (стекло) — отдельный проход с блендингом, после непрозрачного мира.
        // Пропускаем целиком, если видимого стекла нет (частая ситуация — экономит состояние GL).
        if (anyTrans) {
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glDepthMask(false); // стекло не перекрывает то, что за ним (прозрачность)
            for (int i = 0; i < visible.size(); i++) {
                visible.get(i).renderTrans();
            }
            glDepthMask(true);
            glDisable(GL_BLEND);
        }

        // Догружаем невидимые чанки оставшимся бюджетом —
        // чтобы при повороте камеры мир был уже готов.
        if (uploads > 0 && cull) {
            for (Chunk chunk : chunks.values()) {
                if (uploads <= 0) break;
                if (chunk.isUploadedToGPU()) continue;
                ChunkPos p = chunk.position();
                int ox = p.x() * Chunk.SIZE_X;
                int oz = p.z() * Chunk.SIZE_Z;
                if (frustum.boxVisible(ox - CULL_MARGIN, -CULL_MARGIN, oz - CULL_MARGIN,
                        ox + Chunk.SIZE_X + CULL_MARGIN, Chunk.SIZE_Y + CULL_MARGIN,
                        oz + Chunk.SIZE_Z + CULL_MARGIN)) {
                    continue; // уже учтён выше
                }
                chunk.uploadToGPU();
                uploads--;
            }
        }
    }

    // ---------------- Вода (слой жидкости поверх рельефа) ----------------

    private final org.maintir.world.fluid.FluidStore fluids = new org.maintir.world.fluid.FluidStore();
    private org.maintir.world.fluid.FluidSim fluidSim;

    public org.maintir.world.fluid.FluidSim fluids() {
        if (fluidSim == null) fluidSim = new org.maintir.world.fluid.FluidSim(this, fluids);
        return fluidSim;
    }

    public org.maintir.world.fluid.FluidStore fluidStore() {
        return fluids;
    }

    /** Шаг физики воды (каждый кадр). */
    public void tickFluids() {
        if (fluidSim != null) fluidSim.tick();
    }

    /** Заполнить водой океаны, озёра и русла рек в свежем чанке: от грунта до уровня моря. */
    private void fillGeneratedWater(Chunk chunk) {
        int sea = org.maintir.world.fluid.TerrainHydro.SEA_LEVEL;
        int ox = chunk.position().x() * Chunk.SIZE_X;
        int oz = chunk.position().z() * Chunk.SIZE_Z;
        for (int lx = 0; lx < Chunk.SIZE_X; lx++) {
            for (int lz = 0; lz < Chunk.SIZE_Z; lz++) {
                int ground = groundY(chunk, lx, lz);
                if (ground < 0) continue;
                int top = Math.min(sea - 1, Chunk.SIZE_Y - 1);   // верхняя ячейка: её потолок = уровень моря
                if (ground >= top) continue;              // суша выше уровня моря
                int wx = ox + lx, wz = oz + lz;
                for (int wy = ground + 1; wy <= top; wy++) {
                    if (chunk.getBlock(lx, wy, lz) != 0) continue;   // ствол/дверь/лист — не трогаем
                    fluids.set(wx, wy, wz, org.maintir.world.fluid.FluidStore.MAX_LEVEL);
                }
            }
        }
    }

    /** Верх сплошного грунта: растения, листья, стволы, стекло и двери поверхностью не считаются. */
    private static int groundY(Chunk chunk, int lx, int lz) {
        for (int y = Chunk.SIZE_Y - 1; y >= 0; y--) {
            byte b = chunk.getBlock(lx, y, lz);
            if (b == Blocks.AIR) continue;
            if (Blocks.isPlant(b) || b == Blocks.LEAVES || b == Blocks.WOOD) continue;
            if (Blocks.isGlass(b) || Blocks.isDoor(b)) continue;
            return y;
        }
        return -1;
    }

    public int getLoadedChunksCount() {
        return chunks.size();
    }

    // ---------- Работа с блоками по мировым координатам ----------

    private Chunk chunkAt(int wx, int wz) {
        int cx = Math.floorDiv(wx, Chunk.SIZE_X);
        int cz = Math.floorDiv(wz, Chunk.SIZE_Z);
        return chunks.get(key(cx, cz));
    }

    /** Загружен ли чанк, содержащий мировую точку (нужно симуляции жидкостей). */
    public boolean isChunkLoaded(int wx, int wz) {
        int cx = Math.floorDiv(wx, Chunk.SIZE_X);
        int cz = Math.floorDiv(wz, Chunk.SIZE_Z);
        return chunks.containsKey(key(cx, cz));
    }

    /** Твёрдый ли блок (для луча и ломания). Незагруженное — воздух. */
    public boolean isSolid(int wx, int wy, int wz) {
        if (wy < 0 || wy >= Chunk.SIZE_Y) return false;
        Chunk c = chunkAt(wx, wz);
        if (c == null) return false;
        return c.getBlock(Math.floorMod(wx, Chunk.SIZE_X), wy, Math.floorMod(wz, Chunk.SIZE_Z)) != 0;
    }

    /** Твёрдый ли блок (для физики игрока). Незагруженные чанки — стена. */
    public boolean isSolidForPhysics(int wx, int wy, int wz) {
        if (wy < 0) return true;
        if (wy >= Chunk.SIZE_Y) return false;
        Chunk c = chunkAt(wx, wz);
        if (c == null) return true;
        byte b = c.getBlock(Math.floorMod(wx, Chunk.SIZE_X), wy, Math.floorMod(wz, Chunk.SIZE_Z));
        if (b == 0) return false;
        if (Blocks.isPlant(b)) return false; // сквозь цветы и кусты проходим
        if (Blocks.isDoor(b)) {
            // Открытая дверь — проходимая для игрока (стекло можно отрисовывать как есть)
            int bottomY = (b == Blocks.DOOR_BOTTOM) ? wy : wy - 1;
            Door d = doors.get(doorKey(wx, bottomY, wz));
            if (d != null && d.openFrac() > 0.85f) return false;
        }
        return true;
    }

    /** Высота поверхности: y первой воздушной ячейки над верхним блоком колонки. */
    public int surfaceHeight(int wx, int wz) {
        Chunk c = chunkAt(wx, wz);
        if (c == null) return Chunk.SIZE_Y - 1;
        int lx = Math.floorMod(wx, Chunk.SIZE_X);
        int lz = Math.floorMod(wz, Chunk.SIZE_Z);
        for (int y = Chunk.SIZE_Y - 1; y >= 0; y--) {
            byte b = c.getBlock(lx, y, lz);
            if (b != 0 && !Blocks.isPlant(b)) return y + 1; // растения не считаем поверхностью
        }
        return 1;
    }

    /** ID верхнего непустого блока колонки (0 — данных нет). Растения пропускаются. */
    public int topBlockId(int wx, int wz) {
        Chunk c = chunkAt(wx, wz);
        if (c == null) return 0;
        int lx = Math.floorMod(wx, Chunk.SIZE_X);
        int lz = Math.floorMod(wz, Chunk.SIZE_Z);
        for (int y = Chunk.SIZE_Y - 1; y >= 0; y--) {
            byte b = c.getBlock(lx, y, lz);
            if (b != 0 && !Blocks.isPlant(b)) return b;
        }
        return 0;
    }

    /** Небесный свет ячейки (0..15) для динамических объектов (двери). */
    public int skyLightAt(int wx, int wy, int wz) {
        Chunk c = chunkAt(wx, wz);
        if (c == null || wy < 0 || wy >= Chunk.SIZE_Y) return 15;
        return c.getSkyLight(Math.floorMod(wx, Chunk.SIZE_X), wy, Math.floorMod(wz, Chunk.SIZE_Z));
    }

    /** Свет ламп ячейки (0..15) для динамических объектов (двери). */
    public int blockLightAt(int wx, int wy, int wz) {
        Chunk c = chunkAt(wx, wz);
        if (c == null || wy < 0 || wy >= Chunk.SIZE_Y) return 0;
        return c.getBlockLight(Math.floorMod(wx, Chunk.SIZE_X), wy, Math.floorMod(wz, Chunk.SIZE_Z));
    }

    /**
     * Луч от глаз игрока по направлению взгляда (алгоритм DDA).
     * @return {x, y, z, nx, ny, nz} — блок и нормаль его грани, в которую попали; null — мимо.
     */
    public int[] raycastBlock(Vector3f origin, Vector3f dir, float maxDist) {
        float ox = origin.x, oy = origin.y, oz = origin.z;
        float dx = dir.x, dy = dir.y, dz = dir.z;

        int ix = (int) Math.floor(ox);
        int iy = (int) Math.floor(oy);
        int iz = (int) Math.floor(oz);

        int stepX = dx > 0 ? 1 : -1;
        int stepY = dy > 0 ? 1 : -1;
        int stepZ = dz > 0 ? 1 : -1;

        double tDeltaX = dx != 0 ? Math.abs(1.0 / dx) : Double.POSITIVE_INFINITY;
        double tDeltaY = dy != 0 ? Math.abs(1.0 / dy) : Double.POSITIVE_INFINITY;
        double tDeltaZ = dz != 0 ? Math.abs(1.0 / dz) : Double.POSITIVE_INFINITY;

        double tMaxX = dx != 0 ? (dx > 0 ? (ix + 1 - ox) : (ox - ix)) * tDeltaX : Double.POSITIVE_INFINITY;
        double tMaxY = dy != 0 ? (dy > 0 ? (iy + 1 - oy) : (oy - iy)) * tDeltaY : Double.POSITIVE_INFINITY;
        double tMaxZ = dz != 0 ? (dz > 0 ? (iz + 1 - oz) : (oz - iz)) * tDeltaZ : Double.POSITIVE_INFINITY;

        int nx = 0, ny = 0, nz = 0;
        double t = 0;
        while (t <= maxDist) {
            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                ix += stepX; t = tMaxX; tMaxX += tDeltaX;
                nx = -stepX; ny = 0; nz = 0;
            } else if (tMaxY < tMaxZ) {
                iy += stepY; t = tMaxY; tMaxY += tDeltaY;
                nx = 0; ny = -stepY; nz = 0;
            } else {
                iz += stepZ; t = tMaxZ; tMaxZ += tDeltaZ;
                nx = 0; ny = 0; nz = -stepZ;
            }
            if (t > maxDist) break;
            if (isSolid(ix, iy, iz)) return new int[]{ix, iy, iz, nx, ny, nz};
        }
        return null;
    }

    /** ID блока по мировым координатам (0 — воздух/нет данных). */
    public byte getBlockAt(int wx, int wy, int wz) {
        if (wy < 0 || wy >= Chunk.SIZE_Y) return 0;
        Chunk c = chunkAt(wx, wz);
        if (c == null) return 0;
        return c.getBlock(Math.floorMod(wx, Chunk.SIZE_X), wy, Math.floorMod(wz, Chunk.SIZE_Z));
    }

    // ---------------------------------------------------------------- добыча
    // Накопленный урон по ячейке: не сбрасывается при отпускании кнопки,
    // обнуляется только при сломе/замене/взрыве блока.

    private static long damageKey(int wx, int wy, int wz) {
        return ((long) wx & 0xFFFFF) | (((long) wy & 0xFF) << 20) | (((long) wz & 0xFFFFF) << 28);
    }

    /** Сколько урона уже накоплено блоком (0 — не трогали). */
    public float blockDamage(int wx, int wy, int wz) {
        Float v = blockDamage.get(damageKey(wx, wy, wz));
        return v == null ? 0f : v;
    }

    /** Прибавляет урон добычи. @return накопленный урон блока. */
    public float addBlockDamage(int wx, int wy, int wz, float amount) {
        if (wy <= 0 || wy >= Chunk.SIZE_Y || amount <= 0f) return blockDamage(wx, wy, wz);
        return blockDamage.merge(damageKey(wx, wy, wz), amount, Float::sum);
    }

    /** Сбрасывает накопленный урон (блок сломан, взорван или заменён). */
    public void clearBlockDamage(int wx, int wy, int wz) {
        blockDamage.remove(damageKey(wx, wy, wz));
    }

    /** Ломает блок (нижний слой мира — неразрушимый). Пересчитывает свет и меш чанка. */
    public boolean breakBlock(int wx, int wy, int wz) {
        if (wy <= 0 || wy >= Chunk.SIZE_Y) return false;
        Chunk c = chunkAt(wx, wz);
        if (c == null) return false;
        int lx = Math.floorMod(wx, Chunk.SIZE_X);
        int lz = Math.floorMod(wz, Chunk.SIZE_Z);
        if (c.getBlock(lx, wy, lz) == 0) return false;
        c.setBlock(lx, wy, lz, (byte) 0);
        clearBlockDamage(wx, wy, wz); // новый блок — урон обнуляется
        editAndRelight(c, wx, wy, wz, (byte) 0);
        // Вода в освободившейся ячейке оживает и начинает течь
        if (fluids.get(wx, wy, wz) > 0) fluids().wake(wx, wy, wz);
        fluids().onBlockRemoved(wx, wy, wz);
        return true;
    }

    /** Результат взрыва: сколько блоков выбито и где стоял динамит (цепная реакция). */
    public static final class BlastResult {
        public final int destroyed;
        public final List<int[]> dynamites;

        BlastResult(int destroyed, List<int[]> dynamites) {
            this.destroyed = destroyed;
            this.dynamites = dynamites;
        }
    }

    /**
     * Взрыв: выбивает блоки в сфере с рваным краем, испаряет воду в воронке,
     * убирает двери и один раз на затронутый чанк запускает пересвет и перестройку меша.
     * Нижний слой мира (y <= 0) неразрушим, как и при обычном ломании.
     */
    public BlastResult explode(float fx, float fy, float fz, float radius, boolean nuclear) {
        int r = Math.max(1, (int) Math.ceil(radius));
        int ox = (int) Math.floor(fx), oy = (int) Math.floor(fy), oz = (int) Math.floor(fz);
        double r2 = (double) radius * radius;
        java.util.Random rnd = new java.util.Random();
        List<int[]> dynamites = new ArrayList<>();
        Set<ChunkPos> touched = new java.util.HashSet<>();
        int destroyed = 0;

        int minY = Math.max(1, oy - r);
        int maxY = Math.min(Chunk.SIZE_Y - 1, oy + r);

        for (int x = ox - r; x <= ox + r; x++) {
            for (int z = oz - r; z <= oz + r; z++) {
                Chunk c = chunkAt(x, z);
                if (c == null) continue;
                int lx = Math.floorMod(x, Chunk.SIZE_X);
                int lz = Math.floorMod(z, Chunk.SIZE_Z);
                ChunkPos pos = new ChunkPos(Math.floorDiv(x, Chunk.SIZE_X), Math.floorDiv(z, Chunk.SIZE_Z));
                Map<Integer, Byte> ov = null;

                for (int y = minY; y <= maxY; y++) {
                    byte id = c.getBlock(lx, y, lz);
                    if (id == 0) continue;
                    double dx = x + 0.5 - fx, dy = y + 0.5 - fy, dz = z + 0.5 - fz;
                    double d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 > r2) continue;

                    double nd = Math.sqrt(d2) / radius;
                    // Центр сносит всё, к краю сфера становится рваной.
                    double solidTo = nuclear ? 0.72 : 0.45;
                    if (nd > solidTo) {
                        double chance = 1.0 - (nd - solidTo) / (1.0 - solidTo);
                        if (rnd.nextDouble() > chance) continue;
                    }

                    if (Blocks.isExplosive(id)) dynamites.add(new int[]{x, y, z});
                    c.setBlock(lx, y, lz, (byte) 0);
                    clearBlockDamage(x, y, z); // взрывом снесли — урона больше нет
                    if (ov == null) {
                        ov = overrides.computeIfAbsent(pos, k -> new java.util.HashMap<>());
                        touched.add(pos);
                    }
                    ov.put(Chunk.packIndex(lx, y, lz), (byte) 0);

                    // Вода в воронке испаряется, вода сверху просыпается и заливает кратер.
                    if (fluids.get(x, y, z) > 0) fluids.set(x, y, z, 0);
                    if (fluids.get(x, y + 1, z) > 0) fluids().wake(x, y + 1, z);
                    destroyed++;
                }
            }
        }

        // Двери, чьи половинки выбило взрывом, больше не рендерим и не анимируем.
        doors.values().removeIf(d -> getBlockAt(d.wx, d.wy, d.wz) != Blocks.DOOR_BOTTOM);

        long e = epoch.get();
        for (ChunkPos pos : touched) {
            queueRelight(pos);
            relightNeighborsOf(pos, e);
        }
        return new BlastResult(destroyed, dynamites);
    }

    /** Ставит блок в пустую ячейку. Пересчитывает свет и меш чанка. */
    public boolean placeBlock(int wx, int wy, int wz, byte blockId) {
        if (wy <= 0 || wy >= Chunk.SIZE_Y) return false;
        Chunk c = chunkAt(wx, wz);
        if (c == null) return false;
        int lx = Math.floorMod(wx, Chunk.SIZE_X);
        int lz = Math.floorMod(wz, Chunk.SIZE_Z);
        if (c.getBlock(lx, wy, lz) != 0) return false;
        c.setBlock(lx, wy, lz, blockId);
        clearBlockDamage(wx, wy, wz); // новый блок начинает жизнь без урона
        editAndRelight(c, wx, wy, wz, blockId);
        // Вода в этой ячейке не исчезает — вытесняется в соседние
        if (fluids.get(wx, wy, wz) > 0) fluids().displace(wx, wy, wz);
        return true;
    }

    /** Ставит дверь (низ + верх) лицом в сторону взгляда. Обе ячейки должны быть пусты. */
    public boolean placeDoor(int wx, int wy, int wz, float lookX, float lookZ) {
        if (getBlockAt(wx, wy, wz) != 0) return false;
        if (wy + 1 >= Chunk.SIZE_Y || getBlockAt(wx, wy + 1, wz) != 0) return false;
        if (!placeBlock(wx, wy, wz, Blocks.DOOR_BOTTOM)) return false;
        if (!placeBlock(wx, wy + 1, wz, Blocks.DOOR_TOP)) {
            breakBlock(wx, wy, wz);
            return false;
        }
        float fx = lookX, fz = lookZ;
        float len = (float) Math.sqrt(fx * fx + fz * fz);
        if (len > 1e-5f) { fx /= len; fz /= len; }
        // Петля — слева от взгляда (вращение панели от игрока).
        float pivotX, pivotZ;
        if (Math.abs(fx) >= Math.abs(fz)) {
            pivotX = 0.5f;                    // панель вдоль Z
            pivotZ = fx > 0 ? 0f : 1f;
        } else {
            pivotZ = 0.5f;                    // панель вдоль X
            pivotX = fz > 0 ? 1f : 0f;
        }
        doors.computeIfAbsent(doorKey(wx, wy, wz), k -> new Door(wx, wy, wz, pivotX, pivotZ));
        return true;
    }

    /** Ставит ступеньку с учётом положения игрока (спина — от игрока). */
    public boolean placeStairs(int wx, int wy, int wz, float playerX, float playerZ, byte baseId) {
        boolean stone = baseId >= Blocks.STAIRS_STONE_N;
        int bnX = 0, bnZ = 0;
        float dx = playerX - (wx + 0.5f), dz = playerZ - (wz + 0.5f);
        if (Math.abs(dx) >= Math.abs(dz)) bnX = dx > 0 ? -1 : 1;
        else bnZ = dz > 0 ? -1 : 1;
        return placeBlock(wx, wy, wz, Blocks.stairId(stone, bnX, bnZ));
    }

    /** Ломает блок; у двери ломаются обе половинки разом. */
    public boolean breakBlockDoor(int wx, int wy, int wz) {
        byte id = getBlockAt(wx, wy, wz);
        if (!Blocks.isDoor(id)) return breakBlock(wx, wy, wz);
        int bottomY = (id == Blocks.DOOR_BOTTOM) ? wy : wy - 1;
        doors.remove(doorKey(wx, bottomY, wz));
        boolean ok = breakBlock(wx, wy, wz);
        int otherY = (id == Blocks.DOOR_BOTTOM) ? wy + 1 : wy - 1;
        if (otherY > 0 && otherY < Chunk.SIZE_Y) breakBlock(wx, otherY, wz);
        return ok;
    }

    /** Открыть/закрыть дверь (клик ПКМ по любой её половинке). */
    public void toggleDoor(int wx, int wy, int wz) {
        byte id = getBlockAt(wx, wy, wz);
        if (!Blocks.isDoor(id)) return;
        int bottomY = (id == Blocks.DOOR_BOTTOM) ? wy : wy - 1;
        Door d = doors.computeIfAbsent(doorKey(wx, bottomY, wz), k -> new Door(wx, bottomY, wz));
        d.toggle();
    }

    /** Индекс нижней ячейки двери в реестре (мировые координаты). */
    private static long doorKey(int wx, int wy, int wz) {
        return ((long) wx & 0xFFFFF) | (((long) wy & 0xFF) << 20) | (((long) wz & 0xFFFFF) << 28);
    }

    /** Регистрирует двери, найденные в изменениях игрока (после загрузки мира). */
    public void scanDoorsFromOverrides() {
        doors.clear();
        for (Map.Entry<ChunkPos, Map<Integer, Byte>> e : overrides.entrySet()) {
            ChunkPos cp = e.getKey();
            for (Map.Entry<Integer, Byte> b : e.getValue().entrySet()) {
                byte id = b.getValue();
                if (id != Blocks.DOOR_BOTTOM && id != Blocks.DOOR_TOP) continue;
                int idx = b.getKey();
                int lx = idx / (Chunk.SIZE_Y * Chunk.SIZE_Z);
                int rem = idx % (Chunk.SIZE_Y * Chunk.SIZE_Z);
                int y = rem / Chunk.SIZE_Z;
                int lz = rem % Chunk.SIZE_Z;
                if (id == Blocks.DOOR_TOP) y--;
                final int wx = cp.x() * Chunk.SIZE_X + lx;
                final int bottomY = y;
                final int wz = cp.z() * Chunk.SIZE_Z + lz;
                doors.computeIfAbsent(doorKey(wx, bottomY, wz), k -> new Door(wx, bottomY, wz));
            }
        }
    }

    /** Активные двери для рендера (DoorRenderer). */
    public Collection<Door> activeDoors() {
        return doors.values();
    }

    /** Анимация открытия/закрытия дверей. */
    public void updateDoors(float dt) {
        for (Door d : doors.values()) d.update(dt);
    }

    /** После правки блока: свет пересчитывается в фоне (асинхронно), меш обновляется сразу. */
    private void editAndRelight(Chunk c, int wx, int wy, int wz, byte id) {
        recordOverride(wx, wy, wz, id);
        ChunkPos pos = new ChunkPos(Math.floorDiv(wx, Chunk.SIZE_X), Math.floorDiv(wz, Chunk.SIZE_Z));
        queueRelight(pos);
        relightNeighborsOf(pos, epoch.get());
    }

    private void queueRelight(ChunkPos pos) {
        if (relightPending.add(pos)) {
            editPool.submit(() -> runRelight(pos));
        } else {
            relightDirty.add(pos); // уже считается — пометим на повтор
        }
    }

    private void runRelight(ChunkPos pos) {
        try {
            do {
                relightDirty.remove(pos);
                Chunk c = chunks.get(pos.key());
                if (c == null) return;
                c.relightData(Lighting.compute(World.this, pos, c));
            } while (relightDirty.contains(pos));
        } finally {
            relightPending.remove(pos);
        }
    }

    /**
     * Периодический пересвет меша под текущее положение солнца (без BFS):
     * копирует блоки/свет из сохранённых массивов чанков и пересобирает меш.
     */
    private void sunRemeshNear(float px, float pz) {
        int pcx = (int) Math.floor(px / Chunk.SIZE_X);
        int pcz = (int) Math.floor(pz / Chunk.SIZE_Z);
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                ChunkPos pos = new ChunkPos(pcx + x, pcz + z);
                if (sunRemeshPending.contains(pos)) continue;
                Chunk c = chunks.get(pos.key());
                if (c == null || !c.isFullyLit()) continue;
                if (sunRemeshPending.add(pos)) {
                    generatorPool.submit(() -> {
                        sunRemeshPending.remove(pos);
                        Chunk ch = chunks.get(pos.key());
                        if (ch == null) return;
                        ch.relightData(Lighting.padFromExisting(World.this, pos, ch));
                    });
                }
            }
        }
    }

    public void cleanup() {
        epoch.incrementAndGet();
        for (Chunk chunk : chunks.values()) {
            chunk.cleanup();
        }
        chunks.clear();
        loadingChunks.clear();
        pigs.clear();
        wolves.clear();
    }
}
