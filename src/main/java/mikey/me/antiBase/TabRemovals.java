package mikey.me.antiBase;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Tab removals our own hidePlayer is about to cause. Only those get dropped from the packet,
 * so a vanish plugin or a quit still removes the entry like normal. */
final class TabRemovals {
    private static final long EXPIRY_NANOS = 5_000_000_000L;
    private final Map<UUID, Map<UUID, Long>> pending = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    TabRemovals() { this(System::nanoTime); }
    TabRemovals(LongSupplier clock) { this.clock = clock; }

    /** Server thread only, called right before hidePlayer. */
    void expect(UUID viewer, UUID target) {
        Map<UUID, Long> targets = pending.computeIfAbsent(viewer, key -> new ConcurrentHashMap<>());
        long now = clock.getAsLong();
        targets.values().removeIf(deadline -> deadline - now <= 0);
        targets.put(target, now + EXPIRY_NANOS);
    }

    /** Called from packet threads. Returns true at most once per expect, and never after it goes stale. */
    boolean consume(UUID viewer, UUID target) {
        Map<UUID, Long> targets = pending.get(viewer);
        if (targets == null) return false;
        Long deadline = targets.remove(target);
        return deadline != null && deadline - clock.getAsLong() > 0;
    }

    /** Cancel when our hide was undone before its packet showed up, or when Paper never sent one
     * because the target was not listed yet. A leftover must not swallow another plugin's removal later. */
    void cancel(UUID viewer, UUID target) {
        Map<UUID, Long> targets = pending.get(viewer);
        if (targets != null) targets.remove(target);
    }

    void remove(UUID player) {
        pending.remove(player);
        pending.values().forEach(targets -> targets.remove(player));
    }

    void clear() { pending.clear(); }
}
