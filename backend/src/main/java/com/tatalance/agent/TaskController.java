package com.tatalance.agent;

import com.tatalance.user.AuthHelper;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/** Owner (browser session) side of the task inbox, approval queue and chat. */
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final AgentTaskService service;
    private final AgentTaskRepository repository;
    private final AuthHelper authHelper;

    public TaskController(AgentTaskService service, AgentTaskRepository repository, AuthHelper authHelper) {
        this.service = service;
        this.repository = repository;
        this.authHelper = authHelper;
    }

    public record NewTask(String type, String prompt, String profileId) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AgentTask create(@RequestBody NewTask body) {
        return service.create(authHelper.getCurrentUserId(), body.type(), body.prompt(), body.profileId(),
                "user", "ui", false);
    }

    @GetMapping
    public List<AgentTask> list(@RequestParam(required = false) String status) {
        String userId = authHelper.getCurrentUserId();
        if (status == null || status.isBlank()) {
            return repository.findByUserIdOrderByCreatedAtDesc(userId).stream().limit(200).toList();
        }
        AgentTaskStatus st;
        try {
            st = AgentTaskStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown status");
        }
        return repository.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, EnumSet.of(st));
    }

    @GetMapping("/approvals")
    public List<AgentTask> approvals() {
        return repository.findByUserIdAndStatusInOrderByCreatedAtDesc(authHelper.getCurrentUserId(),
                EnumSet.of(AgentTaskStatus.NEEDS_APPROVAL));
    }

    @GetMapping("/approvals/count")
    public Map<String, Long> approvalCount() {
        return Map.of("count", repository.countByUserIdAndStatus(authHelper.getCurrentUserId(), AgentTaskStatus.NEEDS_APPROVAL));
    }

    @PostMapping("/{id}/approve")
    public AgentTask approve(@PathVariable String id) {
        return service.approve(authHelper.getCurrentUserId(), id);
    }

    @PostMapping("/{id}/reject")
    public AgentTask reject(@PathVariable String id) {
        return service.reject(authHelper.getCurrentUserId(), id);
    }

    // ---- chat (Objective 3): a chat message is a task of type "chat"; the bot's reply is its result ----

    @GetMapping("/chat")
    public List<AgentTask> chatHistory(@RequestParam(required = false) String profileId) {
        String userId = authHelper.getCurrentUserId();
        return profileId == null || profileId.isBlank()
                ? repository.findByUserIdAndTypeOrderByCreatedAtAsc(userId, AgentTask.TYPE_CHAT)
                : repository.findByUserIdAndTypeAndProfileIdOrderByCreatedAtAsc(userId, AgentTask.TYPE_CHAT, profileId);
    }

    @PostMapping("/chat")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentTask chat(@RequestBody NewTask body) {
        return service.create(authHelper.getCurrentUserId(), AgentTask.TYPE_CHAT, body.prompt(), body.profileId(),
                "user", "ui", false);
    }

    @DeleteMapping("/chat")
    public Map<String, Long> clearChat(@RequestParam(required = false) String profileId) {
        String userId = authHelper.getCurrentUserId();
        long n = profileId == null || profileId.isBlank()
                ? repository.deleteByUserIdAndType(userId, AgentTask.TYPE_CHAT)
                : repository.deleteByUserIdAndTypeAndProfileId(userId, AgentTask.TYPE_CHAT, profileId);
        return Map.of("deleted", n);
    }
}
