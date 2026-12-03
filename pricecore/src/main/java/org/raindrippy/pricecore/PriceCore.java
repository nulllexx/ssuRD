package org.raindrippy.pricecore;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * PriceCore: the mod-side half of the auto-priced shop. It only extracts; ServerSideUtils prices.
 *
 * <ul>
 *   <li>After the server starts, and after every {@code /reload} (so KubeJS/CraftTweaker recipe edits
 *       flow through), the graph is rebuilt off the server thread and written to
 *       {@code pricecore/graph.json.gz} if its fingerprint changed.</li>
 *   <li>{@code /pricecore dump} forces a write; {@code /pricecore survey [radius] [dimension]} runs the
 *       optional worldgen survey; {@code /pricecore status} reports progress.</li>
 * </ul>
 */
@Mod(PriceCore.MOD_ID)
public class PriceCore {
    public static final String MOD_ID = "pricecore";
    private static final Logger LOG = LogUtils.getLogger();

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "PriceCore-extract");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean rerun = new AtomicBoolean();
    private volatile boolean rerunForce;
    private volatile String lastStatus = "not run yet";
    private MinecraftServer server;
    private WorldgenSurvey survey;

    public PriceCore(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onDatapackSync);
        NeoForge.EVENT_BUS.addListener(this::onServerTick);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
    }

    static Path outputDir() {
        return FMLPaths.GAMEDIR.get().resolve("pricecore");
    }

    private void onServerStarted(ServerStartedEvent event) {
        server = event.getServer();
        survey = new WorldgenSurvey(server, LOG, outputDir());
        requestExtraction(false, s -> {});
        int devRadius = Integer.getInteger("pricecore.surveyRadius", 0);
        if (devRadius > 0) {
            // Dev/CI only: survey a small area too, then (with exitAfterDump) stop.
            MinecraftServer srv = server;
            survey.start(WorldgenSurvey.allLevels(srv), devRadius, 16, LOG::info,
                    Boolean.getBoolean("pricecore.exitAfterDump") ? () -> srv.halt(false) : null);
        }
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (survey != null) survey.cancel();
        server = null;
    }

    /** Fired with a null player once per data pack reload, after recipes and tags are in place. */
    private void onDatapackSync(OnDatapackSyncEvent event) {
        if (event.getPlayer() == null && server != null) requestExtraction(false, s -> {});
    }

    private void onServerTick(ServerTickEvent.Post event) {
        if (survey != null) survey.tick();
    }

    /**
     * Snapshots creative tabs on the server thread, then builds and writes the graph on the worker.
     * Requests arriving mid-run are coalesced into one follow-up run.
     */
    private void requestExtraction(boolean force, Consumer<String> reply) {
        MinecraftServer srv = server;
        if (srv == null) return;
        if (!running.compareAndSet(false, true)) {
            rerun.set(true);
            rerunForce |= force;
            reply.accept("Extraction already running; another run is queued.");
            return;
        }
        GraphExtractor extractor = new GraphExtractor(srv, LOG);
        GraphExtractor.TabSnapshot tabs = extractor.snapshotOnServerThread();
        worker.execute(() -> {
            long start = System.currentTimeMillis();
            try {
                var graph = extractor.buildGraph(tabs);
                var result = extractor.write(graph, outputDir(), force);
                long ms = System.currentTimeMillis() - start;
                lastStatus = (result.changed() ? "wrote " : "unchanged ") + result.path().getFileName()
                        + " (" + result.fingerprint().substring(0, 12) + ", " + ms + " ms)";
                LOG.info("[PriceCore] Graph {}", lastStatus);
                reply.accept("Graph " + lastStatus);
                if (Boolean.getBoolean("pricecore.exitAfterDump") && Integer.getInteger("pricecore.surveyRadius", 0) <= 0) {
                    // Dev/CI only: produce a graph from a throwaway server and stop.
                    MinecraftServer s = server;
                    if (s != null) s.execute(() -> s.halt(false));
                }
            } catch (Throwable t) {
                lastStatus = "failed: " + t;
                LOG.error("[PriceCore] Extraction failed", t);
                reply.accept("Extraction failed: " + t.getMessage());
            } finally {
                running.set(false);
                if (rerun.getAndSet(false)) {
                    boolean f = rerunForce;
                    rerunForce = false;
                    MinecraftServer s = server;
                    if (s != null) s.execute(() -> requestExtraction(f, r -> {}));
                }
            }
        });
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("pricecore")
                .requires(src -> src.hasPermission(3))
                .then(Commands.literal("dump").executes(ctx -> {
                    reply(ctx, "Extracting graph...");
                    requestExtraction(true, msg -> serverReply(ctx, msg));
                    return 1;
                }))
                .then(Commands.literal("status").executes(ctx -> {
                    reply(ctx, "Graph: " + lastStatus + (running.get() ? " (running)" : ""));
                    reply(ctx, "Survey: " + (survey == null ? "unavailable" : survey.progress()));
                    return 1;
                }))
                .then(Commands.literal("survey")
                        .executes(ctx -> startSurvey(ctx, 32, null))
                        .then(Commands.literal("cancel").executes(ctx -> {
                            if (survey != null) survey.cancel();
                            reply(ctx, "Survey cancelled.");
                            return 1;
                        }))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(1, 256))
                                .executes(ctx -> startSurvey(ctx, IntegerArgumentType.getInteger(ctx, "radius"), null))
                                .then(Commands.argument("dimension", DimensionArgument.dimension())
                                        .executes(ctx -> startSurvey(ctx, IntegerArgumentType.getInteger(ctx, "radius"),
                                                DimensionArgument.getDimension(ctx, "dimension")))))));
    }

    private int startSurvey(CommandContext<CommandSourceStack> ctx, int radius, ServerLevel only) {
        if (survey == null) return 0;
        if (survey.running()) {
            reply(ctx, "A survey is already running (" + survey.progress() + "). Use /pricecore survey cancel.");
            return 0;
        }
        List<ServerLevel> levels = only != null ? List.of(only) : WorldgenSurvey.allLevels(server);
        survey.start(levels, radius, 2, msg -> serverReply(ctx, msg), null);
        return 1;
    }

    private static void reply(CommandContext<CommandSourceStack> ctx, String msg) {
        ctx.getSource().sendSuccess(() -> Component.literal("[PriceCore] " + msg), false);
    }

    /** Replies from the worker thread go back through the server thread. */
    private void serverReply(CommandContext<CommandSourceStack> ctx, String msg) {
        MinecraftServer s = server;
        if (s != null) s.execute(() -> reply(ctx, msg));
    }
}
