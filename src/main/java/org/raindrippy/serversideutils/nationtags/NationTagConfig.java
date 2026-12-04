package org.raindrippy.serversideutils.nationtags;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * {@code nation-tags.yml} in the plugin's data folder: the switch, and hand-picked tags or
 * colours for nations whose automatic ones are wrong. Re-read while running when the file
 * changes; written with defaults when missing.
 */
public final class NationTagConfig {
    static final String FILE_NAME = "nation-tags.yml";

    static final String DEFAULT_FILE = """
            # Nation tags: each player's Territoria nation is shown as a short PowerRanks usertag,
            # e.g. &7[&cFSOD&7], in the tab list and chat. Changes here apply within a few seconds.
            enabled: true

            # The tag for a nation, when its initials are not what you want.
            # Key: the nation's exact name. Letters and digits only, at most 6.
            tags:
              # The-Free-State-Of-Danzig: DZG

            # The colour of a nation's tag: a colour code (0-9, a-f), as in &c.
            # Default: the code nearest the nation's colour in Territoria.
            colors:
              # The_Astryx_Federation: d
            """;

    private final File file;
    private final Logger logger;
    private boolean enabled = true;
    private Map<String, String> tags = Map.of();
    private Map<String, Character> colours = Map.of();
    private long seenModified = Long.MIN_VALUE;
    private long seenLength = Long.MIN_VALUE;

    public NationTagConfig(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, FILE_NAME);
        this.logger = logger;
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

    /** The colour code for a nation's tag: the override if set, else the nation's own. */
    public char colourFor(NationTags.Nation nation) {
        Character override = colours.get(nation.name().toLowerCase(Locale.ROOT));
        return override != null ? override : nation.colour();
    }

    /** Reads the file again if it changed; writes the default one when it is missing. */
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

        Map<String, Character> newColours = new HashMap<>();
        ConfigurationSection colourSection = yaml.getConfigurationSection("colors");
        if (colourSection != null) {
            for (String nation : colourSection.getKeys(false)) {
                String code = String.valueOf(colourSection.get(nation)).trim()
                        .replace("&", "").toLowerCase(Locale.ROOT);
                if (!code.matches("[0-9a-f]")) {
                    logger.warning(FILE_NAME + ": the colour for " + nation
                            + " must be one code, 0-9 or a-f; using the nation's colour");
                    continue;
                }
                newColours.put(nation.toLowerCase(Locale.ROOT), code.charAt(0));
            }
        }
        tags = newTags;
        colours = newColours;
    }
}
