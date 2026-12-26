package org.maintir.world;

import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * Подожжённые заряды и сами взрывы.
 *
 * Динамит — обычный блок: ПКМ по нему поджигает фитиль, блок остаётся на месте
 * и продолжает светиться искрами, а через пару секунд рвётся. Взрыв выбивает
 * сферу блоков (см. {@link World#explode}), калечит игрока и запускает
 * визуальные эффекты через {@link BlastListener}. Соседний динамит, попавший
 * в зону взрыва, детонирует с небольшой задержкой — получается цепная реакция.
 */
public final class Explosions {

    public enum Kind {
        /** Обычный динамит: небольшая воронка, быстрый огненный шар. */
        DYNAMITE(6.5f, 2.6f),
        /** Ядерный заряд: огромный кратер, грибовидное облако, вспышка и тряска. */
        NUCLEAR(34.0f, 5.0f);

        public final float radius;
        public final float fuse;

        Kind(float radius, float fuse) {
            this.radius = radius;
            this.fuse = fuse;
        }
    }

    /** Слушатель визуальных эффектов (Main подключает сюда ExplosionRenderer). */
    public interface BlastListener {
        void onBlast(float x, float y, float z, float radius, boolean nuclear, int destroyed);
    }

    /** Один подожжённый заряд. Координаты — мировая ячейка блока. */
    public static final class Charge {
        public final int x, y, z;
        public final Kind kind;
        public float fuse;

        Charge(int x, int y, int z, Kind kind, float fuse) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.kind = kind;
            this.fuse = fuse;
        }
    }

    private static final Explosions INSTANCE = new Explosions();

    public static Explosions get() {
        return INSTANCE;
    }

    private final List<Charge> charges = new ArrayList<>();
    private BlastListener listener;

    private Explosions() {}

    public void setListener(BlastListener listener) {
        this.listener = listener;
    }

    /** Активные заряды (для искр на фитиле). */
    public List<Charge> charges() {
        return Collections.unmodifiableList(charges);
    }

    /**
     * Поджигает динамит в указанной ячейке. Если там не динамит — ничего не делает.
     * @return true, если фитиль зажёгся
     */
    public boolean ignite(World world, int x, int y, int z) {
        if (!Blocks.isExplosive(world.getBlockAt(x, y, z))) return false;
        if (find(x, y, z) != null) return false;
        addCharge(x, y, z, Kind.DYNAMITE, Kind.DYNAMITE.fuse);
        return true;
    }

    /** Мгновенный взрыв в точке (консольные команды boom/nuke). */
    public void trigger(World world, Player player, float x, float y, float z, Kind kind) {
        detonate(world, player, x, y, z, kind);
    }

    /** Тик зарядов: отсчитывает фитиль и взрывает то, что догорело. */
    public void update(float dt, World world, Player player) {
        if (charges.isEmpty()) return;
        List<Charge> ready = null;
        Iterator<Charge> it = charges.iterator();
        while (it.hasNext()) {
            Charge c = it.next();
            c.fuse -= dt;
            if (c.fuse > 0f) continue;
            it.remove();
            if (ready == null) ready = new ArrayList<>();
            ready.add(c);
        }
        // Взрываем после обхода списка: detonate() может добавить новые заряды
        // (цепная реакция), а менять список во время итерации нельзя.
        if (ready != null) {
            for (Charge c : ready) {
                detonate(world, player, c.x + 0.5f, c.y + 0.5f, c.z + 0.5f, c.kind);
            }
        }
    }

    private void detonate(World world, Player player, float x, float y, float z, Kind kind) {
        boolean nuclear = kind == Kind.NUCLEAR;
        World.BlastResult result = world.explode(x, y, z, kind.radius, nuclear);

        if (listener != null) {
            listener.onBlast(x, y, z, kind.radius, nuclear, result.destroyed);
        }
        damagePlayer(player, x, y, z, kind);

        // Динамит рядом с эпицентром не исчезает бесследно — он детонирует следом.
        // Свой собственный блок в этот список не берём, иначе заряд взорвётся дважды.
        int ex = (int) Math.floor(x), ey = (int) Math.floor(y), ez = (int) Math.floor(z);
        for (int[] p : result.dynamites) {
            if (p[0] == ex && p[1] == ey && p[2] == ez) continue;
            if (find(p[0], p[1], p[2]) != null) continue;
            addCharge(p[0], p[1], p[2], Kind.DYNAMITE, 0.25f + (float) Math.random() * 0.65f);
        }
    }

    private void damagePlayer(Player player, float x, float y, float z, Kind kind) {
        if (player == null) return;
        Vector3f p = player.getPosition();
        double dx = p.x - x;
        double dy = (p.y + Player.HEIGHT * 0.5f) - y;
        double dz = p.z - z;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dist >= kind.radius) return;
        double t = 1.0 - dist / kind.radius;
        float dmg = (float) (Player.MAX_HP * t * t * (kind == Kind.NUCLEAR ? 1.35 : 0.6));
        player.damage(dmg);
    }

    private void addCharge(int x, int y, int z, Kind kind, float fuse) {
        charges.add(new Charge(x, y, z, kind, fuse));
    }

    private Charge find(int x, int y, int z) {
        for (Charge c : charges) {
            if (c.x == x && c.y == y && c.z == z) return c;
        }
        return null;
    }
}
