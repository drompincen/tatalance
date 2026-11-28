package com.tatalance.agent;

import java.util.Set;

/** Scopes an agent key can hold. Unknown scopes are rejected at key creation. */
public final class AgentScopes {
    public static final String TASKS_RW = "tasks:rw";
    public static final String CLIENTS_READ = "clients:read";
    public static final String RIDES_READ = "rides:read";
    public static final String RIDES_WRITE = "rides:write";
    public static final String INVOICES_READ = "invoices:read";
    public static final String INVOICES_PROPOSE = "invoices:propose";
    public static final String STATS_READ = "stats:read";
    public static final String MAIL_READ = "mail:read";
    public static final String MAIL_DRAFT = "mail:draft";
    public static final String DOCS_WRITE = "docs:write";
    /** For the owner's own CLI key only. Never give it to a bot: a key cannot approve its own proposals anyway. */
    public static final String APPROVALS_WRITE = "approvals:write";

    public static final Set<String> ALL = Set.of(TASKS_RW, CLIENTS_READ, RIDES_READ, RIDES_WRITE,
            INVOICES_READ, INVOICES_PROPOSE, STATS_READ, MAIL_READ, MAIL_DRAFT, DOCS_WRITE, APPROVALS_WRITE);

    private AgentScopes() {}

    public static String authority(String scope) {
        return "SCOPE_" + scope;
    }
}
