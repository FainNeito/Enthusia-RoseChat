package dev.rosewood.rosechat.shadow;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShadowCaptureTest {
    @TempDir Path root;
    static final byte[] ALIAS = key(1);
    static final byte[] SEND = key(2);
    static final byte[] RECEIPT = key(3);
    private static final UUID PLAYER = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");

    private static byte[] key(int value) {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) value);
        return key;
    }

    @Test
    void disabledByDefaultAndNoticeRequired() throws Exception {
        Path dir = root.resolve("spool");
        assertNull(ShadowCapture.open(dir, Map.of()));
        assertFalse(Files.exists(dir));
        assertThrows(IllegalArgumentException.class, () -> ShadowCapture.open(dir,
                Map.of("ROSECHAT_SHADOW_ENABLED", "true")));
        assertFalse(Files.exists(dir));
        assertThrows(IllegalArgumentException.class, () -> new ShadowTransport(
                URI.create("http://example.invalid/v1/collect"), SEND, RECEIPT, false));
    }

    @Test
    void accessHeadersRequirePairedCredentialsAndHttps() {
        URI tls = URI.create("https://example.invalid/v1/collect");
        URI local = URI.create("http://127.0.0.1:8765/v1/collect");
        byte[] body = "[]".getBytes(StandardCharsets.US_ASCII);
        var plain = new ShadowTransport(tls, SEND, RECEIPT, false).request(body);
        assertTrue(plain.headers().firstValue("CF-Access-Client-Id").isEmpty());
        assertTrue(plain.headers().firstValue("CF-Access-Client-Secret").isEmpty());
        var secure = new ShadowTransport(tls, SEND, RECEIPT, false,
                "synthetic.access", "fixture-secret").request(body);
        assertEquals("RoseChatShadow/1.0", secure.headers().firstValue("User-Agent").orElseThrow());
        assertEquals("synthetic.access", secure.headers().firstValue("CF-Access-Client-Id").orElseThrow());
        assertEquals("fixture-secret", secure.headers().firstValue("CF-Access-Client-Secret").orElseThrow());
        assertEquals(ShadowTransport.sign(SEND, "shadow-batch-v1", body),
                secure.headers().firstValue("X-Shadow-MAC").orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> new ShadowTransport(
                tls, SEND, RECEIPT, false, "synthetic.access", ""));
        assertThrows(IllegalArgumentException.class, () -> new ShadowTransport(
                tls, SEND, RECEIPT, false, "synthetic.access", "bad\nheader"));
        assertThrows(IllegalArgumentException.class, () -> new ShadowTransport(
                local, SEND, RECEIPT, true, "synthetic.access", "fixture-secret"));
    }

    @Test
    void accessTokenRotationKeepsExistingSpoolBinding() throws Exception {
        Path spool = root.resolve("spool");
        URI tls = URI.create("https://example.invalid/v1/collect");
        try (var capture = new ShadowCapture(spool, "fixture", "global", ALIAS, tls,
                SEND, RECEIPT, false, false, "synthetic.access", "old-fixture-secret")) {
            capture.offer(PLAYER, "ExamplePlayer", "synthetic queued observation");
        }
        try (var capture = new ShadowCapture(spool, "fixture", "global", ALIAS, tls,
                SEND, RECEIPT, false, false, "replacement.access", "new-fixture-secret")) {
            assertEquals(1, capture.metrics().pendingDisk());
        }
    }

    @Test
    void privateFileMissingDisabledOrMalformedNeverStarts() throws Exception {
        Path config = root.resolve("shadow-private.json");
        assertNull(ShadowCapture.openPrivateFile(root, metrics -> { }));
        Files.writeString(config, "{\"enabled\":false}");
        assertNull(ShadowCapture.openPrivateFile(root, metrics -> { }));
        for (String malformed : java.util.List.of(
                "{\"enabled\":true,\"enabled\":false}",
                "{\"enabled\":\"true\"}",
                "{\"unknown\":true}",
                "{\"enabled\":false} {}",
                "{\"enabled\":false,}",
                " ".repeat(4097))) {
            Files.writeString(config, malformed);
            assertThrows(IOException.class, () -> ShadowCapture.openPrivateFile(root, metrics -> { }));
        }
        Files.writeString(config, "{\"enabled\":true,\"notice_confirmed\":false}");
        assertThrows(IllegalArgumentException.class, () -> ShadowCapture.openPrivateFile(root, metrics -> { }));
        assertFalse(Files.exists(root.resolve("shadow-capture")));
    }

    @Test
    void privateFileUsesExplicitSettingsAndDistinctKeys() throws Exception {
        Path config = root.resolve("shadow-private.json");
        String json = """
                {"enabled":true,"notice_confirmed":true,"scope":"fixture","channel":"global",
                 "endpoint":"https://example.invalid/v1/collect",
                 "alias_key":"%s","send_key":"%s","receipt_key":"%s"}
                """.formatted("01".repeat(32), "02".repeat(32), "03".repeat(32));
        Files.writeString(config, json.replace("03".repeat(32), "02".repeat(32)));
        assertThrows(IllegalArgumentException.class, () -> ShadowCapture.openPrivateFile(root, metrics -> { }));
        assertFalse(Files.exists(root.resolve("shadow-capture")));
        Files.writeString(config, json);
        try (var capture = ShadowCapture.openPrivateFile(root, metrics -> { })) {
            assertTrue(capture.acceptsChannel("global"));
            assertFalse(capture.acceptsChannel("staff"));
        }
        assertTrue(Files.isDirectory(root.resolve("shadow-capture")));
    }

    @Test
    void onlyOrdinaryUnrestrictedChannelIsEligible() {
        var channel = new dev.rosewood.rosechat.hook.channel.rosechat.RoseChatChannel(null);
        var cfg = new org.bukkit.configuration.MemoryConfiguration();
        cfg.set("visible-anywhere", true);
        channel.onLoad("global", cfg);
        assertTrue(channel.isShadowPublicChannel());
        cfg.set("radius", 200);
        channel.onLoad("global", cfg);
        assertFalse(channel.isShadowPublicChannel());
        cfg.set("radius", null);
        cfg.set("worlds", java.util.List.of("private-world"));
        channel.onLoad("global", cfg);
        assertFalse(channel.isShadowPublicChannel());
        cfg.set("worlds", null);
        cfg.set("joinable", false);
        channel.onLoad("global", cfg);
        assertFalse(channel.isShadowPublicChannel());
        cfg.set("joinable", true);
        cfg.set("visible-anywhere", false);
        channel.onLoad("global", cfg);
        assertFalse(channel.isShadowPublicChannel());
    }

    @Test
    void durableSpoolCapacityExpiryAndBinding() throws Exception {
        Path dir = root.resolve("spool");
        long now = System.currentTimeMillis();
        UUID id = UUID.randomUUID();
        byte[] row = "{}".getBytes(StandardCharsets.UTF_8);
        try (var spool = new ShadowSpool(dir, "binding", 1, 1000)) {
            assertTrue(spool.append(now, id, row));
            assertTrue(spool.append(now, id, row));
            assertFalse(spool.append(now, UUID.randomUUID(), row));
            assertThrows(IOException.class, () -> spool.append(now, id, new byte[]{1}));
        }
        assertThrows(IOException.class, () -> new ShadowSpool(dir, "wrong", 1, 1000));
        try (var spool = new ShadowSpool(dir, "binding", 1, 1000)) {
            assertEquals(1, spool.batch(32).size());
            assertArrayEquals("[{}]".getBytes(StandardCharsets.UTF_8), spool.body(spool.batch(32)));
            assertEquals(0, spool.expire(now + 1000));
            assertEquals(1, spool.expire(now + 1001));
            assertTrue(spool.batch(32).isEmpty());
        }
    }

    @Test
    void failedAndForgedReceiptRetainExactBatchAcrossRestart() throws Exception {
        AtomicReference<byte[]> body = new AtomicReference<>();
        AtomicBoolean available = new AtomicBoolean(false);
        AtomicBoolean honest = new AtomicBoolean(false);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/collect", exchange -> {
            try (exchange) {
                byte[] raw = exchange.getRequestBody().readAllBytes();
                body.set(raw);
                assertEquals(ShadowTransport.sign(SEND, "shadow-batch-v1", raw),
                        exchange.getRequestHeaders().getFirst("X-Shadow-MAC"));
                if (!available.get()) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                String receipt = ShadowTransport.sign(RECEIPT, "shadow-committed-v1",
                        ShadowTransport.sha(raw).getBytes(StandardCharsets.US_ASCII));
                exchange.getResponseHeaders().set("X-Shadow-Receipt", honest.get() ? receipt : "bad");
                exchange.sendResponseHeaders(204, -1);
            }
        });
        server.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/collect");
            Path spool = root.resolve("spool");
            byte[] original;
            try (var capture = capture(spool, uri)) {
                assertTrue(capture.acceptsChannel("global"));
                assertFalse(capture.acceptsChannel("staff"));
                capture.offer(PLAYER, "ExamplePlayer", "ExamplePlayer says hello");
                capture.offer(PLAYER, "ExamplePlayer", "my password is fictional");
                capture.cycle();
                assertEquals(1, capture.metrics().persisted());
                assertEquals(1, capture.metrics().dropped());
                assertEquals(0, capture.metrics().delivered());
                original = body.get().clone();
                String text = new String(original, StandardCharsets.UTF_8);
                assertFalse(text.contains(PLAYER.toString()));
                assertFalse(text.contains("ExamplePlayer"));
                assertFalse(text.contains("password"));
            }
            available.set(true);
            try (var capture = capture(spool, uri)) {
                capture.cycle();
                assertArrayEquals(original, body.get());
                assertEquals(0, capture.metrics().delivered());
            }
            honest.set(true);
            try (var capture = capture(spool, uri)) {
                capture.cycle();
                assertArrayEquals(original, body.get());
                assertEquals(1, capture.metrics().delivered());
            }
            try (var capture = capture(spool, uri)) {
                capture.cycle();
                assertEquals(0, capture.metrics().delivered());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void memoryBoundAndCleanShutdownSpoolsWithoutNetwork() throws Exception {
        URI uri = URI.create("http://127.0.0.1:1/v1/collect");
        Path spool = root.resolve("spool");
        try (var capture = capture(spool, uri)) {
            for (int i = 0; i < 300; i++) {
                capture.offer(PLAYER, "ExamplePlayer", "synthetic message " + i);
            }
            assertEquals(256, capture.metrics().pendingMemory());
            assertEquals(44, capture.metrics().dropped());
        }
        try (var paths = Files.list(spool)) {
            assertEquals(256, paths.filter(path -> path.toString().endsWith(".json")).count());
        }
    }

    static ShadowCapture capture(Path path, URI uri) throws IOException {
        return new ShadowCapture(path, "fixture", "global", ALIAS, uri, SEND, RECEIPT, true, false);
    }
}
