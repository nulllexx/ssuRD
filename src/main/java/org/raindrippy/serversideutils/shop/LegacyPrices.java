package org.raindrippy.serversideutils.shop;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Optional {@code pricing/legacy-prices.yml}: exact buy/sell prices per item that the shop keeps as
 * they are (e.g. carried over from an older shop). Without the file, every price is computed.
 *
 * <pre>
 * items:
 *   minecraft:iron_ingot: {buy: 5.0, sell: 1.5}
 *   minecraft:creeper_head: {buy: -1, sell: 150}   # -1 = not sold / not bought
 * </pre>
 */
final class LegacyPrices {
    static final String FILE = "legacy-prices.yml";

    private LegacyPrices() {}

    /** {buy, sell} per item id; empty when the file doesn't exist. */
    static Map<String, double[]> read(Path file) {
        Map<String, double[]> out = new HashMap<>();
        if (!Files.isRegularFile(file)) return out;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file.toFile());
        y.options().pathSeparator('/'); // ids contain ':' and '.', never '/'
        ConfigurationSection items = y.getConfigurationSection("items");
        if (items == null) return out;
        for (String id : items.getKeys(false)) {
            out.put(id, new double[]{items.getDouble(id + "/buy", -1), items.getDouble(id + "/sell", -1)});
        }
        return out;
    }
}
