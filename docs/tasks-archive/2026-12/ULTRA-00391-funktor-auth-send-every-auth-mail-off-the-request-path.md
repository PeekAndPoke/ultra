# ULTRA-00391: funktor-auth: send every auth mail off the request path

> **Status (2026-12-11): DONE.** Strict gate: rounds 1 and 2 not clean, fixed; round 3 CLEAN in all three charters; MINOR batch b24ed9380. Merged into master `5a1b7e166` after the merged tree was tested; master suite 18,560/0. DOCS follow-up ULTRA-00398.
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
  send that succeeded but reported failure. Corrected in gate round 2: each try issues its own tokens, and a failed
  or throwing try REVOKES them before the retry, so in that case the user may hold a mail whose link is already dead;
  the retry's mail carries a live one. Older delivered links are capped or trimmed only after a successful send. A
  cancelled try (worker stopping) revokes nothing: the mail may be out, and its links stay.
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
2. Recovery first (the ULTRA-00389 slice): `recoverAccountInitPasswordReset` parses the address and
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
path used to"). Cause found on 2026-12-11: see "The parked-sender flake" below (a test helper's token swept by the
database's TTL; test only).

- CHANGELOG (for the coordinator, at merge):
  - Breaking: auth mails are sent by the background-job worker, after the call returns. App tests that read
    `CapturedEmails` after a sign-up, re-send, reset or password change call `kontainer.runQueuedJobs()` first.
  - Breaking: `EmailAndPasswordAuth.Services(deps, mailQueue)` and `EmailAndPasswordAuth.Factory(deps, log,
    mailQueue)` take the `AuthMailQueue`; the services gain `queueAuthMail(job)`. `AuthMailPerformer.perform`
    answers `EmailResult?` (null: nothing to send).
  - Fixed: the time an auth route takes no longer tells whether a mail went out (ULTRA-00051's cancel window
    included).
  - New: a failed `SentMessage` for an auth mail that never reached a provider.
  - Breaking (gate round 1): the background-job workers must run (`launchWorkers { }`); without them auth mails wait
    in the queue and nothing says so. `AuthMailJobsStartCheck` (funktor-all) refuses a jobs queue that is not stored,
    and `AuthMailQueueStartCheck` (funktor-auth) an app wired by hand without an `AuthMailQueue`, both only when a
    realm has an email-and-password provider.
  - Breaking (gate round 1): `EmailAndPasswordAuth.Services.queueAuthMail(job)` is new on the interface: an app's own
    `Services` implementation no longer compiles until it adds it.
  - Breaking (gate round 1): a reset job holds the address it was asked for, and its archived copy keeps it for 7
    days (the job archive's expiry).
  - Breaking (gate round 1): the queue is shared state. During a rolling deploy, or with several apps on one jobs
    queue, an auth mail job may be claimed by a node whose code does not know it: that try fails ("No handler
    found"), and when all 3 tries land on such nodes the job is archived and the mail is lost. Keep auth apps on
    their own jobs queue.
  - New (gate round 1): funktor-cluster `Handler.queueIfNotWaiting(data, key)`: one waiting job per caller key,
    for data whose 32-bit hash is not a safe identity. funktor-testing `runQueuedJobs()` answers what ran
    (`QueuedJobsRun`), `runQueuedJobsStrictly()` fails on a failed try or a job not run. funktor-messaging
    `CapturedEmails.failSendsTo()` / `stopFailingSends()`.
  - Breaking (gate round 2): a failed auth mail is retried (3 tries, 30 s apart), so a user may get it twice. Each
    failed or throwing try revokes the tokens it issued; a mail that reported failure but arrived holds a dead link,
    and the retry's mail a live one.
  - Breaking (gate round 2): `Messaging` and the email templates now run on the worker, not in the request: a
    template that reads request state (the call, the session) no longer finds it.
  - Breaking (gate round 2): repeated requests collapse. While a reset, notice or password-changed mail for the same
    data waits, another request queues nothing; a running or retrying job no longer holds the slot.
  - Breaking (gate round 2): funktor-testing depends on funktor-cluster.
  - Breaking (gate round 2): a custom `BackgroundJobs.Queue` must honour `BackgroundJobQueued.dedupeKey` in
    `queueIfNotPresent`: auth mails rely on it to collapse repeated requests.
  - Changed (gate round 2): `Handler.queueIfNotWaiting` inserts once and throws on a storage failure, as `queue()`
    does; `queueIfNotPresent` without a key keeps its retries. A job for a realm that has no email-and-password
    provider (yet) fails its try instead of archiving as done.
  - New (gate round 2): `runQueuedJobs()` pulls forward only never-tried jobs due within
    `QueuedJobsRun.pullForward` (5 s); later jobs and retries wait, `makeQueuedJobsDue()` runs them.
    `CapturedEmails.failSendsTo(..., throwing = true)` makes the send throw.
  - Changed (gate round 3): on the worker only the worker's own stop and a `VirtualMachineError` escape an auth mail;
    an `AssertionError` (a template's, say) or a foreign cancellation is a failed try like any other: tokens revoked,
    a failed `SentMessage`, a WARNING naming the class only, retried. On the request path a timeout is a failure, not
    an escape. One home for both rules: `AuthEscapes`.
  - Changed (gate round 3): a failed render or send is logged with the exception's class only, never its message (a
    template's message may quote the link).
  - Changed (gate round 3): an activation mail cuts the older links (cap, remove, trim) only after it was delivered;
    a failure of that cut is logged and does not fail the try.
  - Changed (gate round 3): the app's `AuthUserAdapter` (`loadById`, `loadByEmail`) and its templates run on the
    worker, in a background job, not in the request.
  - Changed (gate round 3): `AuthMailJobsStartCheck` fires only when the registered `AuthMailQueue` is the
    `AuthMailJobQueue`. A job for an unknown realm fails with `AuthMailRealmUnknownException`.
  - Testing (gate round 3): do not launch the workers (`launchWorkers { }`) in tests that call `runQueuedJobs()`:
    they claim the jobs in a race with it.
- Docs statements made false (for the DOCS follow-up, listed under Docs below).

### Gate round 1 fixes (2026-12-10, kraft-msg)

Every row of the round-1 ledger whose Action is not "pooled":

- **D-M1:** recovery, password-changed and the sign-up-attempt notice queue through funktor-cluster's new
  `Handler.queueIfNotWaiting(data, key)`: one WAITING job per key, enforced by the queue's unique `dedupeKey`
  index. The existing `queueIfNotPresent` keys on a 32-bit hash of the data: "an" and "c0" share `String.hashCode`,
  so two addresses built from them would share a slot and one request would drop the other's mail. The auth key
  (`AuthMailJob.waitingKey()`) is SHA-256 over the length-prefixed kind, realm and address or user id, so only the
  same data shares it. Activation jobs keep one job per reserved slot (no key). A claimed job frees its key, so a
  request during a running or retrying job queues a new one.
- **I-M1:** e2e on both backends with the real performer: a failing sender (`CapturedEmails.failSendsTo`) and a
  throwing recovery template each give 3 tries, an archived failed job, 3 failed `SentMessage`s under the user's
  id (tag `password-reset`), no address or link in the job results, and no reset token left.
- **I-m3:** a failed or throwing send removes the token records that try issued (activation and cancel token, or
  the reset token), so retries do not multiply live tokens.
- **I-m4:** `runQueuedJobs()` answers what ran (`QueuedJobsRun`: each due job as it ended, archived or still
  queued, with its tries); `runQueuedJobsStrictly()` fails on a failed try or a job not run, naming them. Every auth
  e2e drains strictly, which also turns the round-0 flake clue into a list of the jobs left over.
- **I-m2:** both start checks only fire when a realm has an email-and-password provider (`AuthSystem.sendsAuthMails()`).
- **S-m3:** the token scan checks the decoded token and the token as it stands in the link.
- **S-m4:** a template throw is logged with its class only. **D-m3:** the worker's try message ends with the class
  of a throw (no message).
- **S-m1:** recorded in ULTRA-00127 (FIFO timing, dedupe collisions, queue flood).
- **NITs:** KDocs of `issueAndSendActivationToken` and `sendAuthEmail` updated; imports in IntelliJ order (other,
  java, javax, kotlin); ticket header; "parses the address"; a job with nothing to send ends with the output
  "nothing to send".
- **I-m5, the timing of decision 5** (50 calls per kind after 20 warm-up pairs, one app, both backends, medians and
  p90 in ms):

  | Kind | Karango median | p90 | Monko median | p90 |
  |---|---|---|---|---|
  | sign-up, fresh address | 394.5 | 482.6 | 402.3 | 484.8 |
  | sign-up, active (notice queued) | 407.6 | 495.4 | 381.1 | 487.5 |
  | sign-up, active (silent) | 393.0 | 489.3 | 386.3 | 475.1 |
  | reset, known address | 370.0 | 482.3 | 403.1 | 470.4 |
  | reset, unknown address | 371.4 | 490.3 | 396.8 | 465.1 |

  Every public auth route waits a random 250 to 500 ms (`letTheBotsWait`), which dominates: the medians agree within
  that noise (about 40 ms), and no kind is consistently slower on both backends. The timing cannot show a difference
  of a few ms; the parked-sender e2e is the proof that no send is on the request path.

Pooled for the maintainer (open QUESTIONs):
- QUESTION (D-m4): a maximum age for queued auth mail jobs? Recommendation: drop recovery, notice and
  password-changed jobs older than a bound (say 1 hour) instead of sending a stale mail.
- QUESTION (S-m2): a rate bound for the public auth routes (with ULTRA-00128)? A flood of distinct parseable
  addresses stores one job each, kept 7 days in the archive.

Evidence (XML counts, worktree kraft-msg): `:funktor:auth:jvmTest` 477/0; `:funktor:all:jvmTest` 846/0 (new: the
dedupe and collision e2e, the failing-sender and throwing-template e2e, each per backend; the strict-drain e2e per
backend; the handler's "nothing to send"); `:funktor:messaging:jvmTest` 114/0; `:funktor:cluster:jvmTest` 188/0;
`:funktor-demo:server:test` 67/0.

Mutants (backup, mutate, run, restore, cmp; all restored), all killed:
- R1 no dedupe (every mail queued anew): the dedupe e2e, both auth stores (corrected in gate round 2: both apps ran
  a Karango jobs queue; only the auth record store varied. The queue backends are covered in round 2).
- R2 the waiting key a 32-bit hash: the collision e2e, both auth stores.
- R3 the queue ignores the caller's key (dedupe on the data hash, as before): the collision e2e, both auth stores,
  on a Karango queue; this proves the 32-bit collision is real for "an"/"c0" addresses.
- R4 a failed recovery send reads as nothing to send: the failing-sender and throwing-template e2e, both backends.
- R5 a failed try keeps its tokens: the same two e2e, both backends (a reset token left).
- R6 the auth start check ignores whether a realm sends mails: AuthMailJobsSpec.
- R7 the strict drain lets a failed try pass: the strict-drain e2e, both backends.
- Not mutated: the two log changes (S-m4, D-m3); the handler unit spec asserts the exact try message.

The parked-sender e2e passed in all 12 runs since its single Karango failure where no mutant targeted it.

### Gate round 2 fixes (2026-12-10, kraft-msg)

- **I2-M1:** four `queueIfNotWaiting` cases in `BackgroundJobsSpecBase`, so on the Karango and the Monko queue: the
  same key twice leaves one waiting job (different data); two keys with equal data leave two; the key queues again
  while its job is PROCESSING and while it waits for a retry. Evidence line of round 1 corrected (both auth stores,
  one Karango queue).
- **I2-m1:** `recordFailedBeforeSend` catches Throwable and rethrows what must escape (cancellation, VM error,
  assertion); the spec stores through a non-Exception Throwable.
- **I2-m2:** `sendAuthEmail` wraps the provider send; a throw stores a failed record ("Sending the email failed")
  and answers a failed result. Unit spec, and a third cause "a throwing sender" in the real-worker e2e
  (`CapturedEmails.failSendsTo(..., throwing = true)`).
- **I2-m3:** a cancelled try revokes nothing (the mail may be out). Trade-off recorded in decision 2, which is
  corrected: a failed try revokes its tokens, so a mail that reported failure but arrived holds a dead link.
- **D2-m3:** the older activation links are capped or removed, and the cancel tokens trimmed, only after a
  successful send.
- **I2-m4:** unit test per outcome of the activation send (fails, throws, is cancelled, succeeds): which tokens are
  revoked and whether the older links are cut.
- **I2-m5:** `AuthMailSender` throws for a realm without an email-and-password provider; the try fails, is retried
  and ends archived as failed.
- **D2-m4:** a keyed `queueIfNotPresent` inserts once and throws on failure, as `create()` (plain `queue()`) does.
  Not mutation-checked: a failing insert needs a broken store, and the change is the absence of a retry loop.
- **D2-m6:** `runQueuedJobs` pulls forward only never-tried jobs due within `QueuedJobsRun.pullForward` (5 s); KDoc
  and CHANGELOG say so; e2e per backend.
- **I2-m6:** the hardening apps have their own queue and archive collections (`hardening_ka_*`, `hardening_mo_*`);
  the parked-sender test asserts 7 queued jobs before the drain, and its clue names the queue and what this test
  archived; the strict drain's error lists the queue as it was left.
- **I2-m7:** CHANGELOG proposal extended (above).
- **NITs:** `deliverableUser` checks the loaded id; `waitingKey` KDoc; `AuthMailFailedException` internal; a unit
  test and mutant for the funktor/all start check without an email-and-password realm.
- S2-m2, S2-m3: pooled for the maintainer, untouched.

Evidence (XML counts, worktree kraft-msg, one locked run): `:funktor:auth:jvmTest` 484/0; `:funktor:cluster:jvmTest`
196/0 (8 new: the 4 cases per queue); `:funktor:messaging:jvmTest` 114/0; `:funktor:testing:jvmTest` 4/0;
`:funktor-demo:server:test` 67/0; `:funktor:all:jvmTest` 851/1, then 851/0 in a rerun. The one failure is the
parked-sender flake, now on Monko (round 0: Karango).

The flake, with the round 2 clue: the queue was empty and the 7 jobs of the test each ran once, so it is NOT jobs of
another test or app (the I2-m6 guess): `active` got a fresh sign-up mail instead of the sign-up-attempt notice. The
cause is in "The parked-sender flake" below: its activation had failed on a swept token, so the account was never
active, and the next sign-up rightly retired the expired pending account.

Mutants (backup, mutate, run, restore, cmp; all restored), all killed:
- R1c the caller's key dropped (dedupe on the data hash): 2 cases of BackgroundJobsSpecBase per queue, Karango and
  Monko (R1 at cluster level).
- R3c the queue ignores the caller's key: 2 cases per queue, Karango and Monko.
- K1 / K2 a claim keeps the key (Monko / Karango): 4 cases on that queue.
- T1 the failed-record store catches Exception only: DefaultMessagingFailedRecordSpec (the non-Exception store).
- T2 a throwing sender leaves no failed record: DefaultMessagingFailedRecordSpec.
- T3 the activation send revokes only its cancel token: the activation-outcome unit tests (fails, throws).
- T4 a cancellation revokes too: the "is cancelled" outcome.
- T5 older links cut even when the send failed: the "fails" outcome.
- T6 an unknown realm reads as nothing to send: AuthMailJobsSpec.
- T7 the funktor/all start check ignores whether a realm sends mails: AuthMailJobHandlerSpec (R6 for funktor/all).
- T8 runQueuedJobs pulls forward every never-tried job: the "queued for later" e2e, both backends.
- T9 the deliverable user not checked against the job's id: survived first (no test); a unit test was added, then
  killed.
- Not mutated: D2-m4 (the absence of a retry loop); the clue and the strict drain's queue listing (messages only).

### The parked-sender flake: cause found (2026-12-11, kraft-msg)

Test-only. No active account is retired. The account was never activated.

- **Cause.** `activeAccount` in AuthEnumerationE2eSpec signs up and activates on a clock moved back
  `pendingAccountLifetime` + 1 minute: activation seeds the owner notices from the marker (`continuing(marker)`), so
  only an old marker makes an account's first notice due at once. The activation token's `expiresAt` is capped at the
  account's expiry, so it lies in the REAL past from birth (measured: about 6 days). Both auth record repos carry a TTL
  index on `expiresAt` (Mongo's monitor runs every 60 s, Arango's every 30 s), so the database may remove the token
  between the mail and the click. The activation then answers 200 with `success = false`, and the helper checked the
  status only. The account stays pending on a marker 7 days old: the next sign-up of the address retires that EXPIRED
  PENDING account (`retirePendingAccount(expiredOnly = true)`, correct) and mails a fresh account's link. That is
  what the round 2 clue showed for `active`.
- **Proof.** A probe logged every activation in the spec (token present before, its `expiresAt`, the answer, the
  marker after). 25 runs of the two AuthEnumeration specs (50 spec runs, under the lock): 5 failing runs, 8 swept
  activations (`success=false`, marker left; Karango 6, Monko 2). Every failing run had one; no run failed without
  one (runs 14 and 23 swept a link whose test does not tell pending from active). The failing test varied with the
  address swept (the XML named the collision, throwing-sender, owner-notice and password-change tests); the
  parked-sender test is the one that failed in round 0 and in the full run of gate round 2.
- **Step 1 questions.** An account is "activated" exactly when it has no PendingActivation marker; there is no
  separate flag. Every activation drops the marker atomically and only while unclaimed (link: `removeIfUnclaimed`;
  reset: the same claim; SSO: `removeIfClaimedBy`). `retirePendingAccount` acts on a marker only, so it cannot reach
  an account whose activation won (AuthRealmActivationBaseSpec "an ACTIVATED account is never retired"). A sign-up
  racing an activation either loses the marker replace (no mail) or meets an expired marker, which the activation
  itself refuses. In production a token expires in the real future; a link swept after expiry is rightly dead.
- **Fix (test only).** `activeAccountNow` reads the activation's answer and, when the link was swept, asks for a new
  one as a user would (signing up again past the re-send delay), up to 5 links; it asserts no marker is left. The
  re-sends keep the seeded schedule: the marker's `createdAt` stays 7 days back, so the cycle restarts at once.
- **Tests (deterministic, both backends):** a swept link fails the activation with a 200 and leaves the account
  pending, and the next sign-up retires that pending account and mails a fresh link (the flake's picture);
  `activeAccount` survives a swept link, and signing up again only notices the owner.
- **Mutants (all killed, restored):** F1 one link only (2, the survives test per backend); F2 the answer not read
  (4, both new tests per backend); F3 the deterministic test without its simulated sweep (2).
- **After the fix:** 25 runs of the two specs (50 spec runs, under the lock), all green (21/0 each). The sweep took a
  link 6 times on its own (plus the 50 forced by the new test); the helper asked for another each time. The helper
  prints a line when it does, so a run says how often the sweep took a link.

### Gate round 3 MINOR batch (2026-12-11, kraft-msg)

- **S3-m1 = D3-m2 = I3-m1, the escape rule.** One home, `AuthEscapes` (funktor-auth): `onRequest` (a cancellation
  that is not a timeout, a `VirtualMachineError`, an `AssertionError`) and `onWorker` (a `VirtualMachineError`, or the
  worker's own coroutine no longer active). The three copies are gone. The handler, `sendAuthEmail` (render, send,
  failed record) and the revokes use `onWorker`; the notice, `queueLogged` and the activation seed use `onRequest`.
  An assertion or a foreign cancellation on the worker is now an ordinary failed try: tokens revoked, a failed
  `SentMessage`, a WARNING with the class, `AuthMailFailedException` (whose message has no link; the job stores only
  that).
  - Unit cases per arm: `AuthEscapesSpec` (both rules, the own stop on a cancelled coroutine); the handler (assertion
    quoting a link, foreign cancellation, timeout, a JVM error escaping, the own stop escaping with no warning);
    the activation outcomes (asserts, foreign cancellation: revoked; stopped with the worker: kept);
    DefaultMessagingFailedRecordSpec (template or sender asserting or cancelled: failed record; a JVM error escapes);
    a sign-up whose queueing times out still answers.
  - e2e on both backends: a fourth cause, "an asserting template" (`AssertionError` quoting the reset link), on the
    real worker: 3 tries, archived failed, 3 failed records, no token left, no address and no link in the job.
- **D3-m1:** after a delivered activation mail, a failing cap, remove or trim is caught and logged as a WARNING
  (class only); the try returns success. Unit outcome "succeeds, but cutting the older links fails".
- **D3-m3:** `AuthMailJobsStartCheck` takes the registered `AuthMailQueue` and fires only for the `AuthMailJobQueue`.
  Unit test: a Null jobs queue with an app's own queue is quiet, and the realms are not even read.
- **D3-m4:** `runQueuedJobs` KDoc, the CHANGELOG proposal and the Docs list say: do not launch the workers in tests.
- **D3-m5:** recorded in ULTRA-00127 (other reset links outlive a reset or a password change).
- **NITs:**
  - the orphan activation token: a failing cancel-token create now revokes the activation token of the try (unit
    outcome "has its cancel token fail");
  - the unknown-realm reason: `AuthMailRealmUnknownException`, so the worker's class-only log line names it;
  - stale comments: `sendAuthEmail`'s KDoc ("the senders catch Throwable"), the sign-up comment ("mailed the
    link"), `storeFailedBeforeSend` (also a sender that threw); the hardening realm's KDoc, which my template object
    had split from its class;
  - `runQueuedJobs` reads one bounded archive page, newest first (page 0 is the first page on both backends);
  - `createBlueprint` has its own jobs queue and archive collections;
  - the ticket header and the "cause not found" paragraphs;
  - the CHANGELOG proposal: class-only render log, links cut only after success, `AuthUserAdapter` on the worker
    (plus the escape rule, the start check and the test rule).
  - Not done, needs the coordinator: "the unguarded start checks". The framework already turns a throwing start
    check into a finding (AppStartFindings KDoc), and D3-m3 guards the funktor-all one by queue type; I did not find
    what else the row means.
- **Mutants (all killed, restored, cmp):** E1 the worker lets an assertion escape (3); E2 any cancellation (3); E3
  the request path lets a timeout escape (2); E4 the worker ignores its own stop (2); E5 the render catch on the
  request rule (1); C1 a failing cut fails the delivered try (1); O1 the cancel-token failure keeps the activation
  token (1); U1 the unknown realm a plain IllegalStateException (1); H1 the handler on the request rule (1); S1 the
  start check for any AuthMailQueue (1).
- Evidence (XML counts, one locked run): `:funktor:auth:jvmTest` 492/0 (8 new); `:funktor:cluster:jvmTest` 196/0;
  `:funktor:messaging:jvmTest` 114/0; `:funktor:testing:jvmTest` 4/0; `:funktor:all:jvmTest` 860/0 (5 new);
  `:funktor-demo:server:test` 67/0.

### Docs

- For the DOCS follow-up: funktor auth needs the background-job workers launched (`launchWorkers { }`), or auth mails
  are queued and never sent (maintainer, 2026-12-10, "Accept, document").
- For the DOCS follow-up (gate round 3, D3-m4): in tests, do NOT launch the workers; call `kontainer.runQueuedJobs()`
  (or `runQueuedJobsStrictly()`) instead, as workers would claim the jobs in a race with it.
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

## Review record (the ledger)

### Round 1 (strict, rung 2), commits 9fa68750a + e398e7e52

Verdict: NOT CLEAN (implementation 1 MAJOR, domain 1 MAJOR; security clean).

| Id | Sev | Finding | Verified | Action |
|---|---|---|---|---|
| D-M1 | MAJOR | recovery queues one job per request via plain queue(), no dedupe: one client builds an unbounded backlog on the shared queue, stalling every auth mail and other jobs (EmailAndPasswordAuth.kt:1083) | CONFIRMED (read :1083; queueIfNotPresent exists) | recovery, PasswordChanged and SignUpAttemptNotice via queueIfNotPresent (one WAITING job per type+data); check the dataHash collision behaviour (32-bit) and that a collision cannot drop a different address's mail; e2e: N recovery requests for one address leave one job |
| I-M1 | MAJOR | no e2e of a failed send on the REAL performer path; retry e2e uses ScriptedAuthMailPerformer | CONFIRMED (AuthMailJobsE2eSpec.kt:64-87) | e2e per backend with the real performer: failing sender and throwing template: 3 tries, archived failed job, failed SentMessage under the user's refs, no token or address in job results; mutant "failed result becomes null in performMail" |
| S-m1 | MINOR | FIFO timing channel via the shared queue (K requests for V then one for A) | plausible, by reading | D-M1's dedupe collapses K requests for V to one job; record the residual in ULTRA-00127 red team |
| S-m2 = I-m7 | MINOR | a stored job per parseable string (flood of distinct addresses) | CONFIRMED | pooled for the maintainer (rate bound for public auth routes, with ULTRA-00128); CHANGELOG line (7-day archive) |
| S-m3 | MINOR | token scan misses a URL-encoded token | CONFIRMED by reading tokenTo | scan raw AND the href form |
| S-m4 | MINOR | AuthRealm.kt:157 logs a rendering exception in full (may carry the link) | CONFIRMED by reading | log e::class.simpleName only |
| D-m3 | MINOR | worker failure cause in no log | CONFIRMED | add e::class.simpleName to the try message |
| S-m5 = D-m1 = I-m1 | MINOR | CHANGELOG Breaking incomplete | CONFIRMED | add: workers must be launched (silent otherwise), AuthMailJobsStartCheck, AuthMailQueue start check (hand-wired), queueAuthMail is a compile break, 7-day archive of recovery addresses, rolling deploys/shared queues lose mail (D-m2) |
| I-m2 | MINOR | start checks unconditional | CONFIRMED | conditional on a realm with an EmailAndPasswordAuth provider (decision 6 says "an auth realm without a jobs queue") |
| I-m3 | MINOR | retries multiply tokens (cancel-token trim) | CONFIRMED by reading | on a retry, remove the tokens the earlier try issued |
| I-m4 = D-m5 = S-NIT | MINOR | runQueuedJobs hides failed tries / claim failures / foreign jobs | CONFIRMED | helper returns what it ran; strict variant fails on a failed try or a claim failure; e2e specs assert no failed try; the flake clue lists still-queued jobs |
| I-m5 | MINOR | timing measurement promised (decision 5) not recorded | CONFIRMED | run it (50 calls per kind, both backends, medians) and record |
| D-m4 = I-m6 | MINOR | queued jobs have no maximum age | CONFIRMED | pooled for the maintainer (rec: drop recovery, notice, password-changed jobs older than a bound) |
| NITs | NIT | stale KDocs (EmailAndPasswordAuth.kt:837, AuthRealm.kt:119-129), import order, ticket header, "validates the format"; skipped mail archived as Success with null output | CONFIRMED | fix; fixed output "nothing to send" |

### Round 2 (strict, rung 3), commit 3d99a43d5

Verdict: NOT CLEAN (1 MAJOR, a test gap, no code defect). Second unclean round: round 3 waits for the maintainer.

| ID | Sev | Verdict | Reason / evidence |
|---|---|---|---|
| I2-M1 | MAJOR | CONFIRMED | ActivationHardeningE2eApps.kt:406 `cluster = { useKarango() }` in both apps; no `queueIfNotWaiting` test in funktor/cluster (grep: definition and one caller only). Dedupe proven on the Karango queue only. Same finding as D2-m5. Fix: cases in BackgroundJobsSpecBase (both backends): same key twice -> one; equal dataHash, two keys -> two; key free while PROCESSING and while retry-waiting; re-run R1/R3 there; correct the evidence line. |
| I2-m1 = S2-m5 | MINOR | CONFIRMED | `KarangoException : Throwable` (karango/core exceptions.kt); AuthRealm.kt:183 catches Exception. Fix: catch Throwable, rethrow `escapes`; spec with a non-Exception store failure. |
| I2-m2 | MINOR | to fix | a throwing sender stores no failed SentMessage; wrap `mailing.send` in sendAuthEmail; third cause in the e2e. |
| I2-m3 = D2-m2 | MINOR | to fix | do not revoke on `escapes(e)` (CancellationException); record the ambiguous-failure trade-off, correct decision 2's text. |
| D2-m3 | MINOR | to fix | cap/remove/trim of delivered links only after a successful send. |
| I2-m4 = S2-m4 | MINOR | to fix | activation arm of revokingOnFailure untested; unit test + mutant. |
| I2-m5 = D2-m1 | MINOR | CONFIRMED | AuthMailJobs.kt:96-99 returns null -> NOTHING_TO_SEND success; throw instead so the try retries and archives as failed. |
| D2-m4 = S2-m1 | MINOR | to fix | one queue policy on the request path (no retry for keyed, as for plain). |
| D2-m6 | MINOR | to fix | runQueuedJobs pulls forward only jobs due soon, or say it in KDoc and CHANGELOG. |
| I2-m6 | MINOR | to fix | own queue/archive collection names for funktor/all test apps; failure clue prints queue and archive; assert 7 queued in the parked-sender test. |
| I2-m7 | MINOR | to fix | CHANGELOG: retries (duplicates possible, tokens revoked per failed try), Messaging/templates run on the worker, repeated requests collapse, funktor-testing depends on funktor-cluster, custom Queue must honour dedupeKey. |
| S2-m2, S2-m3 | MINOR | POOLED | reset-form strings stored in clear 7 days; recovery mail faucet. |
| NITs | NIT | batch | deliverableUser `takeIf { it._id == id }`; KDoc "one job per key waits"; AuthMailFailedException internal; R6 for the funktor/all start check. |

### Round 3 (strict, rung 3), commits a87cd1b01 + a3fa6d3eb

Verdict: CLEAN in all three charters (maintainer OK for the round, 2026-12-11). Gate done; the MINOR batch below is
checked by the coordinator.

| ID | Sev | Verdict | Reason |
|---|---|---|---|
| S3-m1 = D3-m2 = I3-m1 | MINOR | CONFIRMED (coordinator: AuthMailJobs.kt:62 rethrows, BackgroundJobs.kt:607-616 stores t.message and stack) | the escape predicate lets AssertionError and foreign CancellationException (TimeoutCancellationException) through on the worker: no revoke, no failed record, no WARNING, raw message/stack stored on the job (a template assertion quoting the link puts a live token at rest). Fix: one home per policy; worker escapes only a cancellation of its own coroutine (ensureActive) plus VirtualMachineError; everything else is an ordinary failed try; request path keeps its rule but a TimeoutCancellationException is not an escape there either. Unit case per arm. |
| D3-m1 | MINOR | to fix | cap/trim after a delivered activation mail can throw and fail the try, so the retry mails again; catch, WARNING, return success. |
| D3-m3 | MINOR | to fix | funktor-all start check fires whatever AuthMailQueue is registered; fire only for AuthMailJobQueue. |
| D3-m4 | MINOR | to fix | KDoc, CHANGELOG, DOCS note: do not launch the workers in tests (they race runQueuedJobs). |
| D3-m5 | MINOR | record | pre-existing: other reset links survive a completed reset; a line in ULTRA-00127 (follow-up). |
| NITs | NIT | batch | orphan activation token if the cancel-token create throws; unknown-realm reason lost (log one line before throwing or a dedicated type); start checks unguarded; stale comments (AuthRealm.kt:119-123, :767-769), cut-off KDocs; runQueuedJobs bounded archive page; createBlueprint shared queue (own collection names); FailedBeforeSend KDoc; ticket header and "cause not found" paragraphs; CHANGELOG: class-only render log, links cut only after success, AuthUserAdapter runs on the worker. |

## Acceptance

- Every public auth route answers in the same time whether or not it sends a mail (measured, both backends).
- No auth mail is lost on a send failure without a log entry and a stored failed record.

## History

- 2026-12-10: created after the ULTRA-00051 gate round 2 and the maintainer decision "Reset + queue ticket".
- 2026-12-10: design written (kraft-msg track): decisions 1 to 6 with options and recommendations, the work, the test plan; waiting for the maintainer.
- 2026-12-10: IN PROGRESS. step 1 (mail jobs, worker, start check, test helpers); step 2 waits for ULTRA-00051 on master
- 2026-12-10: step 1 committed (kraft-msg): job types and seam in auth, handler and start check in funktor-all, test helpers; design corrected (no auth to cluster dependency, module cycle).
- 2026-12-10: step 2 committed (kraft-msg): master merged; every auth mail queued, sent by the worker; failed record before the provider; cancel window closed and proven; maintainer "Accept, document" on the worker QUESTION recorded.
- 2026-12-10: gate round 1 NOT clean (2 MAJOR); ledger copied; every non-pooled row fixed, 2 rows pooled as QUESTIONs (kraft-msg).
- 2026-12-10: gate round 2 NOT clean (1 MAJOR, test gap); ledger copied; every row fixed except S2-m2 and S2-m3 (pooled); decision 2 corrected; round 3 waits for the maintainer (kraft-msg).
- 2026-12-11: parked-sender flake: cause found and proven (TTL sweep of a token born expired in a time-shifted test helper; no account retired), test helper fixed (kraft-msg).
- 2026-12-11: gate round 3 CLEAN (gate done); MINOR batch committed for the merge (kraft-msg).
- 2026-12-11: master merged into the branch (547e23d02, no conflicts), one hand-wired test app registers the mail queue (aea5ffd37); merged into master (5a1b7e166); full suite 41 modules, 18,560 tests, 0 failures. CHANGELOG written; DOCS follow-up ULTRA-00398. Archived.
- 2026-12-11: DONE.
