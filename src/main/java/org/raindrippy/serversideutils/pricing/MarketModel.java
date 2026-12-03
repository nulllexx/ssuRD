package org.raindrippy.serversideutils.pricing;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.Map;

/**
 * Supply and demand on top of the computed value (plan section 7):
 *
 * <pre>price_t = v * clamp(exp(-k * netSold / liquidity), 1 - band, 1 + band)</pre>
 *
 * {@code netSold} is units sold to the shop minus units bought, decaying back to zero with the
 * configured half-life. Liquidity scales with how common an item is ({@code base / sqrt(value)}), so
 * cobblestone barely moves and rare items move faster. Thread-safe.
 */
public final class MarketModel {
    private static final class State {
        double net;
        long at;
    }

    private final Map<String, State> states = new HashMap<>();
    private volatile double halfLifeMs;
    private volatile double k;
    private volatile double band;
    private volatile double baseLiquidity;

    public MarketModel(PricingConfig config) {
        configure(config);
    }

    public void configure(PricingConfig config) {
        this.halfLifeMs = Math.max(1, config.halfLifeHours) * 3_600_000d;
        this.k = config.marketK;
        this.band = config.marketBand;
        this.baseLiquidity = Math.max(1, config.baseLiquidity);
    }

    public double liquidity(double value) {
        return baseLiquidity / Math.sqrt(Math.max(value, 0.01));
    }

    public synchronized double netSold(String id, long now) {
        State s = states.get(id);
        if (s == null) return 0;
        decay(s, now);
        return s.net;
    }

    /** Positive for units sold to the shop, negative for units bought from it. */
    public synchronized void record(String id, double signedQty, long now) {
        State s = states.computeIfAbsent(id, x -> new State());
        if (s.at == 0) s.at = now;
        decay(s, now);
        s.net += signedQty;
    }

    public double multiplier(String id, double value, long now) {
        return multiplier(id, value, now, band);
    }

    /** With an item's own band (see {@link #itemBand}). */
    public double multiplier(String id, double value, long now, double itemBand) {
        double net = netSold(id, now);
        if (net == 0) return 1.0;
        double m = Math.exp(-k * net / liquidity(value));
        return Math.max(1 - itemBand, Math.min(1 + itemBand, m));
    }

    /**
     * The widest band that keeps sell below buy at every point: sell*(1+b) < buy*(1-b) means
     * b < (buy - sell) / (buy + sell). Items with a tight spread (kept from the old hand-made shop:
     * heads at 180/150) move less instead of having their prices changed.
     */
    public static double itemBand(double band, double buy, double sell) {
        if (buy <= 0 || sell <= 0) return band;
        return Math.max(0, Math.min(band, 0.95 * (buy - sell) / (buy + sell)));
    }

    private void decay(State s, long now) {
        if (now > s.at) {
            s.net *= Math.pow(0.5, (now - s.at) / halfLifeMs);
            s.at = now;
        }
        if (Math.abs(s.net) < 1e-6) s.net = 0;
    }

    public synchronized JsonObject toJson() {
        JsonObject o = new JsonObject();
        states.forEach((id, s) -> {
            if (s.net == 0) return;
            JsonObject e = new JsonObject();
            e.addProperty("net", s.net);
            e.addProperty("at", s.at);
            o.add(id, e);
        });
        return o;
    }

    public synchronized void load(JsonObject o) {
        states.clear();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            JsonObject v = e.getValue().getAsJsonObject();
            State s = new State();
            s.net = v.get("net").getAsDouble();
            s.at = v.get("at").getAsLong();
            states.put(e.getKey(), s);
        }
    }
}
