package mikey.me.antiBase;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class TabRemovalsTest {
    private final UUID viewer = UUID.randomUUID(), target = UUID.randomUUID();

    @Test void onlyExpectedRemovalIsDroppedOnce() {
        TabRemovals removals = new TabRemovals();
        assertFalse(removals.consume(viewer, target), "a vanish plugins removal must go through");
        removals.expect(viewer, target);
        assertFalse(removals.consume(target, viewer), "per viewer, not per pair in both directions");
        assertTrue(removals.consume(viewer, target));
        assertFalse(removals.consume(viewer, target), "the next removal is someone elses");
    }

    @Test void cancelledExpectationLetsTheNextRemovalThrough() {
        TabRemovals removals = new TabRemovals();
        removals.expect(viewer, target); // Paper never sent it, target not listed yet
        removals.cancel(viewer, target); // We showed them again
        assertFalse(removals.consume(viewer, target), "a vanish plugins removal later must go through");
        removals.cancel(target, viewer); // Nothing expected there, no harm
    }

    @Test void staleExpectationDoesNotEatLaterRemovals() {
        AtomicLong now = new AtomicLong(1_000);
        TabRemovals removals = new TabRemovals(now::get);
        removals.expect(viewer, target);
        now.addAndGet(5_000_000_001L); // No removal was sent, for example the target was not listed yet
        assertFalse(removals.consume(viewer, target));
    }

    @Test void quitDropsBothDirections() {
        TabRemovals removals = new TabRemovals();
        removals.expect(viewer, target);
        removals.expect(target, viewer);
        removals.remove(target);
        assertFalse(removals.consume(viewer, target));
        assertFalse(removals.consume(target, viewer));
    }
}
