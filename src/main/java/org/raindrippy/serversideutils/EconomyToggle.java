package org.raindrippy.serversideutils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;

/**
 * Whether the server economy is on: the shop, selling, {@code /sendmoney} and the balance on the
 * scoreboard. Read from {@code economy.json} in the plugin's data folder:
 *
 * <pre>{"enabled": true, "changed_by": "bako", "changed_at": "2026-12-03T12:00:00Z"}</pre>
 *
 * <p>The admin panel writes the file (atomically) and the plugin re-reads it while running
 * ({@link #refresh}), so a change needs no restart. Only {@code enabled} is read; the rest is for
 * people looking at the file.
 *
 * <p>Off unless the file says otherwise: a missing, unreadable or invalid file means off, which is
 * the safe side (no money changes hands). This replaces the old built-in
 * {@code DIGITAL_ECONOMY_ENABLED}, which was off.
 *
 * <p>Field names are shared with the RainDrippy API ({@code console/economy.rs}); change both
 * together.
 */
public final class EconomyToggle implements BooleanSupplier {
    static final String FILE_NAME = "economy.json";

    private final File file;
    private final Logger logger;
    private volatile boolean enabled;
    /** What the file looked like when last read, so an unchanged file is not parsed again. */
    private long seenModified = Long.MIN_VALUE;
    private long seenLength = Long.MIN_VALUE;

    public EconomyToggle(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, FILE_NAME);
        this.logger = logger;
    }

    /** Whether the economy is on. Cheap; safe from any thread. */
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public boolean getAsBoolean() {
        return enabled;
    }

    /**
     * Reads the file again if it changed since the last read. Returns whether the economy was
     * switched on or off by it.
     */
    public boolean refresh() {
        long modified = file.lastModified(); // 0 when missing
        long length = file.length();
        if (modified == seenModified && length == seenLength) {
            return false;
        }
        seenModified = modified;
        seenLength = length;
        boolean now = read();
        boolean changed = now != enabled;
        enabled = now;
        return changed;
    }

    private boolean read() {
        String raw;
        try {
            raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return false;
        } catch (IOException e) {
            logger.severe("Could not read " + FILE_NAME + " (" + e.getMessage() + "); the economy is off");
            return false;
        }
        Object parsed;
        try {
            parsed = new JSONParser().parse(raw);
        } catch (ParseException e) {
            logger.severe(FILE_NAME + " is not valid JSON; the economy is off");
            return false;
        }
        if (!(parsed instanceof JSONObject json) || !(json.get("enabled") instanceof Boolean on)) {
            logger.severe(FILE_NAME + " must be a JSON object with \"enabled\": true or false; the economy is off");
            return false;
        }
        return on;
    }
}
