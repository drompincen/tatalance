---
name: hosting-recovery
title: "Hosting recovery / wind-down after AWS + Atlas billing lapse"
status: superseded
superseded_by: tatalance-objectives.md
created: 2026-11-28
owner: drom
current_chapter: 1
---

# Hosting Recovery / Wind-down

## Situation (verified 2026-11-28)

- Tatalance was a learning project. Hosting cost more than it was worth, and nobody uses it, so it is **semi-abandoned**.
- drom changed his card and AWS went unpaid. `aws sts get-caller-identity --profile drom-admin` now returns
  `InvalidClientTokenId`, which means the account is suspended (or closed). The EB envs (`tatalance-drom/-luciano/-qa/-prod`)
  and the CloudFront distributions are presumably down.
- MongoDB Atlas is also sending failure emails. It is most likely the same card problem.
- GitHub Actions still deploys to EB on every push to `drom`/`luciano`/`main`, so every push now sends a failure email.
- Code state: `drom` is fully pushed and `mvn clean verify` passed on 2026-11-28. PR #125 (`luciano` → `main`, 28 commits) is open.
- From now on, work continues from the Claude iPhone app project "tatalance". GitHub is the source of truth.

## Decision needed first (drom)

**Decided 2026-11-28:** move to Google Cloud Run, keep it free. See `tatalance-objectives.md` (replaces Chapter 2).

Pick one path before starting Chapter 2:

| Path | Cost | Outcome |
|---|---|---|
| **A. Wind down** (recommended) | $0 | Deploys disabled, data archived or moved to Atlas M0, app runs locally only |
| B. Data only | $0 | Atlas M0 keeps the data, AWS stays dead, cheaper hosting can be added later |
| C. Full restore | AWS bill + Atlas bill | Everything back as it was |

## Chapter 1 — Stop the noise (completed 2026-11-28, via the Cloud Run PR)

Do this whatever path is picked.

- [x] List the workflows: `gh workflow list` (only `deploy.yml`)
- [x] Disable every deploy workflow that targets EB: `deploy.yml` deleted; replaced by `ci.yml` + `deploy-gcp.yml`
- [x] Add a "Hosting status" section to `README.md`: cloud envs are offline, run it locally with the dev profile (embedded Mongo via Flapdoodle)
- [x] Commit and open a PR to `main`. Do not push to `main` directly.

## Chapter 2A — Wind down (pending)

- [ ] drom logs into Atlas and checks the cluster tier and billing status
- [ ] If the data is worth keeping, export it with `mongodump --uri "<atlas-uri>" --out ./backup` for each DB (`tatalance-drom/-luciano/-qa/-prod`).
      Store the dump **outside the repo**, because it contains user data.
- [ ] Either delete the paid cluster, or create a free M0 cluster and `mongorestore` into it.
      You cannot downgrade a paid cluster to M0 directly.
- [ ] Remove the payment method or set billing alerts so nothing else gets charged
- [ ] AWS: leave the account suspended (it closes on its own) or close it on purpose. Before it closes, consider removing the
      GitHub OIDC role trust and the `MONGODB_URI` repo secret: `gh secret list`, then `gh secret delete`.

## Chapter 2C — Full restore (only if chosen)

- [ ] AWS Billing console → Payment methods → add the new card → pay what is owed
- [ ] If the account is still suspended, open an AWS Support **Billing** case to reactivate it.
      A closed account can only be reopened within about 90 days of closing. After that it has to be rebuilt on a new account.
- [ ] Rotate or verify the CLI keys: `aws sts get-caller-identity --profile drom-admin`
- [ ] Check the EB envs: `aws elasticbeanstalk describe-environments --application-name tatalance --profile drom-admin`
- [ ] Check CloudFront: `aws cloudfront list-distributions --profile drom-admin`. If any domain changed, update `CLAUDE.md` and the memory notes.
- [ ] Atlas: update the card, then confirm the cluster is resumed
- [ ] Re-enable the workflows and push a no-op to `drom` to confirm the deploy is green

## Chapter 3 — Leftover code work (optional, pending)

- [ ] Review and merge or close PR #125 (`luciano` → `main`)
- [ ] Open a PR for `drom` → `main` (1 commit of CloudFront docs plus these status docs)
- [ ] Mark the v1 plan (`drom-plans/tatalance-v1.md`) as paused, not completed

## Notes for the phone Claude session

- Read `CLAUDE.md`, `context/MEMORY.md`, then this file.
- AWS/Atlas console steps need drom. The cloud session cannot fix billing. Only do the `gh` and repo steps on your own.
- Never commit secrets, Mongo URIs or dumps.
