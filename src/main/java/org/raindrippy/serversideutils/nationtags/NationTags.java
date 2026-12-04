package org.raindrippy.serversideutils.nationtags;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a Territoria nation into a short PowerRanks usertag in the style staff used to write by
 * hand: {@code &7[&cFSOD&7]}, gray brackets around the nation's initials in its colour.
 *
 * <p>Territoria keeps every nation in a scoreboard team named {@code tr_<8 hex>} whose prefix is
 * {@code "[Nation-Name] "} in the nation's colour. That team is the only part of Territoria a Bukkit
 * plugin can see, so it is what this reads.
 */
public final class NationTags {
    /** Territoria's team names: {@code tr_} plus the first 8 characters of the nation's UUID. */
    public static final String TEAM_PREFIX = "tr_";
    /** Our PowerRanks usertag keys, so ours can be told apart from tags staff made by hand. */
    public static final String KEY_PREFIX = "nation_";
    static final int MAX_TAG_LENGTH = 6;

    /** The 16 chat colours, by code. */
    private static final char[] CODES = "0123456789abcdef".toCharArray();
    private static final int[] RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    private static final Pattern HEX_COLOUR =
            Pattern.compile("§x((?:§[0-9a-fA-F]){6})");
    private static final Pattern LEGACY_COLOUR = Pattern.compile("§([0-9a-fA-F])");
    private static final Pattern FORMAT_CODE = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");
    private static final Pattern BRACKETED = Pattern.compile("^\\s*\\[(.+)]\\s*$");

    private NationTags() {
    }

    /**
     * A nation as its Territoria team shows it.
     *
     * @param id     the team name without {@code tr_}; stable across renames
     * @param name   the nation's name, e.g. {@code The-Free-State-Of-Danzig}
     * @param colour the chat colour code nearest the nation's colour, or {@code 'f'} if the
     *               prefix carried none
     */
    public record Nation(String id, String name, char colour) {
        /** The PowerRanks usertag key for this nation. */
        public String key() {
            return KEY_PREFIX + id;
        }
    }

    /**
     * Reads a Territoria team. Returns null for any other team, or one whose prefix holds no name.
     *
     * @param prefix the team prefix as Bukkit gives it: legacy text with {@code §} codes
     */
    public static Nation parseTeam(String teamName, String prefix) {
        if (teamName == null || !teamName.startsWith(TEAM_PREFIX) || prefix == null) {
            return null;
        }
        String id = teamName.substring(TEAM_PREFIX.length());
        if (id.isEmpty()) {
            return null;
        }
        String plain = FORMAT_CODE.matcher(prefix).replaceAll("");
        Matcher bracketed = BRACKETED.matcher(plain);
        String name = (bracketed.matches() ? bracketed.group(1) : plain).trim();
        if (name.isEmpty()) {
            return null;
        }
        return new Nation(id, name, colourOf(prefix));
    }

    /** The colour code nearest the first colour in a legacy-coded string; {@code 'f'} if none. */
    static char colourOf(String legacy) {
        Matcher hex = HEX_COLOUR.matcher(legacy);
        Matcher code = LEGACY_COLOUR.matcher(legacy);
        int hexAt = hex.find() ? hex.start() : Integer.MAX_VALUE;
        int codeAt = code.find() ? code.start() : Integer.MAX_VALUE;
        if (hexAt == Integer.MAX_VALUE && codeAt == Integer.MAX_VALUE) {
            return 'f';
        }
        if (hexAt <= codeAt) {
            String digits = hex.group(1).replace("§", "");
            return nearestCode(Integer.parseInt(digits, 16));
        }
        return Character.toLowerCase(code.group(1).charAt(0));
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
