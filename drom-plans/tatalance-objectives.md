---
name: tatalance-objectives
title: "Tatalance v2 — objective-based plan: free Google hosting, secure agent API, chat + Gmail/Docs"
status: in-progress
created: 2026-11-28
owner: drom
current_chapter: objective-1
supersedes: "hosting-recovery.md Chapter 2 (the path choice is now: move to Google, keep it free)"
---

# Tatalance v2 — Objectives

Each objective has an **outcome**, **success criteria** (all must be true for it to be done) and
**key results / steps**. Work them in order. Objective 2 depends on 1, and 3 depends on 2.

Ground rules (all objectives):
- **$0/month target.** Every Google resource stays inside the free tier, with a budget alert as a tripwire.
- Never commit secrets, tokens, Mongo URIs, OAuth client secrets or mail content.
- Anything that moves money or sends something to a client/outside party needs a human approval click.
- Same rules as `CLAUDE.md`: `mvn clean verify` before every push, PRs to `main`.

---

## Objective 1 — Move to Google Cloud, keep it free, 3 auto-deploy branches

**Outcome:** a push to `prod`, `luciano` or `drom` auto-deploys that branch to its own Google Cloud Run
service over HTTPS, using its own database, at $0/month. AWS (Elastic Beanstalk + CloudFront) is gone.

| Branch | Cloud Run service | MongoDB database (existing Atlas cluster `tatalance-cluster`) |
|---|---|---|
| `prod` | `tatalance-prod` | `tatalance-prod` |
| `luciano` | `tatalance-luciano` | `tatalance-luciano` |
| `drom` | `tatalance-drom` | `tatalance-drom` |

`main` stays the integration branch (PR target, CI tests only, **no deploy**). The old `tatalance-qa` env is retired.

**Success criteria**
- [ ] Pushing to each of the 3 branches deploys the right service and passes a smoke test (`/api/info` + `/login.html`)
- [ ] Each service uses only its own DB (verify by its connection string / DB name in logs)
- [ ] Login works on an iPhone over the `*.run.app` HTTPS URL. CloudFront is no longer needed.
- [ ] The GCP billing report shows $0 for a full month, and a budget alert at $1 is configured
- [x] No long-lived cloud keys in GitHub. Deploys use Workload Identity Federation (keyless, like the current AWS OIDC)
- [ ] The AWS deploy workflow is deleted (done), and the AWS + Atlas paid resources are shut down or left to lapse (drom)

**Key results / steps**
1. **Atlas:** reuse the existing cluster (`tatalance-cluster.6mdixph.mongodb.net`) and its per-env DBs; no new cluster, no data move.
   (Updated 2026-11-28: drom confirmed we already use Atlas.)
   Allow network access from anywhere (`0.0.0.0/0`), because Cloud Run has no fixed outbound IP on the free tier; rely on strong DB user passwords.
   Use one DB user per environment, each with rights to only its own DB.
2. **GCP project + billing:**
   - Create the project, link a billing account (required even for the free tier) and **set a budget alert at $1**.
   - Pick a free-tier-friendly region (e.g. `us-central1`) and confirm the free-tier regions on Google's current pricing page.
3. **Containerize:**
   - Write a `Dockerfile` that builds the Spring Boot JAR on Java 21 (multi-stage, `-P-dev` so Flapdoodle is excluded).
   - Keep the memory to 512Mi–1Gi, and set `JAVA_TOOL_OPTIONS` to fit the container.
4. **Artifact Registry:**
   - One Docker repo, with a cleanup policy that keeps the last 2–3 images per service.
   - The free tier is about 0.5 GB of storage, so old images are what would cost money.
5. **Secrets:**
   - Store `MONGODB_URI` for each environment (plus later `GOOGLE_CLIENT_ID`, agent keys) in Secret Manager and mount them into each service.
   - Keep the secret count small, because the free tier allows a handful of active secret versions.
6. **Cloud Run services:**
   - Settings: `min-instances=0`, `max-instances=1` (this caps the cost), request-based CPU billing (the default).
   - Allow unauthenticated access, because the UI must be public; the app's own login protects the data.
7. **GitHub Actions:**
   - Write `deploy-gcp.yml`, triggered on push to `prod|luciano|drom`.
   - Steps: `mvn verify` → build and push the image → `gcloud run deploy tatalance-${branch}` → smoke test.
   - Authenticate through Workload Identity Federation. Add GitHub `environments` for prod protection (optional: a required reviewer).
8. **Docs:**
   - Update `CLAUDE.md` (environment table, URLs), `README.md`, `docs/troubleshooting.md` (Cloud Run logs via `gcloud run services logs read`).
   - Record a "Moved AWS → GCP" entry in `context/DECISIONS.md`.
9. **Cleanup:** delete the AWS workflow and the `.ebextensions` references, and close the AWS account or let it lapse.

**Free-tier notes (verify against current Google pricing before relying on them):**
- **Cloud Run:** about 2M requests, 180k vCPU-seconds and 360k GiB-seconds per month, **shared across all 3 services** on the billing account. A bot checking prod once a minute is about 43k requests a month, which is fine.
- **Cold start:** with scale-to-zero, the first request after idle takes about 5–10 seconds (Spring Boot). That's acceptable.
- **Cloud Scheduler:** 3 free jobs per billing account (useful in Objective 2).

---

## Objective 2 — Secure API / CLI access for *my* Grok bot only

**Outcome:** my Grok bot (and a small CLI) can read data and take actions through an agent API. Any other
caller, including other people's AIs, is rejected. Every agent action is audited, and money actions wait for my approval.

**How "only mine" works:** the app can't tell which AI is calling. It can only check whether the caller has a
secret that only I hold. So:
- **Run my own bot code,** a small script or service that holds the key and calls the Grok API for reasoning.
  The key stays in my runner and is never pasted into a prompt or into xAI-hosted tool config.
  Grok only sees tool results, never credentials.
- **Per-agent API keys:**
  - Generated in the app, shown once, stored **hashed**. Each key has scopes (`tasks:rw`, `rides:read`, `rides:write`, `invoices:propose`, …), an expiry date and a revoke button.
  - Sent as `Authorization: Bearer <key>`. No key or a bad key gets a 401, and a missing scope gets a 403.
- **Optional hardening: request signing.**
  - The caller sends an HMAC-SHA256 of `method + path + timestamp + body` in a header.
  - The server rejects any request where the timestamp is more than 5 minutes old or the nonce has been seen before.
  - This blocks replay attacks and stops a leaked log line from being reused.
- **Agent routes are separate:** `/api/agent/**` accepts only API-key authentication (no session, no CSRF). The browser
  routes keep their session + CSRF. Each surface's credentials are rejected on the other surface.
- **Rate limits** per key, plus **audit**: every agent call is written to the activity log with key id, tool, arguments and result.

**Success criteria**
- [x] A call without a key, or with a revoked or expired key, gets 401. A call with a valid key but the wrong scope gets 403 (tests exist for both)
- [x] Keys are stored only as hashes. The plaintext is shown exactly once at creation
- [x] Every agent action shows up in the activity log tagged with which agent
- [x] Money and client-facing actions create `needs_approval` items. Nothing executes until I approve in the UI
- [x] Task inbox works: create task → bot claims it (atomic, with a lease) → bot completes it → UI shows the result
- [x] A `tata` CLI (shell script or small Java/Python tool) can list, create and approve tasks using a key from an env var
- [x] My bot checks every minute and calls Grok **only** when a pending task exists

**Key results / steps**
1. `ApiKey` model + admin UI (create, list, revoke) + `ApiKeyAuthFilter` on `/api/agent/**`
2. `AgentTask` collection with fields `type`, `prompt`, `status` (pending | in_progress | needs_approval | done | failed),
   `createdBy`, `claimedBy`, `leaseUntil`, `attempts`, `result`.
   Claim with `findAndModify`, retry when the lease expires, and fail after 3 attempts.
3. Agent endpoints:
   - Task inbox: `GET /api/agent/tasks/next`, `POST /api/agent/tasks/{id}/claim|complete|fail`
   - Business tools: `search_clients`, `list_rides`, `create_ride`, `complete_ride`, `list_unpaid_invoices`, `propose_invoice`, `get_stats`
4. Approval queue in the UI (badge + approve/reject)
5. Bot runner:
   - Either my existing grokbot host, or a free option: Cloud Scheduler (1 of the 3 free jobs) hitting a Cloud Run Job/endpoint every minute.
   - The runner loads the key from Secret Manager or an env var.
6. Optional: an MCP server (Spring AI / MCP Java SDK) exposing the same tools, for agent frameworks that speak MCP.
   It goes behind the same API-key authentication.
7. Optional: request signing (HMAC + timestamp + nonce)

**Note:** Grok API usage is billed by xAI. It's outside the "free" hosting goal, so set a spend limit there too.

---

## Objective 3 — Chat experience + Gmail / Google Docs business assistant

**Outcome:** I can chat with my business assistant inside the app on my phone. It can also work my
**business Gmail** (triage, draft replies, log new client requests as tasks) and **Google Docs**
(e.g. create invoices or summaries as Docs). Everything goes through the Objective 2 task inbox and guardrails.

**Success criteria**
- [x] Chat panel in `index.html` / `freelance.html`: send a message → a task is created → the bot's answer appears. Replies refresh every few seconds while one is pending
- [x] Chat history is saved per user/profile and can be cleared
- [ ] The Gmail connection uses OAuth for the business account only, with minimal scopes, and the refresh token is stored encrypted in Secret Manager or the DB (never in git)
- [ ] The bot can label and summarize new mail and **create drafts**. Sending needs an approval click
- [ ] The bot can create and update Google Docs it created (`drive.file` scope), e.g. an invoice or monthly summary Doc
- [x] Email content is treated as **untrusted**. Instructions inside emails are never executed without my approval (prompt-injection guard + tests)
- [ ] It all still costs $0 in Google hosting

**Key results / steps**
1. Chat UI (Spanish/English via existing `i18n.js`) on top of the `AgentTask` inbox. No websockets needed.
2. Google OAuth client in the same GCP project (also unblocks the Google sign-in work in #109 and the Maps key in #97).
3. **Check the account type first, because it decides how hard this is:**
   - **Google Workspace business account:** set the OAuth consent screen to **Internal**. No Google verification, and tokens don't expire. Easiest.
   - **Plain @gmail.com account:**
     - The app stays in "Testing" mode, and **refresh tokens expire every 7 days**, so you have to reconnect weekly.
     - Publishing with Gmail's restricted scopes needs Google verification plus a paid security assessment, which is not free.
     - Options: accept the weekly reconnect, or use a Workspace account.
4. Scopes, smallest first: `gmail.readonly` → `gmail.modify` (labels) → `gmail.compose` (drafts). Add `gmail.send` only if
   approved sending happens server-side. Use `drive.file` for Docs, not full `drive`.
5. New-mail trigger: Gmail `watch` → Pub/Sub push to Cloud Run (free tier) instead of checking every minute, or let the bot's
   existing 1-minute check also query `is:unread label:inbox newer_than:1d`.
6. Turn mail into work: a "new client request" email becomes a suggested ride/job (needs_approval).
   Reply drafts link back to the task.
7. Docs: template Doc → copy → fill from invoice/ride data → link it on the invoice record.

---

## Progress (2026-11-28, PR from `claude/project-thread-ghtmwm`)

Built and tested in the repo (`mvn clean verify`: 362 tests, line 84%, branch 62%):
- **Obj 1:** `Dockerfile` (verified: starts in ~4 s on `PORT`, prod profile), `ci.yml` (tests on PRs/main), `deploy-gcp.yml`
  (prod/luciano/drom → Cloud Run + smoke test; skipped until `GCP_PROJECT_ID` is set), AWS `deploy.yml` removed,
  `scripts/gcp-bootstrap.sh` (budget, Artifact Registry cleanup, secrets, per-env service accounts, WIF), docs updated.
- **Obj 2:** `com.tatalance.agent` (ApiKey, AgentSecurityConfig, ApiKeyAuthFilter, AgentTask inbox, approvals,
  rate limit, HMAC signing, audit), `/assistant.html` key manager, `scripts/tata`, `scripts/grokbot/runner.py`
  (checked end to end against a local app with a stub Grok, signed requests included).
- **Obj 3:** chat + approvals widget (`js/assistant.js`), `com.tatalance.google` (OAuth connect, AES-GCM refresh token,
  Gmail list/label/draft, `mail_send` approval, Docs create/copy-template/fill, invoice `docUrl`), untrusted-mail guard.

Needs drom's hands (console / credentials), in order:
1. Atlas (existing cluster): make sure billing is current if the cluster is a paid tier, add `0.0.0.0/0` to Network Access (EB's IPs won't match Cloud Run), and copy each env's `mongodb+srv://…/tatalance-<env>` URI (the old EB `SPRING_DATA_MONGODB_URI` values work) for step 2.
2. GCP: `bash scripts/gcp-bootstrap.sh --project <id> --billing <billing-account>` (paste each env's Mongo URI when asked), then `gh variable set` the 4 values it prints.
3. Merge the PR to `main`, then merge `main` into `prod`, `luciano`, `drom` (each push deploys). Check iPhone login on each `*.run.app` URL.
4. Optional: GitHub environment `prod` with a required reviewer.
5. Google OAuth client (same project): consent screen (Internal if Workspace), redirect URI `https://<service>/api/google/callback`; store `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `APP_TOKEN_ENC_KEY` in Secret Manager and add them to the service.
6. Bot: create a key on `/assistant.html` (scopes `tasks:rw` + tools, **not** `approvals:write`), set `XAI_API_KEY` + an xAI spend limit, schedule `runner.py` every minute.
7. Close or let the AWS account lapse; remove the old `AWS_ROLE_ARN` / `MONGODB_URI` repo secrets.

## Open decisions (drom)
- [ ] Is the business email Google Workspace or plain @gmail.com? (Objective 3, step 3)
- [ ] Where does the grokbot runner live: existing host, or Cloud Scheduler + Cloud Run Job?
- [ ] Keep the old data (dump/restore) or start the new DBs fresh?
- [ ] Should `prod` need a GitHub reviewer approval before deploy?
