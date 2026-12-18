package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;

/** 每个登录窗口独享。状态变更只在 JavaFX 线程执行，网络响应必须仍对应当前请求实例。 */
final class SeatMapState {
    record Key(String room, LocalDateTime start) {}
    record Request(Key key, List<Seat> cached) {}
    record Schedule(LocalDate date, List<Slot> slots) {}

    private final LinkedHashMap<Key, List<Seat>> cache = new LinkedHashMap<>(32, 0.75f, true);
    private Request loading;

    Request begin(String room, LocalDateTime start) {
        Key key = new Key(room, start);
        if (loading != null && key.equals(loading.key())) return null;
        loading = new Request(key, cache.get(key));
        return loading;
    }

    boolean complete(Request request, List<Seat> seats) {
        if (!finish(request)) return false;
        cache.put(request.key(), List.copyOf(seats));
        if (cache.size() > 32) cache.remove(cache.keySet().iterator().next());
        return true;
    }

    boolean finish(Request request) {
        if (request != loading) return false;
        loading = null;
        return true;
    }

    void invalidate() {
        cache.clear();
        loading = null;
    }

    static Schedule schedule(LocalDateTime now, Function<LocalDate, List<Slot>> fetch) {
        LocalDate today = now.toLocalDate();
        for (LocalDate date : List.of(today, today.plusDays(1))) {
            List<Slot> available = fetch.apply(date).stream()
                    .filter(slot -> date.atTime(slot.start()).isAfter(now))
                    .sorted(Comparator.comparing(Slot::start)).toList();
            if (!available.isEmpty()) return new Schedule(date, available);
        }
        return new Schedule(today, List.of());
    }
}
