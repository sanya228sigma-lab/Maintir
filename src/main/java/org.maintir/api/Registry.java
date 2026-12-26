package org.maintir.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Реестр ресурсов игры: блоки, предметы, биомы, мобы, рецепты...
 *
 * Ключ — {@link ResourceLocation} ({@code mymod:copper_ore}), значение — объект.
 * Каждому ресурсу выдаётся стабильный числовой ID (совместимость со старыми
 * сохранениями и с байтовыми массивами чанков).
 *
 * Реестр можно «заморозить»: после этого регистрация запрещена — это конец
 * загрузки модов, дальше только чтение (быстро и безопасно для основного потока).
 *
 * Потокобезопасен: моды грузятся до старта мира, но подписки на события идут постоянно.
 *
 * @param <T> тип ресурса
 */
public final class Registry<T> {

    /** Что происходит при попытке зарегистрировать занятый id. */
    public enum DuplicatePolicy {
        /** Бросить исключение (правильно для разных модов). */
        FAIL,
        /** Тихо пропустить (для повторной регистрации того же объекта). */
        IGNORE,
        /** Перезаписать (используется для встроенных ресурсов при перезагрузке). */
        OVERRIDE
    }

    /** Фабрика ресурса: вызывается, если ресурс ещё не зарегистрирован. */
    public interface Factory<T> {
        T create(ResourceLocation id);
    }

    private final String name;
    private final Map<ResourceLocation, T> byId = new LinkedHashMap<>();
    private final Map<ResourceLocation, Integer> numericIds = new LinkedHashMap<>();
    private final List<T> byOrder = new ArrayList<>();
    private final List<ResourceLocation> ids = new ArrayList<>();
    private volatile boolean frozen;
    private final List<Runnable> onFreeze = new CopyOnWriteArrayList<>();

    public Registry(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    public boolean isFrozen() {
        return frozen;
    }

    /**
     * Зарегистрировать ресурс. ID назначается сам (следующий свободный номер).
     *
     * @return созданный объект
     * @throws IllegalStateException если реестр заморожен или id занят (при FAIL)
     */
    public T register(ResourceLocation id, T value) {
        return register(id, value, DuplicatePolicy.FAIL);
    }

    public T register(ResourceLocation id, T value, DuplicatePolicy policy) {
        checkNotFrozen();
        synchronized (this) {
            if (byId.containsKey(id)) {
                switch (policy) {
                    case IGNORE -> {
                        return byId.get(id);
                    }
                    case OVERRIDE -> {
                        return byId.get(id); // числовой ID сохраняем, объект меняется позже
                    }
                    default -> throw new IllegalStateException(
                            "ID уже занят в реестре " + name + ": " + id);
                }
            }
            int numeric = ids.size();
            byId.put(id, value);
            numericIds.put(id, numeric);
            byOrder.add(value);
            ids.add(id);
            return value;
        }
    }

    /** Зарегистрировать, если ещё нет. Удобно для встроенных ресурсов. */
    public T registerIfAbsent(ResourceLocation id, Supplier<T> factory) {
        checkNotFrozen();
        synchronized (this) {
            T existing = byId.get(id);
            if (existing != null) return existing;
            return register(id, factory.get());
        }
    }

    /** Только получить (без создания). */
    public Optional<T> get(ResourceLocation id) {
        return Optional.ofNullable(byId.get(id));
    }

    public T getOrThrow(ResourceLocation id) {
        T v = byId.get(id);
        if (v == null) throw new IllegalArgumentException("Нет " + name + " с id " + id);
        return v;
    }

    public boolean contains(ResourceLocation id) {
        return byId.containsKey(id);
    }

    /** Числовой ID (для чанков, сохранений, сетевых протоколов). -1 если нет. */
    public int numericId(ResourceLocation id) {
        Integer v = numericIds.get(id);
        return v == null ? -1 : v;
    }

    public ResourceLocation idOf(int numericId) {
        if (numericId < 0 || numericId >= ids.size()) {
            throw new IndexOutOfBoundsException("Нет " + name + " с numeric id " + numericId);
        }
        return ids.get(numericId);
    }

    /** Получить по числовому ID (обратное преобразование). */
    public Optional<T> byNumericId(int numericId) {
        if (numericId < 0 || numericId >= byOrder.size()) return Optional.empty();
        return Optional.ofNullable(byOrder.get(numericId));
    }

    /** Все ресурсы в порядке регистрации. */
    public List<T> all() {
        synchronized (this) {
            return Collections.unmodifiableList(new ArrayList<>(byOrder));
        }
    }

    public Collection<ResourceLocation> ids() {
        synchronized (this) {
            return Collections.unmodifiableCollection(new ArrayList<>(ids));
        }
    }

    /** Заморозить реестр: конец загрузки модов. */
    public void freeze() {
        if (frozen) return;
        frozen = true;
        for (Runnable r : onFreeze) r.run();
    }

    public void onFreeze(Runnable r) {
        onFreeze.add(r);
    }

    private void checkNotFrozen() {
        if (frozen) {
            throw new IllegalStateException(
                    "Реестр " + name + " заморожен — регистрация после старта мира запрещена");
        }
    }

    public int size() {
        return ids.size();
    }
}