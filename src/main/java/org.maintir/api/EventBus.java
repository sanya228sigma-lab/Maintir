package org.maintir.api;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Шина событий: моды подписываются на события и меняют поведение игры,
 * не трогая исходники (никаких миксинов).
 *
 * Подписчики могут:
 *  - читать данные события;
 *  - отменять событие (патчинг старого поведения);
 *  - менять значения (патчинг нового).
 *
 * Приоритет: чем ниже число, тем раньше (HIGHEST=0 … LOWEST=1000).
 */
public final class EventBus {

    /** Уровни приоритета. */
    public static final int HIGHEST = 0;
    public static final int HIGH = 200;
    public static final int NORMAL = 500;
    public static final int LOW = 800;
    public static final int LOWEST = 1000;

    /** Подписчик одного типа событий. */
    public interface Listener<E> {
        void onEvent(E event);
    }

    private record Entry(Class<?> type, Listener<?> listener, int priority, Object owner, int order) {}

    private final List<Entry> listeners = new CopyOnWriteArrayList<>();
    private int orderCounter;

    /** Подписаться на событие. owner — для возможного отписка. */
    public <E> void subscribe(Class<E> type, Listener<E> listener, int priority, Object owner) {
        listeners.add(new Entry(type, listener, priority, owner, orderCounter++));
        sort();
    }

    public <E> void subscribe(Class<E> type, Listener<E> listener) {
        subscribe(type, listener, NORMAL, null);
    }

    /** Отписать всё, что подписал owner. */
    public void unsubscribeOwner(Object owner) {
        if (owner == null) return;
        listeners.removeIf(e -> e.owner() == owner);
        sort();
    }

    private void sort() {
        listeners.sort((a, b) -> {
            int c = Integer.compare(a.priority(), b.priority());
            return c != 0 ? c : Integer.compare(a.order(), b.order());
        });
    }

    /** Отправить событие всем подписчикам по очереди. */
    @SuppressWarnings("unchecked")
    public <E> E post(E event) {
        if (event == null) throw new IllegalArgumentException("Событие null");
        Class<?> type = event.getClass();
        for (Entry e : listeners) {
            if (!type.isAssignableFrom(e.type())) continue;
            ((Listener<E>) e.listener()).onEvent(event);
            if (event instanceof Cancellable c && c.isCancelled()) {
                break; // отменено — дальше не идём
            }
        }
        return event;
    }

    /** Число подписчиков (для отладки). */
    public int listenerCount() {
        return listeners.size();
    }

    public List<String> describe() {
        List<String> out = new ArrayList<>();
        for (Entry e : listeners) {
            out.add(e.priority() + " " + e.type().getSimpleName() + " <- "
                    + (e.owner() == null ? "?" : e.owner().toString()));
        }
        return out;
    }

    /** Событие, которое можно отменить. */
    public interface Cancellable {
        boolean isCancelled();

        void setCancelled(boolean cancelled);
    }
}