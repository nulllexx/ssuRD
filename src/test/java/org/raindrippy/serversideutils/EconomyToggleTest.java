package org.raindrippy.serversideutils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The economy switch the admin panel writes to economy.json. */
class EconomyToggleTest {
    @TempDir
    Path dir;

    private EconomyToggle toggle() {
        return new EconomyToggle(dir.toFile(), Logger.getLogger("test"));
    }

    private void write(String json, long modified) throws Exception {
        Path f = dir.resolve(EconomyToggle.FILE_NAME);
        Files.writeString(f, json);
        // Some filesystems keep only whole seconds; set it so a rewrite is always seen.
        f.toFile().setLastModified(modified);
    }

    @Test
    @DisplayName("off without the file, so nothing changes hands until staff turn it on")
    void offByDefault() {
        EconomyToggle t = toggle();
        assertFalse(t.refresh(), "already off");
        assertFalse(t.isEnabled());
    }

    @Test
    @DisplayName("follows the file while running, and only reports real switches")
    void followsTheFile() throws Exception {
        EconomyToggle t = toggle();
        t.refresh();
        write("{\"enabled\": true, \"changed_by\": \"bako\"}", 1_000_000L);
        assertTrue(t.refresh(), "switched on");
        assertTrue(t.isEnabled());
        assertTrue(t.getAsBoolean());
        assertFalse(t.refresh(), "unchanged file");
        write("{\"enabled\": true, \"changed_by\": \"someone else\"}", 2_000_000L);
        assertFalse(t.refresh(), "rewritten but still on");
        write("{\"enabled\": false}", 3_000_000L);
        assertTrue(t.refresh(), "switched off");
        assertFalse(t.isEnabled());
    }

    @Test
    @DisplayName("a broken or deleted file turns it off")
    void failsClosed() throws Exception {
        EconomyToggle t = toggle();
        for (String bad : new String[]{"{\"enabled\": \"yes\"}", "not json", "[true]", "{}"}) {
            write("{\"enabled\": true}", 1_000_000L);
            t.refresh();
            assertTrue(t.isEnabled());
            write(bad, 2_000_000L);
            assertTrue(t.refresh(), bad);
            assertFalse(t.isEnabled(), bad);
        }
        write("{\"enabled\": true}", 3_000_000L);
        t.refresh();
        Files.delete(dir.resolve(EconomyToggle.FILE_NAME));
        assertTrue(t.refresh());
        assertFalse(t.isEnabled(), "deleted");
    }
}
