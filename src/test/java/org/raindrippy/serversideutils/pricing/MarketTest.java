package org.raindrippy.serversideutils.pricing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The live market multiplier and exploit alerts. */
class MarketTest {
    private static final long H = 3_600_000L;

    private static PricingConfig cfg() {
        PricingConfig c = new PricingConfig();
        c.marketBand = 0.3;
        c.halfLifeHours = 48;
        c.marketK = 1;
        c.baseLiquidity = 2000;
        return c;
    }

    @Test
    @DisplayName("selling pushes the price down, buying pushes it up, always inside the band")
    void direction() {
        MarketModel m = new MarketModel(cfg());
        m.record("a:x", 500, 0);
        assertTrue(m.multiplier("a:x", 1, 0) < 1);
        m.record("a:y", -500, 0);
        assertTrue(m.multiplier("a:y", 1, 0) > 1);
        m.record("a:z", 1e9, 0);
        assertEquals(0.7, m.multiplier("a:z", 1, 0), 1e-9);
        m.record("a:w", -1e9, 0);
        assertEquals(1.3, m.multiplier("a:w", 1, 0), 1e-9);
    }

    @Test
    @DisplayName("net volume halves every half-life")
    void decay() {
        MarketModel m = new MarketModel(cfg());
        m.record("a:x", 1000, 0);
        assertEquals(500, m.netSold("a:x", 48 * H), 1e-6);
        assertEquals(250, m.netSold("a:x", 96 * H), 1e-6);
    }

    @Test
    @DisplayName("rare items move faster than common ones")
    void liquidity() {
        MarketModel m = new MarketModel(cfg());
        m.record("a:cobble", 200, 0);
        m.record("a:gem", 200, 0);
        assertTrue(m.multiplier("a:gem", 150, 0) < m.multiplier("a:cobble", 1, 0));
    }

    @Test
    @DisplayName("market state survives a save/load")
    void persistence() {
        MarketModel m = new MarketModel(cfg());
        m.record("a:x", 300, 1000);
        MarketModel n = new MarketModel(cfg());
        n.load(m.toJson());
        assertEquals(m.netSold("a:x", 5000), n.netSold("a:x", 5000), 1e-9);
    }

    @Test
    @DisplayName("a player far above the median hourly volume raises one alert per hour")
    void playerVolume() {
        PricingConfig c = cfg();
        c.alertMinVolume = 64;
        c.alertPlayerVolumeFactor = 10;
        c.alertSpikeFactor = 1e9;
        ExploitMonitor mon = new ExploitMonitor(c);
        long t0 = 10 * H;
        for (String p : List.of("a", "b", "c", "d")) mon.onSale(p, "a:x", 20, t0 - 2 * H, 0, 1000);
        assertTrue(mon.onSale("dup", "a:x", 150, t0, 0, 1000).isEmpty()); // < 10 x median 20
        List<ExploitMonitor.Alert> a = mon.onSale("dup", "a:x", 100, t0 + 1000, 0, 1000);
        assertEquals(1, a.size());
        assertEquals("player-volume", a.get(0).kind());
        assertTrue(mon.onSale("dup", "a:x", 100, t0 + 2000, 0, 1000).isEmpty());
        assertEquals(1, mon.recent().size());
    }

    @Test
    @DisplayName("net sold far above liquidity is a spike")
    void spike() {
        PricingConfig c = cfg();
        c.alertSpikeFactor = 3;
        ExploitMonitor mon = new ExploitMonitor(c);
        List<ExploitMonitor.Alert> a = mon.onSale("p", "a:x", 1, H, 4000, 1000);
        assertTrue(a.stream().anyMatch(x -> x.kind().equals("volume-spike")));
    }

    @Test
    @DisplayName("a tight spread narrows the item's band so sell stays below buy at every edge")
    void itemBand() {
        double b = MarketModel.itemBand(0.3, 180, 150);
        assertTrue(b < 0.0910 && b > 0.08, String.valueOf(b));
        assertTrue(150 * (1 + b) < 180 * (1 - b));
        assertEquals(0.3, MarketModel.itemBand(0.3, 11, 4), 1e-9);
        MarketModel m = new MarketModel(cfg());
        m.record("a:head", 1e9, 0);
        assertEquals(1 - b, m.multiplier("a:head", 150, 0, b), 1e-9);
    }
}
