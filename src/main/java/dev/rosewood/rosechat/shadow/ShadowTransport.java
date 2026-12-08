package dev.rosewood.rosechat.shadow;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Private collector protocol. A signed 204 receipt binds the exact persisted batch. */
final class ShadowTransport {
    private final URI uri;
    private final byte[] sendKey;
    private final byte[] receiptKey;
    private final HttpClient client;
    private final String accessClientId;
    private final String accessClientSecret;

    ShadowTransport(URI uri, byte[] sendKey, byte[] receiptKey, boolean loopbackFixture) {
        this(uri, sendKey, receiptKey, loopbackFixture, "", "");
    }

    ShadowTransport(URI uri, byte[] sendKey, byte[] receiptKey, boolean loopbackFixture,
                    String accessClientId, String accessClientSecret) {
        boolean secure = "https".equals(uri.getScheme());
        boolean fixture = loopbackFixture && "http".equals(uri.getScheme())
                && "127.0.0.1".equals(uri.getHost());
        if ((!secure && !fixture) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null
                || !"/v1/collect".equals(uri.getPath()) || sendKey.length != 32
                || receiptKey.length != 32 || MessageDigest.isEqual(sendKey, receiptKey)) {
            throw new IllegalArgumentException("Invalid shadow transport settings");
        }
        if (accessClientId == null || accessClientSecret == null
                || accessClientId.isEmpty() != accessClientSecret.isEmpty()
                || (!accessClientId.isEmpty() && (!secure
                    || !accessClientId.matches("[A-Za-z0-9._-]{1,256}")
                    || !accessClientSecret.matches("[A-Za-z0-9._-]{1,256}")))) {
            throw new IllegalArgumentException("Invalid shadow gateway credentials");
        }
        this.accessClientId = accessClientId;
        this.accessClientSecret = accessClientSecret;
        this.uri = uri;
        this.sendKey = sendKey.clone();
        this.receiptKey = receiptKey.clone();
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .proxy(java.net.ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    HttpRequest request(byte[] body) {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4))
                .header("Content-Type", "application/json")
                .header("User-Agent", "RoseChatShadow/1.0")
                .header("X-Shadow-MAC", sign(sendKey, "shadow-batch-v1", body))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (!accessClientId.isEmpty()) {
            request.header("CF-Access-Client-Id", accessClientId);
            request.header("CF-Access-Client-Secret", accessClientSecret);
        }
        return request.build();
    }

    boolean send(byte[] body) throws java.io.IOException, InterruptedException {
        String digest = sha(body);
        HttpRequest req = request(body);
        var response = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (var ignored = response.body()) {
            var receipts = response.headers().allValues("X-Shadow-Receipt");
            if (response.statusCode() != 204 || receipts.size() != 1) {
                return false;
            }
            String expected = sign(receiptKey, "shadow-committed-v1", digest.getBytes(StandardCharsets.US_ASCII));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    receipts.getFirst().getBytes(StandardCharsets.US_ASCII));
        }
    }

    static String sign(byte[] key, String domain, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update((domain + "\n").getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Shadow authentication unavailable", e);
        }
    }

    static String sha(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Shadow digest unavailable", e);
        }
    }
}
