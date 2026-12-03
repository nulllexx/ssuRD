package org.raindrippy.serversideutils.pricing;

import java.util.List;

/** The engine's normalized view of a recipe, whatever mod or JSON shape it came from. */
public final class Recipes {
    private Recipes() {}

    /**
     * One consumed input. {@code alternatives} are value-map keys (item ids, or {@code fluid:<id>}
     * for fluids, measured in mB); the cheapest priced alternative is used. Chemicals and other
     * resources the engine cannot price have kind {@link Kind#OTHER}.
     */
    public record Input(Kind kind, List<String> alternatives, double amount) {}

    /** One product, with its expected amount already folded in ({@code amount * chance}). */
    public record Output(Kind kind, String key, double amount, boolean byproduct) {}

    public enum Kind { ITEM, FLUID, OTHER }

    /** How a recipe was understood; reported as coverage per mod. */
    public enum Source { VANILLA, ADAPTER, GENERIC, PARSED_FALLBACK }

    public record Norm(String id, String type, List<Input> inputs, List<Output> outputs, double energyFe,
                       boolean machine, Source source) {
        public Output primary() {
            for (Output o : outputs) if (!o.byproduct()) return o;
            return outputs.isEmpty() ? null : outputs.get(0);
        }
    }

    /** Why a recipe could not be used. */
    public enum Skip { SPECIAL, BLACKLISTED, DECORATED_OUTPUT, UNPARSED, NO_OUTPUT, UNPRICEABLE_INPUT }
}
