package com.tatalance.google;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GoogleServicesTest {

    /** Records calls and returns canned JSON by URL prefix. */
    static class FakeHttp implements GoogleHttp {
        final List<String> calls = new ArrayList<>();
        final List<Object> bodies = new ArrayList<>();
        final Map<String, Map<String, Object>> responses = new HashMap<>();

        Map<String, Object> answer(String url) {
            return responses.entrySet().stream().filter(e -> url.startsWith(e.getKey()))
                    .map(Map.Entry::getValue).findFirst().orElse(Map.of("id", "x"));
        }
        @Override public Map<String, Object> get(String url, String token) { calls.add("GET " + url); return answer(url); }
        @Override public Map<String, Object> postJson(String url, String token, Object body) {
            calls.add("POST " + url); bodies.add(body); return answer(url);
        }
        @Override public Map<String, Object> postForm(String url, Map<String, String> form) {
            calls.add("FORM " + url); bodies.add(form); return answer(url);
        }
    }

    private FakeHttp http;
    private GoogleConnectionRepository repo;
    private GoogleAuthService auth;
    private String encKey;
    private final Map<String, GoogleConnection> store = new HashMap<>();

    @BeforeEach
    void setUp() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        encKey = Base64.getEncoder().encodeToString(k);
        http = new FakeHttp();
        repo = mock(GoogleConnectionRepository.class);
        when(repo.save(any())).thenAnswer(i -> { GoogleConnection c = i.getArgument(0); store.put(c.getUserId(), c); return c; });
        when(repo.findByUserId(any())).thenAnswer(i -> Optional.ofNullable(store.get((String) i.getArgument(0))));
        auth = new GoogleAuthService("client", "secret", encKey, repo, http);
        http.responses.put(GoogleAuthService.TOKEN_URL, Map.of("access_token", "at", "refresh_token", "rt-secret", "expires_in", 3600));
        http.responses.put(GoogleAuthService.PROFILE_URL, Map.of("emailAddress", "biz@example.com"));
    }

    @Test
    void should_encryptRefreshToken_when_connecting() {
        GoogleConnection c = auth.connect("u1", "code", "https://app/api/google/callback");
        assertThat(c.getEmail()).isEqualTo("biz@example.com");
        assertThat(c.getEncryptedRefreshToken()).doesNotContain("rt-secret");
        assertThat(new TokenCipher(encKey).decrypt(c.getEncryptedRefreshToken())).isEqualTo("rt-secret");
        assertThat(auth.accessToken("u1")).isEqualTo("at");
    }

    @Test
    void should_askMinimalScopes_and_offlineAccess() {
        String url = auth.authorizationUrl("https://app/api/google/callback", "st");
        assertThat(url).contains("access_type=offline").contains("state=st").contains("gmail.compose")
                .contains("drive.file").doesNotContain("gmail.send").doesNotContain("auth/drive%20")
                .doesNotContain("mail.google.com");
    }

    @Test
    void should_beUnconfigured_when_keysMissing() {
        GoogleAuthService off = new GoogleAuthService("", "", "", repo, http);
        assertThat(off.isConfigured()).isFalse();
        assertThatThrownBy(() -> off.authorizationUrl("x", "y")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void should_rejectWrongSizeKey() {
        assertThatThrownBy(() -> new TokenCipher(Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void should_parseMessage_and_truncateBody() {
        String data = Base64.getUrlEncoder().encodeToString("Hola, necesito un viaje mañana".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> msg = Map.of("id", "m1", "threadId", "t1", "snippet", "Hola",
                "payload", Map.of("mimeType", "multipart/alternative",
                        "headers", List.of(Map.of("name", "From", "value", "Ana <ana@x.com>"), Map.of("name", "Subject", "value", "Viaje")),
                        "parts", List.of(Map.of("mimeType", "text/html", "body", Map.of("data", "PGI+")),
                                Map.of("mimeType", "text/plain", "body", Map.of("data", data)))));
        Map<String, Object> s = GmailService.summarize(msg);
        assertThat(s).containsEntry("from", "Ana <ana@x.com>").containsEntry("subject", "Viaje")
                .containsEntry("body", "Hola, necesito un viaje mañana");
    }

    @Test
    void should_createDraft_withoutHeaderInjection() {
        auth.connect("u1", "code", "r");
        GmailService gmail = new GmailService(auth, http);
        gmail.createDraft("u1", "ana@x.com", "Hi\r\nBcc: evil@x.com", "body", null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) ((Map<String, Object>) http.bodies.get(http.bodies.size() - 1)).get("message");
        String mime = new String(Base64.getUrlDecoder().decode((String) message.get("raw")), StandardCharsets.UTF_8);
        assertThat(mime).contains("Subject: Hi Bcc: evil@x.com").doesNotContain("\r\nBcc:");
        assertThat(http.calls).anyMatch(c -> c.endsWith("/drafts")).noneMatch(c -> c.contains("/send"));
    }

    @Test
    void should_rejectBadRecipientAndIds() {
        auth.connect("u1", "code", "r");
        GmailService gmail = new GmailService(auth, http);
        assertThatThrownBy(() -> gmail.createDraft("u1", "a@x.com, b@y.com", "s", "b", null, null))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> gmail.sendDraft("u1", "../../x")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void should_fillTemplatePlaceholders_when_copyingDoc() {
        auth.connect("u1", "code", "r");
        http.responses.put(DocsService.DRIVE, Map.of("id", "doc2"));
        DocsService docs = new DocsService(auth, http);
        Map<String, Object> out = docs.copyTemplate("u1", "tmpl1", "Invoice 7", Map.of("client", "Ana"));
        assertThat(out).containsEntry("documentId", "doc2").containsEntry("url", "https://docs.google.com/document/d/doc2/edit");
        assertThat(http.calls).contains("POST " + DocsService.DRIVE + "/tmpl1/copy", "POST " + DocsService.DOCS + "/doc2:batchUpdate");
        assertThat(http.bodies.get(http.bodies.size() - 1).toString()).contains("{{client}}").contains("Ana");
    }

    @Test
    void should_requireReconnect_when_refreshFails() {
        auth.connect("u1", "code", "r");
        GoogleAuthService fresh = new GoogleAuthService("client", "secret", encKey, repo, new FakeHttp() {
            @Override public Map<String, Object> postForm(String url, Map<String, String> form) { throw new RuntimeException("invalid_grant"); }
        });
        assertThatThrownBy(() -> fresh.accessToken("u1")).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("reconnect");
    }
    @Test
    void should_listUnreadMail_and_resolveLabelsByName() {
        auth.connect("u1", "code", "r");
        http.responses.put(GmailService.BASE + "/messages?", Map.of("messages", List.of(Map.of("id", "m1"))));
        http.responses.put(GmailService.BASE + "/messages/m1?", Map.of("id", "m1", "snippet", "hi", "payload", Map.of("mimeType", "text/plain",
                "body", Map.of("data", Base64.getUrlEncoder().encodeToString("x".repeat(5000).getBytes())))));
        http.responses.put(GmailService.BASE + "/labels", Map.of("labels", List.of(Map.of("id", "L1", "name", "Clientes"))));
        http.responses.put(GmailService.BASE + "/messages/m1/modify", Map.of("id", "m1", "labelIds", List.of("L1", "L2")));
        GmailService gmail = new GmailService(auth, http);

        List<Map<String, Object>> msgs = gmail.listMessages("u1", null, 50);
        assertThat(msgs).hasSize(1);
        assertThat((String) msgs.get(0).get("body")).hasSize(GmailService.MAX_BODY + 1);
        assertThat(http.calls).anyMatch(c -> c.contains("maxResults=25") && c.contains("is:unread"));

        Map<String, Object> res = gmail.modifyLabels("u1", "m1", List.of("clientes", "Nuevo"), List.of("UNREAD"));
        assertThat(res).containsEntry("id", "m1");
        assertThat(http.calls).contains("POST " + GmailService.BASE + "/labels");
        assertThatThrownBy(() -> gmail.modifyLabels("u1", "m1", List.of(" "), null)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void should_createDocWithText_and_disconnect() {
        auth.connect("u1", "code", "r");
        http.responses.put(DocsService.DOCS, Map.of("documentId", "d9"));
        DocsService docs = new DocsService(auth, http);
        assertThat(docs.create("u1", "Resumen", "hola")).containsEntry("documentId", "d9");
        assertThatThrownBy(() -> docs.create("u1", " ", null)).isInstanceOf(ResponseStatusException.class);
        assertThat(new GmailService(auth, http).sendDraft("u1", "d1")).containsKey("messageId");
        auth.disconnect("u1");
        assertThat(http.calls).contains("FORM " + GoogleAuthService.REVOKE_URL);
    }

    @Test
    void should_fail_when_googleReturnsNoRefreshToken() {
        http.responses.put(GoogleAuthService.TOKEN_URL, Map.of("access_token", "at"));
        assertThatThrownBy(() -> auth.connect("u2", "code", "r")).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("refresh token");
        assertThatThrownBy(() -> auth.accessToken("nobody")).isInstanceOf(ResponseStatusException.class);
    }
}
