package com.tatalance.agent;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A unit of work for the agent (Objective 2 task inbox) or a chat turn (Objective 3, type "chat").
 * Approval items (status NEEDS_APPROVAL) carry an {@code action} that only runs after the owner approves.
 */
@Document(collection = "agent_tasks")
@CompoundIndex(name = "user_status_created", def = "{'userId': 1, 'status': 1, 'createdAt': 1}")
public class AgentTask {
    public static final String TYPE_CHAT = "chat";
    public static final String TYPE_JOB = "job";
    public static final String TYPE_APPROVAL = "approval";

    @Id
    private String id;
    private String userId;
    private String profileId;
    private String type = TYPE_JOB;
    private String prompt;
    private AgentTaskStatus status = AgentTaskStatus.PENDING;
    /** "user" for the owner in the UI, "agent:&lt;key name&gt;" for an agent. */
    private String createdBy;
    /** Where the content came from: "ui", "agent", "mail". Mail content is untrusted. */
    private String source = "ui";
    private boolean untrusted;
    private String claimedBy;
    private Instant leaseUntil;
    private int attempts;
    private String result;
    private String error;
    /** For approval items: the action name (e.g. create_invoice, mail_send) and its arguments. */
    private String action;
    private Map<String, Object> args = new LinkedHashMap<>();
    private String parentTaskId;
    /** Key that proposed an approval item; that key can never approve it. */
    private String proposedByKeyId;
    private String decidedBy;
    private Instant decidedAt;
    private Instant createdAt;
    private Instant updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getProfileId() { return profileId; }
    public void setProfileId(String profileId) { this.profileId = profileId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }
    public AgentTaskStatus getStatus() { return status; }
    public void setStatus(AgentTaskStatus status) { this.status = status; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public boolean isUntrusted() { return untrusted; }
    public void setUntrusted(boolean untrusted) { this.untrusted = untrusted; }
    public String getClaimedBy() { return claimedBy; }
    public void setClaimedBy(String claimedBy) { this.claimedBy = claimedBy; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public void setLeaseUntil(Instant leaseUntil) { this.leaseUntil = leaseUntil; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
    public String getResult() { return result; }
    public void setResult(String result) { this.result = result; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public Map<String, Object> getArgs() { return args; }
    public void setArgs(Map<String, Object> args) { this.args = args; }
    public String getParentTaskId() { return parentTaskId; }
    public void setParentTaskId(String parentTaskId) { this.parentTaskId = parentTaskId; }
    public String getProposedByKeyId() { return proposedByKeyId; }
    public void setProposedByKeyId(String proposedByKeyId) { this.proposedByKeyId = proposedByKeyId; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
