package com.tatalance.agent;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Issues and verifies agent keys. Key format: {@code tlk_<prefix>_<secret>}; the prefix is a
 * lookup id, the whole string is hashed with SHA-256 (keys are 256-bit random, so a slow hash adds nothing).
 */
@Service
public class ApiKeyService {

    public static final String KEY_START = "tlk_";
    private static final int MAX_TTL_DAYS = 365;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiKeyRepository repository;

    public ApiKeyService(ApiKeyRepository repository) {
        this.repository = repository;
    }

    public record Created(ApiKey key, String plaintext) {}

    public Created create(String userId, String username, String name, Set<String> scopes, Integer ttlDays) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name is required");
        }
        if (scopes == null || scopes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "at least one scope is required");
        }
        for (String s : scopes) {
            if (!AgentScopes.ALL.contains(s)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown scope: " + s);
            }
        }
        int days = ttlDays == null ? 90 : ttlDays;
        if (days < 1 || days > MAX_TTL_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ttlDays must be 1.." + MAX_TTL_DAYS);
        }
        String prefix = randomToken(6);
        String plaintext = KEY_START + prefix + "_" + randomToken(32);
        Instant now = Instant.now();
        ApiKey key = new ApiKey();
        key.setUserId(userId);
        key.setUsername(username);
        key.setName(name.trim());
        key.setKeyPrefix(prefix);
        key.setKeyHash(sha256(plaintext));
        key.setScopes(new LinkedHashSet<>(scopes));
        key.setCreatedAt(now);
        key.setExpiresAt(now.plus(Duration.ofDays(days)));
        return new Created(repository.save(key), plaintext);
    }

    /** Returns the key only when the plaintext matches, it is not revoked and not expired. */
    public Optional<ApiKey> authenticate(String plaintext) {
        String prefix = prefixOf(plaintext);
        if (prefix == null) return Optional.empty();
        Optional<ApiKey> found = repository.findByKeyPrefix(prefix);
        if (found.isEmpty()) return Optional.empty();
        ApiKey key = found.get();
        boolean match = MessageDigest.isEqual(
                key.getKeyHash().getBytes(StandardCharsets.US_ASCII),
                sha256(plaintext).getBytes(StandardCharsets.US_ASCII));
        if (!match || !key.isActive(Instant.now())) return Optional.empty();
        return Optional.of(key);
    }

    public void touch(ApiKey key) {
        key.setLastUsedAt(Instant.now());
        repository.save(key);
    }

    public ApiKey revoke(String id, String userId) {
        ApiKey key = repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Key not found"));
        if (key.getRevokedAt() == null) {
            key.setRevokedAt(Instant.now());
            key = repository.save(key);
        }
        return key;
    }

    static String prefixOf(String plaintext) {
        if (plaintext == null || !plaintext.startsWith(KEY_START)) return null;
        int end = plaintext.indexOf('_', KEY_START.length());
        if (end <= KEY_START.length()) return null;
        return plaintext.substring(KEY_START.length(), end);
    }

    static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String randomToken(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        // base64url without '_' so the prefix delimiter stays unambiguous
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b).replace('_', 'x');
    }
}
