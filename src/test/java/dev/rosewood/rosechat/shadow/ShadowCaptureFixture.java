package dev.rosewood.rosechat.shadow;

import java.net.URI;
import java.nio.file.Path;
import java.util.UUID;

/** Synthetic process fixture only; never packaged in the plugin. */
public final class ShadowCaptureFixture {
    private ShadowCaptureFixture() { }

    private static byte[] key(int value) {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) value);
        return key;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !java.util.List.of("offer", "drain").contains(args[2])) {
            throw new IllegalArgumentException("Explicit fixture mode required");
        }
        URI uri = URI.create("http://127.0.0.1:" + Integer.parseInt(args[1]) + "/v1/collect");
        try (var capture = new ShadowCapture(Path.of(args[0]), "fixture", "global", key(1), uri, key(2), key(3), true, false)) {
            if ("offer".equals(args[2])) {
                UUID player = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
                capture.offer(player, "ExamplePlayer", "synthetic hello one");
                capture.offer(player, "ExamplePlayer", "synthetic hello two");
            }
            capture.cycle();
            System.out.println(capture.metrics().pendingDisk() + " "
                    + capture.metrics().delivered() + " " + capture.metrics().failures());
        }
    }
}
