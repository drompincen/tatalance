package com.tatalance.agent;

import com.tatalance.client.ClientController;
import com.tatalance.invoice.Invoice;
import com.tatalance.invoice.InvoiceRepository;
import com.tatalance.invoice.InvoiceStatus;
import com.tatalance.ride.Ride;
import com.tatalance.ride.RideController;
import com.tatalance.search.SearchController;
import com.tatalance.stats.StatsController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent surface (Objective 2). Every route needs an API key with the matching scope (see AgentSecurityConfig).
 * Business tools reuse the existing controllers, which scope data to the key owner.
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentTaskService tasks;
    private final ClientController clients;
    private final SearchController search;
    private final RideController rides;
    private final InvoiceRepository invoices;
    private final StatsController stats;
    private final AgentTaskRepository taskRepository;

    /** Header the bot sends with every call made while working a task, so untrusted context is enforced server-side. */
    public static final String TASK_HEADER = "X-Tata-Task-Id";

    public AgentController(AgentTaskService tasks, ClientController clients, SearchController search,
                           RideController rides, InvoiceRepository invoices, StatsController stats,
                           AgentTaskRepository taskRepository) {
        this.taskRepository = taskRepository;
        this.tasks = tasks;
        this.clients = clients;
        this.search = search;
        this.rides = rides;
        this.invoices = invoices;
        this.stats = stats;
    }

    static ApiKey key(HttpServletRequest request) {
        ApiKey key = (ApiKey) request.getAttribute(ApiKeyAuthFilter.ATTR_KEY);
        if (key == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "API key required");
        return key;
    }

    @GetMapping("/whoami")
    public Map<String, Object> whoami(HttpServletRequest request) {
        ApiKey k = key(request);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", k.getName());
        out.put("owner", k.getUsername());
        out.put("scopes", k.getScopes());
        out.put("expiresAt", k.getExpiresAt());
        return out;
    }

    // ---- task inbox ----

    public record NewTask(String type, String prompt, String profileId, String source) {}
    public record Outcome(String result, String error) {}
    public record Proposal(String action, Map<String, Object> args, String summary, String parentTaskId) {}

    @GetMapping("/tasks")
    public List<AgentTask> listTasks(@RequestParam(required = false) String status, HttpServletRequest request) {
        String userId = key(request).getUserId();
        if (status == null || status.isBlank()) {
            return taskRepository.findByUserIdOrderByCreatedAtDesc(userId).stream().limit(50).toList();
        }
        try {
            return taskRepository.findByUserIdAndStatusInOrderByCreatedAtDesc(userId,
                    java.util.EnumSet.of(AgentTaskStatus.valueOf(status.trim().toUpperCase())));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown status");
        }
    }

    // ---- approvals from the owner's CLI key (scope approvals:write) ----

    @GetMapping("/approvals")
    public List<AgentTask> approvals(HttpServletRequest request) {
        return taskRepository.findByUserIdAndStatusInOrderByCreatedAtDesc(key(request).getUserId(),
                java.util.EnumSet.of(AgentTaskStatus.NEEDS_APPROVAL));
    }

    @PostMapping("/approvals/{id}/approve")
    public AgentTask approve(@PathVariable String id, HttpServletRequest request) {
        ApiKey k = key(request);
        return tasks.approve(k.getUserId(), id, k.getId());
    }

    @PostMapping("/approvals/{id}/reject")
    public AgentTask reject(@PathVariable String id, HttpServletRequest request) {
        ApiKey k = key(request);
        return tasks.reject(k.getUserId(), id, k.getId());
    }

    /** Peek at the next pending task: 204 when empty, so the bot skips calling Grok. */
    @GetMapping("/tasks/next")
    public ResponseEntity<AgentTask> next(HttpServletRequest request) {
        return tasks.peekNext(key(request).getUserId()).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/tasks/claim-next")
    public ResponseEntity<AgentTask> claimNext(HttpServletRequest request) {
        ApiKey k = key(request);
        return tasks.claimNext(k.getUserId(), k.getId()).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/tasks/{id}/claim")
    public AgentTask claim(@PathVariable String id, HttpServletRequest request) {
        ApiKey k = key(request);
        return tasks.claim(k.getUserId(), id, k.getId());
    }

    @PostMapping("/tasks/{id}/complete")
    public AgentTask complete(@PathVariable String id, @RequestBody Outcome body, HttpServletRequest request) {
        ApiKey k = key(request);
        return tasks.complete(k.getUserId(), id, k.getId(), body == null ? null : body.result());
    }

    @PostMapping("/tasks/{id}/fail")
    public AgentTask fail(@PathVariable String id, @RequestBody(required = false) Outcome body, HttpServletRequest request) {
        ApiKey k = key(request);
        return tasks.fail(k.getUserId(), id, k.getId(), body == null ? null : body.error());
    }

    /** Agent files new work (e.g. a client request found in mail). Mail-sourced tasks are marked untrusted. */
    @PostMapping("/tasks")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentTask create(@RequestBody NewTask body, HttpServletRequest request) {
        ApiKey k = key(request);
        String source = "mail".equals(body.source()) ? "mail" : "agent";
        return tasks.create(k.getUserId(), body.type(), body.prompt(), body.profileId(),
                "agent:" + k.getName(), source, "mail".equals(source));
    }

    @PostMapping("/tasks/propose")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentTask propose(@RequestBody Proposal body, HttpServletRequest request) {
        ApiKey k = key(request);
        requireScopeForAction(k, body.action());
        return tasks.propose(k.getUserId(), body.action(), body.args(), body.summary(), "agent:" + k.getName(),
                body.parentTaskId(), k.getId());
    }

    /**
     * Prompt-injection guard: while working a task built from untrusted content (mail), the agent cannot
     * write directly. It must propose the change so the owner approves it.
     */
    private void requireTrustedContext(HttpServletRequest request, String proposeAction) {
        String taskId = request.getHeader(TASK_HEADER);
        if (taskId == null || taskId.isBlank()) return;
        boolean untrusted = taskRepository.findByIdAndUserId(taskId, key(request).getUserId())
                .map(AgentTask::isUntrusted).orElse(true);
        if (untrusted) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "task " + taskId + " holds untrusted content; "
                    + (proposeAction == null ? "ask the owner instead" : "propose action '" + proposeAction + "' instead"));
        }
    }

    private static void requireScopeForAction(ApiKey k, String action) {
        String needed = switch (action == null ? "" : action) {
            case CreateInvoiceAction.NAME -> AgentScopes.INVOICES_PROPOSE;
            case "mail_send" -> AgentScopes.MAIL_DRAFT;
            case CreateRideAction.NAME -> AgentScopes.RIDES_WRITE;
            default -> null;
        };
        if (needed != null && !k.getScopes().contains(needed)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "API key lacks scope " + needed);
        }
    }

    // ---- business tools ----

    @GetMapping("/tools/clients")
    public Object searchClients(@RequestParam(required = false) String q,
                                @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "20") int size) {
        if (q != null && !q.isBlank()) {
            return search.search(q);
        }
        return clients.list(PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @GetMapping("/tools/rides")
    public Page<Ride> listRides(@RequestParam(required = false) String profileId,
                                @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "20") int size) {
        return rides.list(profileId, PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @PostMapping("/tools/rides")
    @ResponseStatus(HttpStatus.CREATED)
    public Ride createRide(@Valid @RequestBody Ride ride, @RequestParam(required = false) String profileId,
                           HttpServletRequest request) {
        requireTrustedContext(request, CreateRideAction.NAME);
        return rides.create(ride, profileId);
    }

    @PostMapping("/tools/rides/{id}/complete")
    public Ride completeRide(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                             HttpServletRequest request) {
        requireTrustedContext(request, null);
        return rides.complete(id, body);
    }

    @GetMapping("/tools/invoices/unpaid")
    public List<Invoice> unpaidInvoices(HttpServletRequest request) {
        return invoices.findByUserIdAndStatus(key(request).getUserId(), InvoiceStatus.OUTSTANDING);
    }

    /** Invoices are money: the agent can only propose one. The owner approves it in the UI. */
    @PostMapping("/tools/invoices/propose")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentTask proposeInvoice(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        ApiKey k = key(request);
        Object rideId = body == null ? null : body.get("rideId");
        if (rideId == null || String.valueOf(rideId).isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rideId is required");
        }
        String summary = body.get("summary") != null ? String.valueOf(body.get("summary"))
                : "Create invoice for ride " + rideId;
        return tasks.propose(k.getUserId(), CreateInvoiceAction.NAME, Map.of("rideId", String.valueOf(rideId)),
                summary, "agent:" + k.getName(),
                body.get("parentTaskId") == null ? null : String.valueOf(body.get("parentTaskId")), k.getId());
    }

    @GetMapping("/tools/stats")
    public Map<String, Object> stats() {
        return stats.stats();
    }
}
