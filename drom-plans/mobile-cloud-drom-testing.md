---
name: mobile-cloud-drom-testing
title: "Automated mobile journey testing against deployed drom (AWS) with CloudWatch log correlation"
status: in-progress
created: 2026-06-29
owner: drom
related_issues: ["#115", "#116", "#117", "#118"]
related_plans:
  - mobile-iphone-journey.md
  - mobile-journey-tests-uplift.md
  - mobile-flag-test-loops.md
---

# Mobile Cloud (drom/AWS) Journey Testing

## Goal

Drive the **deployed drom Elastic Beanstalk instance** with a mobile client from this
workstation, journey-by-journey, and **correlate each request with drom's CloudWatch
logs** so we can see — automatically — which mobile pages work on which devices and
why a failure happened (frontend vs. backend vs. auth/nginx).

## Why

The luciano→main changes (freelance MVP, Spanish i18n, mobile UX #116/#117, mobile
account-dropdown fix #118) "only work on certain devices." We need a repeatable,
device-matrixed harness that exercises the **real cloud instance** (not just localhost)
and ties failures to server-side evidence.

## Ground truth (verified 2026-06-29)

- **Deployed drom** is current: `tatalance-drom.eba-7u2dj39y.us-east-1.elasticbeanstalk.com`
  runs version `ce490b9...-drom` = the latest merged code. Green/Ready. **No redeploy needed to test.**
- **Mobile harness exists**: `tests/e2e` Playwright project `"Mobile Safari (iPhone SE)"`
  + specs `m1`–`m6`, page object `pages/mobile.page.ts`, fixture `fixtures/mobile-seed.ts`.
- **Target is parameterized**: `E2E_BASE_URL` + `APP_USERNAME`/`APP_PASSWORD` (basic auth)
  in `tests/e2e/playwright.config.ts`. Point it at the drom CNAME to hit the cloud.
- **Logs readable** via `aws --profile drom-admin --region us-east-1`:
  - `/aws/elasticbeanstalk/tatalance-drom/var/log/web.stdout.log` (Spring Boot app stdout)
  - `/aws/elasticbeanstalk/tatalance-drom/var/log/nginx/access.log`
  - `/aws/elasticbeanstalk/tatalance-drom/var/log/nginx/error.log`
- **Local checkout caveat**: working tree shows ~180 "modified" files that are pure
  **CRLF noise** (Windows checkout, `core.autocrlf` unset). Stash before syncing; never commit.

---

## Chapter 1 — Local baseline (does it work on localhost?)  `status: pending`

Prove the mobile journeys pass locally before blaming the cloud.

- [ ] Stash CRLF noise so the tree is clean: `git stash --include-untracked` (or `git -c core.autocrlf=input ...`)
- [ ] Fast-forward local `drom` to `origin/main` (latest merged code): `git merge --ff-only origin/main`
- [ ] Start the app locally with embedded Mongo (dev profile / Flapdoodle): `mvn spring-boot:run` (port 8080)
- [ ] Run the mobile project against localhost:
      `E2E_BASE_URL=http://localhost:8080 APP_USERNAME=admin APP_PASSWORD=admin npm run test:e2e:mobile`
- [ ] Record pass/fail per spec (m1–m6). This is the **reference result** the cloud run is compared to.

## Chapter 2 — Cloud target config (point the mobile client at drom/AWS)  `status: completed`

- [x] Resolve drom basic-auth creds: **`admin` / `admin`** confirmed (200 on `/index.html` & `/freelance.html`, 401 unauth).
- [x] Smoke the cloud target with one mobile spec — **m1-responsive-shell: 9/9 passed** against drom EB
      (`E2E_BASE_URL=http://tatalance-drom...elasticbeanstalk.com npx playwright test --project="Mobile Safari (iPhone SE)" m1-responsive-shell.spec.ts`).
- [x] Confirmed mobile requests are attributable in nginx log by iPhone UA (`Mobile/14E304 Safari`).

## Chapter 3 — CloudWatch log-correlation harness  `status: in-progress`

Make the server-side evidence appear next to each test result.

> **NOTE (verified):** `aws logs tail --follow` with **multiple** log groups fails (exit 252) in this CLI build.
> Use **`aws logs filter-log-events --log-group-name <one group> --start-time <ms>`** per group instead — deterministic and reliable.
> **First finding from the smoke run:** mobile load of `/index.html` issued `GET /api/drivers?page=0&size=20 → 499`
> (client closed before server responded) — a latency/hang smell on `/api/drivers` to investigate in Chapter 6.

- [x] Proven: probe marker `GET /index.html?probe=<id>` anchors the nginx window; mobile hits are filterable by iPhone UA.
- [ ] Add `scripts/drom-logs-window.sh` — wraps per-group
      `aws logs filter-log-events --log-group-name /aws/elasticbeanstalk/tatalance-drom/var/log/{web.stdout.log,nginx/access.log,nginx/error.log} --start-time <ms> --end-time <ms> --profile drom-admin --region us-east-1`.
      Accepts `--since` / `--marker <id>` to bound a window.
- [ ] Emit a unique per-journey marker request before each journey (e.g. a `?probe=<journey-id>`
      hit on `/index.html`) so the nginx access log gives a clean time anchor per journey.
- [ ] Capture the log window for each journey via `aws logs get-log-events` with `--start-time`/`--end-time`
      bracketing the test, into `reports/mobile-cloud/<run>/<journey>.log`.

## Chapter 4 — Mobile journey runner script (automation)  `status: pending`

- [ ] Add `scripts/mobile-cloud-journeys.sh` (idempotent, `--iteration N`, JSON output, exit 0/non-0). It:
  - [ ] starts log capture (Chapter 3),
  - [ ] runs each mobile journey spec against drom,
  - [ ] stops capture and correlates logs to the journey time window,
  - [ ] writes `reports/mobile-cloud/<run>/summary.json`: `{journey, device, status, httpErrors[], serverErrors[], screenshot}`.
- [ ] Wire `npm run test:mobile:cloud` to call it.

## Chapter 5 — Device matrix + by-journey coverage  `status: pending`

- [ ] Expand the Playwright projects beyond iPhone SE: add iPhone 14 Pro, Pixel 7, iPad Mini, small Android.
- [ ] Map journeys → mobile checks (one spec each), screenshotting each step:
  - [ ] David books a ride (m2)
  - [ ] Driver queue (m3)
  - [ ] Driver start/complete (m4)
  - [ ] Auth/login/register/forgot (m1, m5)
  - [ ] Jobs / freelance + account dropdown overlay #118 (m6)
- [ ] Produce a device×journey pass/fail matrix in the run report (this is the "works on certain devices" answer).

## Chapter 6 — Closed loop + report  `status: pending`

- [ ] Run the matrix against drom; categorize failures by layer (frontend / backend / auth / nginx) using correlated logs.
- [ ] Spawn one fix per failing device/journey category; re-run; compare matrices (regression guard).
- [ ] Final summary → `context/MEMORY.md`: device×journey matrix, root causes, fixes, remaining gaps.

---

## Quick-start commands (reference)

```bash
# Cloud target
export DROM_URL=http://tatalance-drom.eba-7u2dj39y.us-east-1.elasticbeanstalk.com
export APP_USERNAME=admin APP_PASSWORD=...   # drom env creds

# Mobile run against deployed drom
E2E_BASE_URL=$DROM_URL npm run test:e2e:mobile

# Tail drom app logs while testing (separate shell)
aws logs tail /aws/elasticbeanstalk/tatalance-drom/var/log/web.stdout.log \
  --follow --since 2m --profile drom-admin --region us-east-1
```
