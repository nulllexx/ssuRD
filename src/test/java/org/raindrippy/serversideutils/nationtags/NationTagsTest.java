package org.raindrippy.serversideutils.nationtags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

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
    @DisplayName("a nation's usertag key is stable: the first 8 of its UUID")
    void key() {
        NationTags.Nation n = new NationTags.Nation(
                UUID.fromString("a51a0751-1111-2222-3333-444455556666"), "X", 0);
        assertEquals("nation_a51a0751", n.key());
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
    @DisplayName("players can type a colour by name or by code")
    void parsesColours() {
        assertEquals('c', NationTags.parseColour("red"));
        assertEquals('c', NationTags.parseColour("RED"));
        assertEquals('d', NationTags.parseColour("pink"));
        assertEquals('1', NationTags.parseColour("dark-blue"));
        assertEquals('8', NationTags.parseColour("dark grey"));
        assertEquals('e', NationTags.parseColour("&e"));
        assertEquals('5', NationTags.parseColour("5"));
        assertEquals(0, NationTags.parseColour("rainbow"));
        assertEquals(0, NationTags.parseColour("&k"));
        assertEquals(0, NationTags.parseColour(null));
    }

    @Test
    @DisplayName("every colour is offered once, by a name that parses back to it")
    void colourNames() {
        assertEquals(16, NationTags.colourNames().size());
        for (String name : NationTags.colourNames()) {
            char code = NationTags.parseColour(name);
            assertTrue(code != 0, name);
            assertEquals(name, NationTags.colourName(code));
        }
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
