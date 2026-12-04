package org.raindrippy.serversideutils.nationtags;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * The nation tag settings in the plugin's data folder:
 * <ul>
 *   <li>{@code nation-tags.yml}, edited by staff: the switch, and hand-picked tags for nations
 *       whose initials are wrong. Re-read while running when it changes; written with defaults
 *       when missing.</li>
 *   <li>{@code nation-colors.yml}, written by {@code /nationcolor}: the colour each nation picked,
 *       by nation UUID so a rename keeps it.</li>
 * </ul>
 */
public final class NationTagConfig {
    static final String FILE_NAME = "nation-tags.yml";
    static final String COLOURS_FILE_NAME = "nation-colors.yml";

    static final String DEFAULT_FILE = """
            # Nation tags: each player's Territoria nation is shown as a short PowerRanks usertag,
            # e.g. &7[&cFSOD&7], in the tab list and chat. Changes here apply within a few seconds.
            # Tag colours are picked in game with /nationcolor (stored in nation-colors.yml).
            enabled: true

            # The tag for a nation, when its initials are not what you want.
            # Key: the nation's exact name. Letters and digits only, at most 6.
            tags:
              # The-Free-State-Of-Danzig: DZG
            """;

    private final File file;
    private final File coloursFile;
    private final Logger logger;
    private boolean enabled = true;
    private Map<String, String> tags = Map.of();
    private final Map<UUID, Character> colours = new HashMap<>();
    private long seenModified = Long.MIN_VALUE;
    private long seenLength = Long.MIN_VALUE;

    public NationTagConfig(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, FILE_NAME);
        this.coloursFile = new File(dataFolder, COLOURS_FILE_NAME);
        this.logger = logger;
        loadColours();
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** The tag text for a nation: the override if set, else its initials. */
    public String tagFor(NationTags.Nation nation) {
        String override = tags.get(nation.name().toLowerCase(Locale.ROOT));
        String tag = override != null ? override : NationTags.abbreviate(nation.name());
        tag = NationTags.sanitizeTag(tag);
        return tag.isEmpty() ? "?" : tag;
    }

    /** The colour code for a nation's tag: the one it picked, else the nearest to its own. */
    public char colourFor(NationTags.Nation nation) {
        Character picked = colours.get(nation.id());
        return picked != null ? picked : NationTags.nearestCode(nation.rgb());
    }

    /** Whether the nation picked its colour (rather than using its Territoria colour). */
    public boolean hasPickedColour(UUID nation) {
        return colours.containsKey(nation);
    }

    /** Sets (or, with 0, clears) a nation's picked colour and saves it. */
    public void setColour(UUID nation, char code) {
        if (code == 0) {
            colours.remove(nation);
        } else {
            colours.put(nation, code);
        }
        YamlConfiguration yaml = new YamlConfiguration();
        colours.forEach((id, c) -> yaml.set(id.toString(), String.valueOf(c)));
        try {
            yaml.save(coloursFile);
        } catch (IOException e) {
            logger.warning("Could not save " + COLOURS_FILE_NAME + ": " + e.getMessage());
        }
    }

    private void loadColours() {
        if (!coloursFile.exists()) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(coloursFile);
        } catch (IOException | InvalidConfigurationException e) {
            logger.warning(COLOURS_FILE_NAME + " could not be read (" + e.getMessage()
                    + "); nations use their own colours until one is picked again");
            return;
        }
        for (String key : yaml.getKeys(false)) {
            char code = NationTags.parseColour(String.valueOf(yaml.get(key)));
            try {
                if (code != 0) {
                    colours.put(UUID.fromString(key), code);
                }
            } catch (IllegalArgumentException ignored) {
                // not a nation id; skip
            }
        }
    }

    /** Reads nation-tags.yml again if it changed; writes the default one when it is missing. */
    public void refresh() {
        if (!file.exists()) {
            writeDefault();
        }
        long modified = file.lastModified();
        long length = file.length();
        if (modified == seenModified && length == seenLength) {
            return;
        }
        seenModified = modified;
        seenLength = length;
        load();
    }

    private void writeDefault() {
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            Files.writeString(file.toPath(), DEFAULT_FILE, StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warning("Could not write " + FILE_NAME + ": " + e.getMessage());
        }
    }

    private void load() {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException e) {
            // Keep what was loaded before: a half-saved edit should not drop every tag.
            logger.warning(FILE_NAME + " could not be read (" + e.getMessage()
                    + "); keeping the previous settings");
            return;
        }
        enabled = yaml.getBoolean("enabled", true);

        Map<String, String> newTags = new HashMap<>();
        ConfigurationSection tagSection = yaml.getConfigurationSection("tags");
        if (tagSection != null) {
            for (String nation : tagSection.getKeys(false)) {
                String tag = NationTags.sanitizeTag(tagSection.getString(nation));
                if (tag.isEmpty()) {
                    logger.warning(FILE_NAME + ": the tag for " + nation
                            + " needs letters or digits; using its initials");
                    continue;
                }
                newTags.put(nation.toLowerCase(Locale.ROOT), tag);
            }
        }
        tags = newTags;
    }
}
