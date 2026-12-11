# ULTRA-00398: DOCS: funktor auth mails on the background-job worker

> **Status (2026-12-11): DONE.** -ready** (docs committed; the coordinator archives). DOCS follow-up of ULTRA-00391 (every auth mail off the request path), merged `5a1b7e166`. Settled API; the pooled questions (S2-m2 reset-form strings, S2-m3 recovery mail faucet, a separate auth-mail worker lane) may add to it later, not change it.
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Auth mails now leave the request: a queued background job sends them, with retries. An app that does not launch the
background-job workers sends no auth mail and nothing says so, and app tests must drain the queue before they read
captured mails. The docs say neither.

## Decide before implementing

Nothing.

## The work

Pages `docs-site/src/pages/ultra/funktor/*` and the mirror `docs-site/src/data/llms/funktor.md`, moving together.
Source of truth: the CHANGELOG "Unreleased" lines tagged ULTRA-00391 and ULTRA-00391's "Docs" section.

1. `auth.astro`: auth mails are sent by the background-job worker after the call returns; launch the workers
   (`launchWorkers { }`) in production; the two start checks; retries (3 tries, 30 s apart, a mail may arrive twice,
   tokens revoked per failed try); templates and the `AuthUserAdapter` run on the worker (no request state); keep
   auth apps on their own jobs queue (rolling deploys). "Sign-up and activation": the link is mailed after the call.
2. `messaging.astro` "Tests capture instead of sending": for auth mails a test calls `kontainer.runQueuedJobs()` (or
   `runQueuedJobsStrictly()`) before reading `CapturedEmails`; do not launch the workers in tests.
3. funktor-testing helpers (`runQueuedJobs`, `QueuedJobsRun`, `runQueuedJobsStrictly`, `makeQueuedJobsDue`,
   `backgroundJobsContaining`) where the testing docs live; the `CapturedEmails` failure helpers.
4. funktor-cluster: `Handler.queueIfNotWaiting(data, key)`; a custom `BackgroundJobs.Queue` must honour `dedupeKey`.

## Acceptance

- [x] Each item above is on a page and in the mirror, checked against the code on master.
- [x] `docs-site` builds (`pnpm`).

## History

- 2026-12-11: created at the merge of ULTRA-00391.
- 2026-12-11: DONE-ready. Pages and the mirror together:
  - `auth.astro` new "Auth mails" (`#auth-mails`): off the request path, `launchWorkers { init.clone() }` outside
    tests (as `funktor-demo` `server.kt`), the two start checks, retries 3 x 30 s with per-try token revocation and
    collapse of repeated requests, templates/`Messaging`/`AuthUserAdapter` on the worker, own jobs queue for rolling
    deploys. "Sign-up and activation": the link is queued and mailed after the call. Mirror: `### Auth mails`.
  - `messaging.astro` "Tests capture instead of sending": `kontainer.runQueuedJobs()` in the example and the text, no
    workers in tests, `CapturedEmails` `parkSends`/`releaseSends`, `failSendsTo`/`stopFailingSends`. Mirror: the
    capture paragraph.
  - `testing.astro` new "Background jobs in tests" (`#background-jobs`): `runQueuedJobs`/`QueuedJobsRun` (5 s
    pull-forward), `runQueuedJobsStrictly`, `makeQueuedJobsDue`, `backgroundJobsContaining`. Mirror: in the Cluster
    module section (the mirror has no testing section).
  - `cluster.astro` background jobs: `queueIfNotPresent` vs `Handler.queueIfNotWaiting(data, key)`, a custom
    `BackgroundJobs.Queue` honours `dedupeKey`, jobs run only with `launchWorkers`. Mirror: Cluster module.
  - Checked against `funktor/all` `AuthMailJobs.kt` (retry policy, start check), `funktor/auth`
    `emails/AuthMailJobs.kt`, `BackgroundJobs.kt`, `workers/runner.kt`, `funktor/testing` `backgroundJobs.kt`,
    `CapturedEmails.kt`, `AppSpec.kontainer`. `pnpm run build` green; no dashes added.
- 2026-12-11: DONE.
