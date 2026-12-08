package dev.rosewood.rosechat.shadow;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Private local operator file; never read from public bundled defaults. */
final class ShadowFileConfig {
    static final String NAME = "shadow-private.json";
    private static final Set<String> FLAGS = Set.of("enabled", "notice_confirmed");
    private static final Map<String, String> NAMES = Map.of(
            "enabled", "ROSECHAT_SHADOW_ENABLED",
            "notice_confirmed", "ROSECHAT_SHADOW_NOTICE_CONFIRMED",
            "scope", "ROSECHAT_SHADOW_SCOPE",
            "channel", "ROSECHAT_SHADOW_CHANNEL",
            "endpoint", "ROSECHAT_SHADOW_ENDPOINT",
            "alias_key", "ROSECHAT_SHADOW_ALIAS_KEY",
            "send_key", "ROSECHAT_SHADOW_SEND_KEY",
            "receipt_key", "ROSECHAT_SHADOW_RECEIPT_KEY",
            "access_client_id", "ROSECHAT_SHADOW_ACCESS_CLIENT_ID",
            "access_client_secret", "ROSECHAT_SHADOW_ACCESS_CLIENT_SECRET");

    private ShadowFileConfig() { }

    static Map<String, String> read(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return Map.of();
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 4096) {
            throw invalid();
        }
        byte[] bytes;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(4097);
        }
        if (bytes.length > 4096) {
            throw invalid();
        }
        var decoder = StandardCharsets.UTF_8.newDecoder();
        String raw = decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        try (var reader = new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);
            Map<String, String> result = new HashMap<>();
            reader.beginObject();
            while (reader.hasNext()) {
                String field = reader.nextName();
                String key = NAMES.get(field);
                if (key == null || result.containsKey(key)) {
                    throw invalid();
                }
                if (FLAGS.contains(field) && reader.peek() == JsonToken.BOOLEAN) {
                    result.put(key, Boolean.toString(reader.nextBoolean()));
                } else if (!FLAGS.contains(field) && reader.peek() == JsonToken.STRING) {
                    result.put(key, reader.nextString());
                } else {
                    throw invalid();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw invalid();
            }
            return Map.copyOf(result);
        } catch (IllegalStateException | IOException failure) {
            // Gson parse diagnostics can include input; never propagate them.
            throw invalid();
        }
    }

    private static IOException invalid() {
        return new IOException("Invalid private shadow configuration");
    }
}
