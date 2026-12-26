package org.maintir.world;

/**
 * Пасхалки и аномалии особых сидов. Обычный сид — NORMAL, всё как прежде.
 *
 *  666  — проклятый мир: багровое небо, искажённые свиньи, пульсирующие блоки, шёпоты
 *  1337 — неон: фиолетово-зелёное небо,blocks светятся, лёгкое дрожание
 *  420  — «странный»: зелёный туман, день идёт в 4 раза медленнее
 *   13  — вечная ночь, синий туман
 *  777  — золото: тёплое небо, золотые свиньи, больше света
 *  999  — слепота: плотный серый туман, почти нет света
 */
public final class CursedWorld {

    public enum Kind {
        NORMAL, CURSED, NEON, WEIRD, DARK, GOLD, BLIND
    }

    private CursedWorld() {}

    public static Kind kindOf(long seed) {
        if (seed == 666L) return Kind.CURSED;
        if (seed == 1337L) return Kind.NEON;
        if (seed == 420L) return Kind.WEIRD;
        if (seed == 13L) return Kind.DARK;
        if (seed == 777L) return Kind.GOLD;
        if (seed == 999L) return Kind.BLIND;
        return Kind.NORMAL;
    }

    public static boolean isSpecial(long seed) {
        return kindOf(seed) != Kind.NORMAL;
    }

    // ---------------------------------------------------------------- небо и туман

    /** Окрашивает небо/туман мира под его аномалию. */
    public static void tintSky(Kind kind, org.joml.Vector3f sky) {
        switch (kind) {
            case CURSED -> {
                sky.x = Math.min(1.0f, sky.x * 0.55f + 0.24f);
                sky.y *= 0.16f;
                sky.z *= 0.14f;
            }
            case NEON -> {
                sky.x = Math.min(1.0f, sky.x * 0.55f + 0.10f);
                sky.y = Math.min(1.0f, sky.y * 0.70f + 0.14f);
                sky.z = Math.min(1.0f, sky.z * 0.90f + 0.30f);
            }
            case WEIRD -> {
                sky.x *= 0.55f;
                sky.y = Math.min(1.0f, sky.y * 1.05f + 0.05f);
                sky.z *= 0.60f;
            }
            case DARK -> {
                sky.x *= 0.18f;
                sky.y *= 0.20f;
                sky.z = Math.min(1.0f, sky.z * 0.35f + 0.03f);
            }
            case GOLD -> {
                sky.x = Math.min(1.0f, sky.x * 1.10f + 0.10f);
                sky.y = Math.min(1.0f, sky.y * 0.95f + 0.05f);
                sky.z *= 0.60f;
            }
            case BLIND -> {
                sky.x = sky.x * 0.35f + 0.22f;
                sky.y = sky.y * 0.35f + 0.22f;
                sky.z = sky.z * 0.35f + 0.24f;
            }
            default -> { }
        }
    }

    /** Дополнительное сжатие тумана (0 — как обычно, 1 — стена). */
    public static float fogBoost(Kind kind) {
        return switch (kind) {
            case WEIRD -> 0.55f;
            case DARK -> 0.45f;
            case BLIND -> 0.80f;
            case CURSED -> 0.25f;
            default -> 0.0f;
        };
    }

    /** Множитель яркости солнца (меньше 1 — мир темнее). */
    public static float sunScale(Kind kind) {
        return switch (kind) {
            case DARK -> 0.28f;
            case BLIND -> 0.45f;
            case NEON -> 0.80f;
            case GOLD -> 1.15f;
            case WEIRD -> 0.75f;
            default -> 1.0f;
        };
    }

    /** Множитель скорости суток. */
    public static float dayScale(Kind kind) {
        return switch (kind) {
            case WEIRD -> 0.25f;
            case DARK -> 0.0f;      // время стоит: вечная ночь
            case BLIND -> 0.5f;
            default -> 1.0f;
        };
    }

    /** Фиксированное время суток для мира или null — если время идёт normally. */
    public static Float fixedTimeOfDay(Kind kind) {
        return kind == Kind.DARK ? 0.78f : null;
    }

    // ---------------------------------------------------------------- блоки

    /** Дрожание геометрии блоков (0 — ровно). */
    public static float blockDistort(Kind kind) {
        return switch (kind) {
            case CURSED -> 0.045f;
            case NEON -> 0.022f;
            case WEIRD -> 0.012f;
            default -> 0.0f;
        };
    }

    /** Свечение блоков: добавляет свой цвет, минуя свет (0 — нет). */
    public static float blockEmissive(Kind kind) {
        return switch (kind) {
            case NEON -> 0.45f;
            case CURSED -> 0.30f;
            case GOLD -> 0.22f;
            default -> 0.0f;
        };
    }

    /** Цвет свечения блоков. */
    public static float[] emissiveColor(Kind kind) {
        return switch (kind) {
            case NEON -> new float[]{0.20f, 1.00f, 0.45f};
            case CURSED -> new float[]{1.00f, 0.10f, 0.08f};
            case GOLD -> new float[]{1.00f, 0.78f, 0.25f};
            case WEIRD -> new float[]{0.35f, 1.00f, 0.30f};
            default -> new float[]{0f, 0f, 0f};
        };
    }

    // ---------------------------------------------------------------- свиньи

    public static float pigDistortion(Kind kind) {
        return kind == Kind.CURSED ? 1.0f : 0.0f;
    }

    /** Оттенок кожи свиней. */
    public static float[] pigTint(Kind kind) {
        return switch (kind) {
            case CURSED -> new float[]{1.0f, 0.55f, 0.55f};
            case GOLD -> new float[]{1.0f, 0.92f, 0.60f};
            case NEON -> new float[]{0.80f, 1.0f, 0.85f};
            case DARK -> new float[]{0.70f, 0.75f, 0.95f};
            default -> new float[]{1.0f, 1.0f, 1.0f};
        };
    }

    /** Множитель поголовья свиней. */
    public static float pigPopulation(Kind kind) {
        return kind == Kind.BLIND ? 0.15f : 1.0f;
    }

    // ---------------------------------------------------------------- шёпоты

    private static final String[] CURSED_WHISPERS = {
            "ты один",
            "слышишь?",
            "не оборачивайся",
            "оно смотрит",
            "666",
            "беги",
            "мы видели тебя",
    };

    private static final String[] NEON_WHISPERS = {
            "1337",
            "светится изнутри",
            "не смотри вниз",
    };

    private static final String[] WEIRD_WHISPERS = {
            "время идёт иначе",
            "трава тянется",
            "запахло дождём",
    };

    private static final String[] DARK_WHISPERS = {
            "солнце не вернётся",
            "ты забыл, какой был день",
            "тишина",
    };

    private static final String[] GOLD_WHISPERS = {
            "золотое сияние",
            "кладут золото в землю",
    };

    private static final String[] BLIND_WHISPERS = {
            "туман",
            "ничего не видно",
            "кто ты",
    };

    /** Случайная реплика мира (для консоли). null — у обычного мира нет голоса. */
    public static String whisper(Kind kind, java.util.Random rnd) {
        String[] arr = switch (kind) {
            case CURSED -> CURSED_WHISPERS;
            case NEON -> NEON_WHISPERS;
            case WEIRD -> WEIRD_WHISPERS;
            case DARK -> DARK_WHISPERS;
            case GOLD -> GOLD_WHISPERS;
            case BLIND -> BLIND_WHISPERS;
            default -> null;
        };
        if (arr == null || arr.length == 0) return null;
        return arr[rnd.nextInt(arr.length)];
    }

    /** Интервал между шёпотами в секундах. */
    public static float whisperInterval(Kind kind) {
        return switch (kind) {
            case CURSED -> 9.0f;
            case NEON -> 10.0f;
            case BLIND -> 14.0f;
            default -> 14.0f;
        };
    }

    /** Сообщение при создании такого мира. */
    public static String greeting(Kind kind) {
        return switch (kind) {
            case CURSED -> "Ты ввёл сид 666. Небо стало красным. Свиньи... другие.";
            case NEON -> "Сид 1337. Мир светится изнутри.";
            case WEIRD -> "Сид 420. Время здесь идёт медленно, а туман зелёный.";
            case DARK -> "Сид 13. Солнце больше не поднимется.";
            case GOLD -> "Сид 777. Всё вокруг золотое.";
            case BLIND -> "Сид 999. Ничего не видно.";
            default -> null;
        };
    }
}