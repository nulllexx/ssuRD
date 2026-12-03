package org.raindrippy.serversideutils.pricing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared test inputs: the real vanilla 1.21.1 graph PriceCore extracted, and the shipped config. */
final class Fixtures {
    private static Graph vanilla;

    private Fixtures() {}

    static synchronized Graph vanilla() throws IOException {
        if (vanilla == null) {
            Path tmp = Files.createTempFile("vanilla-graph", ".json.gz");
            try (InputStream in = Fixtures.class.getResourceAsStream("/pricing/vanilla-graph.json.gz")) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            vanilla = Graph.load(tmp, null);
            Files.deleteIfExists(tmp);
        }
        return vanilla;
    }

    static Map<String, String> defaultTexts() throws IOException {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String f : PricingConfig.FILES) {
            try (InputStream in = Fixtures.class.getResourceAsStream("/pricing/" + f)) {
                texts.put(f, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return texts;
    }

    static PricingConfig defaults() throws IOException {
        return PricingConfig.fromTexts(defaultTexts());
    }

    /** Defaults plus extra pricing.yml text appended (later keys win in SnakeYAML? no: duplicates fail), so tests patch fields. */
    static PricingConfig defaults(java.util.function.Consumer<PricingConfig> patch) throws IOException {
        PricingConfig c = defaults();
        patch.accept(c);
        return c;
    }
}
