package mikey.me.antiBase;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HideOwnersTest {
    /** Matches CraftPlayer's shape, with the field on a superclass as in the real class. */
    static class FakeCraftPlayer {
        private final Map<UUID, Set<WeakReference<Plugin>>> invertedVisibilityEntities = new HashMap<>();
    }

    static class FakeSubclass extends FakeCraftPlayer { }

    private final Plugin self = mock(Plugin.class), vanish = mock(Plugin.class);
    private final HideOwners owners = new HideOwners(self, null);
    private final UUID target = UUID.randomUUID();

    @Test void onlyOurOwnHideIsNotSomeoneElses() {
        FakeCraftPlayer viewer = new FakeSubclass();
        assertEquals(false, owners.hiddenByOthers(viewer, target), "nobody hides them");
        Set<WeakReference<Plugin>> hiders = new HashSet<>();
        hiders.add(new WeakReference<>(self));
        viewer.invertedVisibilityEntities.put(target, hiders);
        assertEquals(false, owners.hiddenByOthers(viewer, target));
        hiders.add(new WeakReference<>(vanish));
        assertEquals(true, owners.hiddenByOthers(viewer, target));
    }

    @Test void pluginlessHideCountsAsSomeoneElse() {
        FakeCraftPlayer viewer = new FakeCraftPlayer();
        Set<WeakReference<Plugin>> hiders = new HashSet<>();
        hiders.add(null); // Deprecated hidePlayer(Player) without a plugin
        viewer.invertedVisibilityEntities.put(target, hiders);
        assertEquals(true, owners.hiddenByOthers(viewer, target));
    }

    @Test void unreadableStateIsUnknown() {
        assertNull(owners.hiddenByOthers(new Object(), target));
        assertNull(owners.hiddenByOthers(mock(Player.class), target));
    }

    @Test void hiddenByDefaultTargetsFollowCanSee() {
        Player viewer = mock(Player.class), hidden = mock(Player.class);
        when(hidden.isVisibleByDefault()).thenReturn(false);
        when(viewer.canSee(hidden)).thenReturn(false);
        assertEquals(true, owners.hiddenByOthers(viewer, hidden));
        when(viewer.canSee(hidden)).thenReturn(true); // Some plugin shows them to this viewer
        assertEquals(false, owners.hiddenByOthers(viewer, hidden));
    }
}
