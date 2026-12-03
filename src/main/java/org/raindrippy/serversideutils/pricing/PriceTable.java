package org.raindrippy.serversideutils.pricing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The computed prices ({@code prices.json}): one entry per priced item, in currency. Also the
 * contract between the engine and the ESG publisher, and the baseline for {@code /mprice diff}.
 */
public final class PriceTable {
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record Entry(String id, String name, double value, double buy, double sell, String category,
                        String source, boolean published, String excluded, List<String> flags) {
        public String namespace() {
            return Ids.namespace(id);
        }
    }

    public final String fingerprint;
    public final String generatedAt;
    public final Map<String, Entry> entries;
    /** Items with no traceable value, and why. */
    public final Map<String, String> unpriced;

    public PriceTable(String fingerprint, String generatedAt, Map<String, Entry> entries, Map<String, String> unpriced) {
        this.fingerprint = fingerprint;
        this.generatedAt = generatedAt;
        this.entries = Collections.unmodifiableMap(entries);
        this.unpriced = Collections.unmodifiableMap(unpriced);
    }

    public Entry get(String id) {
        return entries.get(id);
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("fingerprint", fingerprint);
        root.addProperty("generated_at", generatedAt);
        JsonObject items = new JsonObject();
        for (Entry e : entries.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", e.name());
            o.addProperty("value", e.value());
            o.addProperty("buy", e.buy());
            o.addProperty("sell", e.sell());
            o.addProperty("category", e.category());
            o.addProperty("source", e.source());
            o.addProperty("published", e.published());
            if (e.excluded() != null) o.addProperty("excluded", e.excluded());
            if (!e.flags().isEmpty()) {
                JsonArray f = new JsonArray();
                e.flags().forEach(f::add);
                o.add("flags", f);
            }
            items.add(e.id(), o);
        }
        root.add("items", items);
        JsonObject un = new JsonObject();
        unpriced.forEach(un::addProperty);
        root.add("unpriced", un);
        return root;
    }

    public static PriceTable fromJson(JsonObject root) {
        Map<String, Entry> entries = new LinkedHashMap<>();
        JsonObject items = root.has("items") ? root.getAsJsonObject("items") : new JsonObject();
        for (Map.Entry<String, JsonElement> en : items.entrySet()) {
            JsonObject o = en.getValue().getAsJsonObject();
            List<String> flags = new ArrayList<>();
            if (o.has("flags")) for (JsonElement f : o.getAsJsonArray("flags")) flags.add(f.getAsString());
            entries.put(en.getKey(), new Entry(en.getKey(), Graph.str(o, "name"), o.get("value").getAsDouble(),
                    o.get("buy").getAsDouble(), o.get("sell").getAsDouble(), Graph.str(o, "category"),
                    Graph.str(o, "source"), !o.has("published") || o.get("published").getAsBoolean(),
                    Graph.strOrNull(o, "excluded"), flags));
        }
        Map<String, String> unpriced = new LinkedHashMap<>();
        if (root.has("unpriced")) {
            root.getAsJsonObject("unpriced").entrySet().forEach(e -> unpriced.put(e.getKey(), e.getValue().getAsString()));
        }
        return new PriceTable(Graph.strOrNull(root, "fingerprint"), Graph.strOrNull(root, "generated_at"), entries, unpriced);
    }

    public void write(Path file) throws IOException {
        writeJson(file, toJson());
    }

    public static PriceTable read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return null;
        return fromJson(JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject());
    }

    static void writeJson(Path file, JsonElement json) throws IOException {
        writeText(file, GSON.toJson(json));
    }

    static void writeText(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
