package com.tatalance.google;

import com.tatalance.agent.ApprovalAction;
import com.tatalance.user.AuthHelper;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Sends a Gmail draft. Agents can only propose this; it runs when the owner approves. */
@Component
public class MailSendAction implements ApprovalAction {
    public static final String NAME = "mail_send";

    private final GmailService gmail;
    private final AuthHelper authHelper;

    public MailSendAction(GmailService gmail, AuthHelper authHelper) {
        this.gmail = gmail;
        this.authHelper = authHelper;
    }

    @Override
    public String name() { return NAME; }

    @Override
    public String execute(Map<String, Object> args) {
        Map<String, Object> sent = gmail.sendDraft(authHelper.getCurrentUserId(), String.valueOf(args.get("draftId")));
        return "Sent draft " + args.get("draftId") + " (message " + sent.get("messageId") + ")";
    }
}
