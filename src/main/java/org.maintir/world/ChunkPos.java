package org.maintir.world;

public record ChunkPos(int x, int z) {
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ChunkPos chunkPos = (ChunkPos) o;
        return x == chunkPos.x && z == chunkPos.z;
    }

    @Override
    public int hashCode() {
        return x * 31 + z;
    }

    /** Упаковка в long — ключ карты чанков без аллокации объектов. */
    public static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    public long key() {
        return key(x, z);
    }
}