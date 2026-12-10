# ULTRA-00128: Sign-up is an unthrottled outbound-mail primitive — needs a suppression point

> **Status (2026-07-27): NOT STARTED.** deferred by the user 2026-07-27, to be handled later
>
> **Part of:** ULTRA-00248 (Auth and sessions epic)

**Found via:** the security review of ULTRA-00126 (account activation) (commit
`31667449`), which is also what introduced the exposure
**Security-critical:** yes → attack scenarios already recorded, see the bottom
**Supersedes:** ULTRA-00124 (messaging followups) §5 — that item asked for the same
mechanism for a different consumer (activation RESEND). This is the same task with a second, already
shipped, consumer.

> **Update (2026-12-10, ULTRA-00051 merged):** sign-up with an existing address now answers 200 like a fresh one; an
> active account's owner gets a throttled notice, a pending one a throttled re-send. Sections 1 and 3 describe the
> state before that.

## The exposure

`POST /login/{realm}/signup` is anonymous and `public()` (`funktor/auth/src/jvmMain/kotlin/api/AuthApi.kt`).
As of account activation it **sends an email to a caller-chosen address** from the app's verified
sending identity (`provider/EmailAndPasswordAuth.kt`, `sendAccountActivationEmail`).

Before that commit, sign-up mailed nothing. The tripwire that asserted exactly this — `emails.capturedTo(email)
shouldBe emptyList()` in `PasswordResetEmailE2eSpec` — was written to go red when activation landed,
and did.

**There is no rate limiting anywhere in the repo.** `grep -riE "ratelimit|rate-limit|throttl"` over
all `*.kt` returns one unrelated hit (a kraft signature-pad option). `letTheBotsWait()`
(`api/AuthApi.kt`) is a 250–500 ms `delay` per request — it bounds neither request rate nor
concurrency, and on a coroutine it costs the server nothing to hold.

### Why it amplifies

A given address STRING can only be signed up once — before ULTRA-00051 the second attempt hit `"User already exists"`
(`provider/EmailAndPasswordAuth.kt`) and mailed nothing; since then it mails on the throttled schedule. So the multiplier is **aliasing**:
`EmailAddress.of` (`ultra/security/src/commonMain/kotlin/user/EmailAddress.kt`) trims, lowercases and
rejects non-ASCII, but folds neither subaddress tags nor dots. Therefore
`victim+1@gmail.com` … `victim+N@gmail.com` (and `v.i.ctim@gmail.com`) are N distinct accounts, N
`PendingActivation` markers, N `system_sent_messages` rows and **N mails into one inbox**.

### Impact

- Mail-bomb any address on the internet from a customer's verified SES/SendGrid identity.
- Complaint-rate and domain-reputation damage, up to sending suspension — which takes down password
  reset and every other transactional mail with it.
- Unbounded row growth. `AuthRecord.PendingActivation` has `expiresAt = null` **by design** (that is
  what stops it failing open — see the record's KDoc), so the TTL indexes in
  `db/karango/KarangoAuthRecordsRepo.kt` and `db/monko/MonkoAuthRecordsRepo.kt` never cull it.
- Compounds with sign-up's enumeration asymmetry (below): the attacker can learn which addresses will
  generate mail before spending the attempt.

### Where the original scope-cut argument went wrong

ULTRA-00126 (account activation) argued that the missing `OnBeforeSend` hook blocks
activation RESEND, not activation, so resend could be cut and the hook deferred. That is true as far
as it goes, and it missed that **sign-up is the same primitive as resend** — an anonymous request that
causes a send to a caller-chosen address. Resend was cut; sign-up shipped.

## Options

Recorded with the trade-offs as assessed during the gate. Not decided.

### A. A suppression point in the send chain — `OnBeforeSend` (the principled fix)

`EmailHooks` has only `OnAfterSend`, so there is no point at which a send can be REFUSED. Add
`OnBeforeSend` returning a decision, and wire a per-address / per-IP cooldown through it.

- Serves every current and future consumer at once: sign-up, activation resend, password reset,
  suppression lists, send-idempotency.
- Needs a counter store. In-process is enough for a single JVM but wrong for a cluster; note that
  `CapturedEmails` is a global singleton precisely because it takes no constructor dependencies
  (`funktor/messaging/src/jvmMain/kotlin/senders/CapturedEmails.kt`) — the same trick applies, with
  the same caveat that per-JVM state is not a cluster-wide limit.
- Composition site is settled: `funktor/messaging/src/jvmMain/kotlin/index_jvm.kt`, the `Mailing`
  factory. Hooks must stay OUTSIDE the dev-config overrides so the throttle judges the ORIGINAL
  recipient, not a dev-redirected one.

### B. A per-flow cooldown in the provider

"Only send if the newest `EmailVerificationToken` for this user is older than N."

- Directly testable, no messaging change.
- **Does not fix this case**: each aliased sign-up creates a NEW user, so a per-user cooldown never
  triggers. It IS the right shape for resend, where the user already exists.

### C. Fold subaddresses in `EmailAddress`

Canonicalize `+tag` (and gmail dots) so the 2nd..Nth aliased sign-up lands on the same account and
its throttle (since ULTRA-00051 a repeat no longer answers "user already exists").

- Attacks the amplification rather than the rate, and is cheap.
- Changes ACCOUNT IDENTITY semantics globally — some users legitimately use `+tags` as separate
  accounts, and dot-folding is provider-specific (gmail yes, most others no). Belongs with the
  existing email-canonicalization work, not here.
- Leaves the one-mail-per-address vector untouched (see red-team §2, pre-registration phishing).

### D. Product-level gate

Captcha / proof-of-work on sign-up, or not granting `Capability.SignUp` on public realms.

## Also worth folding in

- **Sign-up's enumeration asymmetry.** A fresh address returns `200 {success=true,
  requiresActivation=true}`; an existing one returned `400` + `withInfo("User already exists")` (done in ULTRA-00051). Both
  status and body differ. Sign-in, recover-account and activate are all correctly uniform — sign-up is
  the odd one out. Pre-existing. The fix that also helps here: answer with the SAME shape for an
  existing address and mail THAT address a "someone tried to sign up with your address" notice instead
  of an activation link.
- **The activation mail's copy** has no "if you did not sign up, ignore this" (red-team §2). A text
  change, and it belongs with whatever touches this flow next.

- **A timing tell on signing up again (ULTRA-00231 gate, round 1, security).** Signing up again with a pending address
  answers with the same status and body as a fresh sign-up (ULTRA-00231 decision 2), but the silent path inside the
  delay does one or two reads while the fresh and the re-send paths render and send the mail inline
  (`SimpleMailing` → SES/SendGrid over HTTP). `letTheBotsWait()`'s 250–500 ms jitter does not reliably hide a
  100–300 ms gap, so repeated probes can tell a pending address inside its delay, and when a mail went out. The fix
  that also serves this ticket: send the mail off the request path on every branch.

## Red-team scenarios

ULTRA-00127 (redteam account activation) §1 (the amplifier), §3 (enumeration), §4
(pre-registration DoS). COLLECTED — do not execute during feature work.

## Triage and plan summary for the maintainer (2026-12-10, routes track)

### Against master (a17b0c955)

| Premise | State | Evidence |
|---|---|---|
| Sign-up mails a caller-chosen address | OPEN | the first sign-up of every NEW address mails at once; per-account throttles do not see a new alias |
| Re-sign-up of a known address mails without limit | DONE (ULTRA-00051) | pending: `RealmTokenConfig.activationResendDelays` (`RealmTokenConfig.kt:46`); active: `AuthRecord.SignUpAttemptNotice` (`AuthRecord.kt:134`) on the same growing delays |
| No rate limiting anywhere | OPEN | `grep -riE "ratelimit|rate-limit|throttl"` over `funktor`/`ultra` main code: no hit |
| `EmailHooks` cannot refuse a send | OPEN | only `OnAfterSend` (`funktor/messaging/src/jvmMain/kotlin/EmailHooks.kt:16`) |
| Aliasing (`+tags`, gmail dots) multiplies | OPEN | `EmailAddress.of` trims and lowercases only (`EmailAddress.kt:125`) |
| Unbounded row growth of pending accounts | DONE | pending accounts retire after `pendingAccountLifetime` (`RealmTokenConfig.kt:36`, `AuthSystem.kt:145`, `PendingAccountsExpiryWorker`) |
| Sign-up enumeration asymmetry | DONE (ULTRA-00051) | an existing address answers like a fresh one |
| Activation mail has no "did not sign up" | DONE | cancel link, `AccountActivationEmailTemplate.kt:75` |
| Timing tell of mail vs no mail | moved | ULTRA-00391 (ULTRA-00389 merged into it) |
| Path `api/AuthApi.kt` | STALE | the routes live in `api/AuthLoginApi.kt` |

What ULTRA-00391 (queue every auth mail) changes here: once mails leave the request path, the answer no longer depends
on whether a mail goes out, so a throttle can refuse silently without opening a timing channel; and the queue's
consumer is a natural place to ask a suppression point before sending. It does not limit how many mails go out:
an attacker still gets one mail per new alias, only later.

### Decisions, the expensive-to-reverse first

**D1. The throttle key (expensive: it decides who shares a budget, and is persisted).**
Example: `victim+1@gmail.com` ... `victim+500@gmail.com` sign up in one minute.
- A: the address string as stored. Each alias has its own budget: 500 mails.
- B: a canonical MAILBOX key for counting only: drop `+tag`, and for gmail/googlemail drop dots. Account identity is
  unchanged (option C of this ticket is not taken); only the counter is shared, so the inbox gets the budget once.
- C: change account identity (fold subaddresses in `EmailAddress`). Rejected in this ticket already.
- Recommendation: B. It stops the amplifier without touching identity.

**D2. Where the decision runs (expensive: public API of messaging).**
- A: `EmailHooks.OnBeforeSend` in funktor-messaging returning send / suppress, asked for every mail on the ORIGINAL
  recipient, outside the dev overrides (as the ticket says), and so by ULTRA-00391's queue consumer too.
- B: inside funktor-auth only, per flow.
- Recommendation: A. One point for sign-up, re-send, recovery and every future mail; B misses new consumers.

**D3. The counter store (expensive: data on disk, cluster behaviour).**
- A: in-process (per JVM). Wrong in a cluster: N servers, N budgets.
- B: a database collection with a TTL (cluster-wide, survives restarts). On Mongo this relies on the TTL shadow that
  ULTRA-00371 built (Monko `fromEpochSeconds`).
- Recommendation: B.

**D4. What a refused mail does (cheap).** Nothing visible: the request answers as if it was sent (no enumeration),
the refusal is logged and counted. Recommendation: that.

**D5. Limits (cheap, configuration).** Per mailbox key: N per window (e.g. 3 per hour, 10 per day); plus a per-realm
ceiling on sign-up mails per hour as a circuit breaker. Per IP is left out: behind proxies it is unreliable and
easily rotated. Recommendation: per mailbox plus the realm ceiling, both configurable.

**D6. Order with ULTRA-00391.** Recommendation: ULTRA-00391 first (the queue), then this ticket's suppression point
asked by the queue consumer; built in the other order, the refusal would run inline and its timing would leak.

What breaks: nothing for apps that send few mails; an app relying on many mails to one mailbox (tests, imports) needs
the limits configured. A product gate (captcha, option D) stays the app's choice.

## History

- 2026-10-21: numbered ULTRA-00128 (was `docs/tasks/20260727-signup-mail-throttle.md`).
- 2026-11-04: the re-sign-up timing tell added from the ULTRA-00231 gate.
- 2026-12-10: triage against master and plan summary (D1 mailbox key for counting, D2 `OnBeforeSend`, D3 database
  counter, D4 silent refusal, D5 limits, D6 after ULTRA-00391); premises from ULTRA-00051 partly DONE.
