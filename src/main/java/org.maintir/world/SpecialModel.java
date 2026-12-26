package org.maintir.world;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Минимальный загрузчик моделей Blockbench (format_version 1.21.x) без внешних зависимостей.
 * Берёт только боксы: элементы "elements[].from/to" в 16-долевой сетке клетки →
 * доли блока 0..1. Вращения поддерживаются только при angle == 0 (у нашей мебели так).
 * При загрузке считает внутренние перекрытия модели: грань бокса, полностью
 * накрытая копланарной гранью другого бокса, помечается скрытой (иначе z-fight
 * между, например, верхом ножки и низом столешницы).
 */
public final class SpecialModel {
    public static final class Box {
        public final float x0, y0, z0, x1, y1, z1;
        public boolean occludeUp, occludeDown, occludeXp, occludeXm, occludeZp, occludeZm;
        /** Поворот, который НЕ удалось свернуть в bbox (угол не кратен 90°): градусы. */
        public float rotAngle;
        /** Ось поворота: 0 — X, 1 — Y, 2 — Z (только при rotAngle != 0). */
        public int rotAxis;
        /** Точка поворота в долях блока (0..1). */
        public float rotX, rotY, rotZ;
        /** Индекс текстуры модели ("#0", "#1", ...); -1 — нет данных (мебель). */
        public int texIndex = -1;

        Box(float x0, float y0, float z0, float x1, float y1, float z1) {
            this.x0 = x0; this.y0 = y0; this.z0 = z0;
            this.x1 = x1; this.y1 = y1; this.z1 = z1;
        }
    }

    private final String resource;
    private final List<Box> boxes;

    private SpecialModel(String resource, List<Box> boxes) {
        this.resource = resource;
        this.boxes = boxes;
        computeOcclusions();
    }

    public List<Box> boxes() {
        return boxes;
    }

    public String resource() {
        return resource;
    }

    /** Максимум float, который может уйти в буфер на меш одного такого блока. */
    public static int maxFloats(byte id) {
        SpecialModel m = load(Blocks.modelResource(id));
        if (m == null || m.boxes.isEmpty()) return 24 * 12;
        return m.boxes.size() * 6 * 6 * 12; // до 6 граней × 6 вершин × 12 чисел
    }

    /**
     * Внутренние перекрытия: грань бокса скрыта, если найдётся другой бокс,
     * чья копланарная грань лежит в той же плоскости и полностью накрывает её по касательным осям.
     */
    private void computeOcclusions() {
        final float E = 1e-4f;
        List<Box> all = boxes;
        for (Box b : all) {
            for (Box o : all) {
                if (o == b) continue;
                if (Math.abs(o.y0 - b.y1) <= E
                        && o.x0 <= b.x0 + E && o.x1 >= b.x1 - E
                        && o.z0 <= b.z0 + E && o.z1 >= b.z1 - E) b.occludeUp = true;
                if (Math.abs(o.y1 - b.y0) <= E
                        && o.x0 <= b.x0 + E && o.x1 >= b.x1 - E
                        && o.z0 <= b.z0 + E && o.z1 >= b.z1 - E) b.occludeDown = true;
                if (Math.abs(o.x0 - b.x1) <= E
                        && o.y0 <= b.y0 + E && o.y1 >= b.y1 - E
                        && o.z0 <= b.z0 + E && o.z1 >= b.z1 - E) b.occludeXp = true;
                if (Math.abs(o.x1 - b.x0) <= E
                        && o.y0 <= b.y0 + E && o.y1 >= b.y1 - E
                        && o.z0 <= b.z0 + E && o.z1 >= b.z1 - E) b.occludeXm = true;
                if (Math.abs(o.z0 - b.z1) <= E
                        && o.x0 <= b.x0 + E && o.x1 >= b.x1 - E
                        && o.y0 <= b.y0 + E && o.y1 >= b.y1 - E) b.occludeZp = true;
                if (Math.abs(o.z1 - b.z0) <= E
                        && o.x0 <= b.x0 + E && o.x1 >= b.x1 - E
                        && o.y0 <= b.y0 + E && o.y1 >= b.y1 - E) b.occludeZm = true;
            }
        }
    }

    // ---------------------------------------------------------------- кэш

    private static final ConcurrentHashMap<String, SpecialModel> CACHE = new ConcurrentHashMap<>();

    public static SpecialModel load(String resource) {
        if (resource == null) return null;
        SpecialModel cached = CACHE.get(resource);
        if (cached != null) return cached;
        try {
            byte[] data;
            try (InputStream in = SpecialModel.class.getResourceAsStream(resource)) {
                if (in == null) {
                    System.err.println("SpecialModel: не найдено " + resource);
                    return null;
                }
                data = in.readAllBytes();
            }
            SpecialModel m = parse(new String(data, StandardCharsets.UTF_8), resource);
            if (m != null) CACHE.put(resource, m);
            return m;
        } catch (Exception e) {
            System.err.println("SpecialModel: ошибка чтения " + resource + ": " + e);
            return null;
        }
    }

    // ---------------------------------------------------------------- парсер

    /** Парсит JSON. Возвращает Map/List/Double/String/Boolean/null. */
    private static Object parseValue(String s, int[] i) {
        while (i[0] < s.length() && Character.isWhitespace(s.charAt(i[0]))) i[0]++;
        if (i[0] >= s.length()) return null;
        char c = s.charAt(i[0]);
        if (c == '{') return parseObject(s, i);
        if (c == '[') return parseArray(s, i);
        if (c == '"') return parseString(s, i);
        if (c == 't' || c == 'f' || c == 'n') {
            if (s.startsWith("true", i[0]))  { i[0] += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i[0])) { i[0] += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i[0]))  { i[0] += 4; return null; }
            return null;
        }
        return parseNumber(s, i);
    }

    private static Map<String, Object> parseObject(String s, int[] i) {
        Map<String, Object> map = new LinkedHashMap<>();
        i[0]++; // '{'
        while (true) {
            while (i[0] < s.length() && Character.isWhitespace(s.charAt(i[0]))) i[0]++;
            if (i[0] >= s.length()) break;
            if (s.charAt(i[0]) == '}') { i[0]++; break; }
            String key = parseString(s, i);
            while (i[0] < s.length() && Character.isWhitespace(s.charAt(i[0]))) i[0]++;
            if (i[0] < s.length() && s.charAt(i[0]) == ':') i[0]++;
            Object val = parseValue(s, i);
            map.put(key, val);
            while (i[0] < s.length() && Character.isWhitespace(s.charAt(i[0]))) i[0]++;
            if (i[0] < s.length() && s.charAt(i[0]) == ',') i[0]++;
        }
        return map;
    }

    private static List<Object> parseArray(String s, int[] i) {
        List<Object> list = new ArrayList<>();
        i[0]++; // '['
        while (true) {
            while (i[0] < s.length() && Character.isWhitespace(s.charAt(i[0]))) i[0]++;
            if (i[0] >= s.length()) break;
            if (s.charAt(i[0]) == ']') { i[0]++; break; }
            list.add(parseValue(s, i));
            while (i[0] < s.length() && Character.isWhitespace(s.charAt(i[0]))) i[0]++;
            if (i[0] < s.length() && s.charAt(i[0]) == ',') i[0]++;
        }
        return list;
    }

    private static String parseString(String s, int[] i) {
        i[0]++; // '"'
        StringBuilder sb = new StringBuilder();
        while (i[0] < s.length()) {
            char c = s.charAt(i[0]++);
            if (c == '"') break;
            if (c == '\\' && i[0] < s.length()) {
                char e = s.charAt(i[0]++);
                switch (e) {
                    case 'n' -> sb.append('\n');
                    case 't' -> sb.append('\t');
                    case 'r' -> sb.append('\r');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (i[0] + 4 <= s.length()) {
                            sb.append((char) Integer.parseInt(s.substring(i[0], i[0] + 4), 16));
                            i[0] += 4;
                        }
                    }
                    default -> sb.append(e);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Double parseNumber(String s, int[] i) {
        int start = i[0];
        if (i[0] < s.length() && s.charAt(i[0]) == '-') i[0]++;
        while (i[0] < s.length() && (Character.isDigit(s.charAt(i[0])) || s.charAt(i[0]) == '.')) i[0]++;
        if (i[0] < s.length() && (s.charAt(i[0]) == 'e' || s.charAt(i[0]) == 'E')) {
            i[0]++;
            if (i[0] < s.length() && (s.charAt(i[0]) == '+' || s.charAt(i[0]) == '-')) i[0]++;
            while (i[0] < s.length() && Character.isDigit(s.charAt(i[0]))) i[0]++;
        }
        return Double.parseDouble(s.substring(start, i[0]));
    }

    @SuppressWarnings("unchecked")
    private static SpecialModel parse(String text, String resource) throws Exception {
        int[] i = { 0 };
        Object root = parseValue(text, i);
        if (!(root instanceof Map)) return null;
        List<Box> boxes = new ArrayList<>();
        Object elements = ((Map<String, Object>) root).get("elements");
        if (!(elements instanceof List)) return null;
        for (Object el : (List<Object>) elements) {
            if (!(el instanceof Map)) continue;
            Map<String, Object> em = (Map<String, Object>) el;
            double[] from = vec3(em, "from");
            double[] to = vec3(em, "to");
            if (from == null || to == null) continue;

            // Поворот элемента на угол, кратный 90° (спинка стула). Такие повороты
            // оставляют бокс осесимметричным: поворачиваем 8 углов вокруг центра и
            // берём их bounding box. Иные повороты игнорируются (мебель без них).
            double[] rot = rotation(em);
            double[] pendingRot = null;
            if (rot != null) {
                double a = Math.toRadians(rot[3]);
                double c = Math.cos(a), s = Math.sin(a);
                double ox = rot[0], oy = rot[1], oz = rot[2];
                int[] ax = new int[]{ (int) rot[4], (int) rot[5], (int) rot[6] };
                boolean zeroAxis = true;
                for (int t = 0; t < ax.length; t++) if (ax[t] != 0) zeroAxis = false;
                boolean rightAngled = Math.abs(a % (Math.PI / 2)) < 1e-6;
                if (!zeroAxis && rightAngled) {
                    double[] corners = {
                            from[0], to[0],
                            from[1], to[1],
                            from[2], to[2]
                    };
                    double minX = Double.POSITIVE_INFINITY, minY = minX, minZ = minX;
                    double maxX = Double.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
                    for (int cxi = 0; cxi < 2; cxi++) {
                        for (int cyi = 0; cyi < 2; cyi++) {
                            for (int czi = 0; czi < 2; czi++) {
                                double x = corners[cxi], y = corners[2 + cyi], z = corners[4 + czi];
                                x -= ox; y -= oy; z -= oz;
                                double rx, ry, rz;
                                if (ax[0] != 0) {
                                    ry = y * c - z * s; rz = y * s + z * c; rx = x;
                                } else if (ax[1] != 0) {
                                    rx = x * c + z * s; rz = -x * s + z * c; ry = y;
                                } else {
                                    rx = x * c - y * s; ry = x * s + y * c; rz = z;
                                }
                                x = rx + ox; y = ry + oy; z = rz + oz;
                                minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
                                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
                            }
                        }
                    }
                    from = new double[]{ minX, minY, minZ };
                    to = new double[]{ maxX, maxY, maxZ };
                } else if (!zeroAxis) {
                    // Угол не кратен 90° (кирка в руке, наклон -15°): бокс остаётся
                    // исходным, поворот применит рендерер (см. HandRenderer).
                    pendingRot = new double[]{ rot[3], rot[4], rot[5], rot[6],
                            rot[0] / 16.0, rot[1] / 16.0, rot[2] / 16.0 };
                }
            }

                if (from[0] > to[0]) { double t = from[0]; from[0] = to[0]; to[0] = t; }
            if (from[1] > to[1]) { double t = from[1]; from[1] = to[1]; to[1] = t; }
            if (from[2] > to[2]) { double t = from[2]; from[2] = to[2]; to[2] = t; }
            Box box = new Box((float) (from[0] / 16.0), (float) (from[1] / 16.0), (float) (from[2] / 16.0),
                              (float) (to[0] / 16.0), (float) (to[1] / 16.0), (float) (to[2] / 16.0));
            if (pendingRot != null) {
                box.rotAngle = (float) pendingRot[0];
                box.rotAxis = (int) pendingRot[1];
                box.rotX = (float) pendingRot[4];
                box.rotY = (float) pendingRot[5];
                box.rotZ = (float) pendingRot[6];
                pendingRot = null;
            }
            box.texIndex = textureIndex(em);
            boxes.add(box);
        }
        if (boxes.isEmpty()) return null;
        Collections.sort(boxes, (a, b) -> Float.compare(
                (b.x1 - b.x0) * (b.z1 - b.z0) * (b.y1 - b.y0),
                (a.x1 - a.x0) * (a.z1 - a.z0) * (a.y1 - a.y0)));
        return new SpecialModel(resource, boxes);
    }

    /** Индекс текстуры модели из первой грани с валидным "#N" (0/1/...); иначе -1. */
    private static int textureIndex(Map<String, Object> em) {
        Object f = em.get("faces");
        if (!(f instanceof Map)) return -1;
        for (Object v : ((Map<?, ?>) f).values()) {
            if (!(v instanceof Map)) continue;
            Object t = ((Map<?, ?>) v).get("texture");
            if (!(t instanceof String)) continue;
            String s = ((String) t).trim();
            if (!s.startsWith("#")) continue;
            String num = s.substring(1);
            if (num.isEmpty() || !num.chars().allMatch(Character::isDigit)) continue;
            return Integer.parseInt(num);
        }
        return -1;
    }

    private static double[] vec3(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof List)) return null;
        List<?> l = (List<?>) v;
        if (l.size() < 3) return null;
        double[] r = new double[3];
        for (int k = 0; k < 3; k++) {
            if (!(l.get(k) instanceof Number)) return null;
            r[k] = ((Number) l.get(k)).doubleValue();
        }
        return r;
    }

    /**
     * Поворот элемента: {originX, originY, originZ, angleDeg, axisFlagX, axisFlagY, axisFlagZ}.
     * Поддерживается строго одна ось; иначе возвращается null (без поворота).
     * Форматы: {"angle": N, "axis": "x"|"y"|"z", "origin": [...]}
     *           {"x": N, "y": 0, "z": 0, "origin": [...]}
     */
    private static double[] rotation(Map<String, Object> em) {
        Object r = em.get("rotation");
        if (!(r instanceof Map)) return null;
        Map<?, ?> rm = (Map<?, ?>) r;

        double ox = 8.0, oy = 8.0, oz = 8.0;
        if (rm.get("origin") instanceof List) {
            double[] o = numbers((List<?>) rm.get("origin"));
            if (o != null) { ox = o[0]; oy = o[1]; oz = o[2]; }
        }

        double angle = 0;
        int axisX = 0, axisY = 0, axisZ = 0;
        Object ang = rm.get("angle");
        if (ang instanceof Number) {
            angle = ((Number) ang).doubleValue();
            Object ax = rm.get("axis");
            if (ax instanceof String) {
                switch (((String) ax).charAt(0)) {
                    case 'x' -> axisX = 1;
                    case 'y' -> axisY = 1;
                    case 'z' -> axisZ = 1;
                    default -> { return null; }
                }
            }
        } else {
            if (rm.get("x") instanceof Number) {
                angle = ((Number) rm.get("x")).doubleValue();
                if (Math.abs(angle) > 1e-6) axisX = 1;
            }
            if (rm.get("y") instanceof Number) {
                double v = ((Number) rm.get("y")).doubleValue();
                if (Math.abs(v) > 1e-6) { angle = v; axisY = 1; axisX = 0; }
            }
            if (rm.get("z") instanceof Number) {
                double v = ((Number) rm.get("z")).doubleValue();
                if (Math.abs(v) > 1e-6) { angle = v; axisZ = 1; axisX = 0; axisY = 0; }
            }
        }
        if (axisX + axisY + axisZ != 1) return null;
        return new double[]{ ox, oy, oz, angle, axisX, axisY, axisZ };
    }

    private static double[] numbers(List<?> l) {
        if (l.size() < 3) return null;
        double[] r = new double[3];
        for (int k = 0; k < 3; k++) {
            if (!(l.get(k) instanceof Number)) return null;
            r[k] = ((Number) l.get(k)).doubleValue();
        }
        return r;
    }
}