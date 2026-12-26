import org.maintir.world.fluid.FluidStore;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Headless-проверка геометрии воды: строит меши через приватный WaterRenderer.build
 * и смотрит, что вершины реально записаны и поверхность стоит на уровне моря.
 * javac -cp <classes> GeometryCheck.java && java -cp <classes> GeometryCheck
 */
public class GeometryCheck {

    public static void main(String[] args) throws Exception {
        FluidStore store = new FluidStore();

        // колонка A: вода y=30..39 (10 клеток) — до уровня моря 40
        for (int y = 30; y <= 39; y++) store.set(5, y, 7, FluidStore.MAX_LEVEL);
        // колонка B рядом: вода y=30..34 (ниже) — у A справа должен быть торец
        for (int y = 30; y <= 34; y++) store.set(6, y, 7, FluidStore.MAX_LEVEL);
        // колонка C: тонкая вода (уровень 3)
        store.set(8, 20, 7, 3);

        Class<?> wc = Class.forName("org.maintir.engine.WaterRenderer");
        Class<?> surfCls = null;
        for (Class<?> c : wc.getDeclaredClasses()) {
            if (c.getSimpleName().equals("Surface")) surfCls = c;
        }
        Constructor<?> ctor = surfCls.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object s = ctor.newInstance();
        Field countF = surfCls.getDeclaredField("count");
        countF.setAccessible(true);
        Field dataF = surfCls.getDeclaredField("data");
        dataF.setAccessible(true);

        Method build = wc.getDeclaredMethod("build", surfCls, byte[].class, int.class, int.class);
        build.setAccessible(true);
        byte[] levels = store.chunkLevels(0, 0);
        build.invoke(null, s, levels, 0, 0);

        int count = countF.getInt(s);
        float[] data = (float[]) dataF.get(s);

        System.out.println("вершин   = " + count + "  (граней " + count / 6 + ")");
        if (count == 0) {
            System.out.println("FAIL: геометрия пустая");
            return;
        }

        float maxY = -1e9f, minY = 1e9f;
        for (int i = 0; i < count; i++) {
            float y = data[i * 8 + 1];
            maxY = Math.max(maxY, y);
            minY = Math.min(minY, y);
        }
        System.out.println("диапазон Y = " + minY + " .. " + maxY + "   (уровень моря 40, дно 30)");

        int nonZero = 0;
        for (int i = 0; i < count * 8; i++) if (data[i] != 0f) nonZero++;
        System.out.println("ненулевых компонент = " + nonZero + " из " + (count * 8));

        System.out.print("первая вершина = (" + data[0] + ", " + data[1] + ", " + data[2] + ")");
        System.out.println("  uv=(" + data[3] + "," + data[4] + ") light=" + data[5]);

        boolean ok = count >= 6 && maxY == 40f && nonZero > count * 4 && data[1] == 30f;
        System.out.println(ok ? "OK: поверхность воды на y=40, меши записаны"
                              : "FAIL: проверь координаты/счётчик");
        if (!ok) System.exit(1);
    }
}
