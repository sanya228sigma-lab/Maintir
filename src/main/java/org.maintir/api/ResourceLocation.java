package org.maintir.api;

import java.util.Locale;
import java.util.Objects;

/**
 * Идентификатор ресурса вида {@code namespace:path}.
 * Namespace — кто владеет ресурсом (maintir, mymod...), path — имя внутри неймспейса.
 * Модерам больше не нужно знать числовые ID блоков.
 *
 * Пример: {@code maintir:stone}, {@code mymod:copper_ore}.
 */
public final class ResourceLocation implements Comparable<ResourceLocation> {

    /** Неймспейс самой игры. */
    public static final String GAME_NS = "maintir";

    /** Путь по умолчанию, если модер не указал namespace (считается, что это его мод). */
    public static final String DEFAULT_NS = GAME_NS;

    private final String namespace;
    private final String path;

    private ResourceLocation(String namespace, String path) {
        this.namespace = namespace;
        this.path = path;
    }

    // ------------------------------------------------------------------ создание

    /** Разбирает {@code ns:path}; если двоеточия нет — подставляет defaultNamespace. */
    public static ResourceLocation of(String id) {
        return parse(id, DEFAULT_NS);
    }

    /** Разбирает {@code ns:path}; если двоеточия нет — подставляется defaultNamespace. */
    public static ResourceLocation parse(String id, String defaultNamespace) {
        Objects.requireNonNull(id, "id");
        String s = id.trim().toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon < 0) {
            return new ResourceLocation(check(defaultNamespace, "namespace"), check(s, "path"));
        }
        return new ResourceLocation(check(s.substring(0, colon), "namespace"),
                check(s.substring(colon + 1), "path"));
    }

    public static ResourceLocation of(String namespace, String path) {
        return new ResourceLocation(check(namespace.toLowerCase(Locale.ROOT), "namespace"),
                check(path.toLowerCase(Locale.ROOT), "path"));
    }

    /** Идентификатор в пространстве игры: {@code maintir:stone}. */
    public static ResourceLocation mine(String path) {
        return of(GAME_NS, path);
    }

    private static String check(String v, String what) {
        if (v == null || v.isEmpty()) throw new IllegalArgumentException("Пустой " + what);
        for (char c : v.toCharArray()) {
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '/' || c == ':';
            if (!ok) {
                throw new IllegalArgumentException(
                        "Недопустимый символ '" + c + "' в " + what + ": " + v);
            }
        }
        return v;
    }

    // ------------------------------------------------------------------ доступ

    public String namespace() {
        return namespace;
    }

    public String path() {
        return path;
    }

    /** Имя без префикса — для отображения и поиска в реестре. */
    public String getPath() {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    public boolean isFromGame() {
        return namespace.equals(GAME_NS);
    }

    public ResourceLocation withPath(String newPath) {
        return of(namespace, newPath);
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ResourceLocation other)) return false;
        return namespace.equals(other.namespace) && path.equals(other.path);
    }

    @Override
    public int hashCode() {
        return namespace.hashCode() * 31 + path.hashCode();
    }

    @Override
    public int compareTo(ResourceLocation o) {
        int c = namespace.compareTo(o.namespace);
        return c != 0 ? c : path.compareTo(o.path);
    }
}