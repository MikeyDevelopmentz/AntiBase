package mikey.me.antiBase;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockDamageEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

// No redstone or right-click hooks: doors, trapdoors and gates are partial blocks
// whose open state never changes what a scan sees. Anything without an event
// is picked up by the periodic rescan
public final class MiningListener implements Listener {
    private final AntiBase plugin;
    private final BaseObfuscator obfuscator;

    public MiningListener(AntiBase plugin, BaseObfuscator obfuscator) {
        this.plugin = plugin;
        this.obfuscator = obfuscator;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(BlockBreakEvent event) {
        plugin.getMovementListener().protectInteraction(event.getPlayer(), event.getBlock(), "break", event.isCancelled());
        // Removing a block only opens space, so a scan that is already running can still land
        if (!event.isCancelled()) refreshNear(event.getBlock().getWorld(), List.of(event.getBlock()), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDamage(BlockDamageEvent event) {
        plugin.getMovementListener().protectInteraction(event.getPlayer(), event.getBlock(), "damage", event.isCancelled());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlace(BlockPlaceEvent event) {
        plugin.getMovementListener().protectInteraction(event.getPlayer(), event.getBlock(), "place", event.isCancelled());
        if (!event.isCancelled()) refreshNear(event.getBlock().getWorld(), List.of(event.getBlock()), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        refreshPiston(event, event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        refreshPiston(event, event.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        if (!event.isCancelled()) plugin.getMovementListener().queueExplosion(event.getLocation().getWorld(), event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!event.isCancelled()) plugin.getMovementListener().queueExplosion(event.getBlock().getWorld(), event.blockList());
    }

    private void refreshPiston(BlockPistonEvent event, List<Block> moved) {
        List<Block> blocks = new ArrayList<>(moved.size() + 1);
        blocks.add(event.getBlock());
        blocks.addAll(moved);
        // A pushed block can seal a passage
        refreshNear(event.getBlock().getWorld(), blocks, true);
    }

    /** Runs on the next scheduler tick, after the edit actually lands. */
    private void refreshNear(World world, Collection<Block> blocks, boolean closesSpace) {
        if (!plugin.isObfuscationEnabled() || world == null || obfuscator.isWorldBlacklisted(world)) return;
        boolean connected = obfuscator.usesConnectedRendering();
        List<Block> relevant = new ArrayList<>(blocks.size());
        for (Block block : blocks) {
            if (connected || block.getY() < (long) obfuscator.getHideBelowY() + obfuscator.getScanRadius()) relevant.add(block);
        }
        if (relevant.isEmpty()) return;
        double radius = obfuscator.getScanRadius() + 16;
        for (Player viewer : world.getPlayers()) {
            if (!affects(viewer, world, relevant, connected, radius)) continue;
            if (closesSpace) plugin.getMovementListener().invalidateVisibility(viewer);
            else plugin.getMovementListener().updateVisibility(viewer);
        }
    }

    private boolean affects(Player viewer, World world, List<Block> blocks, boolean connected, double radius) {
        if (connected) {
            Location eye = viewer.getEyeLocation();
            ConnectedVisibilityScanner.Window window = ConnectedVisibilityScanner.Window.around(eye.getX(), eye.getY(), eye.getZ(),
                    world.getMinHeight(), world.getMaxHeight(), obfuscator.getScanRadius());
            for (Block block : blocks) if (window.contains(block.getX(), block.getY(), block.getZ())) return true;
            return false;
        }
        Location position = viewer.getLocation();
        for (Block block : blocks) {
            double dx = position.getX() - block.getX(), dy = position.getY() - block.getY(), dz = position.getZ() - block.getZ();
            if (dx * dx + dy * dy + dz * dz <= radius * radius) return true;
        }
        return false;
    }
}
