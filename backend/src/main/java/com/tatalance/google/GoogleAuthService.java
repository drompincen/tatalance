package com.tatalance.google;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OAuth for the owner's business Google account (Objective 3). Smallest scopes that cover the plan:
 * read + label mail, create drafts, and Docs the app creates (drive.file). Sending is done server-side
 * only after an approval, through the compose scope (drafts.send).
 */
@Service
public class GoogleAuthService {

    public static final String SCOPES = String.join(" ",
            "https://www.googleapis.com/auth/gmail.modify",
            "https://www.googleapis.com/auth/gmail.compose",
            "https://www.googleapis.com/auth/drive.file",
            "email");
    static final String AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";
    static final String PROFILE_URL = "https://gmail.googleapis.com/gmail/v1/users/me/profile";

    private final String clientId;
    private final String clientSecret;
    private final TokenCipher cipher;
    private final GoogleConnectionRepository connections;
    private final GoogleHttp http;
    private final Map<String, CachedToken> accessTokens = new ConcurrentHashMap<>();

    private record CachedToken(String token, Instant expiresAt) {}

    public GoogleAuthService(@Value("${GOOGLE_CLIENT_ID:}") String clientId,
                             @Value("${GOOGLE_CLIENT_SECRET:}") String clientSecret,
                             @Value("${APP_TOKEN_ENC_KEY:}") String encKey,
                             GoogleConnectionRepository connections, GoogleHttp http) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.cipher = encKey == null || encKey.isBlank() ? null : new TokenCipher(encKey);
        this.connections = connections;
        this.http = http;
    }

    public boolean isConfigured() {
        return !clientId.isBlank() && !clientSecret.isBlank() && cipher != null;
    }

    public String authorizationUrl(String redirectUri, String state) {
        requireConfigured();
        return UriComponentsBuilder.fromHttpUrl(AUTH_URL)
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("response_type", "code")
                .queryParam("scope", SCOPES)
                .queryParam("access_type", "offline")
                .queryParam("prompt", "consent")
                .queryParam("include_granted_scopes", "true")
                .queryParam("state", state)
                .encode().build().toUriString();
    }

    public GoogleConnection connect(String userId, String code, String redirectUri) {
        requireConfigured();
        Map<String, String> form = new LinkedHashMap<>();
        form.put("code", code);
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        form.put("redirect_uri", redirectUri);
        form.put("grant_type", "authorization_code");
        Map<String, Object> tokens = http.postForm(TOKEN_URL, form);
        Object refresh = tokens.get("refresh_token");
        if (refresh == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Google did not return a refresh token; remove the app at myaccount.google.com/permissions and connect again");
        }
        String access = String.valueOf(tokens.get("access_token"));
        cache(userId, access, tokens.get("expires_in"));
        Map<String, Object> profile = http.get(PROFILE_URL, access);
        GoogleConnection c = connections.findByUserId(userId).orElseGet(GoogleConnection::new);
        c.setUserId(userId);
        c.setEmail(profile == null ? null : (String) profile.get("emailAddress"));
        c.setEncryptedRefreshToken(cipher.encrypt(String.valueOf(refresh)));
        c.setScopes(String.valueOf(tokens.getOrDefault("scope", SCOPES)));
        c.setConnectedAt(Instant.now());
        return connections.save(c);
    }

    public String accessToken(String userId) {
        CachedToken cached = accessTokens.get(userId);
        if (cached != null && cached.expiresAt().isAfter(Instant.now().plusSeconds(60))) {
            return cached.token();
        }
        requireConfigured();
        GoogleConnection c = connections.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Google account is not connected"));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        form.put("refresh_token", cipher.decrypt(c.getEncryptedRefreshToken()));
        form.put("grant_type", "refresh_token");
        Map<String, Object> tokens;
        try {
            tokens = http.postForm(TOKEN_URL, form);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Google refresh failed; reconnect the account (testing-mode tokens expire after 7 days)");
        }
        String access = String.valueOf(tokens.get("access_token"));
        cache(userId, access, tokens.get("expires_in"));
        return access;
    }

    public void disconnect(String userId) {
        connections.findByUserId(userId).ifPresent(c -> {
            try {
                if (cipher != null) {
                    http.postForm(REVOKE_URL, Map.of("token", cipher.decrypt(c.getEncryptedRefreshToken())));
                }
            } catch (RuntimeException ignored) {
                // already revoked or expired: deleting locally is enough
            }
            connections.deleteByUserId(userId);
        });
        accessTokens.remove(userId);
    }

    private void cache(String userId, String token, Object expiresIn) {
        long secs = expiresIn instanceof Number n ? n.longValue() : 3600;
        accessTokens.put(userId, new CachedToken(token, Instant.now().plusSeconds(secs)));
    }

    private void requireConfigured() {
        if (!isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Google is not configured (GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET, APP_TOKEN_ENC_KEY)");
        }
    }
}
