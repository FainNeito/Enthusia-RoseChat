package dev.rosewood.rosechat.chat;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;

public final class PlayerMentions {
    private final Map<UUID, Long> nextSound = new HashMap<>();

    public static boolean allowed(String channel, boolean localPlayer, boolean spy) {
        return localPlayer && !spy && ("global".equalsIgnoreCase(channel) || "guild".equalsIgnoreCase(channel));
    }

    private static Pattern pattern(String name) {
        return Pattern.compile("(?<![\\p{L}\\p{N}_@])@?" + Pattern.quote(name)
                + "(?![\\p{L}\\p{N}_])", Pattern.CASE_INSENSITIVE);
    }

    public static boolean matches(String input, String name) {
        if (input == null || name == null || name.isBlank())
            return false;
        // Most recipients are not mentioned. Avoid compiling patterns on that path.
        for (int i = 0; i <= input.length() - name.length(); i++)
            if (input.regionMatches(true, i, name, 0, name.length()))
                return pattern(name).matcher(input).find();
        return false;
    }

    public static Component highlight(Component rendered, String name) {
        StringBuilder visible = new StringBuilder();
        collect(rendered, visible);
        var matcher = pattern(name).matcher(visible);
        BitSet gold = new BitSet();
        while (matcher.find())
            gold.set(matcher.start(), matcher.end());
        return gold.isEmpty() ? rendered : new Painter(gold).paint(rendered);
    }

    // Gradients can emit one component per letter. Match visible text across
    // those boundaries, never hover text, commands, or item metadata.
    private static void collect(Component node, StringBuilder text) {
        text.append(node instanceof TextComponent t ? t.content() : " ");
        node.children().forEach(child -> collect(child, text));
    }

    private static final class Painter {
        private final BitSet gold;
        private int offset;

        Painter(BitSet gold) {
            this.gold = gold;
        }

        Component paint(Component node) {
            List<Component> children = new java.util.ArrayList<>();
            Component result = node;
            if (node instanceof TextComponent text) {
                String value = text.content();
                int end = offset + value.length();
                int first = gold.nextSetBit(offset);
                if (first >= 0 && first < end) {
                    // Keep the parent style for inherited clicks, hovers and unmarked children.
                    result = text.content("");
                    for (int pos = offset; pos < end;) {
                        boolean marked = gold.get(pos);
                        int next = marked ? gold.nextClearBit(pos) : gold.nextSetBit(pos);
                        if (next < 0 || next > end)
                            next = end;
                        var part = Component.text(value.substring(pos - offset, next - offset));
                        children.add(marked ? part.color(NamedTextColor.GOLD) : part);
                        pos = next;
                    }
                }
                offset = end;
            } else {
                offset++;
            }
            for (var child : node.children())
                children.add(paint(child));
            return result.children(children);
        }
    }

    // Called only on the server thread. Both channels share one recipient cooldown.
    public boolean claim(UUID id, long nowMillis) {
        if (nextSound.getOrDefault(id, Long.MIN_VALUE) > nowMillis)
            return false;
        nextSound.values().removeIf(deadline -> deadline <= nowMillis);
        nextSound.put(id, nowMillis + 5000);
        return true;
    }
}
