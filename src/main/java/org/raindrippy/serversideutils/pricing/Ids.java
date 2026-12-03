package org.raindrippy.serversideutils.pricing;

import java.util.Locale;
import java.util.regex.Pattern;

/** Small helpers for registry ids ({@code namespace:path}) and glob patterns over them. */
public final class Ids {
    /** Prefix that marks a fluid in the solver's value map; one unit is one millibucket. */
    public static final String FLUID = "fluid:";

    private Ids() {}

    public static String namespace(String id) {
        int i = id.indexOf(':');
        return i < 0 ? "minecraft" : id.substring(0, i);
    }

    public static String path(String id) {
        int i = id.indexOf(':');
        return i < 0 ? id : id.substring(i + 1);
    }

    public static String normalize(String id) {
        if (id == null) return null;
        String s = id.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("#")) s = s.substring(1);
        return s.indexOf(':') < 0 ? "minecraft:" + s : s;
    }

    public static String fluidKey(String fluidId) {
        return FLUID + fluidId;
    }

    public static boolean isFluidKey(String key) {
        return key.startsWith(FLUID);
    }

    /** {@code create:cogwheel} -> {@code Cogwheel}; used when the server has no translation. */
    public static String prettify(String id) {
        String p = path(id).replace('/', ' ').replace('_', ' ').trim();
        StringBuilder b = new StringBuilder();
        for (String w : p.split("\\s+")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }

    /** Glob over ids: {@code *} matches any run of characters, everything else is literal. */
    public static Pattern glob(String glob) {
        StringBuilder re = new StringBuilder();
        for (char c : glob.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c == '*') re.append(".*");
            else re.append(Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(re.toString());
    }
}
