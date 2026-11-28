package com.tatalance.google;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Gmail tools for the agent. Message content is returned as untrusted data; this service can label mail
 * and create drafts, and only {@link #sendDraft} sends, which is reachable solely through an approved task.
 */
@Service
public class GmailService {
    static final String BASE = "https://gmail.googleapis.com/gmail/v1/users/me";
    static final int MAX_BODY = 4000;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s<>,;]+@[^@\\s<>,;]+\\.[^@\\s<>,;]+$");

    private final GoogleAuthService auth;
    private final GoogleHttp http;

    public GmailService(GoogleAuthService auth, GoogleHttp http) {
        this.auth = auth;
        this.http = http;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> listMessages(String userId, String query, int max) {
        String token = auth.accessToken(userId);
        String q = query == null || query.isBlank() ? "is:unread in:inbox newer_than:1d" : query;
        String url = UriComponentsBuilder.fromHttpUrl(BASE + "/messages")
                .queryParam("q", q).queryParam("maxResults", Math.max(1, Math.min(max, 25)))
                .encode().build().toUriString();
        Map<String, Object> list = http.get(url, token);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> ref : (List<Map<String, Object>>) list.getOrDefault("messages", List.of())) {
            out.add(summarize(http.get(BASE + "/messages/" + ref.get("id") + "?format=full", token)));
        }
        return out;
    }

    public Map<String, Object> modifyLabels(String userId, String messageId, List<String> addLabelNames,
                                            List<String> removeLabelIds) {
        String token = auth.accessToken(userId);
        List<String> add = new ArrayList<>();
        for (String name : addLabelNames == null ? List.<String>of() : addLabelNames) {
            add.add(labelId(token, name));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("addLabelIds", add);
        body.put("removeLabelIds", removeLabelIds == null ? List.of() : removeLabelIds);
        Map<String, Object> res = http.postJson(BASE + "/messages/" + safeId(messageId) + "/modify", token, body);
        return Map.of("id", String.valueOf(res.get("id")), "labelIds", res.getOrDefault("labelIds", List.of()));
    }

    public Map<String, Object> createDraft(String userId, String to, String subject, String text,
                                           String threadId, String inReplyTo) {
        if (to == null || !EMAIL.matcher(to.trim()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "to must be a single email address");
        }
        String token = auth.accessToken(userId);
        StringBuilder mime = new StringBuilder()
                .append("To: ").append(to.trim()).append("\r\n")
                .append("Subject: ").append(headerSafe(subject)).append("\r\n");
        if (inReplyTo != null && !inReplyTo.isBlank()) {
            mime.append("In-Reply-To: ").append(headerSafe(inReplyTo)).append("\r\n")
                .append("References: ").append(headerSafe(inReplyTo)).append("\r\n");
        }
        mime.append("Content-Type: text/plain; charset=UTF-8\r\n\r\n").append(text == null ? "" : text);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("raw", Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mime.toString().getBytes(StandardCharsets.UTF_8)));
        if (threadId != null && !threadId.isBlank()) message.put("threadId", threadId);
        Map<String, Object> res = http.postJson(BASE + "/drafts", token, Map.of("message", message));
        return Map.of("draftId", String.valueOf(res.get("id")), "to", to.trim(), "subject", headerSafe(subject));
    }

    /** Sends a draft. Only called from an approved {@code mail_send} task. */
    public Map<String, Object> sendDraft(String userId, String draftId) {
        String token = auth.accessToken(userId);
        Map<String, Object> res = http.postJson(BASE + "/drafts/send", token, Map.of("id", safeId(draftId)));
        return Map.of("messageId", String.valueOf(res.get("id")));
    }

    @SuppressWarnings("unchecked")
    private String labelId(String token, String name) {
        if (name == null || name.isBlank() || name.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad label name");
        }
        Map<String, Object> labels = http.get(BASE + "/labels", token);
        for (Map<String, Object> l : (List<Map<String, Object>>) labels.getOrDefault("labels", List.of())) {
            if (name.equalsIgnoreCase(String.valueOf(l.get("name"))) || name.equals(l.get("id"))) {
                return String.valueOf(l.get("id"));
            }
        }
        Map<String, Object> created = http.postJson(BASE + "/labels", token, Map.of("name", name));
        return String.valueOf(created.get("id"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> summarize(Map<String, Object> msg) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", msg.get("id"));
        out.put("threadId", msg.get("threadId"));
        out.put("labelIds", msg.getOrDefault("labelIds", List.of()));
        out.put("snippet", msg.get("snippet"));
        Map<String, Object> payload = (Map<String, Object>) msg.getOrDefault("payload", Map.of());
        for (Map<String, Object> h : (List<Map<String, Object>>) payload.getOrDefault("headers", List.of())) {
            String n = String.valueOf(h.get("name"));
            if (List.of("From", "To", "Subject", "Date", "Message-ID", "Message-Id").contains(n)) {
                out.put(n.toLowerCase().replace("-", ""), h.get("value"));
            }
        }
        String body = plainText(payload);
        out.put("body", body.length() > MAX_BODY ? body.substring(0, MAX_BODY) + "…" : body);
        return out;
    }

    @SuppressWarnings("unchecked")
    static String plainText(Map<String, Object> part) {
        String mime = String.valueOf(part.get("mimeType"));
        Map<String, Object> body = (Map<String, Object>) part.getOrDefault("body", Map.of());
        if (mime.startsWith("text/plain") && body.get("data") != null) {
            return new String(Base64.getUrlDecoder().decode(String.valueOf(body.get("data"))), StandardCharsets.UTF_8);
        }
        for (Map<String, Object> p : (List<Map<String, Object>>) part.getOrDefault("parts", List.of())) {
            String t = plainText(p);
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    static String headerSafe(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n]+", " ").trim();
    }

    static String safeId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,200}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad id");
        }
        return id;
    }
}
