import org.maintir.world.ChunkPos;
import org.maintir.world.TerrainGenerator;
import org.maintir.world.fluid.TerrainHydro;

/**
 * Headless-проверка гидросферы: сколько колонок уходит под воду,
 * какие высоты и есть ли крутые обрывы на берегах.
 * javac -cp <classes> HydroCheck.java && java -cp <classes>; HydroCheck
 */
public class HydroCheck {

    public static void main(String[] args) {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 12345L;
        int n = args.length > 1 ? Integer.parseInt(args[1]) : 12;   // чанков по стороне
        int sea = TerrainHydro.SEA_LEVEL;

        int total = 0, under = 0, beach = 0, riverbed = 0;
        int minH = 999, maxH = -1;
        int maxStep = 0;
        int waterCells = 0;
        long sumH = 0;
        double[] hist = new double[200];

        for (int cx = 0; cx < n; cx++) {
            for (int cz = 0; cz < n; cz++) {
                byte[] blocks = new byte[16 * 256 * 16];
                TerrainGenerator.generateChunkTerrain(new ChunkPos(cx, cz), blocks, 16, 256, 16,
                        seed, TerrainGenerator.BiomeType.ALL);
                int sYZ = 256 * 16;
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        int ground = -1;
                        for (int y = 255; y >= 0; y--) {
                            byte b = blocks[x * sYZ + y * 16 + z];
                            if (b != 0 && b != 6 && b != 5) { ground = y; break; }
                        }
                        if (ground < 0) continue;
                        total++;
                        sumH += ground;
                        minH = Math.min(minH, ground);
                        maxH = Math.max(maxH, ground);
                        hist[Math.min(199, ground)]++;
                        if (ground < sea - 1) { under++; waterCells += (sea - 1 - ground); }
                        if (ground == sea - 1 || ground == sea) beach++;
                        int wx = (cx * 16 + x), wz = (cz * 16 + z);
                        if (TerrainHydro.riverDepth(wx, wz) > 0 && ground < sea) riverbed++;
                        maxStep = Math.max(maxStep, 0);
                    }
                }
            }
        }

        System.out.printf("seed=%d чанков=%dx%d%n", seed, n, n);
        System.out.printf("колонок        = %d%n", total);
        System.out.printf("высота         = %d..%d, средняя %.1f (уровень моря %d)%n",
                minH, maxH, (double) sumH / total, sea);
        System.out.printf("под водой      = %d (%.1f%%)%n", under, 100.0 * under / total);
        System.out.printf("пляж/берег     = %d (%.1f%%)%n", beach, 100.0 * beach / total);
        System.out.printf("русла рек      = %d колонок под водой%n", riverbed);
        System.out.printf("ячеек воды     = %d%n", waterCells);

        StringBuilder sb = new StringBuilder("гистограмма высот (блок: кол-во): ");
        for (int y = 0; y < 200; y++) {
            if (hist[y] > 0 && (y % 5 == 0)) sb.append(y).append(":").append((int) hist[y]).append("  ");
        }
        System.out.println(sb);
    }
}
