package org.raindrippy.serversideutils.nationtags;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Turns a Territoria nation into a short PowerRanks usertag in the style staff used to write by
 * hand: {@code &7[&cFSOD&7]}, gray brackets around the nation's initials in its colour.
 */
public final class NationTags {
    /** Our PowerRanks usertag keys, so ours can be told apart from tags staff made by hand. */
    public static final String KEY_PREFIX = "nation_";
    static final int MAX_TAG_LENGTH = 6;

    /** The 16 chat colours, by code. */
    private static final char[] CODES = "0123456789abcdef".toCharArray();
    private static final int[] RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    /** Colour names players can pick, by code; the first name per code is the one shown. */
    private static final Map<String, Character> COLOUR_NAMES = new LinkedHashMap<>();

    static {
        String[][] names = {
                {"red", "c"}, {"dark_red", "4"}, {"gold", "6"}, {"orange", "6"}, {"yellow", "e"},
                {"green", "a"}, {"lime", "a"}, {"dark_green", "2"}, {"aqua", "b"}, {"cyan", "b"},
                {"dark_aqua", "3"}, {"teal", "3"}, {"blue", "9"}, {"dark_blue", "1"}, {"navy", "1"},
                {"pink", "d"}, {"light_purple", "d"}, {"magenta", "d"}, {"purple", "5"},
                {"dark_purple", "5"}, {"white", "f"}, {"gray", "7"}, {"grey", "7"},
                {"dark_gray", "8"}, {"dark_grey", "8"}, {"black", "0"}};
        for (String[] n : names) {
            COLOUR_NAMES.put(n[0], n[1].charAt(0));
        }
    }

    private NationTags() {
    }

    /**
     * A Territoria nation.
     *
     * @param id   the nation's UUID; stable across renames
     * @param name the nation's name, e.g. {@code The-Free-State-Of-Danzig}
     * @param rgb  the nation's colour in Territoria (map, banner)
     */
    public record Nation(UUID id, String name, int rgb) {
        /** The PowerRanks usertag key for this nation. */
        public String key() {
            return KEY_PREFIX + id.toString().substring(0, 8);
        }
    }

    /** The chat colour code closest to an RGB colour. */
    public static char nearestCode(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        char best = 'f';
        long bestDistance = Long.MAX_VALUE;
        for (int i = 0; i < RGB.length; i++) {
            int dr = r - ((RGB[i] >> 16) & 0xFF);
            int dg = g - ((RGB[i] >> 8) & 0xFF);
            int db = b - (RGB[i] & 0xFF);
            long distance = (long) dr * dr + (long) dg * dg + (long) db * db;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = CODES[i];
            }
        }
        return best;
    }

    /**
     * A colour a player typed: a name ({@code red}, {@code dark_blue}), or a code ({@code c},
     * {@code &c}). Returns 0 if it is neither.
     */
    public static char parseColour(String input) {
        if (input == null) {
            return 0;
        }
        String s = input.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        Character named = COLOUR_NAMES.get(s);
        if (named != null) {
            return named;
        }
        if (s.startsWith("&") || s.startsWith("§")) {
            s = s.substring(1);
        }
        return s.length() == 1 && "0123456789abcdef".indexOf(s.charAt(0)) >= 0 ? s.charAt(0) : 0;
    }

    /** The colour names to offer, one per colour. */
    public static List<String> colourNames() {
        List<String> out = new ArrayList<>();
        List<Character> seen = new ArrayList<>();
        COLOUR_NAMES.forEach((name, code) -> {
            if (!seen.contains(code)) {
                seen.add(code);
                out.add(name);
            }
        });
        return out;
    }

    /** The name shown for a colour code, e.g. {@code red} for {@code c}. */
    public static String colourName(char code) {
        for (Map.Entry<String, Character> e : COLOUR_NAMES.entrySet()) {
            if (e.getValue() == code) {
                return e.getKey();
            }
        }
        return "&" + code;
    }

    /**
     * Initials of a nation name, the way staff wrote them by hand: {@code The-Free-State-Of-Danzig}
     * is FSOD and {@code The-Kingdom-of-Bavaria} is KOB (a leading "The" is dropped), but
     * {@code The_Astryx_Federation} is TAF (kept when dropping it would leave fewer than 3 letters).
     * A one-word name gives its first 3 letters. At most {@value #MAX_TAG_LENGTH} characters.
     */
    public static String abbreviate(String name) {
        String split = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2");
        List<String> words = new ArrayList<>();
        for (String word : split.split("[^A-Za-z0-9]+")) {
            if (!word.isEmpty()) {
                words.add(word);
            }
        }
        if (words.isEmpty()) {
            return "";
        }
        if (words.size() == 1) {
            String word = words.get(0);
            return word.substring(0, Math.min(3, word.length())).toUpperCase(Locale.ROOT);
        }
        if (words.get(0).equalsIgnoreCase("the")) {
            String withoutThe = initials(words.subList(1, words.size()));
            if (withoutThe.length() >= 3) {
                return withoutThe;
            }
        }
        return initials(words);
    }

    private static String initials(List<String> words) {
        StringBuilder out = new StringBuilder();
        for (String word : words) {
            if (out.length() == MAX_TAG_LENGTH) {
                break;
            }
            out.append(Character.toUpperCase(word.charAt(0)));
        }
        return out.toString();
    }

    /**
     * Keeps only letters and digits, at most {@value #MAX_TAG_LENGTH}: the tag goes through a
     * PowerRanks console command, where a space would split it.
     */
    public static String sanitizeTag(String tag) {
        String clean = tag == null ? "" : tag.replaceAll("[^A-Za-z0-9]", "");
        return clean.length() > MAX_TAG_LENGTH ? clean.substring(0, MAX_TAG_LENGTH) : clean;
    }

    /** The usertag text, e.g. {@code &7[&cFSOD&7]}. */
    public static String usertagValue(String tag, char colour) {
        return "&7[&" + colour + tag + "&7]";
    }
}
