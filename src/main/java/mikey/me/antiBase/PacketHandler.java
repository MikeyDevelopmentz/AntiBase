package mikey.me.antiBase;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.DataPalette;
import com.github.retrooper.packetevents.protocol.world.chunk.palette.PaletteType;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

public final class PacketHandler extends PacketListenerAbstract {
    enum UpdateAction { REAL, CLEAR, SUPPRESS }
    private static final Set<PacketType.Play.Server> HANDLED = EnumSet.of(
            PacketType.Play.Server.CHUNK_DATA, PacketType.Play.Server.BLOCK_CHANGE,
            PacketType.Play.Server.MULTI_BLOCK_CHANGE, PacketType.Play.Server.BLOCK_ENTITY_DATA,
            PacketType.Play.Server.PLAYER_INFO_REMOVE, PacketType.Play.Server.UNLOAD_CHUNK,
            // These carry a block position and what happens there: chest lid, break progress, break particles
            PacketType.Play.Server.BLOCK_ACTION, PacketType.Play.Server.BLOCK_BREAK_ANIMATION,
            PacketType.Play.Server.EFFECT);
    private final BaseObfuscator obfuscator;
    private final AntiBase plugin;
    private final ClientViewTracker clients;
    private final InteractionVisibility interactions;
    private final ConsoleDebug debug;
    private final AtomicLong lastError = new AtomicLong();
    private volatile ClientVersion chunkVersion;

    public PacketHandler(AntiBase plugin, BaseObfuscator obfuscator) {
        super(PacketListenerPriority.HIGH);
        this.plugin = plugin;
        this.obfuscator = obfuscator;
        clients = plugin.clientViews();
        interactions = plugin.interactions();
        debug = plugin.diagnostics();
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) return;
        PacketTypeCommon type = event.getPacketType();
        if (!(type instanceof PacketType.Play.Server server) || !HANDLED.contains(server)) return;
        // Mining acks are not touched on purpose
        Player player = event.getPlayer();
        if (player == null) return;
        UUID playerId = player.getUniqueId();
        try {
            if (server == PacketType.Play.Server.PLAYER_INFO_REMOVE) {
                // Only our own hidePlayer removals get dropped, so the tab entry stays
                // A vanish plugin or a quit still removes the entry like normal
                WrapperPlayServerPlayerInfoRemove packet = new WrapperPlayServerPlayerInfoRemove(event);
                List<UUID> remaining = packet.getProfileIds().stream()
                        .filter(id -> !plugin.consumeTabRemoval(playerId, id)).toList();
                if (remaining.isEmpty()) event.setCancelled(true);
                else if (remaining.size() != packet.getProfileIds().size()) {
                    packet.setProfileIds(remaining);
                    event.markForReEncode(true);
                }
                return;
            }
            ViewerState state = plugin.getViewerState(playerId);
            if (state == null) {
                // Nothing registered yet (before join) means nothing was revealed yet either
                if (server == PacketType.Play.Server.UNLOAD_CHUNK || !plugin.isObfuscationEnabled()) return;
                state = untrackedState(player);
                if (state == null) return;
            }
            ClientViewTracker.View view = clients.get(playerId, state.worldId());
            if (server == PacketType.Play.Server.UNLOAD_CHUNK) {
                WrapperPlayServerUnloadChunk packet = new WrapperPlayServerUnloadChunk(event);
                if (view != null) event.getTasksAfterSend().add(() -> view.unload(packet.getChunkX(), packet.getChunkZ()));
                return;
            }
            if (!plugin.isObfuscationEnabled() || !state.protectedWorld()) return;
            ViewerState viewer = state;
            switch (server) {
                case CHUNK_DATA -> {
                    WrapperPlayServerChunkData packet = new WrapperPlayServerChunkData(event);
                    Column source = packet.getColumn();
                    if (source == null || source.getChunks() == null) return;
                    MaskedColumn masked = maskColumn(source, viewer, playerId);
                    packet.setColumn(masked.column());
                    event.markForReEncode(true);
                    if (view != null) event.getTasksAfterSend().add(() -> {
                        view.chunkSent(source.getX(), source.getZ(), masked.real());
                        MovementListener movement = plugin.getMovementListener();
                        if (movement != null && clients.get(playerId, viewer.worldId()) == view) {
                            movement.clientChunkSent(playerId, viewer.worldId(), source.getX(), source.getZ());
                        }
                    });
                    debug.count(playerId, ConsoleDebug.Metric.CHUNKS, 1);
                    debug.count(playerId, ConsoleDebug.Metric.MASKED_BLOCKS, masked.masked());
                }
                case BLOCK_CHANGE -> {
                    WrapperPlayServerBlockChange packet = new WrapperPlayServerBlockChange(event);
                    Vector3i position = packet.getBlockPosition();
                    UpdateAction action = updateAction(playerId, viewer, view, position.getX(), position.getY(), position.getZ());
                    recordDecision(playerId, viewer, position.getX(), position.getY(), position.getZ(), action, "single");
                    if (action == UpdateAction.SUPPRESS) event.setCancelled(true);
                    else {
                        if (action == UpdateAction.CLEAR) {
                            packet.setBlockID(obfuscator.getAirStateId());
                            event.markForReEncode(true);
                        }
                        afterBlock(event, view, position.getX(), position.getY(), position.getZ(), action);
                    }
                }
                case MULTI_BLOCK_CHANGE -> {
                    WrapperPlayServerMultiBlockChange packet = new WrapperPlayServerMultiBlockChange(event);
                    List<WrapperPlayServerMultiBlockChange.EncodedBlock> outgoing = new ArrayList<>();
                    for (WrapperPlayServerMultiBlockChange.EncodedBlock block : packet.getBlocks()) {
                        UpdateAction action = updateAction(playerId, viewer, view, block.getX(), block.getY(), block.getZ());
                        recordDecision(playerId, viewer, block.getX(), block.getY(), block.getZ(), action, "multi");
                        if (action == UpdateAction.SUPPRESS) continue;
                        outgoing.add(action == UpdateAction.CLEAR
                                ? new WrapperPlayServerMultiBlockChange.EncodedBlock(obfuscator.getAirStateId(),
                                        block.getX(), block.getY(), block.getZ()) : block);
                        afterBlock(event, view, block.getX(), block.getY(), block.getZ(), action);
                    }
                    if (outgoing.isEmpty()) event.setCancelled(true);
                    else {
                        packet.setBlocks(outgoing.toArray(WrapperPlayServerMultiBlockChange.EncodedBlock[]::new));
                        event.markForReEncode(true);
                    }
                }
                case BLOCK_ENTITY_DATA -> {
                    Vector3i position = new WrapperPlayServerBlockEntityData(event).getPosition();
                    dropIfHidden(event, playerId, viewer, position, ConsoleDebug.Metric.METADATA_DROPPED);
                }
                case BLOCK_ACTION -> dropIfHidden(event, playerId, viewer,
                        new WrapperPlayServerBlockAction(event).getBlockPosition(), ConsoleDebug.Metric.BLOCK_EVENTS_DROPPED);
                case BLOCK_BREAK_ANIMATION -> dropIfHidden(event, playerId, viewer,
                        new WrapperPlayServerBlockBreakAnimation(event).getBlockPosition(), ConsoleDebug.Metric.BLOCK_EVENTS_DROPPED);
                case EFFECT -> {
                    WrapperPlayServerEffect packet = new WrapperPlayServerEffect(event);
                    // Global events (wither spawn, end portal) are not tied to the block, and portal
                    // travel is sent to the traveller at 0,0,0, which says nothing about any block
                    if (!packet.isGlobalEvent() && packet.getType() != PORTAL_TRAVEL_EFFECT) {
                        dropIfHidden(event, playerId, viewer, packet.getPosition(), ConsoleDebug.Metric.BLOCK_EVENTS_DROPPED);
                    }
                }
                default -> { }
            }
        } catch (Exception | LinkageError exception) {
            // LinkageError too: a removed PacketEvents method must not kill chunk sending
            event.setCancelled(true);
            long now = System.nanoTime(), previous = lastError.get();
            if ((previous == 0 || now - previous > 10_000_000_000L) && lastError.compareAndSet(previous, now)) {
                plugin.getLogger().log(Level.SEVERE, "Cancelled a protected packet after an obfuscation error.", exception);
            }
        }
    }

    private static final int PORTAL_TRAVEL_EFFECT = 1032;

    private ViewerState untrackedState(Player player) {
        World world = player.getWorld();
        if (world == null) return null;
        return new ViewerState(world.getUID(), world.getMinHeight(), !obfuscator.isWorldBlacklisted(world),
                0, 0, 0, VisibilitySnapshot.EMPTY);
    }

    private void dropIfHidden(PacketSendEvent event, UUID player, ViewerState state, Vector3i position, ConsoleDebug.Metric metric) {
        if (position != null && shouldHide(player, state, position.getX(), position.getY(), position.getZ())) {
            event.setCancelled(true);
            debug.count(player, metric, 1);
        }
    }

    UpdateAction updateAction(UUID player, ViewerState state, ClientViewTracker.View view, int x, int y, int z) {
        if (!shouldHide(player, state, x, y, z)) return UpdateAction.REAL;
        // Suppressing is only safe if we actually sent a placeholder before. Revealed or unknown
        // blocks need AIR or the client keeps stale solid blocks, and cancelling alone is not enough
        return view != null && view.isKnownMasked(x, y, z) ? UpdateAction.SUPPRESS : UpdateAction.CLEAR;
    }

    private boolean shouldHide(UUID player, ViewerState state, int x, int y, int z) {
        return state.shouldHide(x, y, z, obfuscator.getHideBelowY())
                && (player == null || !interactions.allows(player, state.worldId(), x, y, z));
    }

    private void afterBlock(PacketSendEvent event, ClientViewTracker.View view, int x, int y, int z, UpdateAction action) {
        if (view != null && y < obfuscator.getHideBelowY()) {
            event.getTasksAfterSend().add(() -> view.blockSent(x, y, z, action == UpdateAction.REAL));
        }
    }

    private void recordDecision(UUID player, ViewerState state, int x, int y, int z, UpdateAction action, String packet) {
        ConsoleDebug.Metric metric = switch (action) {
            case REAL -> ConsoleDebug.Metric.REAL_UPDATES;
            case CLEAR -> ConsoleDebug.Metric.AIR_CLEARS;
            case SUPPRESS -> ConsoleDebug.Metric.SUPPRESSED_UPDATES;
        };
        debug.count(player, metric, 1);
        boolean interaction = interactions.allows(player, state.worldId(), x, y, z);
        if (interaction) debug.count(player, ConsoleDebug.Metric.INTERACTION_CORRECTIONS, 1);
        if (debug.accepts(player) && (interaction || action != UpdateAction.REAL)) {
            String message = "packet=" + packet + " world=" + state.worldId() + " pos=" + x + "," + y + "," + z
                    + " action=" + action + " scanVisible=" + state.visibility().isBlockVisible(x, y, z)
                    + " interaction=" + interaction;
            if (interactions.isPinned(player, state.worldId(), x, y, z)) debug.important(player, message);
            else if (action != UpdateAction.REAL) debug.sample(player, message);
        }
    }

    private ClientVersion chunkVersion() {
        ClientVersion version = chunkVersion;
        if (version == null) {
            // Sections are written in the server's format, and PacketEvents translates per client
            version = PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
            chunkVersion = version;
        }
        return version;
    }

    Column maskColumn(Column column, ViewerState state) { return maskColumn(column, state, null).column(); }

    private MaskedColumn maskColumn(Column column, ViewerState state, UUID player) {
        BaseChunk[] chunks = column.getChunks().clone();
        LongHashSet real = new LongHashSet(256);
        int hideBelow = obfuscator.getHideBelowY(), air = obfuscator.getAirStateId();
        int chunkX = column.getX(), chunkZ = column.getZ();
        InteractionVisibility.Lookup pins = player == null ? null : interactions.lookup(player, state.worldId());
        int maskedCount = 0;
        for (int index = 0; index < chunks.length; index++) {
            BaseChunk section = chunks[index];
            int baseY = state.minHeight() + index * 16;
            if (baseY >= hideBelow) break;
            if (section == null) continue;
            int sectionY = baseY >> 4;
            long[] visible = state.visibility().visibleBits(chunkX, sectionY, chunkZ);
            boolean pinned = pins != null && pins.touchesSection(chunkX, sectionY, chunkZ);
            DataPalette biomes = ((Chunk_v1_18) section).getBiomeData();
            if (state.protectedWorld() && visible == null && !pinned && baseY + 16 <= hideBelow) {
                // Nothing in this section can be shown, so skip 4096 reads and writes on the netty thread
                chunks[index] = airSection(biomes, air);
                maskedCount += 4096;
                continue;
            }
            long[] hidden = new long[64];
            int hiddenCount = 0;
            if (state.protectedWorld()) for (int i = 0; i < 4096; i++) {
                int y = baseY + (i >>> 8);
                if (y >= hideBelow) break; // Index order is y major, so the rest is above the cutoff
                if (visible != null && (visible[i >>> 6] & (1L << i)) != 0) continue;
                if (pinned && pins.allows((chunkX << 4) + (i & 15), y, (chunkZ << 4) + ((i >>> 4) & 15))) continue;
                hidden[i >>> 6] |= 1L << i;
                hiddenCount++;
            }
            maskedCount += hiddenCount;
            Chunk_v1_18 masked = hiddenCount == 0 ? null : airSection(biomes, air);
            for (int i = 0; i < 4096; i++) {
                if ((hidden[i >>> 6] & (1L << i)) != 0) continue;
                int x = i & 15, y = i >>> 8, z = (i >>> 4) & 15;
                int id = section.getBlockId(x, y, z);
                if (masked != null && id != air) masked.set(x, y, z, id);
                // Real air needs no record, since the client cannot tell it apart from a mask anyway
                if (baseY + y < hideBelow && !obfuscator.isAir(id)) {
                    real.add(Coordinates.block((chunkX << 4) + x, baseY + y, (chunkZ << 4) + z));
                }
            }
            if (masked != null) chunks[index] = masked;
        }
        TileEntity[] visibleEntities = Arrays.stream(column.getTileEntities())
                .filter(entity -> !hides(pins, state, (chunkX << 4) + entity.getX(), entity.getY(), (chunkZ << 4) + entity.getZ()))
                .toArray(TileEntity[]::new);
        return new MaskedColumn(new Column(chunkX, chunkZ, column.isFullChunk(),
                chunks, visibleEntities, column.getHeightmaps()), real, maskedCount);
    }

    /** A new palette maps index 0 to whatever gets written first, so writing AIR first makes every
     * cell nobody touches afterwards read as AIR. */
    private Chunk_v1_18 airSection(DataPalette biomes, int air) {
        Chunk_v1_18 section = new Chunk_v1_18(chunkVersion(), 0, PaletteType.CHUNK.create(), biomes);
        section.set(0, 0, 0, air);
        return section;
    }

    private boolean hides(InteractionVisibility.Lookup pins, ViewerState state, int x, int y, int z) {
        return state.shouldHide(x, y, z, obfuscator.getHideBelowY()) && (pins == null || !pins.allows(x, y, z));
    }

    private record MaskedColumn(Column column, LongHashSet real, int masked) { }
}
