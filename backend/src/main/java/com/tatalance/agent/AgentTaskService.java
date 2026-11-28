package com.tatalance.agent;

import com.tatalance.activity.ActivityLogger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Task inbox (Objective 2): atomic claim with a lease, retry when the lease expires, fail after 3 attempts,
 * and an approval queue whose actions only run when the owner approves.
 */
@Service
public class AgentTaskService {

    public static final int MAX_ATTEMPTS = 3;
    static final int MAX_PROMPT = 8000;
    static final int MAX_RESULT = 20000;

    private final AgentTaskRepository repository;
    private final MongoTemplate mongo;
    private final ActivityLogger activityLog;
    private final Map<String, ApprovalAction> actions;
    private final Duration lease;

    public AgentTaskService(AgentTaskRepository repository, MongoTemplate mongo, ActivityLogger activityLog,
                            List<ApprovalAction> actions,
                            @Value("${app.agent.lease-seconds:300}") long leaseSeconds) {
        this.repository = repository;
        this.mongo = mongo;
        this.activityLog = activityLog;
        this.actions = actions.stream().collect(Collectors.toMap(ApprovalAction::name, Function.identity()));
        this.lease = Duration.ofSeconds(leaseSeconds);
    }

    public AgentTask create(String userId, String type, String prompt, String profileId, String createdBy,
                            String source, boolean untrusted) {
        if (prompt == null || prompt.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "prompt is required");
        }
        if (prompt.length() > MAX_PROMPT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "prompt is too long");
        }
        String t = type == null || type.isBlank() ? AgentTask.TYPE_JOB : type.trim();
        if (AgentTask.TYPE_APPROVAL.equals(t)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "use propose for approval items");
        }
        AgentTask task = new AgentTask();
        task.setUserId(userId);
        task.setType(t);
        task.setPrompt(prompt);
        task.setProfileId(blankToNull(profileId));
        task.setCreatedBy(createdBy);
        task.setSource(source);
        task.setUntrusted(untrusted || "mail".equals(source));
        task.setStatus(AgentTaskStatus.PENDING);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(task.getCreatedAt());
        return repository.save(task);
    }

    /** Oldest claimable task without claiming it (lets a bot skip calling the LLM when the inbox is empty). */
    public Optional<AgentTask> peekNext(String userId) {
        expireExhausted(userId);
        return Optional.ofNullable(mongo.findOne(claimable(userId).with(Sort.by("createdAt")).limit(1), AgentTask.class));
    }

    public Optional<AgentTask> claimNext(String userId, String keyId) {
        expireExhausted(userId);
        return Optional.ofNullable(claim(claimable(userId).with(Sort.by("createdAt")), keyId));
    }

    public AgentTask claim(String userId, String taskId, String keyId) {
        expireExhausted(userId);
        Query q = claimable(userId);
        q.addCriteria(Criteria.where("_id").is(taskId));
        AgentTask claimed = claim(q, keyId);
        if (claimed == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "task is not claimable (missing, taken or finished)");
        }
        return claimed;
    }

    public AgentTask complete(String userId, String taskId, String keyId, String result) {
        AgentTask done = finishClaimed(userId, taskId, keyId, new Update()
                .set("status", AgentTaskStatus.DONE)
                .set("result", truncate(result))
                .unset("leaseUntil"));
        activityLog.log(userId, "AGENT_TASK_DONE", "AgentTask", taskId, "Agent completed " + done.getType() + " task");
        return done;
    }

    public AgentTask fail(String userId, String taskId, String keyId, String error) {
        AgentTask current = repository.findByIdAndUserId(taskId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found"));
        AgentTaskStatus next = current.getAttempts() >= MAX_ATTEMPTS ? AgentTaskStatus.FAILED : AgentTaskStatus.PENDING;
        return finishClaimed(userId, taskId, keyId, new Update()
                .set("status", next)
                .set("error", truncate(error))
                .unset("leaseUntil")
                .unset("claimedBy"));
    }

    /** Agent proposes a money or client-facing action. Nothing runs until {@link #approve}. */
    public AgentTask propose(String userId, String action, Map<String, Object> args, String summary,
                             String createdBy, String parentTaskId) {
        return propose(userId, action, args, summary, createdBy, parentTaskId, null);
    }

    public AgentTask propose(String userId, String action, Map<String, Object> args, String summary,
                             String createdBy, String parentTaskId, String proposedByKeyId) {
        if (!actions.containsKey(action)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown action: " + action);
        }
        AgentTask task = new AgentTask();
        task.setUserId(userId);
        task.setType(AgentTask.TYPE_APPROVAL);
        task.setAction(action);
        task.setArgs(args == null ? new LinkedHashMap<>() : new LinkedHashMap<>(args));
        task.setPrompt(summary == null || summary.isBlank() ? action : truncate(summary));
        task.setStatus(AgentTaskStatus.NEEDS_APPROVAL);
        task.setCreatedBy(createdBy);
        task.setSource("agent");
        task.setParentTaskId(parentTaskId);
        task.setProposedByKeyId(proposedByKeyId);
        task.setCreatedAt(Instant.now());
        task.setUpdatedAt(task.getCreatedAt());
        AgentTask saved = repository.save(task);
        activityLog.log(userId, "AGENT_PROPOSE", "AgentTask", saved.getId(),
                createdBy + " proposed " + action + " (waiting for approval)");
        return saved;
    }

    /** Owner approves in the UI: the action runs now, as the owner. */
    public AgentTask approve(String userId, String taskId) {
        return approve(userId, taskId, null);
    }

    /** @param deciderKeyId null for the owner in the UI; a key id when approved from the owner's CLI key. */
    public AgentTask approve(String userId, String taskId, String deciderKeyId) {
        AgentTask task = decide(userId, taskId, deciderKeyId);
        try {
            task.setResult(truncate(actions.get(task.getAction()).execute(task.getArgs())));
            task.setStatus(AgentTaskStatus.DONE);
        } catch (RuntimeException e) {
            task.setStatus(AgentTaskStatus.FAILED);
            task.setError(truncate(e.getMessage()));
        }
        AgentTask saved = repository.save(task);
        activityLog.log(userId, "APPROVE", "AgentTask", taskId, "Approved " + task.getAction() + " -> " + saved.getStatus());
        return saved;
    }

    public AgentTask reject(String userId, String taskId) {
        return reject(userId, taskId, null);
    }

    public AgentTask reject(String userId, String taskId, String deciderKeyId) {
        AgentTask task = decide(userId, taskId, deciderKeyId);
        task.setStatus(AgentTaskStatus.FAILED);
        task.setError("rejected by owner");
        AgentTask saved = repository.save(task);
        activityLog.log(userId, "REJECT", "AgentTask", taskId, "Rejected " + task.getAction());
        return saved;
    }

    private AgentTask decide(String userId, String taskId, String deciderKeyId) {
        AgentTask task = repository.findByIdAndUserId(taskId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found"));
        if (task.getStatus() != AgentTaskStatus.NEEDS_APPROVAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "task is not waiting for approval");
        }
        if (deciderKeyId != null && deciderKeyId.equals(task.getProposedByKeyId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "a key cannot approve its own proposal");
        }
        task.setDecidedBy(deciderKeyId == null ? "user" : "key:" + deciderKeyId);
        task.setDecidedAt(Instant.now());
        task.setUpdatedAt(task.getDecidedAt());
        return task;
    }

    private Query claimable(String userId) {
        Instant now = Instant.now();
        return new Query(new Criteria().andOperator(
                Criteria.where("userId").is(userId),
                Criteria.where("type").ne(AgentTask.TYPE_APPROVAL),
                Criteria.where("attempts").lt(MAX_ATTEMPTS),
                new Criteria().orOperator(
                        Criteria.where("status").is(AgentTaskStatus.PENDING),
                        new Criteria().andOperator(
                                Criteria.where("status").is(AgentTaskStatus.IN_PROGRESS),
                                Criteria.where("leaseUntil").lt(now)))));
    }

    private AgentTask claim(Query query, String keyId) {
        Instant now = Instant.now();
        Update update = new Update()
                .set("status", AgentTaskStatus.IN_PROGRESS)
                .set("claimedBy", keyId)
                .set("leaseUntil", now.plus(lease))
                .set("updatedAt", now)
                .inc("attempts", 1);
        return mongo.findAndModify(query, update, FindAndModifyOptions.options().returnNew(true), AgentTask.class);
    }

    private AgentTask finishClaimed(String userId, String taskId, String keyId, Update update) {
        Query q = new Query(Criteria.where("_id").is(taskId).and("userId").is(userId)
                .and("status").is(AgentTaskStatus.IN_PROGRESS).and("claimedBy").is(keyId));
        AgentTask t = mongo.findAndModify(q, update.set("updatedAt", Instant.now()),
                FindAndModifyOptions.options().returnNew(true), AgentTask.class);
        if (t == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "task is not claimed by this key (lease may have expired)");
        }
        return t;
    }

    /** Tasks whose lease ran out on the last allowed attempt become FAILED. */
    private void expireExhausted(String userId) {
        Query q = new Query(Criteria.where("userId").is(userId)
                .and("status").is(AgentTaskStatus.IN_PROGRESS)
                .and("leaseUntil").lt(Instant.now())
                .and("attempts").gte(MAX_ATTEMPTS));
        mongo.updateMulti(q, new Update().set("status", AgentTaskStatus.FAILED)
                .set("error", "lease expired after " + MAX_ATTEMPTS + " attempts")
                .set("updatedAt", Instant.now()), AgentTask.class);
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() > MAX_RESULT ? s.substring(0, MAX_RESULT) : s;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
