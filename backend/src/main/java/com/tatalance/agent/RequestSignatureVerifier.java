package com.tatalance.agent;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional HMAC request signing (Objective 2 hardening).
 * signature = hex(HMAC-SHA256(key = sha256hex(apiKey), msg = METHOD \n PATH \n TIMESTAMP \n NONCE \n BODY))
 * Requests older than 5 minutes, or with a nonce seen in that window, are rejected.
 */
public class RequestSignatureVerifier {
    public static final String HEADER_SIGNATURE = "X-Tata-Signature";
    public static final String HEADER_TIMESTAMP = "X-Tata-Timestamp";
    public static final String HEADER_NONCE = "X-Tata-Nonce";
    static final long MAX_SKEW_SECONDS = 300;

    private final Clock clock;
    private final Map<String, Long> seenNonces = new ConcurrentHashMap<>();

    public RequestSignatureVerifier(Clock clock) {
        this.clock = clock;
    }

    public boolean verify(String keyHash, String method, String path, String timestamp, String nonce,
                          byte[] body, String signature) {
        if (timestamp == null || nonce == null || signature == null || nonce.isBlank() || nonce.length() > 100) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return false;
        }
        long now = clock.millis() / 1000;
        if (Math.abs(now - ts) > MAX_SKEW_SECONDS) return false;
        String expected = sign(keyHash, method, path, timestamp, nonce, body);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.toLowerCase().getBytes(StandardCharsets.US_ASCII))) {
            return false;
        }
        seenNonces.values().removeIf(t -> now - t > MAX_SKEW_SECONDS);
        return seenNonces.putIfAbsent(keyHash + ":" + nonce, now) == null;
    }

    public static String sign(String keyHash, String method, String path, String timestamp, String nonce, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyHash.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String head = method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n";
            mac.update(head.getBytes(StandardCharsets.UTF_8));
            if (body != null) mac.update(body);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
