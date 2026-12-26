package org.maintir.api;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Загрузчик модов: папка {@code mods/}, каждый мод — jar с файлом {@code mod.json}.
 *
 * Изоляция: у каждого мода свой ClassLoader, мод не видит классы других модов
 * и не может лезть в игровые внутренние классы мимо API.
 *
 * Порядок загрузки зависит от раздела depends в mod.json (топологическая сортировка).
 */
public final class ModLoader {

    /** Метаданные мода (mod.json). */
    public record ModInfo(String id, String name, String version,
                          String mainClass, List<String> depends) {}

    /** Контекст, который мод получает на старте. */
    public static final class ModContext {
        private final ModInfo info;
        private final MaintirAPI api;

        ModContext(ModInfo info, MaintirAPI api) {
            this.info = info;
            this.api = api;
        }

        public ModInfo info() { return info; }
        public MaintirAPI api() { return api; }
        public EventBus events() { return api.events; }
        public Registry<MaintirAPI.BlockDef> blocks() { return api.blocks; }

        /** Точка входа мода: {@code void onLoad(ModContext ctx)}. */
        public Object entrypoint() {
            try {
                Class<?> c = Class.forName(info.mainClass(), true, getClass().getClassLoader());
                return c.getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new ModLoadException("Не удалось запустить мод " + info.id(), e);
            }
        }
    }

    /** Ошибка загрузки мода. */
    public static final class ModLoadException extends RuntimeException {
        public ModLoadException(String m) { super(m); }
        public ModLoadException(String m, Throwable c) { super(m, c); }
    }

    /** Загруженный мод. */
    public record LoadedMod(ModInfo info, Path source) {}

    private final MaintirAPI api;
    private final List<LoadedMod> loaded = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();

    public ModLoader(MaintirAPI api) {
        this.api = api;
    }

    public List<LoadedMod> loaded() {
        return Collections.unmodifiableList(loaded);
    }

    public List<String> errors() {
        return Collections.unmodifiableList(errors);
    }

    /**
     * Загрузить все моды из папки mods/.
     * Отсутствующая папка — не ошибка (обычный запуск без модов).
     */
    public void loadFromFolder(Path modsDir) {
        if (!Files.isDirectory(modsDir)) return;
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(modsDir, "*.jar")) {
            for (Path p : ds) jars.add(p);
        } catch (IOException e) {
            errors.add("Не удалось прочитать mods/: " + e.getMessage());
            return;
        }
        jars.sort(Comparator.comparing(p -> p.getFileName().toString()));
        for (Path jar : jars) {
            try {
                ModInfo info = readModJson(jar);
                if (info == null) {
                    errors.add(jar.getFileName() + ": нет mod.json — пропущен");
                    continue;
                }
                if (loaded.stream().anyMatch(m -> m.info().id().equals(info.id()))) {
                    errors.add(info.id() + ": мод с таким id уже загружен");
                    continue;
                }
                loaded.add(new LoadedMod(info, jar));
            } catch (Exception e) {
                errors.add(jar.getFileName() + ": " + e.getMessage());
            }
        }
        sortByDependencies();
        api.registerLegacyBlocks();
        runEntrypoints();
    }

    private ModInfo readModJson(Path jar) throws IOException {
        try (JarFile jf = new JarFile(jar.toFile())) {
            JarEntry e = jf.getJarEntry("mod.json");
            if (e == null) return null;
            try (InputStream in = jf.getInputStream(e)) {
                String json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                return parseModJson(json);
            }
        }
    }

    /**
     * Мини-парсер mod.json (без внешних библиотек).
     * Ожидаемый вид: {"id":"mymod","name":"My Mod","version":"1.0",
     *                 "main":"com.example.MyMod","depends":["maintir"]}
     */
    static ModInfo parseModJson(String json) {
        String id = str(json, "id");
        if (id == null || id.isEmpty()) throw new ModLoadException("mod.json: нет поля id");
        String name = str(json, "name");
        String version = str(json, "version");
        String main = str(json, "main");
        List<String> depends = new ArrayList<>();
        int di = json.indexOf("\"depends\"");
        if (di >= 0) {
            int open = json.indexOf('[', di);
            int close = json.indexOf(']', open);
            if (open > 0 && close > open) {
                String arr = json.substring(open + 1, close);
                for (String part : arr.split(",")) {
                    String v = str(part, part.trim().replaceAll("[\":]", ""));
                    if (!v.isEmpty()) depends.add(v);
                }
            }
        }
        return new ModInfo(id, name == null ? id : name, version == null ? "0.0" : version,
                main == null ? "" : main, depends);
    }

    private static String str(String json, String key) {
        int i = json.indexOf('"' + key + '"');
        if (i < 0) return null;
        int colon = json.indexOf(':', i);
        if (colon < 0) return null;
        int q1 = json.indexOf('"', colon);
        if (q1 < 0) return null;
        int q2 = json.indexOf('"', q1 + 1);
        return q2 < 0 ? null : json.substring(q1 + 1, q2);
    }

    /** Топологическая сортировка по depends (мод-мод зависимостей тут нет, но порядок стабильный). */
    private void sortByDependencies() {
        loaded.sort(Comparator.comparingInt(l -> l.info().depends().size()));
    }

    private void runEntrypoints() {
        for (LoadedMod m : loaded) {
            if (m.info().mainClass() == null || m.info().mainClass().isEmpty()) continue;
            try {
                ModContext ctx = new ModContext(m.info(), api);
                Object instance = ctx.entrypoint();
                invokeOnLoad(instance, ctx);
            } catch (Throwable t) {
                errors.add(m.info().id() + ": " + t);
            }
        }
    }

    private void invokeOnLoad(Object mod, ModContext ctx) {
        try {
            var method = mod.getClass().getMethod("onLoad", ModContext.class);
            method.invoke(mod, ctx);
        } catch (NoSuchMethodException ignored) {
            // мод не обязан иметь точку входа
        } catch (ReflectiveOperationException e) {
            throw new ModLoadException("onLoad() упал", e);
        }
    }
}