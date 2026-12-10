# ULTRA-00391: funktor-auth: send every auth mail off the request path

> **Status (2026-12-10): IN PROGRESS.** step 1 (mail jobs, worker, start check, test helpers); step 2 waits for ULTRA-00051 on master
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Auth mails (activation, re-send, the sign-up attempt notice of ULTRA-00051, password recovery, password changed) are
sent inline, inside the request. A mail round trip costs far more than the jitter of `letTheBotsWait`, so the answer
time tells "a mail was sent" from "no mail was sent". On the public routes that is an account enumeration channel:

- Sign-up: active, pending and fresh addresses mail on different schedules (ULTRA-00051 gate round 2, security M1);
  the first call for each kind of address differs anyway.
- Password recovery: a known address mails, an unknown one does not (ULTRA-00389 covers recovery's timing only).

Throttle tweaks only narrow the channel; taking the send off the request path closes it.

## Maintainer decisions (2026-12-10)

- "Reset + queue ticket": ULTRA-00051 makes the notice schedule restart with the pending-account lifetime, and this
  ticket queues every auth mail so the timing channel closes for good.

## Maintainer decisions (2026-12-10, on the design)

- "Background job per mail (Rec.)"
- "3 tries, 30 s apart (Rec.)"
- "Accept the breaks (Rec.)"
- "Merge into 00391 (Rec.)"
- On the step-1 QUESTION (no worker launched): "Accept, document".

## Decide before implementing

Read against wt/routes at 3203b948e (ULTRA-00051 round 2, not merged) and master at 8eb38ca43. Facts the options
rest on:

- Five auth mails leave `EmailAndPasswordAuth` through `sendLogged` / `issueAndSendActivationToken`: activation
  (sign-up, `reSendIfPending`), sign-up attempt notice (`noticeSignUpAttempt`), password recovery
  (`recoverAccountInitPasswordReset`), password changed (set password, reset with token). All go through
  `AuthRealm.Messaging`, which returns `EmailResult`; no HTTP response carries it, callers only log it.
- Three of them carry a raw single-use token in a URL (activation, cancel, reset); the auth store keeps only hashes.
- funktor-cluster background jobs: `Handler.queue(data)` stores `data` in the queue; the worker polls every 500 ms,
  claims a job (WAITING to PROCESSING), runs it, and on a thrown failure reschedules by `BackgroundJobRetryPolicy`;
  the job, `data` included, is archived for 7 days. A job left PROCESSING by a crash is never reclaimed.
- funktor/auth does not depend on funktor/cluster today (cluster does not depend on auth either: no cycle).

### 1. Mechanism, and what survives a restart

- **A. Cluster background job per mail.** Example: `recoverAccountInitPasswordReset` calls
  `AuthMailJob.queue(PasswordRecovery(realm, address))` and returns; the worker on any server sends within about
  500 ms. Survives a restart: everything queued and not yet claimed. Costs: funktor/auth depends on funktor/cluster;
  job data is stored and archived, so it must carry no secret.
- **B. In-process queue** (a `Channel` drained by one coroutine per realm). Example: the route puts
  `PasswordRecovery(user, resetUrl)` into the channel and returns. Survives a restart: nothing; a deploy drops every
  queued mail without a trace (no log, no record), which the second acceptance line forbids. Tokens stay in memory.
- **Recommendation: A**, with the token issued BY THE JOB, not the request: job data holds only ids (realm, user
  id, marker id and its `resends` for a re-send) or, for recovery, the address. The worker creates the token record,
  builds the URL, sends. So no raw token is ever at rest in the queue or the archive, and the request path does less
  work that depends on the kind of address. Recovery queues one job for EVERY well-formed address, known or not; the
  worker resolves the user and drops unknown, retired, claimed or expired ones. Its request path is then identical
  for all addresses (parse, one insert). Reason: B loses mail silently on every deploy, and A is what the project
  already runs for durable background work. Cost to accept: the recovery job keeps the typed address for 7 days in
  the archive (the sent-messages storage already keeps it longer).

### 2. Delivery guarantee and duplicates

- **At most once**: `BackgroundJobRetryPolicy.None`; a failed send is archived as failed. Example: SES throttles for
  2 s, the recovery mail is lost, the user asks again.
- **At least once on a reported failure**: `LinearDelay(delayInMs = 30_000, maxTries = 3)`; the handler throws when
  `EmailResult.success` is false. Example: SES throttles, the second try 30 s later delivers. A duplicate needs a
  send that succeeded but reported failure; each try issues its own token, and the older link stays valid within
  `activationLinkOverlap` (activation) or until it expires (recovery), so a duplicate is harmless.
- A crash between claim and archive leaves the job PROCESSING forever (no reclaim in funktor-cluster): at most once
  for crashes either way; recorded, not fixed here.
- **Recommendation: at least once on reported failure, 3 tries, 30 s apart.** Reason: a lost activation or recovery
  mail costs the user a support contact; a duplicate costs nothing but a second mail. Only the notice and the
  password-changed mail could go without retry, but one policy is simpler to reason about.

### 3. Relation to ULTRA-00389

- **One design (this ticket), recovery first**: ULTRA-00389's recovery mail is the first slice of step 2 below, and
  ULTRA-00389 is closed as merged into this ticket.
- **ULTRA-00389 first, on its own**: a recovery-only queue now, the rest later. Example: two handlers, two token
  issuers, written twice.
- **Recommendation: one design, recovery as the first slice.** Reason: the same handler, token-in-the-worker rule and
  tests cover all five mails; doing recovery alone would design the same things twice.

### 4. How a failed send is reported

- Today `EmailResult` goes back to `sendLogged`, which logs a WARNING; `StoringEmailHook` stores a sent message for
  every send that reached `mailing.send` (success or not); a refused retired account or a render failure stores
  nothing.
- **Options:** (a) log only; (b) log plus the archived job (state, every try's error, 7 days); (c) (b) plus a
  `SentMessage` with a failed result for failures before `mailing.send` too.
- **Recommendation: (c)**: the handler logs each failed try at WARNING (user id, never the address), the job
  archive keeps every try, and a send that never reached the provider stores a failed `SentMessage` (tag, refs), so
  "no auth mail is lost without a log entry and a stored failed record" holds on every path. Example: an app
  template that throws for one locale gives a WARNING per try, an archived failed job, and a failed record under the
  user's refs in the sent-messages inspector.

### 5. Measuring "same answer time" on both backends without flaky tests

- **Wall-clock comparison in CI** (median of N calls per kind of address): `letTheBotsWait` adds 250 to 500 ms of
  jitter, the databases add their own; a stable threshold is either too wide to mean anything or flaky.
- **Structural test (gate):** a test sender that parks every send until the test opens it. Every public auth route,
  for every kind of address (fresh, pending, active, unknown, retired), must answer while all sends are parked; then
  the test opens the gate, drains the job queue, and asserts exactly the expected mails. A send on the request path
  cannot pass: the route would hang (bounded by a timeout that fails the test).
- **Measured evidence (record, not a CI assertion):** one run per backend with `letTheBotsWait` stubbed, 50 calls per
  kind, medians and spread recorded in this ticket; the residual is the database work that differs by kind on
  sign-up (creating a user and marker vs replacing a marker vs a notice record).
- **Recommendation: the structural test as the gate, the measurement as evidence.** Reason: the channel was the mail
  round trip; the parked sender proves it is gone, deterministically, on both backends.

### 6. Public API breaks

- `AuthRealm.Messaging` keeps its signatures (the worker calls it), and no response model changes (`EmailResult`
  was never in one).
- Break: funktor/auth depends on funktor/cluster, and an app needs the background jobs worker running (funktor/all
  wires it). A start check refuses an auth realm without a jobs queue, so a missing worker is not silent mail loss.
- Break (behaviour): a mail is no longer sent when the call returns. App tests that read `CapturedEmails` right after
  a sign-up or reset must drain the queue first; funktor/testing gains a helper (`runQueuedJobs()` on
  `AppUnderTest`). CHANGELOG under Breaking.
- **Recommendation:** accept both; there is no way to take the send off the request path and keep "mail is out
  when the call returns".

## The work

1. funktor/auth gains `implementation(project(":funktor:cluster"))`; an `AuthMailJob` handler (one job type, a
   sealed data type per mail: `Activation(realm, user, marker, resends)`, `SignUpAttemptNotice(realm, user)`,
   `PasswordRecovery(realm, address)`, `PasswordChanged(realm, user)`), registered by the auth module.
2. Recovery first (the ULTRA-00389 slice): `recoverAccountInitPasswordReset` validates the address format and
   queues; the handler does the lookup, retired, claimed and expired checks, token, URL and send.
3. Activation: `signUp` and `reSendIfPending` keep the account bookkeeping and the slot reservation in the request,
   and queue `Activation`; the handler re-reads the marker, skips when it is gone, claimed, or moved past the queued
   `resends`, then issues the activation and cancel tokens (the current `issueAndSendActivationToken` body) and sends.
4. Notice and password changed: queued after their reservation or the password write.
5. Failure reporting per decision 4; retry policy per decision 2; start check per decision 6.
6. funktor/testing: `runQueuedJobs()`; existing auth e2e tests that read captured mail drain first.
7. CHANGELOG (Breaking: the dependency, the worker requirement, mail after the call; Fixes: the timing channel),
   docs statements made false listed, ULTRA-00389 closed as merged.

### Step 1 (2026-12-10, kraft-msg): what landed

Nothing in `EmailAndPasswordAuth.kt` or `AuthRealm.kt` changed; no mail is queued yet. Step 2 wires the send paths.

- **Design correction: funktor/auth does NOT depend on funktor/cluster.** The design above said "no cycle"; Gradle
  says otherwise: funktor-cluster's ksp needs funktor-inspect, which depends on funktor-auth. So the job sits behind
  a seam, like `PendingAccountsExpiryWorker`:
  - funktor/auth: `AuthMailJob` (sealed: `Activation`, `SignUpAttemptNotice`, `PasswordRecovery`, `PasswordChanged`;
    ids or the address, no token), `AuthMailQueue` (default `Unconfigured`, which throws), `AuthMailPerformer`
    (default `Unwired`; step 2 implements it), and `AuthMailQueueStartCheck` (error "Auth" when the queue is
    `Unconfigured`).
  - funktor/all: `AuthMailJobHandler` (job type `funktor-auth-mail`, `LinearDelay(30 s, 3 tries)`, one WARNING per
    failed try naming the mail kind and the try, no error detail, so no address or link in log or job results),
    registered as itself, and `AuthMailJobQueue`, the `AuthMailQueue` that queues its jobs. Found on the way: a
    handler registered only under another service type is not in the jobs' handler list; its jobs are archived
    as "No handler found". `AuthMailJobsStartCheck` (error "Auth" when the jobs queue is
    `BackgroundJobs.Queue.Null`).
  - The break is smaller: no new auth dependency. An app wiring `funktorAuth` without funktor-all must register an
    `AuthMailQueue`, and the start check says so.
- funktor/testing: `runQueuedJobs()`, `makeQueuedJobsDue()`, `backgroundJobsContaining(text)` (the token scan, over
  queued and archived jobs) on `Kontainer`; depends on funktor-cluster now.
- funktor/messaging: `CapturedEmails.parkSends()` / `releaseSends()` / `parkedSends` (the parked test sender for
  decision 5); `SentMessagesStorage.storeFailedBeforeSend(...)` (the failed `SentMessage` for a mail that failed
  before any provider, decision 4).
- The start check catches a missing stored queue, not a missing `launchWorkers { }`; jobs then wait without being
  sent. Maintainer, 2026-12-10: "Accept, document". No check; see Docs below.

Evidence (XML counts, worktree kraft-msg): `:funktor:messaging:jvmTest` 113/0; `:funktor:auth:jvmTest` 448/0;
`:funktor:all:jvmTest` 744/0 (AuthMailJobsE2eSpec 6 per backend, AuthMailJobHandlerSpec 2,
StartCheckAuthMailJobsE2eSpec 1); `:funktor-demo:server:test` 66/0. Mutants (backup, mutate, run, restore, cmp; all
restored), all killed: A1 queue start check blind (AuthMailJobsSpec), A2 recovery job names the address
(AuthMailJobsSpec), M1 test sender ignores the park gate (CapturedEmailsSpec), M2 pre-provider failure stored as success
(SentMessagesStorage, both backends), J1 failed try not thrown (handler spec, retry e2e both backends), J2 no retry
policy (retry e2e both), J3 error detail in the message (handler spec, retry e2e both), J4 jobs start check blind
(StartCheckAuthMailJobsE2eSpec), J5 queue registration removed (every app refused by the auth start check), J6 scan
skips the archive (scan e2e both), J8 runQueuedJobs leaves fresh jobs waiting (5 e2e per backend), J9 retries run at once by runQueuedJobs (survived the first run: the retry test never called runQueuedJobs with a
retry pending; a check that it leaves the retry to its delay was added, then killed in the retry e2e on both backends).

- Found while testing: `queue()` makes a job due 200 ms later, so `runQueuedJobs()` first makes never-tried jobs
  due (retries keep their delay; `makeQueuedJobsDue()` advances those).
- CHANGELOG (for the coordinator, at merge), New: funktor-testing `runQueuedJobs()`, `makeQueuedJobsDue()`,
  `backgroundJobsContaining()`; funktor-messaging `CapturedEmails.parkSends()` / `releaseSends()`,
  `storeFailedBeforeSend()`; funktor-auth `AuthMailQueue` with its start check (funktor-all wires it). The
  Breaking entries wait for step 2, when mail actually leaves the request path. Docs: no statement is false yet.

### Step 2 (2026-12-10, kraft-msg): the send paths on the queue

Merged master first (6f443b968, ULTRA-00051 on master; the one conflict, the archived ULTRA-00389, taken from master,
whose file already holds the "merged into ULTRA-00391" line).

- Every auth mail is queued; the request does the bookkeeping, the worker re-reads and sends:
  - recovery: the request parses the address and queues `PasswordRecovery` for every parseable address, known or
    not; the worker does the lookup, the retired, claimed and expired checks (an expired pending account is retired
    there), the token and the send.
  - activation: `signUp` and `reSendIfPending` keep the marker and the slot reservation, and queue
    `Activation(marker, resends)`; the worker sends only while the marker is the queued one, on the queued slot,
    unclaimed and not expired, and the account deliverable. Activated, retired or re-sent meanwhile: nothing.
  - notice and password changed: queued after their reservation or the password write; the worker skips a gone or
    retired account.
  - ULTRA-00051's throttle and re-send schedule still decide WHETHER a mail is queued; the job only sends.
- `AuthMailSender` (funktor/auth) is the `AuthMailPerformer`: it finds the realm's email-and-password provider and
  calls its `performMail`. `perform` answers `EmailResult?`; null (nothing to send any more) archives the job as done.
  The handler rethrows cancellation, JVM errors and assertions, logs a `NotImplementedError` at ERROR, any other
  throw at WARNING, and retries.
- Queueing is best effort like the send was: a failing queue is logged (`levelOf`), the answer does not change.
- `DefaultMessaging` stores a failed `SentMessage` for a mail that never reached a provider (retired account,
  render failure), under the user's refs and the mail's tag, with a fixed reason and no error detail (decision 4).
- **The cancel window of ULTRA-00051 is closed.** An owner's cancel frees the address, so the next sign-up mails at
  once where an active address inside its delay stays silent. The schedules still differ (accepted), but the mail
  is off the request path, so the answers are alike: proven with every send parked.
- Decision 5 measured without timing: the test sender parks every send (`parkSends()`); a request that answers
  while parked, with `parkedSends == 0`, provably does not send on its path. No timing assertion, so no flake.
- Tests that read captured mail drain the queue first (`kontainer.runQueuedJobs()`).

Evidence (XML counts, worktree kraft-msg): `:funktor:auth:jvmTest` 475/0 (new DefaultMessagingFailedRecordSpec 3);
`:funktor:all:jvmTest` 837/0; new e2e in AuthEnumerationE2eSpec, both backends: "Off the request path"
(every public mail route answers while sends are parked, for fresh, pending, active, unknown and retired addresses,
and the reset completion; after the drain exactly the expected mails; no mailed token in any queued or archived job),
"the cancel window is closed", "a re-send queued, then the account activated before the worker runs: no mail, no new
link", "a sign-up and its re-send both queued: the worker mails only the newest slot", "a queued activation whose
account expired before the worker runs: no mail". `:funktor:messaging:jvmTest` 113/0; `:funktor-demo:server:test`
67/0 (MessagingDemoTest drains the queue).

Mutants (backup, mutate, run, restore, cmp; all restored), all killed:
- S1 recovery mail sent on the request path: the parked-sender e2e, both backends.
- S2 activation mails (sign-up, re-send) sent on the request path: the parked-sender e2e, the cancel-window e2e, the
  activated-before-run, newest-slot and expired e2e, both backends.
- S3 the worker ignores the queued marker and slot: survived the auth unit tests (every e2e drained right after its
  request, so no two activation jobs ever waited at once); the newest-slot e2e was added, killed on both backends.
- S4 the worker sends for a claimed or expired marker: survived the auth unit tests likewise; the expired e2e was
  added, killed on both backends.
- S5 the reset token lands in a job: the token scan in the parked-sender e2e, both backends.
- S6 only known addresses queued: EmailAndPasswordAuthSpec, EmailCanonicalizationSpec.
- S7 queueing swallows an assertion: EmailAndPasswordAuthSpec.
- S8 no failed record before the provider: DefaultMessagingFailedRecordSpec (2 of 3).
- The retry throw (J1), the token scan (J6) and the queue wiring (J5) were killed in step 1 and are unchanged.

Flake seen once: the parked-sender e2e failed on Karango in one baseline run ("the worker mails what the request
path used to"), and passed in the three runs since where it was not a mutant's target (S3, S4, the final 837/0).
Cause not found; the clue now names every mail sent per address, so a repeat says which mail was missing.

- CHANGELOG (for the coordinator, at merge):
  - Breaking: auth mails are sent by the background-job worker, after the call returns. App tests that read
    `CapturedEmails` after a sign-up, re-send, reset or password change call `kontainer.runQueuedJobs()` first.
  - Breaking: `EmailAndPasswordAuth.Services(deps, mailQueue)` and `EmailAndPasswordAuth.Factory(deps, log,
    mailQueue)` take the `AuthMailQueue`; the services gain `queueAuthMail(job)`. `AuthMailPerformer.perform`
    answers `EmailResult?` (null: nothing to send).
  - Fixed: the time an auth route takes no longer tells whether a mail went out (ULTRA-00051's cancel window
    included).
  - New: a failed `SentMessage` for an auth mail that never reached a provider.
- Docs statements made false (for the DOCS follow-up, listed under Docs below).

### Docs

- For the DOCS follow-up: funktor auth needs the background-job workers launched (`launchWorkers { }`), or auth mails
  are queued and never sent (maintainer, 2026-12-10, "Accept, document").
- Made false by step 2: `docs-site/src/pages/ultra/funktor/messaging.astro` "Tests capture instead of sending"
  reads the mail right after triggering the flow; for auth mails a test calls `kontainer.runQueuedJobs()` first.
  `auth.astro` "Sign-up and activation" says sign-up "mails a link": still true, but after the call. Nothing else
  found (grep for `Services(`, `Factory`, `CapturedEmails`, `launchWorkers`).

### Test plan

- e2e (AppSpec, `MatrixTest2d` on Karango and Monko): parked-sender test per public route and per kind of address
  (decision 5); after the drain, exactly the expected mails with working links (activation, cancel, reset end to
  end); unknown and retired addresses produce no mail and no token record.
- e2e: a failing sender gives 3 tries, a WARNING per try, an archived failed job and a failed `SentMessage`; a
  throwing template likewise.
- e2e: a re-send queued, then the account activated before the worker runs: no mail, no token.
- e2e: no raw token in any stored job or archived job (scan the stored documents for the mailed token).
- Unit: the handler per mail type with a fake queue; the start check.
- Mutants: the send back on the request path (parked-sender test RED); the marker re-check in the handler removed
  (activated-before-run test RED); the retry throw removed (failing-sender test RED); the token put into job data
  (token-scan test RED); unknown addresses not queued (recovery request path differs, its unit test RED).
- Measured evidence per decision 5, both backends, recorded here.

## Acceptance

- Every public auth route answers in the same time whether or not it sends a mail (measured, both backends).
- No auth mail is lost on a send failure without a log entry and a stored failed record.

## History

- 2026-12-10: created after the ULTRA-00051 gate round 2 and the maintainer decision "Reset + queue ticket".
- 2026-12-10: design written (kraft-msg track): decisions 1 to 6 with options and recommendations, the work, the test plan; waiting for the maintainer.
- 2026-12-10: IN PROGRESS. step 1 (mail jobs, worker, start check, test helpers); step 2 waits for ULTRA-00051 on master
- 2026-12-10: step 1 committed (kraft-msg): job types and seam in auth, handler and start check in funktor-all, test helpers; design corrected (no auth to cluster dependency, module cycle).
- 2026-12-10: step 2 committed (kraft-msg): master merged; every auth mail queued, sent by the worker; failed record before the provider; cancel window closed and proven; maintainer "Accept, document" on the worker QUESTION recorded.
