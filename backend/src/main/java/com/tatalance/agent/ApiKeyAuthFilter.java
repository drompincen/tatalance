package com.tatalance.agent;

import com.tatalance.activity.ActivityLogger;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * Authenticates /api/agent/** with {@code Authorization: Bearer tlk_...} only, enforces the per-key
 * rate limit and optional request signing, and writes one activity-log entry per call.
 */
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    public static final String ATTR_KEY = ApiKeyAuthFilter.class.getName() + ".key";
    private static final int MAX_LOGGED_BODY = 500;

    private final ApiKeyService keys;
    private final AgentRateLimiter rateLimiter;
    private final RequestSignatureVerifier signatures;
    private final boolean requireSignature;
    private final ActivityLogger activityLog;

    public ApiKeyAuthFilter(ApiKeyService keys, AgentRateLimiter rateLimiter, RequestSignatureVerifier signatures,
                            boolean requireSignature, ActivityLogger activityLog) {
        this.keys = keys;
        this.rateLimiter = rateLimiter;
        this.signatures = signatures;
        this.requireSignature = requireSignature;
        this.activityLog = activityLog;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            chain.doFilter(request, response); // no credentials: the entry point answers 401
            return;
        }
        Optional<ApiKey> found = keys.authenticate(header.substring(7).trim());
        if (found.isEmpty()) {
            reject(response, 401, "invalid, revoked or expired API key");
            return;
        }
        ApiKey key = found.get();
        if (!rateLimiter.tryAcquire(key.getId())) {
            reject(response, 429, "rate limit exceeded");
            return;
        }
        ContentCachingRequestWrapper wrapped = new ContentCachingRequestWrapper(request);
        if (requireSignature || request.getHeader(RequestSignatureVerifier.HEADER_SIGNATURE) != null) {
            byte[] body = request.getInputStream().readAllBytes();
            CachedBodyRequest replay = new CachedBodyRequest(request, body);
            boolean ok = signatures.verify(key.getKeyHash(), request.getMethod(), pathWithQuery(request),
                    request.getHeader(RequestSignatureVerifier.HEADER_TIMESTAMP),
                    request.getHeader(RequestSignatureVerifier.HEADER_NONCE), body,
                    request.getHeader(RequestSignatureVerifier.HEADER_SIGNATURE));
            if (!ok) {
                reject(response, 401, "bad or replayed request signature");
                return;
            }
            wrapped = new ContentCachingRequestWrapper(replay);
        }

        List<SimpleGrantedAuthority> authorities = key.getScopes().stream()
                .map(s -> new SimpleGrantedAuthority(AgentScopes.authority(s))).toList();
        var auth = new UsernamePasswordAuthenticationToken(key.getUsername(), null, authorities);
        auth.setDetails(key);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        request.setAttribute(ATTR_KEY, key);
        try {
            chain.doFilter(wrapped, response);
        } finally {
            keys.touch(key);
            audit(key, wrapped, response.getStatus());
            SecurityContextHolder.clearContext();
        }
    }

    private void audit(ApiKey key, ContentCachingRequestWrapper request, int status) {
        try {
            String body = new String(request.getContentAsByteArray(), StandardCharsets.UTF_8);
            if (body.length() > MAX_LOGGED_BODY) body = body.substring(0, MAX_LOGGED_BODY) + "…";
            String summary = "agent '" + key.getName() + "' " + request.getMethod() + " " + pathWithQuery(request)
                    + " -> " + status + (body.isBlank() ? "" : " args=" + body);
            activityLog.log(key.getUserId(), "AGENT_CALL", "ApiKey", key.getId(), summary);
        } catch (RuntimeException ignored) {
            // auditing must never break the call
        }
    }

    private static String pathWithQuery(HttpServletRequest request) {
        String q = request.getQueryString();
        return request.getRequestURI() + (q == null ? "" : "?" + q);
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }
}
