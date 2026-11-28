package com.tatalance.google;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Google Docs tools (drive.file scope: the app can only touch Docs it created). A template is just a Doc
 * the app created with {{placeholders}}; copy it and fill the placeholders to make an invoice or summary.
 */
@Service
public class DocsService {
    static final String DOCS = "https://docs.googleapis.com/v1/documents";
    static final String DRIVE = "https://www.googleapis.com/drive/v3/files";

    private final GoogleAuthService auth;
    private final GoogleHttp http;

    public DocsService(GoogleAuthService auth, GoogleHttp http) {
        this.auth = auth;
        this.http = http;
    }

    public Map<String, Object> create(String userId, String title, String text) {
        String token = auth.accessToken(userId);
        Map<String, Object> doc = http.postJson(DOCS, token, Map.of("title", required(title, "title")));
        String id = String.valueOf(doc.get("documentId"));
        if (text != null && !text.isEmpty()) {
            http.postJson(DOCS + "/" + id + ":batchUpdate", token, Map.of("requests", List.of(
                    Map.of("insertText", Map.of("location", Map.of("index", 1), "text", text)))));
        }
        return view(id, title);
    }

    public Map<String, Object> copyTemplate(String userId, String templateId, String title, Map<String, String> values) {
        String token = auth.accessToken(userId);
        Map<String, Object> copy = http.postJson(DRIVE + "/" + GmailService.safeId(templateId) + "/copy", token,
                Map.of("name", required(title, "title")));
        String id = String.valueOf(copy.get("id"));
        replace(userId, id, values);
        return view(id, title);
    }

    public Map<String, Object> replace(String userId, String docId, Map<String, String> values) {
        String token = auth.accessToken(userId);
        List<Map<String, Object>> requests = new ArrayList<>();
        (values == null ? Map.<String, String>of() : values).forEach((k, v) -> requests.add(Map.of("replaceAllText",
                Map.of("containsText", Map.of("text", "{{" + k + "}}", "matchCase", true), "replaceText", v == null ? "" : v))));
        if (!requests.isEmpty()) {
            http.postJson(DOCS + "/" + GmailService.safeId(docId) + ":batchUpdate", token, Map.of("requests", requests));
        }
        return view(docId, null);
    }

    static Map<String, Object> view(String id, String title) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("documentId", id);
        if (title != null) m.put("title", title);
        m.put("url", "https://docs.google.com/document/d/" + id + "/edit");
        return m;
    }

    private static String required(String v, String name) {
        if (v == null || v.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " is required");
        return v.trim();
    }
}
