package dev.rosewood.rosechat.shadow;

import com.google.gson.Gson;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/** Opt-in public-chat observation, independent of moderation and Discord dispatch. */
public final class ShadowCapture implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final int MEMORY_LIMIT = 256;
    private static final int DISK_LIMIT = 10000;
    private static final long RETENTION = TimeUnit.HOURS.toMillis(72);
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final Pattern PRIVATE_HINT = Pattern.compile(
            "(?i)\\b(?:password|api key|access token|home address|phone number|credit card|social security|doxx?)\\b");
    private static final Pattern CONTACT = Pattern.compile(
            "(?i)(?:https?://\\S+|www\\.\\S+|\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b"
                    + "|\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b|\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b"
                    + "|(?<!\\w)(?:\\+?\\d[ ().-]*){10,15}(?!\\w))");
    private final String scope;
    private final String channel;
    private final byte[] aliasKey;
    private final ShadowSpool spool;
    private final ShadowTransport transport;
    private final ArrayBlockingQueue<Input> incoming = new ArrayBlockingQueue<>(MEMORY_LIMIT);
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "rosechat-shadow-capture");
        thread.setDaemon(true);
        return thread;
    });
    private final LongAdder dropped = new LongAdder();
    private final LongAdder expired = new LongAdder();
    private final LongAdder persisted = new LongAdder();
    private final LongAdder delivered = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private volatile boolean closed;
    private java.util.function.Consumer<Metrics> reporter = metrics -> { };
    private long nextReport;
    private long nextSend;
    private long nextExpiry;
    private int backoffSeconds = 2;

    record Input(long time, UUID sender, String name, String text) { }

    public record Metrics(long persisted, long delivered, long dropped, long expired, long failures,
                          int pendingMemory, int pendingDisk) { }

    /** Production plugin path: local file only, no environment override. */
    public static ShadowCapture openPrivateFile(Path dataFolder,
                                                java.util.function.Consumer<Metrics> reporter) throws IOException {
        return open(dataFolder.resolve("shadow-capture"),
                ShadowFileConfig.read(dataFolder.resolve(ShadowFileConfig.NAME)), reporter);
    }

    /** Internal settings seam for tests; no bundled private address or key. */
    static ShadowCapture open(Path folder, Map<String, String> env) throws IOException {
        return open(folder, env, metrics -> { });
    }

    static ShadowCapture open(Path folder, Map<String, String> env,
                                     java.util.function.Consumer<Metrics> reporter) throws IOException {
        if (!"true".equals(env.get("ROSECHAT_SHADOW_ENABLED"))) {
            return null;
        }
        if (!"true".equals(env.get("ROSECHAT_SHADOW_NOTICE_CONFIRMED"))) {
            throw new IllegalArgumentException("Public chat notice must be confirmed");
        }
        String scope = env.get("ROSECHAT_SHADOW_SCOPE");
        String channel = env.get("ROSECHAT_SHADOW_CHANNEL");
        URI uri = URI.create(env.getOrDefault("ROSECHAT_SHADOW_ENDPOINT", ""));
        byte[] alias = key(env, "ROSECHAT_SHADOW_ALIAS_KEY");
        byte[] send = key(env, "ROSECHAT_SHADOW_SEND_KEY");
        byte[] receipt = key(env, "ROSECHAT_SHADOW_RECEIPT_KEY");
        if (java.security.MessageDigest.isEqual(alias, send)
                || java.security.MessageDigest.isEqual(alias, receipt)) {
            throw new IllegalArgumentException("Distinct shadow keys required");
        }
        var capture = new ShadowCapture(folder, scope, channel, alias, uri, send, receipt, false, false,
                env.getOrDefault("ROSECHAT_SHADOW_ACCESS_CLIENT_ID", ""),
                env.getOrDefault("ROSECHAT_SHADOW_ACCESS_CLIENT_SECRET", ""));
        capture.reporter = java.util.Objects.requireNonNull(reporter);
        capture.worker.scheduleWithFixedDelay(capture::cycle, 0, 1, TimeUnit.SECONDS);
        return capture;
    }

    private static byte[] key(Map<String, String> env, String name) {
        String value = env.getOrDefault(name, "");
        if (!value.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Missing or invalid shadow key");
        }
        return HexFormat.of().parseHex(value);
    }

    ShadowCapture(Path folder, String scope, String channel, byte[] alias, URI uri,
                  byte[] send, byte[] receipt, boolean fixture, boolean start) throws IOException {
        this(folder, scope, channel, alias, uri, send, receipt, fixture, start, "", "");
    }

    ShadowCapture(Path folder, String scope, String channel, byte[] alias, URI uri,
                  byte[] send, byte[] receipt, boolean fixture, boolean start,
                  String accessClientId, String accessClientSecret) throws IOException {
        if (scope == null || !ID.matcher(scope).matches() || channel == null || !ID.matcher(channel).matches()
                || alias.length != 32) {
            throw new IllegalArgumentException("Invalid shadow capture scope");
        }
        this.scope = scope;
        this.channel = channel;
        this.aliasKey = alias.clone();
        this.transport = new ShadowTransport(uri, send, receipt, fixture, accessClientId, accessClientSecret);
        String identity = scope + "\n" + channel + "\n" + uri + "\n"
                + ShadowTransport.sha(alias) + "\n" + ShadowTransport.sha(send) + "\n" + ShadowTransport.sha(receipt);
        this.spool = new ShadowSpool(folder, ShadowTransport.sha(identity.getBytes(StandardCharsets.UTF_8)),
                DISK_LIMIT, RETENTION);
        if (start) {
            worker.scheduleWithFixedDelay(this::cycle, 0, 1, TimeUnit.SECONDS);
        }
    }

    public boolean acceptsChannel(String candidate) {
        return !closed && channel.equals(candidate);
    }

    /** Hot path: bounded nonblocking offer, no disk, network, rendering or model calls. */
    public void offer(UUID sender, String name, String text) {
        if (closed || sender == null || name == null || name.length() > 64 || text == null
                || text.isBlank() || text.length() > 2000 || text.startsWith("/")) {
            return;
        }
        if (!incoming.offer(new Input(System.currentTimeMillis(), sender, name, text))) {
            dropped.increment();
        }
    }

    void cycle() {
        if (closed) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now >= nextExpiry) {
                expired.add(spool.expire(now));
                nextExpiry = now + 60_000;
            }
            drain(64);
            if (now >= nextSend) {
                sendBatch(now);
            }
        } catch (IOException | RuntimeException exception) {
            failures.increment();
            delay(System.currentTimeMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            long now = System.currentTimeMillis();
            if (now >= nextReport) {
                nextReport = now + 60_000;
                try {
                    reporter.accept(metrics());
                } catch (RuntimeException ignored) {
                    // Diagnostics must not stop the worker.
                }
            }
        }
    }

    private void drain(int maximum) throws IOException {
        for (int i = 0; i < maximum; i++) {
            Input input = incoming.poll();
            if (input == null) {
                return;
            }
            if (PRIVATE_HINT.matcher(input.text()).find()) {
                dropped.increment();
                continue;
            }
            UUID id = UUID.randomUUID();
            try {
                if (spool.append(input.time(), id, encode(input, id))) {
                    persisted.increment();
                } else {
                    dropped.increment();
                }
            } catch (IOException | RuntimeException exception) {
                dropped.increment();
                throw exception;
            }
        }
    }

    private byte[] encode(Input input, UUID id) {
        String speaker = ShadowTransport.sign(aliasKey, "shadow-speaker-v1",
                (scope + "\n" + input.sender()).getBytes(StandardCharsets.US_ASCII)).substring(0, 32);
        String text = CONTACT.matcher(input.text()).replaceAll("[REDACTED]");
        if (!input.name().isBlank()) {
            text = Pattern.compile("(?i)(?<![a-z0-9_])" + Pattern.quote(input.name()) + "(?![a-z0-9_])")
                    .matcher(text).replaceAll("[SPEAKER]");
        }
        var row = new com.google.gson.JsonObject();
        row.addProperty("event_id", id.toString());
        row.addProperty("scope", scope);
        row.addProperty("channel", channel);
        row.addProperty("occurred_ms", input.time());
        row.addProperty("speaker", speaker);
        row.addProperty("text", text);
        row.addProperty("source", "minecraft_public_attempt");
        return GSON.toJson(row).getBytes(StandardCharsets.UTF_8);
    }

    private void sendBatch(long now) throws IOException, InterruptedException {
        List<Path> batch = spool.batch(32);
        if (batch.isEmpty()) {
            return;
        }
        if (transport.send(spool.body(batch))) {
            spool.acknowledge(batch);
            delivered.add(batch.size());
            backoffSeconds = 2;
            nextSend = 0;
        } else {
            failures.increment();
            delay(now);
        }
    }

    private void delay(long now) {
        nextSend = now + TimeUnit.SECONDS.toMillis(backoffSeconds);
        backoffSeconds = Math.min(60, backoffSeconds * 2);
    }

    public Metrics metrics() {
        return new Metrics(persisted.sum(), delivered.sum(), dropped.sum(), expired.sum(), failures.sum(),
                incoming.size(), spool.pending());
    }

    @Override
    public void close() throws IOException {
        closed = true;
        worker.shutdownNow();
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IOException("Shadow capture worker still owns spool");
            }
            // Flush remaining memory on clean shutdown, without network.
            try {
                drain(MEMORY_LIMIT);
            } finally {
                spool.close();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Shadow capture shutdown interrupted", exception);
        }
    }
}
