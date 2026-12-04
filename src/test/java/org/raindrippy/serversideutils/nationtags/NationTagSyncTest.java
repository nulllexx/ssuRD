package org.raindrippy.serversideutils.nationtags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The PowerRanks commands nation tags issue, and the colours nations pick. */
class NationTagSyncTest {
    @TempDir
    Path dir;

    private final FakePowerRanks pr = new FakePowerRanks();
    private NationTagConfig config;
    private NationTagSync sync;

    private static final NationTags.Nation DANZIG = new NationTags.Nation(
            UUID.fromString("a51a0751-0000-0000-0000-000000000001"), "The-Free-State-Of-Danzig", 0xd81b60);
    private static final UUID MA = UUID.randomUUID();
    private static final UUID JOE = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        config = new NationTagConfig(dir.toFile(), Logger.getLogger("test"));
        config.refresh();
        sync = new NationTagSync(pr, null, config, Logger.getLogger("test"));
    }

    @Test
    @DisplayName("a nation member gets the nation's tag, replacing a hand-made one")
    void tagsMembers() {
        pr.defined.put("FSOD", "&7[&cFSOD&7]");
        pr.tags.put(MA, new HashSet<>(Set.of("FSOD")));
        sync.sync(List.of(new NationTagSync.Online("ma_cix42", MA, DANZIG)));
        assertEquals(List.of(
                "createusertag nation_a51a0751 &7[&cFSOD&7]",
                "setusertag ma_cix42 nation_a51a0751"), pr.commands);
    }

    @Test
    @DisplayName("nothing is sent once everything is in line")
    void idle() {
        pr.defined.put("nation_a51a0751", "&7[&cFSOD&7]");
        pr.tags.put(MA, new HashSet<>(Set.of("nation_a51a0751")));
        sync.sync(List.of(new NationTagSync.Online("ma_cix42", MA, DANZIG)));
        assertTrue(pr.commands.isEmpty(), pr.commands.toString());
    }

    @Test
    @DisplayName("a picked colour edits the tag and redraws its members")
    void pickedColour() {
        pr.defined.put("nation_a51a0751", "&7[&cFSOD&7]");
        pr.tags.put(MA, new HashSet<>(Set.of("nation_a51a0751")));
        config.setColour(DANZIG.id(), 'd');
        sync.sync(List.of(new NationTagSync.Online("ma_cix42", MA, DANZIG)));
        assertEquals(List.of(
                "editusertag nation_a51a0751 &7[&dFSOD&7]",
                "setusertag ma_cix42 nation_a51a0751"), pr.commands);
    }

    @Test
    @DisplayName("picked colours survive a restart, by nation id; reset goes back to Territoria's")
    void coloursPersist() {
        config.setColour(DANZIG.id(), '5');
        NationTagConfig reloaded = new NationTagConfig(dir.toFile(), Logger.getLogger("test"));
        assertEquals('5', reloaded.colourFor(DANZIG));
        assertTrue(reloaded.hasPickedColour(DANZIG.id()));
        NationTags.Nation renamed = new NationTags.Nation(DANZIG.id(), "Danzig-Reborn", 0xd81b60);
        assertEquals('5', reloaded.colourFor(renamed));

        reloaded.setColour(DANZIG.id(), (char) 0);
        NationTagConfig again = new NationTagConfig(dir.toFile(), Logger.getLogger("test"));
        assertEquals('c', again.colourFor(DANZIG));
        assertFalse(again.hasPickedColour(DANZIG.id()));
    }

    @Test
    @DisplayName("leaving a nation drops our tag only; hand-made ones stay")
    void untagsLeavers() {
        pr.tags.put(JOE, new HashSet<>(Set.of("nation_a51a0751", "VIP")));
        sync.sync(List.of(new NationTagSync.Online("Joe", JOE, null)));
        assertEquals(List.of("delusertag Joe nation_a51a0751"), pr.commands);
    }

    @Test
    @DisplayName("nation-tags.yml overrides the tag text")
    void overrides() throws Exception {
        Path file = dir.resolve(NationTagConfig.FILE_NAME);
        Files.writeString(file, """
                enabled: true
                tags:
                  The-Free-State-Of-Danzig: D Z G
                """);
        file.toFile().setLastModified(5_000_000L);
        config.refresh();
        sync.sync(List.of(new NationTagSync.Online("ma_cix42", MA, DANZIG)));
        assertEquals("createusertag nation_a51a0751 &7[&cDZG&7]", pr.commands.get(0));
    }

    @Test
    @DisplayName("writes a default nation-tags.yml that is on")
    void defaultFile() {
        assertTrue(Files.exists(dir.resolve(NationTagConfig.FILE_NAME)));
        assertTrue(config.isEnabled());
        assertEquals("FSOD", config.tagFor(DANZIG));
        assertEquals('c', config.colourFor(DANZIG));
    }

    private static final class FakePowerRanks implements PowerRanksBridge {
        final Map<String, String> defined = new HashMap<>();
        final Map<UUID, Set<String>> tags = new HashMap<>();
        final List<String> commands = new ArrayList<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public Map<String, String> usertags() {
            return defined;
        }

        @Override
        public Set<String> playerTags(UUID player) {
            return tags.get(player);
        }

        @Override
        public void command(String args) {
            commands.add(args);
        }

        @Override
        public void refreshTabName(Player player) {
            commands.add("refresh " + player.getName());
        }
    }
}
