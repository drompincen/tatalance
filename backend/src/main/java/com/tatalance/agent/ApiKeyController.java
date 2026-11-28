package com.tatalance.agent;

import com.tatalance.activity.ActivityLogger;
import com.tatalance.user.AuthHelper;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Browser (session) endpoints to manage agent keys. Not reachable with an agent key. */
@RestController
@RequestMapping("/api/keys")
public class ApiKeyController {

    private final ApiKeyService service;
    private final ApiKeyRepository repository;
    private final AuthHelper authHelper;
    private final ActivityLogger activityLog;

    public ApiKeyController(ApiKeyService service, ApiKeyRepository repository, AuthHelper authHelper, ActivityLogger activityLog) {
        this.service = service;
        this.repository = repository;
        this.authHelper = authHelper;
        this.activityLog = activityLog;
    }

    public record CreateKeyRequest(String name, Set<String> scopes, Integer ttlDays) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody CreateKeyRequest req) {
        String userId = authHelper.getCurrentUserId();
        String username = SecurityContextHolder.getContext().getAuthentication().getName();
        ApiKeyService.Created created = service.create(userId, username, req.name(), req.scopes(), req.ttlDays());
        activityLog.log(userId, "CREATE", "ApiKey", created.key().getId(),
                "Created agent key '" + created.key().getName() + "' scopes=" + created.key().getScopes());
        Map<String, Object> out = view(created.key());
        out.put("key", created.plaintext());
        out.put("notice", "Copy this key now. It is not shown again.");
        return out;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return repository.findByUserIdOrderByCreatedAtDesc(authHelper.getCurrentUserId())
                .stream().map(ApiKeyController::view).toList();
    }

    @GetMapping("/scopes")
    public Set<String> scopes() {
        return AgentScopes.ALL;
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> revoke(@PathVariable String id) {
        String userId = authHelper.getCurrentUserId();
        ApiKey key = service.revoke(id, userId);
        activityLog.log(userId, "REVOKE", "ApiKey", key.getId(), "Revoked agent key '" + key.getName() + "'");
        return view(key);
    }

    static Map<String, Object> view(ApiKey k) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", k.getId());
        m.put("name", k.getName());
        m.put("prefix", ApiKeyService.KEY_START + k.getKeyPrefix());
        m.put("scopes", k.getScopes());
        m.put("createdAt", k.getCreatedAt());
        m.put("expiresAt", k.getExpiresAt());
        m.put("revokedAt", k.getRevokedAt());
        m.put("lastUsedAt", k.getLastUsedAt());
        return m;
    }
}
