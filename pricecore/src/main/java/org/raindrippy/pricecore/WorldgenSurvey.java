package org.raindrippy.pricecore;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Counts how often each block occurs in a square of chunks around each dimension's spawn, so ores
 * nobody seeded by hand can be priced by rarity. Runs on the server thread a few chunks per tick
 * (chunk access is not thread-safe) and writes {@code pricecore/survey.json}:
 *
 * <pre>{"generated_at":..., "dimensions":{"minecraft:overworld":{"chunks":4225,
 *   "blocks":{"minecraft:iron_ore":{"count":123,"sum_y":4567}}}}}</pre>
 *
 * Chunks that do not exist yet are generated, so survey a pregenerated area or expect load. Run it
 * once per pack change; it is not run automatically.
 */
public final class WorldgenSurvey {
    private record Job(ServerLevel level, Deque<long[]> chunks, int total) {}

    private final MinecraftServer server;
    private final Logger log;
    private final Path outDir;
    private final Deque<Job> jobs = new ArrayDeque<>();
    private final Map<String, Map<String, long[]>> counts = new TreeMap<>();
    private final Map<String, Integer> chunkCounts = new TreeMap<>();
    private Consumer<String> reporter = s -> {};
    private Runnable onDone = () -> {};
    private int chunksPerTick = 2;
    private int done;
    private int total;

    public WorldgenSurvey(MinecraftServer server, Logger log, Path outDir) {
        this.server = server;
        this.log = log;
        this.outDir = outDir;
    }

    public boolean running() {
        return !jobs.isEmpty();
    }

    public String progress() {
        return running() ? done + "/" + total + " chunks" : "idle";
    }

    /** Queues a survey of {@code (2r+1)^2} chunks around spawn in each given level. */
    public void start(List<ServerLevel> levels, int radius, int perTick, Consumer<String> reporter, Runnable onDone) {
        this.onDone = onDone == null ? () -> {} : onDone;
        jobs.clear();
        counts.clear();
        chunkCounts.clear();
        this.reporter = reporter;
        this.chunksPerTick = Math.max(1, perTick);
        done = 0;
        total = 0;
        for (ServerLevel level : levels) {
            var spawn = level.getSharedSpawnPos();
            int cx = spawn.getX() >> 4;
            int cz = spawn.getZ() >> 4;
            Deque<long[]> q = new ArrayDeque<>();
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) q.add(new long[]{cx + dx, cz + dz});
            }
            total += q.size();
            jobs.add(new Job(level, q, q.size()));
        }
        reporter.accept("Surveying " + total + " chunks across " + levels.size() + " dimension(s), "
                + this.chunksPerTick + " per tick.");
    }

    /** Called every server tick; does a bounded slice of work. */
    public void tick() {
        if (jobs.isEmpty()) return;
        for (int i = 0; i < chunksPerTick && !jobs.isEmpty(); i++) {
            Job job = jobs.peek();
            long[] c = job.chunks().poll();
            if (c == null) {
                jobs.poll();
                continue;
            }
            scan(job.level(), (int) c[0], (int) c[1]);
            done++;
            if (done % 500 == 0) reporter.accept("Survey: " + done + "/" + total + " chunks.");
        }
        if (jobs.isEmpty()) finish();
    }

    private void scan(ServerLevel level, int cx, int cz) {
        String dim = level.dimension().location().toString();
        ChunkAccess chunk;
        try {
            chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, true);
        } catch (Throwable t) {
            return;
        }
        if (chunk == null) return;
        chunkCounts.merge(dim, 1, Integer::sum);
        Map<String, long[]> dimCounts = counts.computeIfAbsent(dim, k -> new HashMap<>());
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection section = sections[i];
            if (section == null || section.hasOnlyAir()) continue;
            int midY = (chunk.getSectionYFromSectionIndex(i) << 4) + 8;
            section.getStates().count((BlockState state, int n) -> {
                if (state.isAir()) return;
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                long[] acc = dimCounts.computeIfAbsent(id, k -> new long[2]);
                acc[0] += n;
                acc[1] += (long) n * midY;
            });
        }
    }

    private void finish() {
        JsonObject root = new JsonObject();
        root.addProperty("generated_at", Instant.now().toString());
        JsonObject dims = new JsonObject();
        counts.forEach((dim, blocks) -> {
            JsonObject d = new JsonObject();
            d.addProperty("chunks", chunkCounts.getOrDefault(dim, 0));
            JsonObject b = new JsonObject();
            new TreeMap<>(blocks).forEach((id, acc) -> {
                JsonObject e = new JsonObject();
                e.addProperty("count", acc[0]);
                e.addProperty("sum_y", acc[1]);
                b.add(id, e);
            });
            d.add("blocks", b);
            dims.add(dim, d);
        });
        root.add("dimensions", dims);
        try {
            Files.createDirectories(outDir);
            Path tmp = outDir.resolve("survey.json.tmp");
            Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(root), StandardCharsets.UTF_8);
            Files.move(tmp, outDir.resolve("survey.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            reporter.accept("Survey done: " + done + " chunks written to pricecore/survey.json.");
            log.info("[PriceCore] Worldgen survey written ({} chunks).", done);
        } catch (IOException e) {
            reporter.accept("Survey failed to write: " + e.getMessage());
            log.error("[PriceCore] Could not write survey.json", e);
        }
        counts.clear();
        reporter = s -> {};
        Runnable done = onDone;
        onDone = () -> {};
        done.run();
    }

    public void cancel() {
        jobs.clear();
        counts.clear();
    }

    static List<ServerLevel> allLevels(MinecraftServer server) {
        List<ServerLevel> out = new ArrayList<>();
        server.getAllLevels().forEach(out::add);
        return out;
    }
}
