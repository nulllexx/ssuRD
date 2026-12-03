package org.raindrippy.pricecore;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootTable;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.CreativeModeTabRegistry;
import net.neoforged.neoforgespi.language.IModInfo;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Reads the game's real data -- registries, tags, every recipe type, fluids and loot tables -- into
 * the graph ServerSideUtils prices ({@code pricecore/graph.json.gz}, schema 1).
 *
 * <p>The extractor deliberately does no pricing and no recipe interpretation beyond what vanilla's
 * {@link Recipe} interface offers. Every recipe also carries its codec JSON ({@code raw}), so the
 * plugin's per-mod adapters read Create, Mekanism, Thermal etc. without this mod depending on them,
 * and new recipe shapes are handled by changing (and unit-testing) plain Java on the plugin side.
 *
 * <p>Split into {@link #snapshotOnServerThread} (creative tabs, which mutate tab state while they are
 * rebuilt) and {@link #buildGraph} (read-only registry access, safe off-thread once the server has
 * started and data packs are loaded).
 */
public final class GraphExtractor {
    public static final int SCHEMA = 1;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private final MinecraftServer server;
    private final Logger log;

    public GraphExtractor(MinecraftServer server, Logger log) {
        this.server = server;
        this.log = log;
    }

    /** What must be read on the server thread: creative tab contents (rebuilding them mutates the tabs). */
    public record TabSnapshot(JsonArray tabs, Map<ResourceLocation, List<String>> itemTabs) {}

    public TabSnapshot snapshotOnServerThread() {
        JsonArray tabs = new JsonArray();
        Map<ResourceLocation, List<String>> itemTabs = new LinkedHashMap<>();
        RegistryAccess access = server.registryAccess();
        try {
            CreativeModeTabs.tryRebuildTabContents(server.getWorldData().enabledFeatures(), true, access);
        } catch (Throwable t) {
            log.warn("[PriceCore] Could not rebuild creative tabs; shop sections fall back to one per mod: {}", t.toString());
        }
        int order = 0;
        for (CreativeModeTab tab : CreativeModeTabRegistry.getSortedCreativeModeTabs()) {
            ResourceLocation tabId = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
            if (tabId == null || tab.getType() != CreativeModeTab.Type.CATEGORY) continue;
            JsonObject t = new JsonObject();
            t.addProperty("id", tabId.toString());
            t.addProperty("name", safeString(() -> tab.getDisplayName().getString(), tabId.getPath()));
            t.addProperty("icon", safeString(() -> key(tab.getIconItem().getItem()), "minecraft:barrier"));
            t.addProperty("order", order++);
            JsonArray contents = new JsonArray();
            Set<String> seen = new LinkedHashSet<>();
            try {
                for (ItemStack stack : tab.getDisplayItems()) {
                    String id = key(stack.getItem());
                    if (seen.add(id)) {
                        contents.add(id);
                        itemTabs.computeIfAbsent(ResourceLocation.parse(id), k -> new ArrayList<>()).add(tabId.toString());
                    }
                }
            } catch (Throwable ignored) {
                // A tab whose generator touches client-only code just contributes no grouping.
            }
            t.add("items", contents);
            tabs.add(t);
        }
        return new TabSnapshot(tabs, itemTabs);
    }

    /** Builds the whole graph. Read-only on registries; safe to call off the server thread. */
    public JsonObject buildGraph(TabSnapshot tabs) {
        RegistryAccess access = server.registryAccess();
        RegistryOps<JsonElement> ops = access.createSerializationContext(JsonOps.INSTANCE);

        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA);
        root.addProperty("minecraft", server.getServerVersion());
        root.add("mods", mods());
        root.add("datapacks", datapacks());
        root.add("tabs", tabs.tabs());
        root.add("items", items(tabs.itemTabs()));
        root.add("item_tags", itemTags());
        root.add("fluid_tags", fluidTags());
        root.add("other_tags", otherRegistryTags());
        root.add("ore_blocks", oreBlocks());
        root.add("fluids", fluids());
        root.add("recipes", recipes(access, ops));
        root.add("entities", entities());
        root.add("loot_tables", lootTables(ops));
        return root;
    }

    // ---------------------------------------------------------------- sections

    private JsonArray mods() {
        JsonArray out = new JsonArray();
        List<IModInfo> mods = new ArrayList<>(ModList.get().getMods());
        mods.sort((a, b) -> a.getModId().compareTo(b.getModId()));
        for (IModInfo m : mods) {
            JsonObject o = new JsonObject();
            o.addProperty("id", m.getModId());
            o.addProperty("name", m.getDisplayName());
            o.addProperty("version", m.getVersion().toString());
            out.add(o);
        }
        return out;
    }

    private JsonArray datapacks() {
        JsonArray out = new JsonArray();
        server.getPackRepository().getSelectedIds().stream().sorted().forEach(out::add);
        return out;
    }

    private JsonArray items(Map<ResourceLocation, List<String>> itemTabs) {
        JsonArray out = new JsonArray();
        for (Item item : BuiltInRegistries.ITEM) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
            if (id.getPath().equals("air")) continue;
            try {
                ItemStack stack = new ItemStack(item);
                JsonObject o = new JsonObject();
                o.addProperty("id", id.toString());
                o.addProperty("name", safeString(() -> stack.getHoverName().getString(), id.getPath()));
                o.addProperty("max_stack", stack.getMaxStackSize());
                o.addProperty("max_damage", stack.getMaxDamage());
                o.addProperty("rarity", stack.getRarity().name());
                FoodProperties food = stack.get(DataComponents.FOOD);
                if (food != null) {
                    JsonObject f = new JsonObject();
                    f.addProperty("nutrition", food.nutrition());
                    f.addProperty("saturation", food.saturation());
                    o.add("food", f);
                }
                ItemStack remainder = safeRemainder(stack);
                if (!remainder.isEmpty()) o.addProperty("remainder", key(remainder.getItem()));
                if (item instanceof BlockItem bi) o.addProperty("block", BuiltInRegistries.BLOCK.getKey(bi.getBlock()).toString());
                JsonArray t = new JsonArray();
                for (String tab : itemTabs.getOrDefault(id, List.of())) t.add(tab);
                o.add("tabs", t);
                out.add(o);
            } catch (Throwable t) {
                log.debug("[PriceCore] Skipping item {}: {}", id, t.toString());
            }
        }
        return out;
    }

    private static ItemStack safeRemainder(ItemStack stack) {
        try {
            return stack.getCraftingRemainingItem();
        } catch (Throwable t) {
            return ItemStack.EMPTY;
        }
    }

    private JsonObject itemTags() {
        Map<String, JsonArray> sorted = new TreeMap<>();
        BuiltInRegistries.ITEM.getTags().forEach(pair -> sorted.put(pair.getFirst().location().toString(),
                holders(pair.getSecond(), h -> BuiltInRegistries.ITEM.getKey(h.value()).toString())));
        JsonObject out = new JsonObject();
        sorted.forEach(out::add);
        return out;
    }

    private JsonObject fluidTags() {
        Map<String, JsonArray> sorted = new TreeMap<>();
        BuiltInRegistries.FLUID.getTags().forEach(pair -> sorted.put(pair.getFirst().location().toString(),
                holders(pair.getSecond(), h -> BuiltInRegistries.FLUID.getKey(h.value()).toString())));
        JsonObject out = new JsonObject();
        sorted.forEach(out::add);
        return out;
    }

    /**
     * Tags of every modded registry (e.g. Mekanism's chemicals: a metallurgic infuser takes
     * {@code {"tag":"mekanism:carbon"}}), keyed by registry id. Vanilla registries are skipped.
     */
    private JsonObject otherRegistryTags() {
        JsonObject out = new JsonObject();
        for (net.minecraft.core.Registry<?> registry : BuiltInRegistries.REGISTRY) {
            ResourceLocation rid = registry.key().location();
            if (rid.getNamespace().equals("minecraft")) continue;
            JsonObject tags = tagsOf(registry);
            if (!tags.isEmpty()) out.add(rid.toString(), tags);
        }
        return out;
    }

    private static <T> JsonObject tagsOf(net.minecraft.core.Registry<T> registry) {
        Map<String, JsonArray> sorted = new TreeMap<>();
        try {
            registry.getTags().forEach(pair -> sorted.put(pair.getFirst().location().toString(),
                    holders(pair.getSecond(), h -> String.valueOf(registry.getKey(h.value())))));
        } catch (Throwable ignored) {
            // A registry without tag support contributes nothing.
        }
        JsonObject out = new JsonObject();
        sorted.forEach(out::add);
        return out;
    }

    /** Blocks tagged as ores ({@code c:ores}, {@code c:ores/*}, legacy {@code forge:ores*}); used by the survey. */
    private JsonArray oreBlocks() {
        Set<String> ores = new java.util.TreeSet<>();
        BuiltInRegistries.BLOCK.getTags().forEach(pair -> {
            TagKey<Block> tag = pair.getFirst();
            String ns = tag.location().getNamespace();
            String path = tag.location().getPath();
            if ((ns.equals("c") || ns.equals("forge")) && (path.equals("ores") || path.startsWith("ores/"))) {
                pair.getSecond().forEach(h -> ores.add(BuiltInRegistries.BLOCK.getKey(h.value()).toString()));
            }
        });
        JsonArray out = new JsonArray();
        ores.forEach(out::add);
        return out;
    }

    private JsonArray fluids() {
        JsonArray out = new JsonArray();
        for (Fluid fluid : BuiltInRegistries.FLUID) {
            if (fluid == Fluids.EMPTY || !fluid.isSource(fluid.defaultFluidState())) continue;
            JsonObject o = new JsonObject();
            o.addProperty("id", BuiltInRegistries.FLUID.getKey(fluid).toString());
            Item bucket = fluid.getBucket();
            if (bucket != null && bucket != net.minecraft.world.item.Items.AIR) o.addProperty("bucket", key(bucket));
            out.add(o);
        }
        return out;
    }

    private JsonArray recipes(RegistryAccess access, RegistryOps<JsonElement> ops) {
        JsonArray out = new JsonArray();
        int failedRaw = 0;
        for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
            // Note: modded machine recipes (Create, Mekanism) report isSpecial() = true just to stay
            // out of the recipe book; "special" alone does not mean "dynamic".
            Recipe<?> recipe = holder.value();
            JsonObject o = new JsonObject();
            o.addProperty("id", holder.id().toString());
            o.addProperty("type", keyOrUnknown(BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType())));
            o.addProperty("serializer", keyOrUnknown(BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.getSerializer())));
            o.addProperty("special", safeBool(recipe::isSpecial));

            // Parsed view through the vanilla interface. Authoritative for vanilla types; a fallback
            // for modded ones (many implement it partially, e.g. first output only).
            JsonArray inputs = new JsonArray();
            try {
                for (Ingredient ing : recipe.getIngredients()) {
                    if (ing.isEmpty()) continue;
                    JsonArray alts = new JsonArray();
                    int count = 1;
                    Set<String> seen = new LinkedHashSet<>();
                    for (ItemStack s : ing.getItems()) {
                        if (s.isEmpty()) continue;
                        if (seen.add(key(s.getItem()))) alts.add(key(s.getItem()));
                        count = Math.max(1, s.getCount());
                    }
                    if (alts.isEmpty()) continue;
                    JsonObject in = new JsonObject();
                    in.add("items", alts);
                    in.addProperty("count", count);
                    inputs.add(in);
                }
            } catch (Throwable ignored) {
                inputs = new JsonArray();
            }
            o.add("inputs", inputs);
            try {
                ItemStack result = recipe.getResultItem(access);
                if (result != null && !result.isEmpty()) {
                    JsonObject r = new JsonObject();
                    r.addProperty("id", key(result.getItem()));
                    r.addProperty("count", result.getCount());
                    r.addProperty("pristine", result.getComponentsPatch().isEmpty());
                    o.add("output", r);
                }
            } catch (Throwable ignored) {
                // Some modded recipes compute outputs dynamically; raw JSON covers them.
            }
            try {
                JsonElement raw = Recipe.CODEC.encodeStart(ops, recipe).getOrThrow();
                o.add("raw", raw);
            } catch (Throwable t) {
                failedRaw++;
                o.add("raw", JsonNull.INSTANCE);
            }
            out.add(o);
        }
        if (failedRaw > 0) log.info("[PriceCore] {} recipes had no serializable codec; they carry only the parsed view.", failedRaw);
        return out;
    }

    private JsonArray entities() {
        JsonArray out = new JsonArray();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            try {
                JsonObject o = new JsonObject();
                o.addProperty("id", BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
                o.addProperty("category", type.getCategory().getName());
                @SuppressWarnings("unchecked")
                EntityType<? extends LivingEntity> living = (EntityType<? extends LivingEntity>) type;
                if (!DefaultAttributes.hasSupplier(living)) continue;
                o.addProperty("max_health", DefaultAttributes.getSupplier(living).getBaseValue(Attributes.MAX_HEALTH));
                ResourceKey<LootTable> loot = type.getDefaultLootTable();
                if (loot != null) o.addProperty("loot_table", loot.location().toString());
                out.add(o);
            } catch (Throwable ignored) {
                // Non-living entity types have no attributes; skip them.
            }
        }
        return out;
    }

    private JsonObject lootTables(RegistryOps<JsonElement> ops) {
        Map<String, JsonElement> sorted = new TreeMap<>();
        var registries = server.reloadableRegistries();
        for (ResourceLocation id : registries.getKeys(Registries.LOOT_TABLE)) {
            String path = id.getPath();
            // Mob drops, chest loot and gameplay loot (fishing, archaeology) are what price items.
            // Block loot is skipped: it mostly says "a block drops itself" and is large.
            if (!(path.startsWith("entities/") || path.startsWith("chests/") || path.startsWith("gameplay/")
                    || path.startsWith("archaeology/"))) continue;
            try {
                LootTable table = registries.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
                sorted.put(id.toString(), LootTable.DIRECT_CODEC.encodeStart(ops, table).getOrThrow());
            } catch (Throwable ignored) {
                // Tables with runtime-only functions are skipped; affected items show as unpriced.
            }
        }
        JsonObject out = new JsonObject();
        sorted.forEach(out::add);
        return out;
    }

    // ---------------------------------------------------------------- output

    /** Result of {@link #write}: where the graph went and whether it differed from the last one. */
    public record WriteResult(Path path, String fingerprint, boolean changed) {}

    /**
     * Fingerprints the graph and writes it (gzip, atomically) unless an identical graph is already on
     * disk. The fingerprint covers content only -- mods, versions, datapacks, recipes, tags -- so an
     * unchanged pack never makes the plugin recompute.
     */
    public WriteResult write(JsonObject graph, Path dir, boolean force) throws IOException {
        Files.createDirectories(dir);
        String body = GSON.toJson(graph);
        String fingerprint = sha256(body);
        Path target = dir.resolve("graph.json.gz");
        if (!force && fingerprint.equals(readFingerprint(target))) {
            return new WriteResult(target, fingerprint, false);
        }
        graph.addProperty("fingerprint", fingerprint);
        graph.addProperty("generated_at", Instant.now().toString());
        Path tmp = dir.resolve("graph.json.gz.tmp");
        try (Writer w = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(tmp)), StandardCharsets.UTF_8)) {
            GSON.toJson(graph, w);
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return new WriteResult(target, fingerprint, true);
    }

    static String readFingerprint(Path graph) {
        if (!Files.isRegularFile(graph)) return null;
        try (var reader = new java.io.InputStreamReader(new GZIPInputStream(Files.newInputStream(graph)), StandardCharsets.UTF_8)) {
            com.google.gson.stream.JsonReader r = new com.google.gson.stream.JsonReader(reader);
            r.beginObject();
            while (r.hasNext()) {
                String name = r.nextName();
                if (name.equals("fingerprint")) return r.nextString();
                r.skipValue();
            }
        } catch (Exception ignored) {
            // Unreadable or truncated: treat as changed.
        }
        return null;
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String key(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static String keyOrUnknown(ResourceLocation id) {
        return id == null ? "unknown:unknown" : id.toString();
    }

    private static <T> JsonArray holders(HolderSet.Named<T> set, java.util.function.Function<net.minecraft.core.Holder<T>, String> f) {
        Set<String> ids = new java.util.TreeSet<>();
        set.forEach(h -> ids.add(f.apply(h)));
        JsonArray a = new JsonArray();
        ids.forEach(a::add);
        return a;
    }

    private interface StringSupplier { String get() throws Throwable; }
    private interface BoolSupplier { boolean get() throws Throwable; }

    private static String safeString(StringSupplier s, String fallback) {
        try {
            String v = s.get();
            return v == null || v.isBlank() ? fallback : v;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static boolean safeBool(BoolSupplier s) {
        try {
            return s.get();
        } catch (Throwable t) {
            return false;
        }
    }
}
