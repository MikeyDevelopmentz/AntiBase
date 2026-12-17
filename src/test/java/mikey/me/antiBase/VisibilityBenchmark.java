package mikey.me.antiBase;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.protocol.world.chunk.impl.v_1_18.Chunk_v1_18;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import com.github.retrooper.packetevents.util.LogManager;
import org.bukkit.configuration.file.YamlConfiguration;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

import static org.mockito.Mockito.*;

/** Opt-in synthetic benchmark with no wall-clock assertions in the test suite. */
public final class VisibilityBenchmark {
    private static volatile long sink;

    public static void main(String[] args) {
        VisibilityScanner.BlockAccess cave = (x, y, z) -> Math.abs(x) <= 30 && Math.abs(z) <= 30 && y >= -60 && y <= -1 ? 0 : 1;
        System.out.println("== line-of-sight: two scans + delta");
        run("large-cave", cave);
        run("open-air", (x, y, z) -> 0);
        run("tunnel", (x, y, z) -> y >= -32 && y <= -29 && Math.abs(z) <= 2 ? 0 : 1);

        System.out.println("== connected (default mode): one full scan on a worker");
        VisibilityScanner.BlockAccess surface = (x, y, z) -> y >= 60 ? 0 : 1;
        for (int radius : new int[]{64, 96}) {
            measure("connected cave r=" + radius, 5, 11,
                    () -> ConnectedVisibilityScanner.scan(cave, 0.5, -30.5, 0.5, -64, 320, 0, radius));
            measure("connected sea level (y=62) r=" + radius, 5, 11,
                    () -> ConnectedVisibilityScanner.scan(surface, 0.5, 62.5, 0.5, -64, 320, 0, radius));
        }
        VisibilitySnapshot inCave = ConnectedVisibilityScanner.scan(cave, 0.5, -30.5, 0.5, -64, 320, 0, 64);

        System.out.println("== chunk masking: per player per chunk on netty threads");
        PacketEventsAPI<?> api = mock(PacketEventsAPI.class);
        ServerManager server = mock(ServerManager.class);
        when(server.getVersion()).thenReturn(ServerVersion.V_26_2);
        when(api.getServerManager()).thenReturn(server);
        when(api.getSettings()).thenReturn(new PacketEventsSettings());
        when(api.getLogManager()).thenReturn(mock(LogManager.class));
        PacketEvents.setAPI(api);
        try {
            AntiBase plugin = mock(AntiBase.class);
            when(plugin.clientViews()).thenReturn(new ClientViewTracker());
            when(plugin.interactions()).thenReturn(new InteractionVisibility());
            when(plugin.diagnostics()).thenReturn(new ConsoleDebug());
            PacketHandler handler = new PacketHandler(plugin, new BaseObfuscator(new YamlConfiguration(), Logger.getLogger("bench"), 0, 13));
            BaseChunk[] sections = new BaseChunk[24];
            for (int i = 0; i < sections.length; i++) {
                Chunk_v1_18 section = new Chunk_v1_18(ServerVersion.V_26_2.toClientVersion());
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    section.set(x, y, z, (x * 7 + y * 13 + z) % 23 == 0 ? 2 : 1);
                }
                sections[i] = section;
            }
            // Same chunk with the cave's real contents: the open part is CAVE_AIR (13) and the rest solid
            BaseChunk[] carved = new BaseChunk[24];
            for (int i = 0; i < carved.length; i++) {
                Chunk_v1_18 section = new Chunk_v1_18(ServerVersion.V_26_2.toClientVersion());
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    section.set(x, y, z, cave.blockAt(x, -64 + i * 16 + y, z) == 0 ? 13 : 1);
                }
                carved[i] = section;
            }
            Column near = new Column(0, 0, true, sections, new TileEntity[0]);
            Column cavern = new Column(0, 0, true, carved, new TileEntity[0]);
            Column far = new Column(40, 40, true, sections, new TileEntity[0]);
            ViewerState nothing = new ViewerState(UUID.randomUUID(), -64, true, 0, -30, 0, VisibilitySnapshot.EMPTY);
            ViewerState caving = new ViewerState(UUID.randomUUID(), -64, true, 0, -30, 0, inCave);
            measure("mask, nothing visible", 200, 400, () -> handler.maskColumn(near, nothing));
            measure("mask, far chunk while caving", 200, 400, () -> handler.maskColumn(far, caving));
            measure("mask, visible cave chunk (real contents)", 200, 400, () -> handler.maskColumn(cavern, caving));
            measure("mask, visible chunk all solid (worst case)", 200, 400, () -> handler.maskColumn(near, caving));
        } finally {
            PacketEvents.setAPI(null);
        }

        System.out.println("== chunk arrival: resend check for 4 arrived chunks");
        LongHashSet arrived = new LongHashSet(4);
        for (int i = 0; i < 4; i++) arrived.add(Coordinates.chunk(-1 + i, 0));
        measure("walk whole visible set (old)", 20, 50, () -> {
            long[] hits = {0};
            inCave.forEachTerrainBlock(key -> {
                if (arrived.contains(Coordinates.chunk(Coordinates.blockX(key) >> 4, Coordinates.blockZ(key) >> 4))) hits[0]++;
            });
            return hits[0];
        });
        measure("walk arrived columns only (new)", 20, 50, () -> {
            long[] hits = {0};
            arrived.forEach(chunk -> inCave.forEachTerrainBlockInColumn(Coordinates.chunkX(chunk), Coordinates.chunkZ(chunk),
                    -4, -1, key -> hits[0]++));
            return hits[0];
        });
    }

    private static void run(String name, VisibilityScanner.BlockAccess world) {
        for (int i = 0; i < 12; i++) measure(world);
        long[][] values = new long[15][];
        for (int i = 0; i < values.length; i++) values[i] = measure(world);
        long[] times = Arrays.stream(values).mapToLong(value -> value[0]).sorted().toArray();
        long[] bytes = Arrays.stream(values).mapToLong(value -> value[1]).sorted().toArray();
        long[] result = values[values.length - 1];
        System.out.printf(Locale.ROOT,
                "%s: twoScansMedianMs=%.3f allocatedKiB=%.1f visible=%d deltaRecords=%d airOnlyDeltas=%d%n",
                name, times[times.length / 2] / 1_000_000.0, bytes[bytes.length / 2] / 1024.0,
                result[2], result[3], result[4]);
    }

    private static long[] measure(VisibilityScanner.BlockAccess world) {
        var memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long beforeBytes = memory.getThreadAllocatedBytes(Thread.currentThread().threadId());
        long before = System.nanoTime();
        VisibilitySnapshot first = VisibilityScanner.scan(world, 0.5, -30.5, 0.5, -64, 320, 0, 64, 50000, 2000000);
        VisibilitySnapshot second = VisibilityScanner.scan(world, 0.8, -30.5, 0.5, -64, 320, 0, 64, 50000, 2000000);
        int[] deltas = {0, 0};
        second.forEachChangedBlock(first, key -> {
            deltas[0]++;
            if (world.blockAt(Coordinates.blockX(key), Coordinates.blockY(key), Coordinates.blockZ(key)) == 0) deltas[1]++;
        });
        sink = second.blockCount() + deltas[0];
        return new long[]{System.nanoTime() - before,
                memory.getThreadAllocatedBytes(Thread.currentThread().threadId()) - beforeBytes,
                second.blockCount(), deltas[0], deltas[1]};
    }

    private static void measure(String name, int warmup, int runs, Supplier<Object> work) {
        var memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().threadId();
        for (int i = 0; i < warmup; i++) sink += work.get().hashCode();
        long[] times = new long[runs], bytes = new long[runs];
        for (int i = 0; i < runs; i++) {
            long allocated = memory.getThreadAllocatedBytes(id), started = System.nanoTime();
            sink += work.get().hashCode();
            times[i] = System.nanoTime() - started;
            bytes[i] = memory.getThreadAllocatedBytes(id) - allocated;
        }
        Arrays.sort(times);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "%-40s median=%8.3f ms  p90=%8.3f ms  alloc=%9.1f KiB%n", name,
                times[runs / 2] / 1e6, times[(int) (runs * 0.9)] / 1e6, bytes[runs / 2] / 1024.0);
    }
}
