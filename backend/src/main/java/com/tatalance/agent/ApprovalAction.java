package com.tatalance.agent;

import java.util.Map;

/**
 * An action that changes money or reaches an outside party. Agents can only propose it;
 * {@link AgentTaskService#approve} runs it in the owner's own request after the owner clicks Approve.
 */
public interface ApprovalAction {
    String name();

    /** Runs the action as the currently authenticated owner and returns a short result for the task. */
    String execute(Map<String, Object> args);
}
