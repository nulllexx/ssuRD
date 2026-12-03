package org.raindrippy.serversideutils.pricing;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Everything the admin tunes, read from {@code pricing.yml}, {@code seeds.yml},
 * {@code materials.yml}, {@code overrides.yml} and {@code blacklist.yml}. Plain Java (SnakeYAML)
 * so the engine and its tests need no server.
 */
public final class PricingConfig {
    public static final List<String> FILES = List.of("pricing.yml", "seeds.yml", "materials.yml", "overrides.yml",
            "blacklist.yml");

    public record Spread(double buy, double sell) {}

    public record Material(Double value, String like, double factor) {}

    // scale + inputs
    public String anchorItem = "minecraft:cobblestone";
    public double anchorValue = 1.0;
    public double energyPricePerFe = 0.0005;
    public String fuelItem = "minecraft:coal";
    public double fuelPerSmelt = 0.125;
    public double laborCrafting = 0.05;
    public double laborMachine = 0.10;
    public double laborTierStep = 0.05;
    public Map<String, Integer> machineTiers = new LinkedHashMap<>();
    public boolean bestRoute = true;

    // base values
    public boolean worldgenEnabled = true;
    public double worldgenBeta = 0.7;
    public double worldgenDepthPer64 = 0.10;
    public Map<String, Double> dimensionMultipliers = new LinkedHashMap<>(Map.of("the_nether", 1.3, "the_end", 1.6));
    public Map<String, String> worldgenAnchors = new LinkedHashMap<>(Map.of(
            "minecraft:coal_ore", "minecraft:coal",
            "minecraft:iron_ore", "minecraft:raw_iron",
            "minecraft:diamond_ore", "minecraft:diamond"));
    public boolean mobDropsEnabled = true;
    public double mobDropK = 0.1;
    public double passiveMobDiscount = 0.5;
    public double renewableBase = 0.5;
    public double renewableDiscount = 0.5;
    public List<String> renewableTags = new ArrayList<>(List.of("minecraft:saplings", "c:seeds", "c:crops",
            "minecraft:flowers", "minecraft:small_flowers", "c:mushrooms", "minecraft:leaves"));

    // adjustments + spread
    public double utilityMultiplier = 1.15;
    public Map<String, Double> rarityPremium = new LinkedHashMap<>(Map.of("UNCOMMON", 1.05, "RARE", 1.10, "EPIC", 1.20));
    public double machineMinValue = 50;
    public Map<String, String> categoryOverrides = new LinkedHashMap<>();
    public Map<String, Spread> spreads = new LinkedHashMap<>();
    public int sigFigs = 2;
    public double floor = 0.01;

    // validation
    public List<Pattern> recipeBlacklist = new ArrayList<>();
    public double outlierRatio = 0.25;
    public double diffAlertFactor = 3.0;

    // market
    public boolean marketEnabled = true;
    public double marketBand = 0.30;
    public double halfLifeHours = 48;
    public double marketK = 1.0;
    public double baseLiquidity = 2000;
    public double alertPlayerVolumeFactor = 10;
    public int alertMinVolume = 256;
    public double alertSpikeFactor = 3;

    // shop layout
    public boolean publishVanilla = true;
    /** Keep the prices in legacy-prices.yml (if it exists) exactly, and price from them. */
    public boolean importManualPrices = true;
    /** Title of the shop GUI's front page. */
    public String shopTitle = "&2Shop";
    public int splitThreshold = 90;
    public String sort = "tab";

    // sell guard
    public boolean sellGuardEnabled = true;
    public List<Pattern> sellGuardAllowMeta = new ArrayList<>();

    // paths (relative to the server root)
    public String graphPath = "pricecore/graph.json.gz";
    public String surveyPath = "pricecore/survey.json";

    // seeds.yml / overrides.yml / materials.yml / blacklist.yml
    public Map<String, Double> seeds = new LinkedHashMap<>();
    public Map<String, Double> overrides = new LinkedHashMap<>();
    public Map<String, Double> forms = new LinkedHashMap<>();
    public Map<String, Material> materials = new LinkedHashMap<>();
    public List<String> blacklistNamespaces = new ArrayList<>();
    public List<Pattern> blacklistItems = new ArrayList<>();
    public List<String> blacklistTags = new ArrayList<>();
    public List<String> blacklistTabs = new ArrayList<>();
    public boolean blacklistSpawnEggs = true;

    /** SHA-256 over the raw config files, so a config change invalidates the cached table. */
    public String hash = "";

    public PricingConfig() {
        spreads.put("raw", new Spread(1.15, 0.30));
        spreads.put("processed", new Spread(1.10, 0.40));
        spreads.put("food", new Spread(1.15, 0.30));
        spreads.put("tool", new Spread(1.20, 0.35));
        spreads.put("machine", new Spread(1.25, 0.50));
        spreads.put("decorative", new Spread(1.10, 0.25));
        for (String g : List.of("*:recycling", "*:uncrafting", "*:disassembly", "*:transmutation", "projecte:*",
                "*:creative*", "minecraft:smithing_trim")) {
            recipeBlacklist.add(Ids.glob(g));
        }
        forms.putAll(Map.of("ingots", 1.0, "gems", 1.0, "raw_materials", 1.0, "dusts", 1.0, "ores", 1.0,
                "nuggets", 1.0 / 9, "storage_blocks", 9.0));
    }

    // ------------------------------------------------------------------ loading

    /** Loads from a directory; missing files keep defaults. */
    public static PricingConfig load(Path dir) throws IOException {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String f : FILES) {
            Path p = dir.resolve(f);
            texts.put(f, Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : "");
        }
        return fromTexts(texts);
    }

    public static PricingConfig fromTexts(Map<String, String> texts) {
        PricingConfig c = new PricingConfig();
        Yaml yaml = new Yaml();
        StringBuilder all = new StringBuilder();
        for (String f : FILES) {
            String t = texts.getOrDefault(f, "");
            all.append(f).append('\0').append(t).append('\0');
            Object parsed = t.isBlank() ? null : yaml.load(t);
            Map<String, Object> m = parsed instanceof Map<?, ?> mm ? cast(mm) : Map.of();
            switch (f) {
                case "pricing.yml" -> c.applyPricing(m);
                case "seeds.yml" -> c.applySeeds(m);
                case "materials.yml" -> c.applyMaterials(m);
                case "overrides.yml" -> c.overrides.putAll(doubles(m.get("items")));
                case "blacklist.yml" -> c.applyBlacklist(m);
                default -> { }
            }
        }
        c.hash = sha256(all.toString());
        return c;
    }

    private void applyPricing(Map<String, Object> m) {
        Map<String, Object> scale = map(m.get("scale"));
        anchorItem = Ids.normalize(str(scale.get("anchor"), anchorItem));
        anchorValue = num(scale.get("anchor_value"), anchorValue);
        energyPricePerFe = num(m.get("energy_price_per_fe"), energyPricePerFe);
        Map<String, Object> fuel = map(m.get("fuel"));
        fuelItem = Ids.normalize(str(fuel.get("item"), fuelItem));
        fuelPerSmelt = num(fuel.get("per_smelt"), fuelPerSmelt);
        Map<String, Object> labor = map(m.get("labor"));
        laborCrafting = num(labor.get("crafting"), laborCrafting);
        laborMachine = num(labor.get("machine"), laborMachine);
        laborTierStep = num(labor.get("tier_step"), laborTierStep);
        map(labor.get("machine_tiers")).forEach((k, v) -> machineTiers.put(k, (int) num(v, 1)));
        bestRoute = !"baseline-route".equalsIgnoreCase(str(m.get("processing_policy"), "best-route"));

        Map<String, Object> wg = map(m.get("worldgen"));
        worldgenEnabled = bool(wg.get("enabled"), worldgenEnabled);
        worldgenBeta = num(wg.get("beta"), worldgenBeta);
        worldgenDepthPer64 = num(wg.get("depth_per_64"), worldgenDepthPer64);
        if (wg.get("dims") instanceof Map<?, ?>) dimensionMultipliers = new LinkedHashMap<>(doubles(wg.get("dims")));
        if (wg.get("anchors") instanceof Map<?, ?> a) {
            worldgenAnchors = new LinkedHashMap<>();
            a.forEach((k, v) -> worldgenAnchors.put(Ids.normalize(String.valueOf(k)), Ids.normalize(String.valueOf(v))));
        }
        Map<String, Object> mob = map(m.get("mob_drops"));
        mobDropsEnabled = bool(mob.get("enabled"), mobDropsEnabled);
        mobDropK = num(mob.get("k"), mobDropK);
        passiveMobDiscount = num(mob.get("passive_discount"), passiveMobDiscount);
        renewableDiscount = num(m.get("renewable_discount"), renewableDiscount);
        Map<String, Object> ren = map(m.get("renewables"));
        renewableBase = num(ren.get("base"), renewableBase);
        renewableDiscount = num(ren.get("discount"), renewableDiscount);
        if (ren.get("tags") instanceof List<?> l) renewableTags = normalizedList(l);

        Map<String, Object> adj = map(m.get("adjustments"));
        utilityMultiplier = num(adj.get("utility_multiplier"), utilityMultiplier);
        if (adj.get("rarity") instanceof Map<?, ?>) {
            rarityPremium = new LinkedHashMap<>();
            doubles(adj.get("rarity")).forEach((k, v) -> rarityPremium.put(k.toUpperCase(Locale.ROOT), v));
        }
        Map<String, Object> cats = map(m.get("categories"));
        machineMinValue = num(cats.get("machine_min_value"), machineMinValue);
        map(cats.get("overrides")).forEach((k, v) -> categoryOverrides.put(k, String.valueOf(v)));
        map(m.get("spread")).forEach((k, v) -> {
            Map<String, Object> s = map(v);
            Spread d = spreads.getOrDefault(k, new Spread(1.1, 0.4));
            spreads.put(k, new Spread(num(s.get("buy"), d.buy()), num(s.get("sell"), d.sell())));
        });
        Map<String, Object> rounding = map(m.get("rounding"));
        sigFigs = (int) num(rounding.get("sig_figs"), sigFigs);
        floor = num(rounding.get("floor"), floor);

        if (m.get("recipe_type_blacklist") instanceof List<?> l) {
            recipeBlacklist = new ArrayList<>();
            for (Object o : l) recipeBlacklist.add(Ids.glob(String.valueOf(o)));
        }
        Map<String, Object> val = map(m.get("validation"));
        outlierRatio = num(val.get("outlier_ratio"), outlierRatio);
        diffAlertFactor = num(val.get("diff_alert_factor"), diffAlertFactor);

        Map<String, Object> market = map(m.get("market"));
        marketEnabled = bool(market.get("enabled"), marketEnabled);
        marketBand = num(market.get("band"), marketBand);
        halfLifeHours = num(market.get("half_life_hours"), halfLifeHours);
        marketK = num(market.get("k"), marketK);
        baseLiquidity = num(market.get("base_liquidity"), baseLiquidity);
        Map<String, Object> alerts = map(market.get("alerts"));
        alertPlayerVolumeFactor = num(alerts.get("player_volume_factor"), alertPlayerVolumeFactor);
        alertMinVolume = (int) num(alerts.get("min_volume"), alertMinVolume);
        alertSpikeFactor = num(alerts.get("spike_factor"), alertSpikeFactor);

        Map<String, Object> shop = map(m.get("shop"));
        publishVanilla = bool(shop.get("publish_vanilla"), publishVanilla);
        importManualPrices = bool(shop.get("import_manual_prices"), importManualPrices);
        shopTitle = str(shop.get("title"), shopTitle);
        splitThreshold = (int) num(shop.get("split_threshold"), splitThreshold);
        sort = str(shop.get("sort"), sort).toLowerCase(Locale.ROOT);

        Map<String, Object> guard = map(m.get("sell_guard"));
        sellGuardEnabled = bool(guard.get("enabled"), sellGuardEnabled);
        if (guard.get("allow_meta") instanceof List<?> l) {
            for (Object o : l) sellGuardAllowMeta.add(Pattern.compile(String.valueOf(o)));
        }
        graphPath = str(m.get("graph_path"), graphPath);
        surveyPath = str(m.get("survey_path"), surveyPath);
    }

    private void applySeeds(Map<String, Object> m) {
        doubles(m.get("items")).forEach((k, v) -> seeds.put(Ids.normalize(k), v));
        doubles(m.get("fluids")).forEach((k, v) -> seeds.put(Ids.fluidKey(Ids.normalize(k)), v));
        doubles(m.get("resources")).forEach((k, v) -> seeds.put(k.startsWith("chemical:") ? k : "chemical:" + Ids.normalize(k), v));
    }

    private void applyMaterials(Map<String, Object> m) {
        if (m.get("forms") instanceof Map<?, ?>) forms = new LinkedHashMap<>(doubles(m.get("forms")));
        map(m.get("materials")).forEach((name, v) -> {
            if (v instanceof Number n) {
                materials.put(name, new Material(n.doubleValue(), null, 1));
            } else {
                Map<String, Object> mm = map(v);
                materials.put(name, new Material(mm.get("value") instanceof Number n ? n.doubleValue() : null,
                        mm.get("like") == null ? null : String.valueOf(mm.get("like")), num(mm.get("factor"), 1)));
            }
        });
    }

    private void applyBlacklist(Map<String, Object> m) {
        if (m.get("namespaces") instanceof List<?> l) for (Object o : l) blacklistNamespaces.add(String.valueOf(o));
        if (m.get("items") instanceof List<?> l) for (Object o : l) blacklistItems.add(Ids.glob(Ids.normalize(String.valueOf(o))));
        if (m.get("regex") instanceof List<?> l) for (Object o : l) blacklistItems.add(Pattern.compile(String.valueOf(o)));
        if (m.get("tags") instanceof List<?> l) blacklistTags = normalizedList(l);
        if (m.get("creative_tabs") instanceof List<?> l) blacklistTabs = normalizedList(l);
        blacklistSpawnEggs = bool(m.get("spawn_eggs"), blacklistSpawnEggs);
    }

    // ------------------------------------------------------------------ queries

    public boolean isRecipeBlacklisted(String type, String serializer, String id) {
        for (Pattern p : recipeBlacklist) {
            if (p.matcher(type).matches() || (serializer != null && p.matcher(serializer).matches())
                    || p.matcher(id).matches()) return true;
        }
        return false;
    }

    public int machineTier(String type) {
        int tier = 1;
        for (Map.Entry<String, Integer> e : machineTiers.entrySet()) {
            if (Ids.glob(e.getKey()).matcher(type).matches()) tier = Math.max(tier, e.getValue());
        }
        return tier;
    }

    public Spread spread(String category) {
        return spreads.getOrDefault(category, spreads.getOrDefault("processed", new Spread(1.1, 0.4)));
    }

    // ------------------------------------------------------------------ yaml helpers

    private static Map<String, Object> cast(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? cast(m) : Map.of();
    }

    static Map<String, Double> doubles(Object o) {
        Map<String, Double> out = new LinkedHashMap<>();
        map(o).forEach((k, v) -> {
            if (v instanceof Number n) out.put(k, n.doubleValue());
        });
        return out;
    }

    private static List<String> normalizedList(List<?> l) {
        List<String> out = new ArrayList<>();
        for (Object o : l) out.add(Ids.normalize(String.valueOf(o)));
        return out;
    }

    private static double num(Object o, double def) {
        return o instanceof Number n ? n.doubleValue() : def;
    }

    private static boolean bool(Object o, boolean def) {
        return o instanceof Boolean b ? b : def;
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
