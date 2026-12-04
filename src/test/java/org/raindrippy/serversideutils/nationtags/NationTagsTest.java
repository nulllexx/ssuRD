package org.raindrippy.serversideutils.nationtags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Territoria nations turned into hand-made-looking usertags. */
class NationTagsTest {
    @Test
    @DisplayName("initials match the tags staff wrote by hand for the live nations")
    void matchesHandMadeTags() {
        assertEquals("FSOD", NationTags.abbreviate("The-Free-State-Of-Danzig"));
        assertEquals("TAF", NationTags.abbreviate("The_Astryx_Federation"));
        assertEquals("KOB", NationTags.abbreviate("The-Kingdom-of-Bavaria"));
    }

    @Test
    @DisplayName("other name shapes give sensible initials")
    void otherNames() {
        assertEquals("ROM", NationTags.abbreviate("Rome"));
        assertEquals("ML", NationTags.abbreviate("MapleLeaf"));
        assertEquals("NR", NationTags.abbreviate("north  republic"));
        assertEquals("THE", NationTags.abbreviate("The"));
        assertEquals("ABCDEF", NationTags.abbreviate("a b c d e f g h"));
        assertEquals("", NationTags.abbreviate("---"));
    }

    @Test
    @DisplayName("reads Territoria's team, with the hex colour Bukkit spells as §x codes")
    void parsesHexPrefix() {
        NationTags.Nation n = NationTags.parseTeam("tr_a51a0751",
                "§x§d§8§1§b§6§0[The-Free-State-Of-Danzig] ");
        assertEquals("a51a0751", n.id());
        assertEquals("The-Free-State-Of-Danzig", n.name());
        assertEquals('c', n.colour());
        assertEquals("nation_a51a0751", n.key());
    }

    @Test
    @DisplayName("also reads a plain colour code, or none")
    void parsesLegacyPrefix() {
        assertEquals('e', NationTags.parseTeam("tr_1", "§e[Bavaria] §r").colour());
        assertEquals('f', NationTags.parseTeam("tr_1", "[Bavaria] ").colour());
        assertEquals("Bavaria", NationTags.parseTeam("tr_1", "§e[Bavaria] §r").name());
    }

    @Test
    @DisplayName("ignores other teams and empty prefixes")
    void ignoresOtherTeams() {
        assertNull(NationTags.parseTeam("0-Owner", "[x] "));
        assertNull(NationTags.parseTeam("tr_", "[x] "));
        assertNull(NationTags.parseTeam("tr_1", "§c "));
        assertNull(NationTags.parseTeam("tr_1", null));
    }

    @Test
    @DisplayName("nation colours round to the nearest chat colour")
    void nearestColour() {
        assertEquals('c', NationTags.nearestCode(0xd81b60)); // Danzig
        assertEquals('9', NationTags.nearestCode(0x3949ab)); // Astryx
        assertEquals('e', NationTags.nearestCode(0xfdd835)); // Bavaria
        assertEquals('f', NationTags.nearestCode(0xffffff));
    }

    @Test
    @DisplayName("tag text is safe for a console command and styled like the hand-made ones")
    void tagText() {
        assertEquals("FSOD", NationTags.sanitizeTag("F S-O_D"));
        assertEquals("ABCDEF", NationTags.sanitizeTag("ABCDEFGH"));
        assertEquals("", NationTags.sanitizeTag(null));
        assertEquals("&7[&cFSOD&7]", NationTags.usertagValue("FSOD", 'c'));
    }
}
