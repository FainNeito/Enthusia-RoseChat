package dev.rosewood.rosechat.chat;

import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlayerMentionsTest {
    @Test void matchesNamesAsWords() {
        for (String input : new String[]{"Hi Fain_1!", "@fAiN_1,", "Fain_1", "(Fain_1)"})
            assertTrue(PlayerMentions.matches(input, "Fain_1"), input);
        for (String input : new String[]{"Fain_12", "_Fain_1", "x@Fain_1", "Fain_1_", "Fain", ""})
            assertFalse(PlayerMentions.matches(input, "Fain_1"), input);
        assertTrue(PlayerMentions.matches("hey @.Steve!", ".Steve"));
        assertFalse(PlayerMentions.matches("xSteve", ".Steve"));
    }

    @Test void limitsDelivery() {
        assertTrue(PlayerMentions.allowed("global", true, false));
        assertTrue(PlayerMentions.allowed("guild", true, false));
        for (String channel : new String[]{"staff", "ally", "guildmod", "local"})
            assertFalse(PlayerMentions.allowed(channel, true, false));
        assertFalse(PlayerMentions.allowed("global", false, false));
        assertFalse(PlayerMentions.allowed("guild", true, true));
    }

    @Test void highlightsOnlyVisibleTextWithoutMutatingOriginal() {
        var original = Component.text("Hello ").hoverEvent(Component.text("Alex"))
                .append(Component.text("@Alex!", NamedTextColor.WHITE));
        var copy = PlayerMentions.highlight(original, "Alex");
        assertNotEquals(original, copy);
        assertEquals(original.hoverEvent(), copy.hoverEvent());
        assertTrue(copy.toString().contains("gold"));
        assertFalse(original.toString().contains("gold"));
        assertEquals(original, PlayerMentions.highlight(original, "Al"));
        var hoverOnly = Component.text("Hidden").hoverEvent(Component.text("Alex"));
        assertEquals(hoverOnly, PlayerMentions.highlight(hoverOnly, "Alex"));
    }

    @Test void matchesAcrossGradientAndStyleBoundaries() {
        var gradient = Component.text("Hi ").append(Component.text("Fa", NamedTextColor.BLUE))
                .append(Component.text("in", NamedTextColor.RED));
        var result = PlayerMentions.highlight(gradient, "Fain");
        assertNotEquals(gradient, result);
        assertEquals(gradient, PlayerMentions.highlight(gradient, "Fa"));
        assertEquals(gradient, PlayerMentions.highlight(gradient, "in"));
    }

    @Test void sharesCooldownPerListener() {
        var pings = new PlayerMentions();
        UUID id = UUID.randomUUID();
        assertTrue(pings.claim(id, 0));
        assertFalse(pings.claim(id, 4999));
        assertTrue(pings.claim(UUID.randomUUID(), 4999));
        assertTrue(pings.claim(id, 5000));
    }
}
