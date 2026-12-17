package mikey.me.antiBase;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MiningListenerTest {
    private AntiBase plugin;
    private MovementListener movement;
    private BaseObfuscator obfuscator;
    private World world;
    private Player near, far;

    @BeforeEach
    void setUp() {
        plugin = mock(AntiBase.class);
        movement = mock(MovementListener.class);
        obfuscator = mock(BaseObfuscator.class);
        world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(plugin.getMovementListener()).thenReturn(movement);
        when(plugin.isObfuscationEnabled()).thenReturn(true);
        when(obfuscator.getScanRadius()).thenReturn(32);
        near = viewer(4, -8, 0);
        far = viewer(500, -8, 0);
        when(world.getPlayers()).thenReturn(List.of(near, far));
    }

    @Test void noRedstoneOrRightClickHooks() {
        for (Method method : MiningListener.class.getMethods()) {
            if (!method.isAnnotationPresent(EventHandler.class)) continue;
            Class<?> event = method.getParameterTypes()[0];
            assertNotEquals(BlockRedstoneEvent.class, event);
            assertNotEquals(PlayerInteractEvent.class, event);
        }
        assertTrue(Arrays.stream(MiningListener.class.getMethods()).anyMatch(m -> m.isAnnotationPresent(EventHandler.class)));
    }

    @Test void pistonInvalidatesOnlyViewersInRange() {
        Block piston = block(2, -8, 0), pushed = block(3, -8, 0);
        BlockPistonExtendEvent event = new BlockPistonExtendEvent(piston, List.of(pushed), BlockFace.EAST);
        new MiningListener(plugin, obfuscator).onPistonExtend(event);
        verify(movement).invalidateVisibility(near);
        verify(movement, never()).invalidateVisibility(far);
        verify(movement, never()).updateVisibility(any());
    }

    @Test void connectedModeUsesTheScanWindow() {
        when(obfuscator.usesConnectedRendering()).thenReturn(true);
        Block piston = block(60, 200, 0); // Way above the cutoff, still counts in connected mode
        new MiningListener(plugin, obfuscator).onPistonExtend(new BlockPistonExtendEvent(piston, List.of(), BlockFace.UP));
        verify(movement, never()).invalidateVisibility(any());
        Block inside = block(10, -8, 0);
        new MiningListener(plugin, obfuscator).onPistonExtend(new BlockPistonExtendEvent(inside, List.of(), BlockFace.UP));
        verify(movement).invalidateVisibility(near);
        verify(movement, never()).invalidateVisibility(far);
    }

    @Test void blacklistedOrDisabledDoesNothing() {
        when(obfuscator.isWorldBlacklisted(world)).thenReturn(true);
        new MiningListener(plugin, obfuscator).onPistonExtend(new BlockPistonExtendEvent(block(2, -8, 0), List.of(), BlockFace.UP));
        when(obfuscator.isWorldBlacklisted(world)).thenReturn(false);
        when(plugin.isObfuscationEnabled()).thenReturn(false);
        new MiningListener(plugin, obfuscator).onPistonExtend(new BlockPistonExtendEvent(block(2, -8, 0), List.of(), BlockFace.UP));
        verifyNoInteractions(movement);
    }

    private Player viewer(double x, double y, double z) {
        Player player = mock(Player.class);
        when(player.getLocation()).thenReturn(new Location(world, x, y, z));
        when(player.getEyeLocation()).thenReturn(new Location(world, x, y + 1.62, z));
        return player;
    }

    private Block block(int x, int y, int z) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        return block;
    }
}
