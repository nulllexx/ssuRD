package org.raindrippy.serversideutils.pricing;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.raindrippy.serversideutils.pricing.Recipes.Input;
import org.raindrippy.serversideutils.pricing.Recipes.Kind;
import org.raindrippy.serversideutils.pricing.Recipes.Norm;
import org.raindrippy.serversideutils.pricing.Recipes.Output;
import org.raindrippy.serversideutils.pricing.Recipes.Skip;
import org.raindrippy.serversideutils.pricing.Recipes.Source;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns every extracted recipe into a {@link Norm}, in three tiers:
 * <ol>
 *   <li><b>Vanilla</b> types use the parsed view (vanilla's own {@code getIngredients()} /
 *       {@code getResultItem()}); cooking also consumes 1/8 coal of fuel.</li>
 *   <li><b>Adapters</b> for shapes the generic reader would get wrong: Create sequenced assembly
 *       (loops, transitional items) and held-item deploying; Mekanism/IE secondary outputs.</li>
 *   <li><b>Generic</b>: reads the codec JSON for fields named
 *       {@code ingredient(s)/input(s)/result(s)/output(s)/count/amount/chance/fluid/energy}.</li>
 * </ol>
 * Whatever is left falls back to the parsed view, or is reported as unparsed with its type.
 */
public final class RecipeNormalizer {
    /** Result of normalizing one recipe. {@code norm} is set unless {@code skip} says why not. */
    public record Result(Graph.Recipe recipe, Norm norm, Skip skip, boolean routeAllowed) {}

    private static final Set<String> COOKING = Set.of("minecraft:smelting", "minecraft:blasting", "minecraft:smoking");
    private static final String[] INPUT_KEYS = {
            "ingredient", "ingredients", "input", "inputs", "item_input", "item_inputs", "input_item",
            "input_items", "fluid_input", "fluid_inputs", "fluid_ingredient", "fluid_ingredients", "input_fluid",
            "input_fluids", "base", "addition", "template", "main_input", "extra_input", "secondary_input",
            "chemical_input", "gas_input", "infusion_input", "slurry_input", "pigment_input", "left_input",
            "right_input", "additives"};
    private static final String[] PRIMARY_OUTPUT_KEYS = {
            "result", "results", "output", "outputs", "item_output", "main_output", "output_item",
            "fluid_output", "output_fluid", "result_fluid", "chemical_output", "gas_output", "left_chemical_output"};
    private static final String[] BYPRODUCT_OUTPUT_KEYS = {
            "secondary_output", "secondary_outputs", "secondaries", "byproduct", "byproducts", "slag",
            "right_chemical_output"};
    private static final String[] ENERGY_KEYS = {"energy", "energy_required", "energy_cost", "power", "fe"};
    private static final Set<String> OTHER_RESOURCE_KEYS = Set.of(
            "chemical", "chemicals", "gas", "infuse_type", "infusion", "pigment", "slurry", "aspect", "source");

    private final Graph graph;
    private final PricingConfig config;

    public RecipeNormalizer(Graph graph, PricingConfig config) {
        this.graph = graph;
        this.config = config;
    }

    public List<Result> normalizeAll() {
        List<Result> out = new ArrayList<>(graph.recipes.size());
        for (Graph.Recipe r : graph.recipes) {
            Result res = normalize(r);
            out.add(res);
            out.addAll(splitRoutes(res));
        }
        out.addAll(bucketRecipes());
        return out;
    }

    public Result normalize(Graph.Recipe r) {
        // Vanilla's dynamic recipes (dyeing, map cloning) are "special" and carry no output. Modded
        // machine recipes (Create, Mekanism) are also flagged special, only to stay out of the recipe
        // book, and they do carry outputs: those are normal recipes.
        if (r.special() && !hasRawOutput(r.raw())) return new Result(r, null, Skip.SPECIAL, false);
        boolean allowed = !config.isRecipeBlacklisted(r.type(), r.serializer(), r.id());
        if (r.output() != null && !r.output().pristine()) return new Result(r, null, Skip.DECORATED_OUTPUT, false);

        Norm norm = null;
        String ns = Ids.namespace(r.type());
        boolean parsedUsable = r.output() != null && !r.inputs().isEmpty();
        if (ns.equals("minecraft") && parsedUsable) {
            norm = fromParsed(r, Source.VANILLA);
        }
        if (norm == null && r.raw() != null) {
            try {
                norm = fromRaw(r);
            } catch (RuntimeException ignored) {
                norm = null;
            }
        }
        if (norm == null && parsedUsable) norm = fromParsed(r, Source.PARSED_FALLBACK);
        if (norm == null) return new Result(r, null, r.output() == null && r.raw() == null ? Skip.NO_OUTPUT : Skip.UNPARSED, false);
        for (Input in : norm.inputs()) {
            if (in.alternatives().isEmpty()) return new Result(r, norm, Skip.UNPRICEABLE_INPUT, false);
        }
        return new Result(r, norm, null, allowed);
    }

    // ------------------------------------------------------------------ tier 1: parsed

    private Norm fromParsed(Graph.Recipe r, Source source) {
        List<Input> ins = new ArrayList<>();
        for (Graph.ParsedInput p : r.inputs()) ins.add(new Input(Kind.ITEM, List.copyOf(p.items()), p.count()));
        ins = merge(ins);
        if (COOKING.contains(r.type()) && config.fuelPerSmelt > 0) {
            ins.add(new Input(Kind.ITEM, List.of(config.fuelItem), config.fuelPerSmelt));
        }
        List<Output> outs = new ArrayList<>();
        outs.add(new Output(Kind.ITEM, r.output().id(), r.output().count(), false));
        addRemainders(ins, outs);
        return new Norm(r.id(), r.type(), ins, outs, 0, isMachine(r.type()), source);
    }

    /** Container items handed back by crafting (the bucket from a milk bucket) are byproducts. */
    private void addRemainders(List<Input> ins, List<Output> outs) {
        for (Input in : ins) {
            if (in.kind() != Kind.ITEM || in.alternatives().size() != 1) continue;
            Graph.Item item = graph.items.get(in.alternatives().get(0));
            if (item != null && item.remainder() != null && !item.remainder().equals(item.id())) {
                outs.add(new Output(Kind.ITEM, item.remainder(), in.amount(), true));
            }
        }
    }

    private boolean isMachine(String type) {
        if (Ids.namespace(type).equals("minecraft")) return false;
        String p = Ids.path(type);
        return !(p.contains("crafting") || p.contains("shaped") || p.contains("shapeless"));
    }

    // ------------------------------------------------------------------ tiers 2 + 3: raw JSON

    private Norm fromRaw(Graph.Recipe r) {
        JsonObject raw = r.raw();
        if (raw.has("pattern") && raw.has("key")) return null; // shaped: the parsed view is exact

        List<Input> ins = new ArrayList<>();
        Source source = Source.GENERIC;
        if (r.type().equals("create:sequenced_assembly")) {
            return sequencedAssembly(r, raw);
        }
        for (String key : INPUT_KEYS) {
            if (raw.has(key)) ins.addAll(inputs(raw.get(key)));
        }
        if (bool(raw, "keep_held_item") && ins.size() > 1) {
            ins.remove(ins.size() - 1); // Create deploying/item application: the held item survives
            source = Source.ADAPTER;
        }

        Map<String, double[]> outs = new LinkedHashMap<>();
        Map<String, Kind> kinds = new LinkedHashMap<>();
        Set<String> byproducts = new LinkedHashSet<>();
        for (String key : PRIMARY_OUTPUT_KEYS) {
            if (raw.has(key)) collectOutputs(raw.get(key), 1.0, outs, kinds);
        }
        int primaryCount = outs.size();
        for (String key : BYPRODUCT_OUTPUT_KEYS) {
            if (!raw.has(key)) continue;
            double chance = number(raw, key.startsWith("secondary") ? "secondary_chance" : "chance", 1.0);
            Map<String, double[]> b = new LinkedHashMap<>();
            collectOutputs(raw.get(key), chance, b, kinds);
            b.forEach((k, v) -> {
                outs.merge(k, v, (x, y) -> new double[]{x[0] + y[0]});
                byproducts.add(k);
            });
            source = Source.ADAPTER;
        }
        if (ins.isEmpty() || outs.isEmpty() || primaryCount == 0) return null;

        List<Output> outputs = new ArrayList<>();
        boolean first = true;
        for (Map.Entry<String, double[]> e : outs.entrySet()) {
            boolean by = !first || byproducts.contains(e.getKey()) || kinds.get(e.getKey()) == Kind.OTHER;
            outputs.add(new Output(kinds.get(e.getKey()), e.getKey(), e.getValue()[0], by && !first));
            first = false;
        }
        addRemainders(ins, outputs);
        return new Norm(r.id(), r.type(), ins, outputs, energy(raw), isMachine(r.type()), source);
    }

    /** Create: one base ingredient run through {@code loops} passes of a step sequence. */
    private Norm sequencedAssembly(Graph.Recipe r, JsonObject raw) {
        List<Input> ins = new ArrayList<>(inputs(raw.get("ingredient")));
        int loops = (int) Math.max(1, number(raw, "loops", 1));
        if (raw.has("sequence") && raw.get("sequence").isJsonArray()) {
            for (JsonElement step : raw.getAsJsonArray("sequence")) {
                if (!step.isJsonObject()) continue;
                JsonObject s = step.getAsJsonObject();
                List<Input> stepIns = new ArrayList<>();
                for (String key : INPUT_KEYS) if (s.has(key)) stepIns.addAll(inputs(s.get(key)));
                // The first ingredient of every step is the transitional item itself.
                if (!stepIns.isEmpty()) stepIns.remove(0);
                if (bool(s, "keep_held_item") && !stepIns.isEmpty()) stepIns.remove(stepIns.size() - 1);
                for (Input in : stepIns) ins.add(new Input(in.kind(), in.alternatives(), in.amount() * loops));
            }
        }
        Map<String, double[]> outs = new LinkedHashMap<>();
        Map<String, Kind> kinds = new LinkedHashMap<>();
        collectOutputs(raw.get("results"), 1.0, outs, kinds);
        if (ins.isEmpty() || outs.isEmpty()) return null;
        // Result "chances" are relative weights (120 : 8 : 8): normalize to one product per run.
        double totalWeight = outs.values().stream().mapToDouble(a -> a[0]).sum();
        if (totalWeight > 0) outs.values().forEach(a -> a[0] /= totalWeight);
        // The main product is the likeliest result; the rest is scrap.
        String main = outs.entrySet().stream().max((a, b) -> Double.compare(a.getValue()[0], b.getValue()[0]))
                .map(Map.Entry::getKey).orElseThrow();
        List<Output> outputs = new ArrayList<>();
        outputs.add(new Output(kinds.get(main), main, outs.get(main)[0], false));
        outs.forEach((k, v) -> {
            if (!k.equals(main)) outputs.add(new Output(kinds.get(k), k, v[0], true));
        });
        return new Norm(r.id(), r.type(), ins, outputs, energy(raw), true, Source.ADAPTER);
    }

    // ------------------------------------------------------------------ ingredient shapes

    /** Parses an ingredient field; arrays of ingredients become several inputs. */
    List<Input> inputs(JsonElement e) {
        List<Input> out = new ArrayList<>();
        if (e == null || e.isJsonNull()) return out;
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                Input in = input(x, 1);
                if (in != null) out.add(in);
            }
        } else {
            Input in = input(e, 1);
            if (in != null) out.add(in);
        }
        return merge(out);
    }

    /** Identical inputs listed per slot (three planks) are summed. */
    private static List<Input> merge(List<Input> ins) {
        Map<List<String>, Input> m = new LinkedHashMap<>();
        for (Input in : ins) {
            m.merge(in.alternatives(), in, (a, b) -> new Input(a.kind(), a.alternatives(), a.amount() + b.amount()));
        }
        return new ArrayList<>(m.values());
    }

    Input input(JsonElement e, double defaultAmount) {
        if (e == null || e.isJsonNull()) return null;
        if (e.isJsonPrimitive()) {
            String s = e.getAsString();
            if (s.startsWith("#")) return itemTag(s.substring(1), defaultAmount);
            return single(Ids.normalize(s), defaultAmount, null);
        }
        if (e.isJsonArray()) {
            Set<String> alts = new LinkedHashSet<>();
            Kind kind = Kind.ITEM;
            double amount = defaultAmount;
            for (JsonElement x : e.getAsJsonArray()) {
                Input in = input(x, defaultAmount);
                if (in == null) continue;
                alts.addAll(in.alternatives());
                kind = in.kind();
                amount = in.amount();
            }
            return alts.isEmpty() ? null : new Input(kind, List.copyOf(alts), amount);
        }
        JsonObject o = e.getAsJsonObject();
        double count = number(o, "count", number(o, "amount", defaultAmount));
        String type = o.has("type") && o.get("type").isJsonPrimitive() ? o.get("type").getAsString() : "";

        if (type.equals("neoforge:compound") && o.has("children")) {
            Input in = input(o.get("children"), count);
            return in == null ? null : new Input(in.kind(), in.alternatives(), count);
        }
        if (type.equals("neoforge:intersection") && o.has("children")) {
            Set<String> common = null;
            Kind kind = Kind.ITEM;
            for (JsonElement child : o.getAsJsonArray("children")) {
                Input in = input(child, count);
                if (in == null) return null;
                kind = in.kind();
                if (common == null) common = new LinkedHashSet<>(in.alternatives());
                else common.retainAll(in.alternatives());
            }
            return common == null ? null : new Input(kind, List.copyOf(common), count);
        }
        if (type.equals("neoforge:difference") && o.has("base")) {
            Input base = input(o.get("base"), count);
            if (base == null) return null;
            Set<String> alts = new LinkedHashSet<>(base.alternatives());
            Input minus = o.has("subtracted") ? input(o.get("subtracted"), count) : null;
            if (minus != null) alts.removeAll(minus.alternatives());
            return new Input(base.kind(), List.copyOf(alts), count);
        }
        if (o.has("ingredient")) {
            Input inner = input(o.get("ingredient"), count);
            return inner == null ? null : new Input(inner.kind(), inner.alternatives(), count);
        }
        for (String k : OTHER_RESOURCE_KEYS) {
            if (o.has(k) && o.get(k).isJsonPrimitive()) {
                return new Input(Kind.OTHER, List.of("chemical:" + Ids.normalize(o.get(k).getAsString())), count);
            }
        }
        if (o.has("fluid") && o.get("fluid").isJsonPrimitive()) {
            return new Input(Kind.FLUID, List.of(Ids.fluidKey(Ids.normalize(o.get("fluid").getAsString()))),
                    number(o, "amount", 1000));
        }
        for (String k : new String[]{"fluid_tag", "fluidTag"}) {
            if (o.has(k)) return fluidTag(Ids.normalize(o.get(k).getAsString()), number(o, "amount", 1000));
        }
        if (o.has("tag")) {
            String tag = Ids.normalize(o.get("tag").getAsString());
            boolean sized = o.has("amount") && !o.has("count");
            if (sized && graph.fluidTags.containsKey(tag) && !graph.itemTags.containsKey(tag)) return fluidTag(tag, count);
            if (sized && !graph.itemTags.containsKey(tag) && graph.otherTags.containsKey(tag)) {
                // A tag of another registry (Mekanism chemicals): {"tag":"mekanism:carbon","amount":10}
                List<String> keys = new ArrayList<>();
                for (String id : graph.otherTags.get(tag)) keys.add("chemical:" + id);
                return new Input(Kind.OTHER, keys, count);
            }
            return itemTag(tag, count);
        }
        if (o.has("item")) {
            JsonElement item = o.get("item");
            if (item.isJsonObject()) return input(item, count);
            return single(Ids.normalize(item.getAsString()), count, o);
        }
        if (o.has("items")) return input(o.get("items"), count);
        if (o.has("id") && o.get("id").isJsonPrimitive()) {
            return single(Ids.normalize(o.get("id").getAsString()), count, o);
        }
        return null;
    }

    private Input single(String id, double amount, JsonObject o) {
        boolean fluidHint = o != null && o.has("amount") && !o.has("count");
        if (!graph.isItem(id) && graph.isFluid(id)) fluidHint = true;
        if (fluidHint && graph.isFluid(id)) return new Input(Kind.FLUID, List.of(Ids.fluidKey(id)), amount);
        return new Input(Kind.ITEM, List.of(id), amount);
    }

    private Input itemTag(String tag, double amount) {
        String t = Ids.normalize(tag);
        List<String> ids = graph.itemTags.getOrDefault(t, List.of());
        return new Input(Kind.ITEM, List.copyOf(ids), amount);
    }

    private Input fluidTag(String tag, double amount) {
        List<String> keys = new ArrayList<>();
        for (String f : graph.fluidTags.getOrDefault(tag, List.of())) keys.add(Ids.fluidKey(f));
        return new Input(Kind.FLUID, keys, amount);
    }

    // ------------------------------------------------------------------ output shapes

    private void collectOutputs(JsonElement e, double chance, Map<String, double[]> outs, Map<String, Kind> kinds) {
        if (e == null || e.isJsonNull()) return;
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) collectOutputs(x, chance, outs, kinds);
            return;
        }
        if (e.isJsonPrimitive()) {
            add(outs, kinds, Kind.ITEM, Ids.normalize(e.getAsString()), chance);
            return;
        }
        JsonObject o = e.getAsJsonObject();
        double c = chance * number(o, "chance", number(o, "probability", 1.0));
        if (o.has("output") && !o.get("output").isJsonPrimitive()) { // IE secondaries: {output:{...}, chance}
            collectOutputs(o.get("output"), c, outs, kinds);
            return;
        }
        if (o.has("item") && o.get("item").isJsonObject()) { // {item:{id,count}, chance}
            collectOutputs(o.get("item"), c, outs, kinds);
            return;
        }
        if (o.has("result") && o.get("result").isJsonObject()) {
            collectOutputs(o.get("result"), c, outs, kinds);
            return;
        }
        if (o.has("basePredicate")) { // Immersive Engineering TagOutput: {basePredicate:{tag|item}, count}
            collectOutputs(o.get("basePredicate"), c * number(o, "count", 1), outs, kinds);
            return;
        }
        if (o.has("tag") && o.get("tag").isJsonPrimitive() && !o.has("id") && !o.has("item")) {
            // Output named by tag: the mod picks an item at runtime; take the tag's first entry.
            String tag = Ids.normalize(o.get("tag").getAsString());
            List<String> ids = graph.itemTags.getOrDefault(tag, List.of());
            if (!ids.isEmpty()) {
                add(outs, kinds, Kind.ITEM, ids.get(0), c * number(o, "count", 1));
            } else if (!graph.fluidTags.getOrDefault(tag, List.of()).isEmpty()) {
                add(outs, kinds, Kind.FLUID, Ids.fluidKey(graph.fluidTags.get(tag).get(0)), c * number(o, "amount", 1000));
            }
            return;
        }
        for (String k : OTHER_RESOURCE_KEYS) {
            if (o.has(k) && o.get(k).isJsonPrimitive()) {
                add(outs, kinds, Kind.OTHER, "chemical:" + Ids.normalize(o.get(k).getAsString()), c * number(o, "amount", 1));
                return;
            }
        }
        if (o.has("fluid") && o.get("fluid").isJsonPrimitive()) {
            add(outs, kinds, Kind.FLUID, Ids.fluidKey(Ids.normalize(o.get("fluid").getAsString())), c * number(o, "amount", 1000));
            return;
        }
        String id = null;
        for (String k : new String[]{"id", "item", "name"}) {
            if (o.has(k) && o.get(k).isJsonPrimitive()) {
                id = Ids.normalize(o.get(k).getAsString());
                break;
            }
        }
        if (id == null) return;
        if (o.has("components") && o.get("components").isJsonObject() && !o.getAsJsonObject("components").isEmpty()) {
            return; // a configured variant (filled tank, upgraded tool): not the default stack the shop sells
        }
        boolean sized = o.has("amount") && !o.has("count");
        boolean fluid = (sized && graph.isFluid(id)) || (!graph.isItem(id) && graph.isFluid(id));
        if (fluid) add(outs, kinds, Kind.FLUID, Ids.fluidKey(id), c * number(o, "amount", 1000));
        // {"id": ..., "amount": n} naming neither a fluid nor an item: a chemical (Mekanism gases etc.)
        else if (sized && !graph.isItem(id)) add(outs, kinds, Kind.OTHER, "chemical:" + id, c * number(o, "amount", 1));
        else add(outs, kinds, Kind.ITEM, id, c * number(o, "count", 1));
    }

    private static void add(Map<String, double[]> outs, Map<String, Kind> kinds, Kind kind, String key, double amount) {
        if (amount <= 0) return;
        outs.merge(key, new double[]{amount}, (a, b) -> new double[]{a[0] + b[0]});
        kinds.putIfAbsent(key, kind);
    }

    /**
     * A recipe that only splits chemicals/fluids (Mekanism's electrolytic separator: water -> hydrogen
     * + oxygen, a centrifuge) makes each product on purpose, so each one is also a route of its own,
     * with the others credited as byproducts. Recipes with item products keep one main product.
     */
    private List<Result> splitRoutes(Result res) {
        Norm n = res.norm();
        if (n == null || res.skip() != null || n.outputs().size() < 2) return List.of();
        for (Output o : n.outputs()) if (o.kind() == Kind.ITEM) return List.of();
        List<Result> out = new ArrayList<>();
        for (int i = 1; i < n.outputs().size(); i++) {
            List<Output> outs = new ArrayList<>();
            Output main = n.outputs().get(i);
            outs.add(new Output(main.kind(), main.key(), main.amount(), false));
            for (int j = 0; j < n.outputs().size(); j++) {
                Output o = n.outputs().get(j);
                if (j != i) outs.add(new Output(o.kind(), o.key(), o.amount(), true));
            }
            Norm mirrored = new Norm(n.id() + "#" + i, n.type(), n.inputs(), outs, n.energyFe(), n.machine(), n.source());
            out.add(new Result(res.recipe(), mirrored, null, res.routeAllowed()));
        }
        return out;
    }

    // ------------------------------------------------------------------ bucket <-> fluid

    /**
     * Implicit recipes linking a fluid to its bucket: filling (empty bucket + 1000 mB -> filled bucket)
     * and emptying (filled bucket -> 1000 mB + empty bucket back). With these, a fluid priced by
     * its bucket prices recipes that use the fluid, and vice versa.
     */
    private List<Result> bucketRecipes() {
        List<Result> out = new ArrayList<>();
        String empty = "minecraft:bucket";
        if (!graph.isItem(empty)) return out;
        graph.fluidBuckets.forEach((fluid, bucket) -> {
            if (!graph.isItem(bucket)) return;
            String key = Ids.fluidKey(fluid);
            Graph.Recipe fillSrc = new Graph.Recipe("pricecore:fill/" + fluid, "pricecore:bucket_fill", null, false,
                    List.of(), null, null);
            Norm fill = new Norm(fillSrc.id(), fillSrc.type(),
                    List.of(new Input(Kind.ITEM, List.of(empty), 1), new Input(Kind.FLUID, List.of(key), 1000)),
                    List.of(new Output(Kind.ITEM, bucket, 1, false)), 0, false, Source.ADAPTER);
            Graph.Recipe emptySrc = new Graph.Recipe("pricecore:empty/" + fluid, "pricecore:bucket_empty", null, false,
                    List.of(), null, null);
            Norm drain = new Norm(emptySrc.id(), emptySrc.type(),
                    List.of(new Input(Kind.ITEM, List.of(bucket), 1)),
                    List.of(new Output(Kind.FLUID, key, 1000, false), new Output(Kind.ITEM, empty, 1, true)),
                    0, false, Source.ADAPTER);
            out.add(new Result(fillSrc, fill, null, true));
            out.add(new Result(emptySrc, drain, null, true));
        });
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static boolean hasRawOutput(JsonObject raw) {
        if (raw == null) return false;
        for (String k : PRIMARY_OUTPUT_KEYS) if (raw.has(k)) return true;
        return false;
    }

    private static double energy(JsonObject raw) {
        double e = 0;
        for (String k : ENERGY_KEYS) {
            if (raw.has(k) && raw.get(k).isJsonPrimitive() && raw.get(k).getAsJsonPrimitive().isNumber()) {
                e += raw.get(k).getAsDouble();
            }
        }
        return e;
    }

    static double number(JsonObject o, String key, double def) {
        if (!o.has(key)) return def;
        JsonElement v = o.get(key);
        if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) return v.getAsDouble();
        if (v.isJsonObject()) return LootEstimator.numberProvider(v);
        return def;
    }

    private static boolean bool(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isBoolean()
                && o.get(key).getAsBoolean();
    }

    static JsonArray array(JsonElement e) {
        if (e == null) return new JsonArray();
        if (e.isJsonArray()) return e.getAsJsonArray();
        JsonArray a = new JsonArray();
        a.add(e);
        return a;
    }
}
