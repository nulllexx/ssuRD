package org.raindrippy.serversideutils.shop;

import org.bukkit.Material;
import org.raindrippy.serversideutils.pricing.Ids;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Maps registry ids to Bukkit materials. Arclight adds every modded item to {@link Material} as
 * {@code <MODID>_<ITEMID>} ({@code create:cogwheel} -> {@code CREATE_COGWHEEL}).
 *
 * <p>Each id is resolved by the material's namespaced key first, then by that naming rule, and
 * verified by round-tripping. Two ids that flatten to the same name (mod {@code a_b} + item
 * {@code c} vs mod {@code a} + item {@code b_c}) are both refused rather than guessed.
 */
public final class MaterialResolver {
    public record Resolution(Map<String, Material> byId, Map<Material, String> byMaterial, Map<String, String> failures) {}

    private MaterialResolver() {}

    public static Resolution resolve(Collection<String> ids) {
        return resolve(ids, List.of(Material.values()));
    }

    public static Resolution resolve(Collection<String> idList, Collection<Material> materials) {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>(idList);
        Map<String, Material> byKey = new HashMap<>();
        Map<String, Material> byName = new HashMap<>();
        for (Material m : materials) {
            if (isLegacy(m) || !isItem(m)) continue;
            String key = keyOf(m);
            if (key != null) byKey.putIfAbsent(key, m);
            byName.putIfAbsent(m.name(), m);
        }
        Map<String, Integer> nameUse = new HashMap<>();
        for (String id : ids) nameUse.merge(flatName(id), 1, Integer::sum);

        Map<String, Material> out = new LinkedHashMap<>();
        Map<Material, String> reverse = new LinkedHashMap<>();
        Map<String, String> failures = new LinkedHashMap<>();
        for (String id : ids) {
            Material m = byKey.get(id);
            if (m == null) {
                String name = flatName(id);
                if (nameUse.getOrDefault(name, 0) > 1) {
                    failures.put(id, "name collision: several ids flatten to " + name);
                    continue;
                }
                m = byName.get(name);
                if (m != null) {
                    String key = keyOf(m);
                    // A key naming a different real item means the name belongs to something else.
                    if (key != null && !key.equals(id) && !key.equals("minecraft:" + name.toLowerCase(Locale.ROOT))
                            && ids.contains(key)) {
                        failures.put(id, name + " is " + key);
                        continue;
                    }
                }
            }
            if (m == null) {
                failures.put(id, "no Bukkit material (expected " + flatName(id) + ")");
                continue;
            }
            if (reverse.containsKey(m)) {
                failures.put(id, m.name() + " already maps to " + reverse.get(m));
                continue;
            }
            out.put(id, m);
            reverse.put(m, id);
        }
        return new Resolution(out, reverse, failures);
    }

    /** Arclight's flattened enum name for a registry id. */
    public static String flatName(String id) {
        String ns = Ids.namespace(id);
        String path = Ids.path(id);
        String raw = ns.equals("minecraft") ? path : ns + "_" + path;
        return raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
    }

    @SuppressWarnings("deprecation")
    private static boolean isLegacy(Material m) {
        try {
            return m.isLegacy();
        } catch (Throwable t) {
            return m.name().startsWith("LEGACY_");
        }
    }

    private static boolean isItem(Material m) {
        try {
            return m.isItem();
        } catch (Throwable t) {
            return true; // modded materials on some hybrids throw here; let the round trip decide
        }
    }

    private static String keyOf(Material m) {
        try {
            return m.getKey().toString();
        } catch (Throwable t) {
            return null;
        }
    }
}
