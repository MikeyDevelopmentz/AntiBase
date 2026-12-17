package mikey.me.antiBase;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Reads which plugins hide an entity from a viewer. Bukkit has no API for this, and the distinction
 * matters: our own hide keeps the tab entry, while a vanish plugin's hide removes it. CraftBukkit
 * stores this in CraftPlayer.invertedVisibilityEntities. If unreadable, callers fall back to the
 * vanish metadata flag. Not final so tests can stub what Bukkit reports.
 */
class HideOwners {
    private static final String FIELD = "invertedVisibilityEntities";
    private static final ClassValue<Optional<Field>> FIELDS = new ClassValue<>() {
        @Override
        protected Optional<Field> computeValue(Class<?> type) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                try {
                    Field field = current.getDeclaredField(FIELD);
                    if (!Map.class.isAssignableFrom(field.getType())) return Optional.empty();
                    field.setAccessible(true);
                    return Optional.of(field);
                } catch (NoSuchFieldException ignored) {
                } catch (RuntimeException exception) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        }
    };

    private final Plugin self;
    private final Logger logger;
    private volatile boolean warned;

    HideOwners(Plugin self, Logger logger) {
        this.self = self;
        this.logger = logger;
    }

    /** Must run on the viewer and target region thread. Returns null if Bukkit's hide state cannot be read. */
    Boolean hiddenByOthers(Player viewer, Player target) {
        // When hidden by default, the map records who shows the entity instead of who hides it
        if (!target.isVisibleByDefault()) return !viewer.canSee(target);
        return hiddenByOthers((Object) viewer, target.getUniqueId());
    }

    Boolean hiddenByOthers(Object viewer, UUID target) {
        Map<?, ?> hides = hides(viewer);
        if (hides == null) return null;
        if (!(hides.get(target) instanceof Collection<?> owners)) return false;
        for (Object owner : owners) {
            // A null entry is the deprecated plugin-less hidePlayer, a cleared reference an unloaded plugin
            Object plugin = owner instanceof Reference<?> reference ? reference.get() : owner;
            if (plugin != self) return true;
        }
        return false;
    }

    private Map<?, ?> hides(Object viewer) {
        Optional<Field> field = FIELDS.get(viewer.getClass());
        try {
            if (field.isPresent() && field.get().get(viewer) instanceof Map<?, ?> map) return map;
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        if (!warned && logger != null && viewer.getClass().getName().startsWith("org.bukkit.craftbukkit")) {
            warned = true;
            logger.warning("Could not read which plugins hide a player, vanish detection falls back to the \"vanished\" metadata flag.");
        }
        return null;
    }
}
