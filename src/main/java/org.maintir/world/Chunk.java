package org.maintir.world;

import org.lwjgl.BufferUtils;
import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Чанк 30×175×30: блоки, воксельный свет и меш.
 * Вертекс: pos3 + uv2 + normal3 + texIndex1 + skyLight1 + blockLight1 + sunOcclusion1 = 12 float.
 * Свет на вершину — среднее по 4 ячейкам у угла грани (мягкие градиенты и круги от ламп).
 */
public class Chunk {
    public static final int SIZE_X = 30;

    public static final int SIZE_Y = 175;
    public static final int SIZE_Z = 30;

    private final ChunkPos position;
    // Плоский массив блоков (индекс packIndex): меньше разыменований и лучше кэш,
    // чем byte[][][]. Свет уже хранится плоско — раскладка совпадает.
    private final byte[] blocks = new byte[SIZE_X * SIZE_Y * SIZE_Z];

    // Упакованный свет внутренней области: (sky<<4)|block
    private volatile byte[] light = new byte[SIZE_X * SIZE_Y * SIZE_Z];
    private volatile boolean fullyLit = false;      // посчитан со всеми загруженными соседями

    // Массив вершин, рассчитанный в фоновом потоке
    private volatile float[] meshData;
    private volatile int vertexCount = 0;
    private volatile boolean meshBuilt = false;

    // Полупрозрачные грани (стекло) — отдельный меш, рисуется с блендингом после непрозрачного
    private volatile float[] transMeshData;
    private volatile int transVertexCount = 0;

    private int vao, vbo;
    private int transVao, transVbo;
    private volatile boolean uploadedToGPU = false;
    private volatile boolean gpuStale = false;      // данные пересчитаны, нужно перезалить

    // Сколько вершин реально лежит в VBO. Фоновый поток может пересчитать меш
    // во время кадра — рисовать нужно ровно столько, сколько залито в буфер,
    // иначе glDrawArrays читает за границей VBO (падение драйвера).
    private int uploadedVertexCount = 0;
    private int uploadedTransVertexCount = 0;
    private final Object meshLock = new Object();
    /** Номер поколения меша: растёт при каждой фоновой пересборке. */
    private volatile long meshVersion = 0;
    private long uploadedMeshVersion = -1;

    public Chunk(ChunkPos position, long seed, TerrainGenerator.BiomeType biome) {
        this.position = position;
        TerrainGenerator.generateChunkTerrain(position, blocks, SIZE_X, SIZE_Y, SIZE_Z, seed, biome);
    }

    /** Высота верхнего непустого блока в локальных координатах (-1 = пусто). */
    public int surfaceY(int lx, int lz) {
        for (int y = SIZE_Y - 1; y >= 0; y--) {
            if (blocks[packIndex(lx, y, lz)] != 0) return y;
        }
        return -1;
    }

    public ChunkPos position() {
        return position;
    }

    /** Первичная установка света и меша при генерации (фоновый поток). */
    public void installGenerated(Lighting.Pad pad) {
        absorbLight(pad);
        fullyLit = pad.completeNeighbors;
        generateMeshCPU(pad);
        if (uploadedToGPU) gpuStale = true; // уже был залит — нужен перезалив
    }

    /** Пересчёт света/меша существующего чанка (фоновый поток; GL трогать нельзя). */
    public void relightData(Lighting.Pad pad) {
        absorbLight(pad);
        fullyLit = pad.completeNeighbors;
        generateMeshCPU(pad);
        gpuStale = true; // главный поток заметит и перезальёт буфер
    }

    /** Копирует внутреннюю область пада в компактный массив света чанка. */
    private void absorbLight(Lighting.Pad pad) {
        byte[] dst = new byte[SIZE_X * SIZE_Y * SIZE_Z];
        for (int x = 0; x < SIZE_X; x++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int y = 0; y < SIZE_Y; y++) {
                    dst[packIndex(x, y, z)] = pad.light[pad.idx(x + Lighting.MARGIN, y, z + Lighting.MARGIN)];
                }
            }
        }
        light = dst;
    }

    public boolean isFullyLit() {
        return fullyLit;
    }

    public int getSkyLight(int lx, int y, int lz) {
        return (light[packIndex(lx, y, lz)] >> 4) & 0xF;
    }

    public int getBlockLight(int lx, int y, int lz) {
        return light[packIndex(lx, y, lz)] & 0xF;
    }

    public static int packIndex(int lx, int y, int lz) {
        return lx * SIZE_Y * SIZE_Z + y * SIZE_Z + lz;
    }

    /** Применяет сохранённые изменения блоков (вызвать ДО расчёта света и меша). */
    public void applyOverrides(java.util.Map<Integer, Byte> overrides) {
        if (overrides == null) return;
        for (java.util.Map.Entry<Integer, Byte> e : overrides.entrySet()) {
            int idx = e.getKey();
            int lx = idx / (SIZE_Y * SIZE_Z);
            int rem = idx % (SIZE_Y * SIZE_Z);
            int y = rem / SIZE_Z;
            int lz = rem % SIZE_Z;
            blocks[packIndex(lx, y, lz)] = e.getValue();
        }
    }

    /**
     * Сборка меша. Вершины пишем в МИРОВЫХ координатах (шейдер использует model = identity),
     * свет берём из пада (индекс пада = локальные координаты + MARGIN).
     * Вызывается в фоновом потоке (никакого OpenGL!).
     */
    public void generateMeshCPU(Lighting.Pad pad) {
        int originX = position.x() * SIZE_X;
        int originZ = position.z() * SIZE_Z;

        // Верхний непустой блок каждой колонки — чтобы не сканировать пустое небо
        int[] colTop = new int[SIZE_X * SIZE_Z];
        for (int x = 0; x < SIZE_X; x++) {
            for (int z = 0; z < SIZE_Z; z++) {
                for (int y = SIZE_Y - 1; y >= 0; y--) {
                    if (blocks[packIndex(x, y, z)] != 0) { colTop[z * SIZE_X + x] = y; break; }
                }
            }
        }

        float[] buf = new float[8192 * 12];
        int pointer = 0;
        float[] tbuf = new float[2048 * 12];
        int tptr = 0;

        for (int x = 0; x < SIZE_X; x++) {
            for (int z = 0; z < SIZE_Z; z++) {
                int topY = colTop[z * SIZE_X + x];
                for (int y = 0; y <= topY; y++) {
                    byte blockType = blocks[packIndex(x, y, z)];
                    if (blockType == 0) continue;

                    float texIndex = Blocks.texLayer(blockType);

                    // Достаточно места под максимум граней одного блока (куб: 6 граней×6 вершин)
                    int reserve = 6 * 6 * 12;
                    if (Blocks.isSpecialModel(blockType)) {
                        reserve = SpecialModel.maxFloats(blockType);
                    }
                    boolean glass = Blocks.isGlass(blockType);
                    if (buf.length - pointer < reserve || (glass && tbuf.length - tptr < reserve)) {
                        if (buf.length - pointer < reserve) {
                            buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, pointer + reserve));
                        }
                        if (glass && tbuf.length - tptr < reserve) {
                            tbuf = java.util.Arrays.copyOf(tbuf, Math.max(tbuf.length * 2, tptr + reserve));
                        }
                    }

                    if (Blocks.isFullCube(blockType)) {
                        // Полные кубы: грани к воздуху собираются greedy-мешем ниже,
                        // здесь — только грани, примыкающие к неполным блокам.
                        pointer = addCoveredCubeFaces(buf, pointer, x, y, z, originX, originZ,
                                blockType, texIndex, pad);
                    } else if (Blocks.isStairs(blockType)) {
                        pointer = addStairs(buf, pointer, x, y, z, originX, originZ, blockType, texIndex, pad);
                    } else if (Blocks.isPlant(blockType)) {
                        pointer = addCrossPlant(buf, pointer, x, y, z, originX, originZ, texIndex, pad);
                    } else if (Blocks.isSlab(blockType)) {
                        pointer = addSlab(buf, pointer, x, y, z, originX, originZ, blockType, texIndex, pad);
                    } else if (Blocks.isDoor(blockType)) {
                        // Двери рисует DoorRenderer динамически (анимация открывания) — в статике пропускаем
                    } else if (Blocks.isSpecialModel(blockType)) {
                        pointer = addSpecialModel(buf, pointer, x, y, z, originX, originZ, blockType, texIndex, pad);
                    } else if (glass) {
                        tptr = addGlassCube(tbuf, tptr, x, y, z, originX, originZ, blockType, texIndex, pad);
                    } else {
                        pointer = addCube(buf, pointer, x, y, z, originX, originZ, blockType, texIndex, pad);
                    }
                }
            }
        }

        // Greedy-меш для открытых граней полных кубов: одна стена 10×10 даёт
        // один квад вместо 100. Остальные (неполные) блоки уже добавлены выше.
        int[] greedyPtr = { pointer };
        buf = addGreedyCubes(buf, greedyPtr, originX, originZ, pad);
        pointer = greedyPtr[0];

        int newVertexCount = pointer / 12;
        float[] newMesh = newVertexCount > 0 ? java.util.Arrays.copyOf(buf, pointer) : null;
        int newTransCount = tptr / 12;
        float[] newTrans = newTransCount > 0 ? java.util.Arrays.copyOf(tbuf, tptr) : null;
        synchronized (meshLock) {
            vertexCount = newVertexCount;
            meshData = newMesh;
            transVertexCount = newTransCount;
            transMeshData = newTrans;
            meshBuilt = true;
            meshVersion++;
        }
    }

    /**
     * Растение-крестик: две скрещенные плоскости во всю высоту клетки, каждая
     * двусторонняя (4 квада). Прозрачные пиксели текстуры отсекаются шейдером
     * (альфа &lt; 0.45), поэтому куб не нужен. Свет берём из своей же ячейки.
     */
    private int addCrossPlant(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                              float texIndex, Lighting.Pad pad) {
        final int M = Lighting.MARGIN;
        final int pi = pad.idx(lx + M, y, lz + M);
        float sky = pad.skyAt(pi) / 15.0f;   // растение освещено тем же, что и земля под ним
        float blk = pad.blockLightAt(pi) / 15.0f;
        float sun = sunOcclusion(pad, ox + lx + 0.5f, y + 0.5f, oz + lz + 0.5f, ox, oz);

        // Небольшой отступ от граней клетки, чтобы не слипаться с соседями
        final float e = 0.02f;
        float x0 = ox + lx + e, x1 = ox + lx + 1.0f - e;
        float z0 = oz + lz + e, z1 = oz + lz + 1.0f - e;
        float yb = y, yt = y + 1.0f;

        // Плоскость 1: (x0,z0)-(x1,z1), плоскость 2: (x0,z1)-(x1,z0)
        ptr = crossQuad(buf, ptr, x0, yb, z0, x1, yt, z1, texIndex, sky, blk, sun);
        ptr = crossQuad(buf, ptr, x1, yb, z0, x0, yt, z1, texIndex, sky, blk, sun);
        ptr = crossQuad(buf, ptr, x0, yb, z1, x1, yt, z0, texIndex, sky, blk, sun);
        ptr = crossQuad(buf, ptr, x1, yb, z1, x0, yt, z0, texIndex, sky, blk, sun);
        return ptr;
    }

    /**
     * Один квад растения: вертикальная плоскость с нижним ребром (ax,ay,az)-(bx,ay,bz)
     * и верхним (ax,by,az)-(bx,by,bz). UV: u вдоль ребра, v снизу вверх.
     * Нормаль — знак вектора, перпендикулярного ребру (мягкий боковой свет).
     */
    private static int crossQuad(float[] buf, int ptr,
                                 float ax, float ay, float az, float bx, float by, float bz,
                                 float tex, float sky, float blk, float sun) {
        float dx = bx - ax, dz = bz - az;
        int nx, nz;
        if (dx * dx + dz * dz > 1e-5f) {
            nx = dz > 0 ? 1 : -1;   // перпендикуляр ребру: (dz, 0, -dx)
            nz = dx > 0 ? -1 : 1;
        } else {
            nx = 0;
            nz = 1;
        }

        ptr = putVert(buf, ptr, ax, ay, az, 0f, 0f, nx, 0, nz, tex, sky, blk, sun);
        ptr = putVert(buf, ptr, bx, ay, bz, 1f, 0f, nx, 0, nz, tex, sky, blk, sun);
        ptr = putVert(buf, ptr, bx, by, bz, 1f, 1f, nx, 0, nz, tex, sky, blk, sun);
        ptr = putVert(buf, ptr, ax, ay, az, 0f, 0f, nx, 0, nz, tex, sky, blk, sun);
        ptr = putVert(buf, ptr, bx, by, bz, 1f, 1f, nx, 0, nz, tex, sky, blk, sun);
        ptr = putVert(buf, ptr, ax, by, az, 0f, 1f, nx, 0, nz, tex, sky, blk, sun);
        return ptr;
    }

    /** Грани полного куба, примыкающие к неполным блокам (воздух собирает greedy-меш). */
    private int addCoveredCubeFaces(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                                    byte id, float tex, Lighting.Pad pad) {
        if (neighborAt(lx + 1, y, lz) != 0) ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 1, 0, 0, pad);
        if (neighborAt(lx - 1, y, lz) != 0) ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, -1, 0, 0, pad);
        if (neighborAt(lx, y, lz + 1) != 0) ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, 0, 1, pad);
        if (neighborAt(lx, y, lz - 1) != 0) ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, 0, -1, pad);
        if (neighborAt(lx, y + 1, lz) != 0) ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, 1, 0, pad);
        return cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, -1, 0, pad);
    }

    // Шесть направлений граней: +X, -X, +Y, -Y, +Z, -Z.
    private static final int[][] GREEDY_DIRS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };
    private static final ThreadLocal<long[]> GREEDY_MASK =
            ThreadLocal.withInitial(() -> new long[SIZE_X * SIZE_Y]);

    /**
     * Greedy meshing открытых граней полных кубов. Для каждой плоскости
     * (6 направлений × слой) строится маска одинаковых граней; соседние
     * грани сливаются в прямоугольники. Ключ включает ID блока, 4 угла
     * небесного/блочного света и затенение солнцем, поэтому освещение
     * не меняется по сравнению с обычной сборкой.
     */
    private float[] addGreedyCubes(float[] buf, int[] ptrRef, int ox, int oz, Lighting.Pad pad) {
        long[] mask = GREEDY_MASK.get();
        for (int[] d : GREEDY_DIRS) {
            int nx = d[0], ny = d[1], nz = d[2];
            int nAxis = nx != 0 ? 0 : (ny != 0 ? 1 : 2);
            int uSize, vSize, nSize;
            if (nAxis == 1) { uSize = SIZE_X; vSize = SIZE_Z; nSize = SIZE_Y; }
            else if (nAxis == 0) { uSize = SIZE_Z; vSize = SIZE_Y; nSize = SIZE_X; }
            else { uSize = SIZE_X; vSize = SIZE_Y; nSize = SIZE_Z; }

            for (int slice = 0; slice < nSize; slice++) {
                java.util.Arrays.fill(mask, 0, uSize * vSize, 0L);
                for (int v = 0; v < vSize; v++) {
                    for (int u = 0; u < uSize; u++) {
                        int lx, y, lz;
                        if (nAxis == 1) { lx = u; y = slice; lz = v; }
                        else if (nAxis == 0) { lx = slice; y = v; lz = u; }
                        else { lx = u; y = v; lz = slice; }

                        byte id = blocks[packIndex(lx, y, lz)];
                        if (!Blocks.isFullCube(id)) continue;
                        if (neighborAt(lx + nx, y + ny, lz + nz) != 0) continue; // не воздух — уже обработано
                        mask[v * uSize + u] = greedyFaceKey(pad, lx, y, lz, ox, oz, id, nx, ny, nz);
                    }
                }

                for (int v = 0; v < vSize; v++) {
                    for (int u = 0; u < uSize; ) {
                        int base = v * uSize + u;
                        long key = mask[base];
                        if (key == 0) { u++; continue; }

                        int w = 1;
                        while (u + w < uSize && mask[base + w] == key) w++;

                        int h = 1;
                        scan:
                        while (v + h < vSize) {
                            int row = (v + h) * uSize + u;
                            for (int k = 0; k < w; k++) {
                                if (mask[row + k] != key) break scan;
                            }
                            h++;
                        }

                        for (int vv = 0; vv < h; vv++) {
                            int row = (v + vv) * uSize + u;
                            for (int uu = 0; uu < w; uu++) mask[row + uu] = 0;
                        }

                        buf = emitGreedyQuad(buf, ptrRef, nx, ny, nz, slice, u, v, w, h, key, ox, oz);
                        u += w;
                    }
                }
            }
        }
        return buf;
    }

    /** Ключ грани: id (8) + 4×sky (6) + 4×block (6) + sun (8) = 64 бита. */
    private static long greedyFaceKey(Lighting.Pad pad, int lx, int y, int lz, int ox, int oz,
                                      byte id, int nx, int ny, int nz) {
        float X0 = ox + lx, X1 = X0 + 1f;
        float Y0 = y, Y1 = y + 1f;
        float Z0 = oz + lz, Z1 = Z0 + 1f;

        float p0x, p0y, p0z, p1x, p1y, p1z, p2x, p2y, p2z, p3x, p3y, p3z;
        if (ny == 1) {
            p0x = X0; p0y = Y1; p0z = Z1; p1x = X1; p1y = Y1; p1z = Z1;
            p2x = X1; p2y = Y1; p2z = Z0; p3x = X0; p3y = Y1; p3z = Z0;
        } else if (ny == -1) {
            p0x = X0; p0y = Y0; p0z = Z0; p1x = X1; p1y = Y0; p1z = Z0;
            p2x = X1; p2y = Y0; p2z = Z1; p3x = X0; p3y = Y0; p3z = Z1;
        } else if (nz == 1) {
            p0x = X0; p0y = Y0; p0z = Z1; p1x = X1; p1y = Y0; p1z = Z1;
            p2x = X1; p2y = Y1; p2z = Z1; p3x = X0; p3y = Y1; p3z = Z1;
        } else if (nz == -1) {
            p0x = X1; p0y = Y0; p0z = Z0; p1x = X0; p1y = Y0; p1z = Z0;
            p2x = X0; p2y = Y1; p2z = Z0; p3x = X1; p3y = Y1; p3z = Z0;
        } else if (nx == 1) {
            p0x = X1; p0y = Y0; p0z = Z1; p1x = X1; p1y = Y0; p1z = Z0;
            p2x = X1; p2y = Y1; p2z = Z0; p3x = X1; p3y = Y1; p3z = Z1;
        } else {
            p0x = X0; p0y = Y0; p0z = Z0; p1x = X0; p1y = Y0; p1z = Z1;
            p2x = X0; p2y = Y1; p2z = Z1; p3x = X0; p3y = Y1; p3z = Z0;
        }

        int axisA, axisB;
        if (ny != 0) { axisA = 0; axisB = 2; }
        else if (nx != 0) { axisA = 2; axisB = 1; }
        else { axisA = 0; axisB = 1; }

        float cxW = (X0 + X1) * 0.5f, cyW = (Y0 + Y1) * 0.5f, czW = (Z0 + Z1) * 0.5f;
        float sunOccl = sunOcclusion(pad, cxW, cyW, czW, ox, oz);
        final int M = Lighting.MARGIN;
        int bx = ((int) Math.floor(cxW - ox + 0.5f * nx + 1e-3f)) + M;
        int by = (int) Math.floor(cyW + 0.5f * ny + 1e-3f);
        int bz = ((int) Math.floor(czW - oz + 0.5f * nz + 1e-3f)) + M;
        for (int s = 0; s < 3; s++) {
            if (bx < 0 || bx >= pad.px || by < 0 || by >= pad.py || bz < 0 || bz >= pad.pz) break;
            if (pad.blocks[pad.idx(bx, by, bz)] == 0) break;
            bx += nx; by += ny; bz += nz;
        }
        final int fx = bx, fy = by, fz = bz;
        final boolean lamp = Blocks.texLayer(id) == 8.0f;

        int s0 = cornerLightSum(pad, fx, fy, fz, axisA, axisB, p0x, p0y, p0z, cxW, cyW, czW, true);
        int s1 = cornerLightSum(pad, fx, fy, fz, axisA, axisB, p1x, p1y, p1z, cxW, cyW, czW, true);
        int s2 = cornerLightSum(pad, fx, fy, fz, axisA, axisB, p2x, p2y, p2z, cxW, cyW, czW, true);
        int s3 = cornerLightSum(pad, fx, fy, fz, axisA, axisB, p3x, p3y, p3z, cxW, cyW, czW, true);
        int b0 = lamp ? 60 : cornerLightSum(pad, fx, fy, fz, axisA, axisB, p0x, p0y, p0z, cxW, cyW, czW, false);
        int b1 = lamp ? 60 : cornerLightSum(pad, fx, fy, fz, axisA, axisB, p1x, p1y, p1z, cxW, cyW, czW, false);
        int b2 = lamp ? 60 : cornerLightSum(pad, fx, fy, fz, axisA, axisB, p2x, p2y, p2z, cxW, cyW, czW, false);
        int b3 = lamp ? 60 : cornerLightSum(pad, fx, fy, fz, axisA, axisB, p3x, p3y, p3z, cxW, cyW, czW, false);

        int sunQ = Math.round(Math.max(0f, Math.min(1f, sunOccl)) * 255f);
        return (id & 0xFFL)
                | ((long) (s0 & 0x3F) << 8) | ((long) (s1 & 0x3F) << 14)
                | ((long) (s2 & 0x3F) << 20) | ((long) (s3 & 0x3F) << 26)
                | ((long) (b0 & 0x3F) << 32) | ((long) (b1 & 0x3F) << 38)
                | ((long) (b2 & 0x3F) << 44) | ((long) (b3 & 0x3F) << 50)
                | ((long) (sunQ & 0xFF) << 56);
    }

    /** Выпускает один слитый прямоугольный квад (2 треугольника). */
    private static float[] emitGreedyQuad(float[] buf, int[] ptrRef,
                                          int nx, int ny, int nz, int slice,
                                          int u0, int v0, int w, int h, long key, int ox, int oz) {
        int ptr = ptrRef[0];
        int need = 6 * 12;
        if (buf.length - ptr < need) {
            buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, ptr + need));
        }

        float X0 = 0f, X1 = 0f, Y0 = 0f, Y1 = 0f, Z0 = 0f, Z1 = 0f;
        if (ny != 0) {
            X0 = ox + u0; X1 = X0 + w;
            Z0 = oz + v0; Z1 = Z0 + h;
            float plane = ny > 0 ? slice + 1f : slice;
            Y0 = plane; Y1 = plane;
        } else if (nx != 0) {
            Z0 = oz + u0; Z1 = Z0 + w;
            Y0 = v0; Y1 = Y0 + h;
            float plane = ox + slice + (nx > 0 ? 1f : 0f);
            X0 = plane; X1 = plane;
        } else {
            X0 = ox + u0; X1 = X0 + w;
            Y0 = v0; Y1 = Y0 + h;
            float plane = oz + slice + (nz > 0 ? 1f : 0f);
            Z0 = plane; Z1 = plane;
        }

        float p0x, p0y, p0z, p1x, p1y, p1z, p2x, p2y, p2z, p3x, p3y, p3z;
        if (ny == 1) {
            p0x = X0; p0y = Y1; p0z = Z1; p1x = X1; p1y = Y1; p1z = Z1;
            p2x = X1; p2y = Y1; p2z = Z0; p3x = X0; p3y = Y1; p3z = Z0;
        } else if (ny == -1) {
            p0x = X0; p0y = Y0; p0z = Z0; p1x = X1; p1y = Y0; p1z = Z0;
            p2x = X1; p2y = Y0; p2z = Z1; p3x = X0; p3y = Y0; p3z = Z1;
        } else if (nz == 1) {
            p0x = X0; p0y = Y0; p0z = Z1; p1x = X1; p1y = Y0; p1z = Z1;
            p2x = X1; p2y = Y1; p2z = Z1; p3x = X0; p3y = Y1; p3z = Z1;
        } else if (nz == -1) {
            p0x = X1; p0y = Y0; p0z = Z0; p1x = X0; p1y = Y0; p1z = Z0;
            p2x = X0; p2y = Y1; p2z = Z0; p3x = X1; p3y = Y1; p3z = Z0;
        } else if (nx == 1) {
            p0x = X1; p0y = Y0; p0z = Z1; p1x = X1; p1y = Y0; p1z = Z0;
            p2x = X1; p2y = Y1; p2z = Z0; p3x = X1; p3y = Y1; p3z = Z1;
        } else {
            p0x = X0; p0y = Y0; p0z = Z0; p1x = X0; p1y = Y0; p1z = Z1;
            p2x = X0; p2y = Y1; p2z = Z1; p3x = X0; p3y = Y1; p3z = Z0;
        }

        int axisA, axisB;
        if (ny != 0) { axisA = 0; axisB = 2; }
        else if (nx != 0) { axisA = 2; axisB = 1; }
        else { axisA = 0; axisB = 1; }

        float baseA = axisA == 0 ? X0 : Z0;
        float baseB = axisB == 1 ? Y0 : Z0;

        int id = (int) (key & 0xFF);
        float s0 = ((key >>> 8) & 0x3F) / 60f;
        float s1 = ((key >>> 14) & 0x3F) / 60f;
        float s2 = ((key >>> 20) & 0x3F) / 60f;
        float s3 = ((key >>> 26) & 0x3F) / 60f;
        float b0 = ((key >>> 32) & 0x3F) / 60f;
        float b1 = ((key >>> 38) & 0x3F) / 60f;
        float b2 = ((key >>> 44) & 0x3F) / 60f;
        float b3 = ((key >>> 50) & 0x3F) / 60f;
        float sun = ((key >>> 56) & 0xFF) / 255f;
        float tex = Blocks.texLayer((byte) id);

        ptr = putVert(buf, ptr, p0x, p0y, p0z, coordOf(axisA, p0x, p0y, p0z) - baseA,
                coordOf(axisB, p0x, p0y, p0z) - baseB, nx, ny, nz, tex, s0, b0, sun);
        ptr = putVert(buf, ptr, p1x, p1y, p1z, coordOf(axisA, p1x, p1y, p1z) - baseA,
                coordOf(axisB, p1x, p1y, p1z) - baseB, nx, ny, nz, tex, s1, b1, sun);
        ptr = putVert(buf, ptr, p2x, p2y, p2z, coordOf(axisA, p2x, p2y, p2z) - baseA,
                coordOf(axisB, p2x, p2y, p2z) - baseB, nx, ny, nz, tex, s2, b2, sun);
        ptr = putVert(buf, ptr, p0x, p0y, p0z, coordOf(axisA, p0x, p0y, p0z) - baseA,
                coordOf(axisB, p0x, p0y, p0z) - baseB, nx, ny, nz, tex, s0, b0, sun);
        ptr = putVert(buf, ptr, p2x, p2y, p2z, coordOf(axisA, p2x, p2y, p2z) - baseA,
                coordOf(axisB, p2x, p2y, p2z) - baseB, nx, ny, nz, tex, s2, b2, sun);
        ptr = putVert(buf, ptr, p3x, p3y, p3z, coordOf(axisA, p3x, p3y, p3z) - baseA,
                coordOf(axisB, p3x, p3y, p3z) - baseB, nx, ny, nz, tex, s3, b3, sun);
        ptrRef[0] = ptr;
        return buf;
    }

    private int addCube(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz, byte id, float tex,
                        Lighting.Pad pad) {
        ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, 1, 0, pad);
        ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, -1, 0, pad);
        ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, 0, 1, pad);
        ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 0, 0, -1, pad);
        ptr = cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, 1, 0, 0, pad);
        return cubeFace(buf, ptr, lx, y, lz, ox, oz, id, tex, -1, 0, 0, pad);
    }

    /**
     * Стекло: полупрозрачный куб. Грани рисуем, только если сосед не куб и не стекло
     * (иначе было бы двойное перекрытие/мерцание между панелями).
     */
    private int addGlassCube(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz, byte id, float tex,
                             Lighting.Pad pad) {
        ptr = glassFace(buf, ptr, lx, y, lz, ox, oz, tex, 0, 1, 0, pad);
        ptr = glassFace(buf, ptr, lx, y, lz, ox, oz, tex, 0, -1, 0, pad);
        ptr = glassFace(buf, ptr, lx, y, lz, ox, oz, tex, 0, 0, 1, pad);
        ptr = glassFace(buf, ptr, lx, y, lz, ox, oz, tex, 0, 0, -1, pad);
        ptr = glassFace(buf, ptr, lx, y, lz, ox, oz, tex, 1, 0, 0, pad);
        return glassFace(buf, ptr, lx, y, lz, ox, oz, tex, -1, 0, 0, pad);
    }

    /** Грань стекла: сосед-куб/стекло перекрывает грань. */
    private int glassFace(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz, float tex,
                          int nx, int ny, int nz, Lighting.Pad pad) {
        byte nb = neighborAt(lx + nx, y + ny, lz + nz);
        if (Blocks.isGlass(nb)) return ptr;
        return cubeFace(buf, ptr, lx, y, lz, ox, oz, (byte) 0, tex, nx, ny, nz, pad);
    }

    /**
     * Грань полного куба: закрыта соседом-кубом или спиной ступеньки;
     * напротив плиты ступеньки рисуем только верхнюю половину.
     */
    private int cubeFace(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz, byte id, float tex,
                         int nx, int ny, int nz, Lighting.Pad pad) {
        float emitYFrom = partialCoverY(lx + nx, y + ny, lz + nz, nx, ny, nz);
        if (emitYFrom < 0f) return ptr; // полностью закрыто
        return emitFace(buf, ptr, lx, y, lz, ox, oz, 0, 0, 0, 1, 1, 1, nx, ny, nz, tex, emitYFrom, pad);
    }

    /** Возвращает y-отрез (0..1) от которого видим грань, либо -1 (закрыта целиком). */
    private float partialCoverY(int nx2, int ny2, int nz2, int nx, int ny, int nz) {
        byte nb = neighborAt(nx2, ny2, nz2);
        if (nb == 0) return 0f;
        if (Blocks.isFullCube(nb)) return -1f;
        if (Blocks.isDoor(nb)) return 0f; // дверь в середине ячейки, грань видна целиком
        if (Blocks.isSlab(nb) && (nx != 0 || nz != 0)) return 0.5f; // полублок закрывает нижнюю половину
        if (!Blocks.isStairs(nb)) return 0f;
        if (nx == 0 && nz == 0) return 0f; // горизонтальные грани не режутся
        int bnX = Blocks.stairBackNx(nb), bnZ = Blocks.stairBackNz(nb);
        // Спина поперёк грани: её полубокс идёт во всю глубину ячейки — закрывает всё по высоте
        if ((nx != 0 && bnX == 0) || (nz != 0 && bnZ == 0)) return -1f;
        // Спина примыкает к плоскости грани (высокая часть у этой грани) — закрывает всё
        if ((nx != 0 && bnX == -nx) || (nz != 0 && bnZ == -nz)) return -1f;
        // Спина в дальней половине — у плоскости только плита (нижняя половина)
        if ((nx != 0 && bnX == nx) || (nz != 0 && bnZ == nz)) return 0.5f;
        return 0f;
    }

    /** Ступенька: высокая часть («спина») + низкая плита («перед»). */
    private int addStairs(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                          byte id, float tex, Lighting.Pad pad) {
        int bnX = Blocks.stairBackNx(id), bnZ = Blocks.stairBackNz(id);
        float bx0 = 0f, bx1 = 1f, bz0 = 0f, bz1 = 1f;
        int cutX = 0, cutZ = 0; // внутренняя грань между спиной и плитой
        if (bnX != 0) {
            if (bnX < 0) { bx0 = 0f; bx1 = 0.5f; }
            else         { bx0 = 0.5f; bx1 = 1f; }
            cutX = -bnX; // направление скоса (к переду)
        } else {
            if (bnZ < 0) { bz0 = 0f; bz1 = 0.5f; }
            else         { bz0 = 0.5f; bz1 = 1f; }
            cutZ = -bnZ;
        }

        // Спина — полный полубокс (внутренняя грань к плите пропускается)
        ptr = stairBox(buf, ptr, lx, y, lz, ox, oz, bx0, 0, bz0, bx1, 1, bz1, tex, pad,
                cutX, 0, cutZ);

        // Ниша: стенка на плоскости среза видна только выше плиты (y > 0.5),
        // нижняя часть (0..0.5) спрятана внутри плиты.
        ptr = emitFace(buf, ptr, lx, y, lz, ox, oz, bx0, 0, bz0, bx1, 1, bz1, cutX, 0, cutZ, tex, 0.5f, pad);

        // Плита — передняя нижняя половина (внутренняя грань к спине пропускается)
        float fx0 = bx0, fx1 = bx1, fz0 = bz0, fz1 = bz1;
        if (bnX != 0) {
            if (bnX < 0) { fx1 = 1f; } else { fx0 = 0f; }
        } else {
            if (bnZ < 0) { fz1 = 1f; } else { fz0 = 0f; }
        }
        ptr = stairBox(buf, ptr, lx, y, lz, ox, oz, fx0, 0, fz0, fx1, 0.5f, fz1, tex, pad,
                -cutX, 0, -cutZ);

        return ptr;
    }

    /** Грани полубокса ступеньки; внутренняя грань к плите пропускается. */
    private int stairBox(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                         float bx0, float by0, float bz0, float bx1, float by1, float bz1,
                         float tex, Lighting.Pad pad, int skipX, int skipY, int skipZ) {
        return boxFaces(buf, ptr, lx, y, lz, ox, oz,
                bx0, by0, bz0, bx1, by1, bz1, tex, pad, skipX, skipY, skipZ);
    }

    private int boxFaces(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                         float bx0, float by0, float bz0, float bx1, float by1, float bz1,
                         float tex, Lighting.Pad pad, int skipX, int skipY, int skipZ) {
        if (skipY != 1) ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, 1, 0, tex, pad);
        if (skipY != -1) ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, -1, 0, tex, pad);
        if (skipZ != 1) ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, 0, 1, tex, pad);
        if (skipZ != -1) ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, 0, -1, tex, pad);
        if (skipX != 1) ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 1, 0, 0, tex, pad);
        if (skipX != -1) ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, -1, 0, 0, tex, pad);
        return ptr;
    }

    /**
     * Грань полубокса с учётом соседа: закрыта кубом, спиной ступеньки
     * или полной половиной, иначе показывается (при необходимости только верхняя часть).
     */
    private int partialFace(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                            float bx0, float by0, float bz0, float bx1, float by1, float bz1,
                            int nx, int ny, int nz, float tex, Lighting.Pad pad) {
        float emitYFrom = partialCoverY(lx + nx, y + ny, lz + nz, nx, ny, nz);
        if (emitYFrom < 0f) return ptr;
        return emitFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, nx, ny, nz, tex, emitYFrom, pad);
    }

    /** Полублок: нижняя половина ячейки [0..0.5] по Y. */
    private int addSlab(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                        byte id, float tex, Lighting.Pad pad) {
        float bx0 = 0f, by0 = 0f, bz0 = 0f, bx1 = 1f, by1 = 0.5f, bz1 = 1f;

        // Верхняя грань: скрыта полным кубом (полублок над нами — воздух между, грань видна)
        byte up = neighborAt(lx, y + 1, lz);
        if (!Blocks.isFullCube(up)) {
            ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, 1, 0, tex, pad);
        }

        // Нижняя грань: скрыта полным кубом или полублоком (совпадает плоскость)
        byte down = neighborAt(lx, y - 1, lz);
        if (!Blocks.isFullCube(down) && !Blocks.isSlab(down)) {
            ptr = partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, -1, 0, tex, pad);
        }

        // Боковые грани: закрыты полным кубом или соседним полублоком того же уровня (совпадение плоскостей)
        ptr = slabSide(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 1, 0, 0, tex, pad);
        ptr = slabSide(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, -1, 0, 0, tex, pad);
        ptr = slabSide(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, 0, 1, tex, pad);
        return slabSide(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, 0, 0, -1, tex, pad);
    }

    private int slabSide(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                         float bx0, float by0, float bz0, float bx1, float by1, float bz1,
                         int nx, int ny, int nz, float tex, Lighting.Pad pad) {
        byte nb = neighborAt(lx + nx, y + ny, lz + nz);
        if (Blocks.isFullCube(nb)) return ptr;
        if (Blocks.isSlab(nb)) return ptr; // копланарная грань соседнего полублока — убрать z-fight
        return partialFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, nx, ny, nz, tex, pad);
    }

    /**
     * Мебель (модель Blockbench): каждый бокс рисуем всеми 6 гранями.
     * Z-fighting лечим по правилам:
     *  - грани, накрытые другим боксом этой же модели (верх ножек), не рисуем (occlude*);
     *  - свесы за границу ячейки сжимаем до ячейки, если рядом такой же стол/полный куб;
     *  - грани на границе ячейки прячем, если сосед полный куб или такой же стол;
     *  - внутренние грани ячейки всегда видимы (полубоксы соседей их не режут);
     *  - вертикальную грань на границе с полублоком режем по правилу partialCoverY.
     */
    private int addSpecialModel(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                                byte id, float tex, Lighting.Pad pad) {
        SpecialModel m = SpecialModel.load(Blocks.modelResource(id));
        if (m == null) return ptr;
        for (SpecialModel.Box b : m.boxes()) {
            float x0 = b.x0, y0 = b.y0, z0 = b.z0, x1 = b.x1, y1 = b.y1, z1 = b.z1;

            // Сжимаем свесы, если рядом полный куб или такой же стол (убрать копланарные грани)
            if (isCoverByNeighbor(lx + 1, y, lz, id)) x1 = Math.min(x1, 1f);
            if (isCoverByNeighbor(lx - 1, y, lz, id)) x0 = Math.max(x0, 0f);
            if (isCoverByNeighbor(lx, y + 1, lz, id)) y1 = Math.min(y1, 1f);
            if (isCoverByNeighbor(lx, y - 1, lz, id)) y0 = Math.max(y0, 0f);
            if (isCoverByNeighbor(lx, y, lz + 1, id)) z1 = Math.min(z1, 1f);
            if (isCoverByNeighbor(lx, y, lz - 1, id)) z0 = Math.max(z0, 0f);

            ptr = specialFace(buf, ptr, lx, y, lz, ox, oz, x0, y0, z0, x1, y1, z1, tex, pad, 0, 1, 0, b.occludeUp);
            ptr = specialFace(buf, ptr, lx, y, lz, ox, oz, x0, y0, z0, x1, y1, z1, tex, pad, 0, -1, 0, b.occludeDown);
            ptr = specialFace(buf, ptr, lx, y, lz, ox, oz, x0, y0, z0, x1, y1, z1, tex, pad, 1, 0, 0, b.occludeXp);
            ptr = specialFace(buf, ptr, lx, y, lz, ox, oz, x0, y0, z0, x1, y1, z1, tex, pad, -1, 0, 0, b.occludeXm);
            ptr = specialFace(buf, ptr, lx, y, lz, ox, oz, x0, y0, z0, x1, y1, z1, tex, pad, 0, 0, 1, b.occludeZp);
            ptr = specialFace(buf, ptr, lx, y, lz, ox, oz, x0, y0, z0, x1, y1, z1, tex, pad, 0, 0, -1, b.occludeZm);
        }
        return ptr;
    }

    /** Сосед, который может закрыть свес/грань: полный куб или такой же стол. */
    private boolean isCoverByNeighbor(int nx2, int ny2, int nz2, byte id) {
        byte nb = neighborAt(nx2, ny2, nz2);
        return Blocks.isFullCube(nb) || Blocks.isSpecialModel(nb);
    }

    /** Одна грань бокса мебели с учётом соседей и внутренних перекрытий модели. */
    private int specialFace(float[] buf, int ptr, int lx, int y, int lz, int ox, int oz,
                            float bx0, float by0, float bz0, float bx1, float by1, float bz1,
                            float tex, Lighting.Pad pad, int nx, int ny, int nz, boolean occluded) {
        if (occluded) return ptr;

        float plane = planeOf(nx, ny, nz, bx0, by0, bz0, bx1, by1, bz1);
        final float E = 1e-4f;
        if (plane < -E || plane > 1f + E) {
            // Свес за границу ячейки: виден, только если соседняя ячейка пустая
            byte nb = neighborAt(lx + nx, y + ny, lz + nz);
            if (nb != 0) return ptr;
            return emitFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, nx, ny, nz, tex, 0f, pad);
        }

        if (plane > E && plane < 1f - E) {
            // Внутренняя грань ячейки — видна всегда
            return emitFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, nx, ny, nz, tex, 0f, pad);
        }

        // Грань лежит на границе ячейки: режем/прячем по соседу
        byte nb = neighborAt(lx + nx, y + ny, lz + nz);
        if (Blocks.isFullCube(nb) || Blocks.isSpecialModel(nb)) return ptr;
        float emitYFrom = partialCoverY(lx + nx, y + ny, lz + nz, nx, ny, nz);
        if (emitYFrom < 0f) return ptr;
        return emitFace(buf, ptr, lx, y, lz, ox, oz, bx0, by0, bz0, bx1, by1, bz1, nx, ny, nz, tex, emitYFrom, pad);
    }

    /** Координата плоскости грани по оси её нормали. */
    private static float planeOf(int nx, int ny, int nz,
                                 float bx0, float by0, float bz0, float bx1, float by1, float bz1) {
        if (ny == 1) return by1;
        if (ny == -1) return by0;
        if (nz == 1) return bz1;
        if (nz == -1) return bz0;
        if (nx == 1) return bx1;
        return bx0;
    }

    private static float[] ensureCapacity(float[] buf, int pointer) {
        return buf.length - pointer < 6 * 12 ? java.util.Arrays.copyOf(buf, buf.length * 2) : buf;
    }

    public boolean isUploadedToGPU() {
        return uploadedToGPU;
    }

    public byte getBlock(int x, int y, int z) {
        if (x < 0 || x >= SIZE_X || z < 0 || z >= SIZE_Z || y < 0 || y >= SIZE_Y) return 0;
        return blocks[packIndex(x, y, z)];
    }

    /** Меняет блок без пересчёта меша (меш пересчитает вызывающий через пад). */
    public void setBlock(int x, int y, int z, byte blockId) {
        if (x < 0 || x >= SIZE_X || z < 0 || z >= SIZE_Z || y < 0 || y >= SIZE_Y) return;
        blocks[packIndex(x, y, z)] = blockId;
    }

    /**
     * Главный поток: если данные меша пересчитаны в фоне — удалить старые
     * GL-буферы, чтобы render()/uploadToGPU() залили свежие.
     */
    public void refreshGpu() {
        // Перезаливаем только если в памяти лежит более новое поколение меша.
        // Счётчик версий защищает от гонки: фоновый поток может пересчитать меш
        // прямо во время кадра, пока старый буфер ещё рисуется.
        if (uploadedToGPU && uploadedMeshVersion != meshVersion) {
            glDeleteBuffers(vbo);
            glDeleteVertexArrays(vao);
            if (transVbo != 0) glDeleteBuffers(transVbo);
            if (transVao != 0) glDeleteVertexArrays(transVao);
            vao = 0;
            vbo = 0;
            transVao = 0;
            transVbo = 0;
            uploadedToGPU = false;
        }
        gpuStale = false;
    }

    // 2. ВЫЗЫВАЕТСЯ В ГЛАВНОМ ПОТОКЕ (Загрузка в GPU)
    public void uploadToGPU() {
        if (!meshBuilt || uploadedToGPU) return;
        uploadNow();
    }

    /**
     * Перезаливка меша с удалением старых GL-буферов. Нужна, когда чанк уже
     * был в GPU, но меш пересчитали (досветка при генерации, правка блоков).
     * Главный поток.
     */
    public void reuploadToGPU() {
        // Если нового меша нет (старый уже залит), старые буферы трогать нельзя:
        // иначе чанк останется без геометрии до следующей пересборки.
        boolean hasNew;
        synchronized (meshLock) {
            hasNew = meshData != null;
        }
        if (!hasNew) {
            gpuStale = false;
            return;
        }
        if (vbo != 0) glDeleteBuffers(vbo);
        if (vao != 0) glDeleteVertexArrays(vao);
        if (transVbo != 0) glDeleteBuffers(transVbo);
        if (transVao != 0) glDeleteVertexArrays(transVao);
        vao = 0;
        vbo = 0;
        transVao = 0;
        transVbo = 0;
        uploadedToGPU = false;
        gpuStale = false;
        if (meshBuilt) uploadNow();
    }

    private void uploadNow() {
        float[] data;
        int count;
        float[] transData;
        int transCount;
        long version;
        synchronized (meshLock) {
            data = meshData;
            count = vertexCount;
            transData = transMeshData;
            transCount = transVertexCount;
            version = meshVersion;
            meshData = null;
            transMeshData = null;
        }

        if (count > 0 && data != null) {
            // Защита от рассинхрона счётчика и массива: рисуем не больше, чем залили.
            count = Math.min(count, data.length / 12);
            FloatBuffer buffer = BufferUtils.createFloatBuffer(data.length);
            buffer.put(data).flip();
            vao = glGenVertexArrays();
            vbo = glGenBuffers();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, buffer, GL_STATIC_DRAW);
            setupAttribs();
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindVertexArray(0);
            uploadedVertexCount = count;
        } else {
            uploadedVertexCount = 0;
        }

        if (transCount > 0 && transData != null) {
            transCount = Math.min(transCount, transData.length / 12);
            FloatBuffer buffer = BufferUtils.createFloatBuffer(transData.length);
            buffer.put(transData).flip();
            transVao = glGenVertexArrays();
            transVbo = glGenBuffers();
            glBindVertexArray(transVao);
            glBindBuffer(GL_ARRAY_BUFFER, transVbo);
            glBufferData(GL_ARRAY_BUFFER, buffer, GL_STATIC_DRAW);
            setupAttribs();
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glBindVertexArray(0);
            uploadedTransVertexCount = transCount;
        } else {
            uploadedTransVertexCount = 0;
        }

        uploadedMeshVersion = version;
        uploadedToGPU = true;
    }

    private void setupAttribs() {
        int stride = 12 * Float.BYTES;
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);                  // Pos
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(1, 2, GL_FLOAT, false, stride, 3 * Float.BYTES);    // UV
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(2, 3, GL_FLOAT, false, stride, 5 * Float.BYTES);    // Normal
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(3, 1, GL_FLOAT, false, stride, 8 * Float.BYTES);    // TexIndex
        glEnableVertexAttribArray(3);
        glVertexAttribPointer(4, 1, GL_FLOAT, false, stride, 9 * Float.BYTES);    // SkyLight 0..1
        glEnableVertexAttribArray(4);
        glVertexAttribPointer(5, 1, GL_FLOAT, false, stride, 10 * Float.BYTES);   // BlockLight 0..1
        glEnableVertexAttribArray(5);
        glVertexAttribPointer(6, 1, GL_FLOAT, false, stride, 11 * Float.BYTES);   // SunOcclusion 0..1
        glEnableVertexAttribArray(6);
    }

    /** Блок соседа во внутреннем массиве (за границей чанка — воздух). */
    private byte neighborAt(int x, int y, int z) {
        if (y < 0 || y >= SIZE_Y) return 0;
        if (x < 0 || x >= SIZE_X || z < 0 || z >= SIZE_Z) return 0;
        return blocks[packIndex(x, y, z)];
    }

    /**
     * Добавляет одну грань бокса в МИРОВЫХ координатах (зейдер работает с model = identity),
     * с мягким освещением: для каждого угла усредняется свет 4 ячеек пада вокруг угла.
     * emitYFrom > 0 режет вертикальную грань снизу (для перекрытых плитой частей).
     * Индекс пада = мировые координаты - origin + MARGIN (по Y без сдвига).
     */
    private int emitFace(float[] buf, int ptr,
                         int lx, int y, int lz, int ox, int oz,
                         float bx0, float by0, float bz0, float bx1, float by1, float bz1,
                         int nx, int ny, int nz, float texIndex, float emitYFrom,
                         Lighting.Pad pad) {
        float X0 = ox + lx + bx0, X1 = ox + lx + bx1;
        float Y0 = y + Math.max(by0, emitYFrom), Y1 = y + by1;
        float Z0 = oz + lz + bz0, Z1 = oz + lz + bz1;
        if (Y1 <= Y0 + 1e-5f) return ptr; // загрань целиком ниже среза

        float p0x, p0y, p0z, p1x, p1y, p1z, p2x, p2y, p2z, p3x, p3y, p3z;
        if (ny == 1) {
            p0x = X0; p0y = Y1; p0z = Z1;  p1x = X1; p1y = Y1; p1z = Z1;
            p2x = X1; p2y = Y1; p2z = Z0;  p3x = X0; p3y = Y1; p3z = Z0;
        } else if (ny == -1) {
            p0x = X0; p0y = Y0; p0z = Z0;  p1x = X1; p1y = Y0; p1z = Z0;
            p2x = X1; p2y = Y0; p2z = Z1;  p3x = X0; p3y = Y0; p3z = Z1;
        } else if (nz == 1) {
            p0x = X0; p0y = Y0; p0z = Z1;  p1x = X1; p1y = Y0; p1z = Z1;
            p2x = X1; p2y = Y1; p2z = Z1;  p3x = X0; p3y = Y1; p3z = Z1;
        } else if (nz == -1) {
            p0x = X1; p0y = Y0; p0z = Z0;  p1x = X0; p1y = Y0; p1z = Z0;
            p2x = X0; p2y = Y1; p2z = Z0;  p3x = X1; p3y = Y1; p3z = Z0;
        } else if (nx == 1) {
            p0x = X1; p0y = Y0; p0z = Z1;  p1x = X1; p1y = Y0; p1z = Z0;
            p2x = X1; p2y = Y1; p2z = Z0;  p3x = X1; p3y = Y1; p3z = Z1;
        } else {
            p0x = X0; p0y = Y0; p0z = Z0;  p1x = X0; p1y = Y0; p1z = Z1;
            p2x = X0; p2y = Y1; p2z = Z1;  p3x = X0; p3y = Y1; p3z = Z0;
        }

        // Тангенциальные оси грани
        int axisA, axisB;
        if (ny != 0)      { axisA = 0; axisB = 2; }
        else if (nx != 0) { axisA = 2; axisB = 1; }
        else              { axisA = 0; axisB = 1; }

        // Ячейка света перед гранью (в координатах пада): сели занята — шагаем по нормали
        float cxW = (X0 + X1) * 0.5f, cyW = (Y0 + Y1) * 0.5f, czW = (Z0 + Z1) * 0.5f;
        float sunOccl = sunOcclusion(pad, cxW, cyW, czW, ox, oz);
        final int M = Lighting.MARGIN;
        int bx = ((int) Math.floor(cxW - ox + 0.5f * nx + 1e-3f)) + M;
        int by = (int) Math.floor(cyW + 0.5f * ny + 1e-3f);
        int bz = ((int) Math.floor(czW - oz + 0.5f * nz + 1e-3f)) + M;
        for (int s = 0; s < 3; s++) {
            if (bx < 0 || bx >= pad.px || by < 0 || by >= pad.py || bz < 0 || bz >= pad.pz) break;
            if (pad.blocks[pad.idx(bx, by, bz)] == 0) break;
            bx += nx; by += ny; bz += nz;
        }
        final int fx = bx, fy = by, fz = bz;

        // UV тайлятся по ячейке блока (не по мировой координате!):
        // полубоксы (ступеньки/полублоки) показывают часть текстуры, а не растягивают её
        final int oA = axisA == 1 ? y : (axisA == 0 ? ox + lx : oz + lz);
        final int oB = axisB == 1 ? y : (axisB == 0 ? ox + lx : oz + lz);
        final boolean lamp = texIndex == 8.0f;
        ptr = putVert(buf, ptr, p0x, p0y, p0z, coordOf(axisA, p0x, p0y, p0z) - oA, coordOf(axisB, p0x, p0y, p0z) - oB,
                nx, ny, nz, texIndex, cornerSky(pad, fx, fy, fz, axisA, axisB, p0x, p0y, p0z, cxW, cyW, czW),
                cornerBlk(pad, fx, fy, fz, axisA, axisB, p0x, p0y, p0z, cxW, cyW, czW, lamp), sunOccl);
        ptr = putVert(buf, ptr, p1x, p1y, p1z, coordOf(axisA, p1x, p1y, p1z) - oA, coordOf(axisB, p1x, p1y, p1z) - oB,
                nx, ny, nz, texIndex, cornerSky(pad, fx, fy, fz, axisA, axisB, p1x, p1y, p1z, cxW, cyW, czW),
                cornerBlk(pad, fx, fy, fz, axisA, axisB, p1x, p1y, p1z, cxW, cyW, czW, lamp), sunOccl);
        ptr = putVert(buf, ptr, p2x, p2y, p2z, coordOf(axisA, p2x, p2y, p2z) - oA, coordOf(axisB, p2x, p2y, p2z) - oB,
                nx, ny, nz, texIndex, cornerSky(pad, fx, fy, fz, axisA, axisB, p2x, p2y, p2z, cxW, cyW, czW),
                cornerBlk(pad, fx, fy, fz, axisA, axisB, p2x, p2y, p2z, cxW, cyW, czW, lamp), sunOccl);
        ptr = putVert(buf, ptr, p0x, p0y, p0z, coordOf(axisA, p0x, p0y, p0z) - oA, coordOf(axisB, p0x, p0y, p0z) - oB,
                nx, ny, nz, texIndex, cornerSky(pad, fx, fy, fz, axisA, axisB, p0x, p0y, p0z, cxW, cyW, czW),
                cornerBlk(pad, fx, fy, fz, axisA, axisB, p0x, p0y, p0z, cxW, cyW, czW, lamp), sunOccl);
        ptr = putVert(buf, ptr, p2x, p2y, p2z, coordOf(axisA, p2x, p2y, p2z) - oA, coordOf(axisB, p2x, p2y, p2z) - oB,
                nx, ny, nz, texIndex, cornerSky(pad, fx, fy, fz, axisA, axisB, p2x, p2y, p2z, cxW, cyW, czW),
                cornerBlk(pad, fx, fy, fz, axisA, axisB, p2x, p2y, p2z, cxW, cyW, czW, lamp), sunOccl);
        return putVert(buf, ptr, p3x, p3y, p3z, coordOf(axisA, p3x, p3y, p3z) - oA, coordOf(axisB, p3x, p3y, p3z) - oB,
                nx, ny, nz, texIndex, cornerSky(pad, fx, fy, fz, axisA, axisB, p3x, p3y, p3z, cxW, cyW, czW),
                cornerBlk(pad, fx, fy, fz, axisA, axisB, p3x, p3y, p3z, cxW, cyW, czW, lamp), sunOccl);
    }

    /** Пишет одну вершину (12 float) и возвращает новый указатель. */
    private static int putVert(float[] buf, int ptr,
                               float x, float y, float z, float u, float v,
                               int nx, int ny, int nz, float tex, float sky, float blk, float sun) {
        buf[ptr++] = x; buf[ptr++] = y; buf[ptr++] = z;
        buf[ptr++] = u; buf[ptr++] = v;
        buf[ptr++] = nx; buf[ptr++] = ny; buf[ptr++] = nz;
        buf[ptr++] = tex;
        buf[ptr++] = sky;
        buf[ptr++] = blk;
        buf[ptr++] = sun;
        return ptr;
    }

    private static float coordOf(int axis, float x, float y, float z) {
        return axis == 0 ? x : (axis == 1 ? y : z);
    }

    private static float cornerSky(Lighting.Pad pad, int fx, int fy, int fz, int axisA, int axisB,
                                   float px, float py, float pz, float cx, float cy, float cz) {
        return cornerLightSum(pad, fx, fy, fz, axisA, axisB, px, py, pz, cx, cy, cz, true) / 60.0f;
    }

    private static float cornerBlk(Lighting.Pad pad, int fx, int fy, int fz, int axisA, int axisB,
                                   float px, float py, float pz, float cx, float cy, float cz, boolean lamp) {
        if (lamp) return 1f;
        return cornerLightSum(pad, fx, fy, fz, axisA, axisB, px, py, pz, cx, cy, cz, false) / 60.0f;
    }

    private static int cornerLightSum(Lighting.Pad pad, int fx, int fy, int fz, int axisA, int axisB,
                                      float px, float py, float pz, float cx, float cy, float cz, boolean sky) {
        int sA = signAlong(px, py, pz, axisA, cx, cy, cz);
        int sB = signAlong(px, py, pz, axisB, cx, cy, cz);
        int sum = 0;
        for (int m = 0; m < 4; m++) {
            int a = fx, b = fy, c = fz;
            if ((m & 1) != 0) {
                if (axisA == 0) a += sA; else if (axisA == 1) b += sA; else c += sA;
            }
            if ((m & 2) != 0) {
                if (axisB == 0) a += sB; else if (axisB == 1) b += sB; else c += sB;
            }
            if (a < 0 || a >= pad.px || b < 0 || b >= pad.py || c < 0 || c >= pad.pz) continue;
            int idx = pad.idx(a, b, c);
            if (pad.blocks[idx] != 0) continue;
            sum += sky ? pad.skyAt(idx) : pad.blockLightAt(idx);
        }
        return sum;
    }

    /**
     * Затенение солнцем 0..1 для грани: луч от центра грани к солнцу через блоки пада.
     * Первый же твёрдый блок останавливает луч; полутень ≈ 2 ячейки у кромки тени.
     * Солнце ниже горизонта — 0.
     */
    private static float sunOcclusion(Lighting.Pad pad, float cx, float cy, float cz, int ox, int oz) {
        float sx = pad.sunX, sy = pad.sunY, sz = pad.sunZ;
        if (sy <= 1e-4f) return 0f; // солнце ниже горизонта — тени нет
        float len = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (len < 1e-4f) return 0f;
        float dx = sx / len, dy = sy / len, dz = sz / len;
        // Дальше 3 блоков полутень равна нулю (см. формулу ниже) — маршировать дальше нет смысла.
        final float STEP = 0.5f, MAXD = 3f;
        final int M = Lighting.MARGIN;
        float t = 0.25f;
        while (t <= MAXD) {
            int ax = ((int) Math.floor(cx + dx * t - ox)) + M;
            int ay = (int) Math.floor(cy + dy * t);
            int az = ((int) Math.floor(cz + dz * t - oz)) + M;
            if (ay >= pad.py) break; // выше мира — солнце видно
            if (ay >= 0 && ax >= 0 && ax < pad.px && az >= 0 && az < pad.pz
                    && pad.blocks[pad.idx(ax, ay, az)] != 0
                    && Lighting.opaque(pad.blocks[pad.idx(ax, ay, az)])) {
                float occ = Math.max(0f, Math.min(1f, (3f - t) / 2f));
                return 1f - occ;
            }
            t += STEP;
        }
        return 1f;
    }

    private static int signAlong(float px, float py, float pz, int axis, float cx, float cy, float cz) {
        float v = switch (axis) { case 0 -> px; case 1 -> py; default -> pz; };
        float c = switch (axis) { case 0 -> cx; case 1 -> cy; default -> cz; };
        return v > c ? 1 : -1;
    }

    public void render() {
        if (!uploadedToGPU) {
            uploadToGPU(); // Если еще не загрузили в GPU, загружаем прямо перед отрисовкой
        }
        if (uploadedVertexCount == 0 || !uploadedToGPU) return;

        glBindVertexArray(vao);
        glDrawArrays(GL_TRIANGLES, 0, uploadedVertexCount);
        glBindVertexArray(0);
    }

    /** Полупрозрачные грани (стекло) — рисуются отдельным проходом с блендингом. */
    public void renderTrans() {
        if (!uploadedToGPU || uploadedTransVertexCount == 0) return;
        glBindVertexArray(transVao);
        glDrawArrays(GL_TRIANGLES, 0, uploadedTransVertexCount);
        glBindVertexArray(0);
    }

    public boolean hasTrans() {
        return uploadedTransVertexCount > 0;
    }

    public void cleanup() {
        if (uploadedToGPU) {
            glDeleteBuffers(vbo);
            glDeleteVertexArrays(vao);
            if (transVbo != 0) glDeleteBuffers(transVbo);
            if (transVao != 0) glDeleteVertexArrays(transVao);
            uploadedToGPU = false;
        }
    }
}
