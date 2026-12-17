package mikey.me.antiBase;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.github.retrooper.packetevents.util.LogManager;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayerConnectionListenerTest {
    @Test void joinRegistersBeforeTheFirstScan() {
        AntiBase plugin = mock(AntiBase.class);
        MovementListener movement = mock(MovementListener.class);
        when(plugin.getMovementListener()).thenReturn(movement);
        Player player = mock(Player.class);
        Location spawn = new Location(null, 0, -20, 0);
        when(player.getLocation()).thenReturn(spawn);
        new PlayerConnectionListener(plugin).onJoin(new PlayerJoinEvent(player, (Component) null));
        InOrder order = inOrder(plugin, movement);
        order.verify(plugin).updatePosition(player, spawn);
        order.verify(movement).updateVisibility(player);
    }

    @Test void quitClearsTheTabEntriesWeKept() {
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
        ServerManager versions = mock(ServerManager.class);
        when(versions.getVersion()).thenReturn(ServerVersion.V_26_2);
        when(api.getServerManager()).thenReturn(versions);
        when(api.getSettings()).thenReturn(new PacketEventsSettings());
        when(api.getLogManager()).thenReturn(mock(LogManager.class));
        PlayerManager packets = mock(PlayerManager.class);
        when(api.getPlayerManager()).thenReturn(packets);
        PacketEvents.setAPI(api);
        try {
            AntiBase plugin = mock(AntiBase.class);
            Server server = mock(Server.class);
            when(plugin.getServer()).thenReturn(server);
            Player leaving = mock(Player.class), hiding = mock(Player.class), seeing = mock(Player.class);
            UUID leavingId = UUID.randomUUID(), hidingId = UUID.randomUUID(), seeingId = UUID.randomUUID();
            when(leaving.getUniqueId()).thenReturn(leavingId);
            when(hiding.getUniqueId()).thenReturn(hidingId);
            when(seeing.getUniqueId()).thenReturn(seeingId);
            doReturn(List.of(leaving, hiding, seeing)).when(server).getOnlinePlayers();
            when(plugin.isHidden(hidingId, leavingId)).thenReturn(true);
            new PlayerConnectionListener(plugin).onQuit(new PlayerQuitEvent(leaving, (Component) null,
                    PlayerQuitEvent.QuitReason.DISCONNECTED));
            ArgumentCaptor<PacketWrapper<?>> sent = ArgumentCaptor.forClass(PacketWrapper.class);
            InOrder order = inOrder(plugin, packets);
            // Cleanup first, so our own tab filter cannot eat the manual removal
            order.verify(plugin).cleanupPlayer(leavingId);
            order.verify(packets).sendPacket(eq(hiding), sent.capture());
            assertEquals(List.of(leavingId), ((WrapperPlayServerPlayerInfoRemove) sent.getValue()).getProfileIds());
            verify(packets, never()).sendPacket(eq(seeing), any(PacketWrapper.class)); // Paper already handles those
        } finally {
            PacketEvents.setAPI(null);
        }
    }
}
