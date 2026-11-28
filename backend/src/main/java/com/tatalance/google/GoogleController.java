package com.tatalance.google;

import com.tatalance.activity.ActivityLogger;
import com.tatalance.user.AuthHelper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Owner connects / disconnects the business Google account (browser session only). */
@RestController
@RequestMapping("/api/google")
public class GoogleController {
    static final String STATE_ATTR = "google.oauth.state";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GoogleAuthService auth;
    private final GoogleConnectionRepository connections;
    private final AuthHelper authHelper;
    private final ActivityLogger activityLog;
    private final String baseUrl;

    public GoogleController(GoogleAuthService auth, GoogleConnectionRepository connections, AuthHelper authHelper,
                            ActivityLogger activityLog, @Value("${APP_BASE_URL:}") String baseUrl) {
        this.auth = auth;
        this.connections = connections;
        this.authHelper = authHelper;
        this.activityLog = activityLog;
        this.baseUrl = baseUrl;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configured", auth.isConfigured());
        connections.findByUserId(authHelper.getCurrentUserId()).ifPresentOrElse(c -> {
            out.put("connected", true);
            out.put("email", c.getEmail());
            out.put("connectedAt", c.getConnectedAt());
        }, () -> out.put("connected", false));
        return out;
    }

    @GetMapping("/connect")
    public void connect(HttpServletRequest request, HttpServletResponse response) throws IOException {
        authHelper.getCurrentUserId();
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        String state = HexFormat.of().formatHex(b);
        request.getSession(true).setAttribute(STATE_ATTR, state);
        response.sendRedirect(auth.authorizationUrl(redirectUri(), state));
    }

    @GetMapping("/callback")
    public void callback(@RequestParam(required = false) String code, @RequestParam(required = false) String state,
                         @RequestParam(required = false) String error,
                         HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpSession session = request.getSession(false);
        String expected = session == null ? null : (String) session.getAttribute(STATE_ATTR);
        if (session != null) session.removeAttribute(STATE_ATTR);
        if (error != null) {
            response.sendRedirect("/index.html?google=denied");
            return;
        }
        if (expected == null || state == null || code == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII), state.getBytes(StandardCharsets.US_ASCII))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad OAuth state");
        }
        String userId = authHelper.getCurrentUserId();
        GoogleConnection c = auth.connect(userId, code, redirectUri());
        activityLog.log(userId, "CONNECT", "Google", c.getId(), "Connected Google account " + c.getEmail());
        response.sendRedirect("/index.html?google=connected");
    }

    @DeleteMapping
    public Map<String, Object> disconnect() {
        String userId = authHelper.getCurrentUserId();
        auth.disconnect(userId);
        activityLog.log(userId, "DISCONNECT", "Google", null, "Disconnected Google account");
        return Map.of("connected", false);
    }

    private String redirectUri() {
        String base = baseUrl == null || baseUrl.isBlank()
                ? ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString()
                : baseUrl.replaceAll("/+$", "");
        return base + "/api/google/callback";
    }
}
