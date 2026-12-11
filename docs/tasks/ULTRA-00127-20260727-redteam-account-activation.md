# ULTRA-00127: Red-team scenarios: account activation

> **Status (2026-07-27): NOT STARTED.** COLLECTED 2026-07-27 — **do NOT execute during feature work.** These are for a dedicated
> penetration-test session.
>
> **Part of:** ULTRA-00259 (Red-team sessions epic)

**Feature:** ULTRA-00126 (account activation) (commit `31667449`)
**Related:** ULTRA-00117 (redteam value class emailaddress) §1–2 (SSO auto-link),
ULTRA-00125 (redteam messaging)

Ordered by expected severity. Each was raised or confirmed during the review gate and verified to be
reachable in the code; none has been attempted.

> **Update (2026-12-10, ULTRA-00051 merged):** sign-up with an existing address now answers 200 like a fresh one; an
> active account's owner gets a throttled notice, a pending one a throttled re-send. Sections 1 and 3 describe the
> state before that.

## 1. Sign-up as an outbound-mail amplifier

`POST /login/{realm}/signup` is `public()`, and as of this feature it SENDS AN EMAIL to an
attacker-chosen address. There is no rate limiting anywhere in the repo (grep for
`ratelimit|throttl` returns only an unrelated kraft signature-pad option); `letTheBotsWait()` is a
250–500 ms per-request `delay` that bounds neither rate nor concurrency.

A given address string mailed once per sign-up before ULTRA-00051 ("User already exists" → no mail); since then a
repeat mails on the throttled schedule. So the
amplification comes from ALIASING: `EmailAddress.of` trims and lowercases but folds neither
subaddress tags nor dots, so `victim+1@gmail.com` … `victim+N@gmail.com` are N distinct accounts
delivering to one inbox.

- **Attempt:** drive N sign-ups with subaddress variants of one victim address; measure delivered
  mail, `system_sent_messages` rows, and provider complaint rate.
- **Attempt:** the same with random addresses — measure user-row and `PendingActivation` growth. The
  marker has `expiresAt = null` BY DESIGN, so the TTL indexes
  (`db/karango/KarangoAuthRecordsRepo.kt`, `db/monko/MonkoAuthRecordsRepo.kt`) never cull it.
- **Impact if it works:** mail-bomb from the customer's verified sending identity; SES/SendGrid
  reputation damage up to sending suspension; unbounded DB growth.

## 2. Pre-registration phishing — the victim's click completes the setup

The activation mail (`AuthRealm.DefaultMessaging.sendAccountActivationEmail`) is a pure
call-to-action: "Welcome! Click the link below to activate your account." There is no "if you did not
sign up, ignore this", no requesting IP, no time.

- **Attempt:** register `victim@corp.com` with a password the attacker chooses; observe whether the
  victim, receiving an unsolicited but entirely affirmative mail from a real vendor domain, activates
  it. Then sign in with the attacker's password.
- **Chain:** combine with the SSO auto-link gap (ULTRA-00118 (sso email verification))
  so the victim's later SSO sign-in lands on the same row and the attacker retains co-access.
- **Note:** the diff still strictly IMPROVES on the previous behaviour, which handed the attacker a
  session with no victim interaction at all. This is residual risk, and it is a copy change to close.

## 3. Sign-up as an account-enumeration oracle

Before ULTRA-00051: a fresh address returned `200 {success=true, requiresActivation=true}`; an existing one `400`
with `withInfo("User already exists")`. Fixed by ULTRA-00051 (same 200 for every address) (`provider/EmailAndPasswordAuth.kt`, `api/AuthApi.kt`). Both
status and body differ. Sign-in, recover-account and activate are all correctly uniform — sign-up is
the odd one out. **Pre-existing**, but it compounds §1: enumeration tells the attacker which
addresses will generate mail.

- **Attempt:** enumerate a customer list by probing sign-up.

## 4. Denial of service by pre-registration

Registering a victim's address before they do leaves them with an account they cannot use until they
prove the mailbox.

UPDATED 2026-10-19: resend is reachable only for someone who knows the password, so a pre-registered victim cannot
use it. Their routes in: "forgot password" (activates, and supersedes the attacker's password), SSO with a verified
address (activates and deletes the attacker's password), or the mail's "Didn't sign up? Cancel" link (retires the
account and frees the address). Untouched, the account expires after 7 days and the address is free again.

- **Attempt:** pre-register a target address, then walk the victim's real options end to end and
  measure whether any of them is discoverable without already knowing what happened.

## 5. Token replay across realm / provider / account

Verified scoped in code, so these are confirmation attempts rather than suspicions:
`findByToken` filters by realm AND record type AND expiry, and `removePendingActivations` uses the
owner from the TOKEN RECORD rather than from the request.

- **Attempt:** redeem a realm-A verification token against realm B; redeem it with
  `provider = "google-sso"`; redeem another user's token and check whose marker is dropped.
- **Attempt:** replay a consumed token, and replay one whose 24 h lifetime has passed.
- **Note:** `EmailVerificationToken` carries NO provider field. Only `EmailAndPasswordAuth` issues
  them today, so nothing is exploitable — but a second sign-up-capable provider minting the same
  record type would make cross-provider redemption live.

## 6. Bypassing the gate through another session-minting path

The check lives in `EmailAndPasswordAuth.signIn`, not in `AuthRealm.issueSignIn`. Every other route
into `issueSignIn` ignores the marker.

- **Attempt:** with a pending marker on an account, obtain a session via Google SSO, GitHub SSO,
  `selectOrg`, or `refreshToken`.
- **Expected (2026-10-19):** SSO on a pending account succeeds ONLY with a provider-verified address, and then
  activates it after deleting the sign-up password (`AuthRealm.resolveSsoAccount`); unverified is refused.
  `selectOrg` and `refreshToken` are downstream of a completed provider sign-in. Confirm all three.
- **The real target:** any provider an app adds to the same realm inherits no marker check. Try a
  hand-rolled magic-link or API-key provider.

## 7. Weak password through the recovery path

`recoverAccountSetPasswordWithToken` never enforced `realm.passwordPolicy` (`setPassword` does).
Pre-existing — but this feature makes that method the designated, and currently ONLY, recovery route
for a lapsed activation, so it is now the path locked-out users are guaranteed to take.

- **Attempt:** complete a reset with a one-character password.

## 8. Resend: the growing delay is a check-then-act

RETIRED IN PART 2026-11-04 (ULTRA-00231): the resend endpoint and its token are gone. The check-then-act lives on in
signing up again (see "Added by email-first sign-up" below); the token attempts no longer apply.

REWRITTEN 2026-10-19 (ULTRA-00222 (activation hardening)). The July premise — "K concurrent requests must
share ONE token" — was false: every refused sign-in minted a fresh token and none was revoked. Now minting revokes the
owner's earlier tokens, a token is consumed only by the request whose delete removed it (`count == 1`), and the delay
lives on the `PendingActivation` marker: read, compare, write, send. The write (`replaceIfUnclaimed`) is conditional on
`claimedBy` only — it loses to a retire or an SSO claim, never to another resend.

- **Attempt:** fire K concurrent sign-ins for one pending account, then K concurrent resends with whatever tokens
  survived each other's revocation. Count the mails, and whether the marker's `resends` advanced once or K times.
- **Attempt:** K concurrent resends sharing ONE token — expected: exactly one passes the delete count.
- **Bounding it:** the schedule grows per account and the account expires after 7 days, so a won race adds mail inside
  one window; it does not reset the schedule. Fix if it reproduces: a compare-and-set save of the marker
  (ULTRA-00130 (activation resend cooldown atomicity), option A).

## 9. Resend authorization

RETIRED 2026-11-04 (ULTRA-00231): `ActivationResendToken` and the resend endpoint no longer exist.

The property to attack: `resendActivation` must be unreachable without a live
`AuthRecord.ActivationResendToken`, which is minted ONLY in `AuthRealm.signIn` after a correct
password for a pending account.

- **Attempt:** call resend with a forged/guessed token, with another realm's token, with an
  already-consumed token, and with an expired one.
- **Attempt:** obtain a resend token for account A and use it to trigger mail for account B (the owner
  comes from the token record, not the request — confirm).
- **Attempt:** harvest a resend token from a browser (it is held in memory on `AuthState`, not in
  localStorage or the URL — confirm it does not leak into history or `Referer`).

## Added by the activation-resend gate, round 2 (2026-10-19)

RETIRED 2026-11-04 (ULTRA-00231), as far as they need the resend token or an attacker's sign-up password: scanner
detonation followed by "sign in with the attacker's password", the sustained resend stream from an attacker-owned
account, resend-token row growth, type confusion with a resend token, a custom provider throwing
`AccountNotActivated`, the K-parallel resend burst. The pre-registration takeover itself is closed by email first:
a pending account holds no password. Accounts signed up BEFORE the upgrade still hold one; see below.

Collected, not executed. §2's "a copy change to close" is wrong once activation is zero-click.

- **Scanner detonation** — pre-register an address on a Defender / Mimecast / Proofpoint tenant; does the sandbox fire the
  activation? Then sign in with the attacker's password; retry via resend.
- **Sustained resend stream** — from an attacker-owned pending account, loop sign-in + resend at the cooldown cadence;
  mails per day to a non-aliasable address, and does anything ever stop it?
- **Persistence after the victim's reset** — take a session after a zero-click activation; let the victim reset the
  password; does `refresh-token` keep renewing the attacker's JWT?
- **Resend-token row growth** — N refused sign-ins give N rows; Mongo TTL culling; `findByToken` latency under growth.
- **Type confusion** — a resend token at `/activate`, a verification token at `/activate/resend`; a resend token redeemed
  through a second `EmailAndPasswordAuth` with other `FrontendUrls`.
- **Custom providers** — a provider that throws `AccountNotActivated(userId)` before its own credential check makes the
  realm mint a resend token for an arbitrary user (`AuthRealm.kt:269-287` trusts `e.userId`).
- **Concurrent burst** — K parallel sign-ins mint K resend tokens; K parallel resends race the non-atomic cooldown.

## Added by the activation hardening (2026-10-19)

Collected, not executed. The design: ULTRA-00222 (activation hardening).

- **Scanner detonation, again** — the page now needs a click. Does a sandbox that runs JS and clicks the first primary
  button (some do) activate a pre-registered account? Does any gateway follow the CANCEL link and click it, retiring
  legitimate sign-ups at scale?
- **Retired-key collisions** — sign up the exact retired key (`retired-<sha256(addr)>@<tag>#retired.invalid`, revised
  2026-10-19: the address is hashed, not kept), its upper-case form, with surrounding whitespace, with a Unicode
  look-alike of `#`; every path must refuse. Then try to make a retirement collide on the unique index (two accounts
  whose `_id`s hash to the same 16 bytes is out of reach; look for a realm whose `retire()` renames from something
  other than the account).
- **Reversing the address hash** — the hash is unkeyed by decision: measure how fast a dictionary of a customer's known
  addresses maps retired rows back to addresses, and whether any other field on a retired row (name, profile, audit
  data) still carries the address.
- **Reviving a retired account** — password reset to the retired string, SSO whose provider reports it, an admin or
  app path that loads users by email; any session for a retired row is a finding.
- **Cancel as a weapon** — the cancel token IS the activation token. Can anyone but the mailbox holder obtain it
  (Referer, browser history of the `/cancel-signup/{token}` route, stored mail anonymization)? Can a cancel retire an
  ACTIVE account through a race with activation or reset?
- **SSO verified-claim spoofing** — Google: a Workspace on an attacker domain asserting `email_verified` for a victim
  address on that domain; GitHub: an unverified secondary set as primary, a token without the `user:email` scope, an
  `/user/emails` error path. Each must leave the pending account untouched.
- **Sweep head-of-line blocking** — the sweep takes the 100 OLDEST expired markers per realm; seed 100 accounts whose
  `retire()` keeps failing and check whether younger expired accounts are ever retired.
- **Expiry boundary** — activate, cancel and resend at `pendingAccountLifetime ± 1 s`, with the app clock and the DB
  clock skewed; the link's capped `expiresAt` and the marker's `createdAt` come from the same Kronos only if the repo
  hook and the provider share it.
- **Retire vs activate race** — click Activate while the sweep (or a cancel) retires the same account; possible outcomes
  include an account reported activated that is in fact retired.


## Added by the activation-hardening gate, round 1 (2026-10-19)

Collected, not executed.

- **Re-registration of an expired victim sign-up** — the victim signs up and lets it lapse; the attacker polls sign-up
  for that address, re-registers it the moment it expires, and the victim — who is EXPECTING an activation mail —
  clicks Activate on the attacker's account. Measure the window and whether the mail gives the victim any cue.
- **Cancel → immediate re-registration loops** — the victim cancels, the attacker re-registers within seconds,
  repeatedly. Does anything slow the loop down, and does the victim's mailbox become a mail stream?
- **Resend racing a cancel** — a resend that loaded the user just before a cancel retired it: does it issue a live link
  for a retired row, with a stale `Stored` user whose address is still the original (so the retired-recipient guard
  does not fire)? It also finds no `SignUpCancelToken` (the retire deleted them) and MINTS a new one on the retired
  account (`EmailAndPasswordAuth.resendActivation`): check what that orphan token can still reach.
- **SSO racing the sweep or a cancel** — an SSO sign-in that resolved the user before a retire renamed it: is a session
  issued for the retired row, and does `refreshToken` keep renewing it?

## History

- 2026-10-21: numbered ULTRA-00127 (was `docs/tasks/20260727-redteam-account-activation.md`).

## Added by email-first sign-up (ULTRA-00231 gate, round 1, 2026-11-04)

Collected, not executed. The design: ULTRA-00231 (email first signup).

- **The activation link is a session credential now.** Within `emailVerificationTokenLifetime` (24 h by default) it
  chooses the password and signs in. Leak it — `Referer` from the activation page, a mail scanner that renders and
  submits forms, forwarding, a shared mailbox, browser history of `/activate/{token}` — and take the pending account.
  Does the session survive the owner's later reset (ULTRA-00136)?
- **Anonymous link rotation.** Sign the victim's address up again once the delay is up, while the victim is typing a
  password on the activation page: their submit meets a dead link. Measure how often an attacker can do it per day
  (the growing delays) and whether the victim ever gets a working link in time.
- **Timing oracle on signing up again** (ULTRA-00128): pending-inside-the-delay against new, and the schedule.
- **Activation racing a reset, SSO, a cancel, the sweep** — two links of one mailbox submitted at once; an SSO sign-in
  between activation's password write and its marker removal; a cancel landing in the same window. Any session for a
  retired row, any active account without a password, any password the owner did not choose is a finding.
- **Pre-upgrade pending accounts.** Accounts signed up under 0.114–0.117 hold their sign-up password. Sign in with it
  (refused?), activate through the link, reset, SSO: after each, is the old password row gone and dead?
- **A signup-only provider** (`capabilities = setOf(SignUp)`): does the activation POST hand out a session anyway?
- **The display name.** Pre-register a victim's address with a display name that phishes ("Call support at …");
  the victim's own sign-up re-sends the link and they activate an account carrying it. Where does that name show
  (mails, admin screens)? Parked for the maintainer in ULTRA-00231.


## Added by activation round 2 (ULTRA-00289, 2026-11-05)

- **The display-name scenario above is closed by design:** sign-up takes no name, the activation page sets it.
  Probe that it stays closed: sign up with a `displayName` (an old client) and check that it is ignored. Activate
  through a reset or SSO and check that the account carries only the default derived from the address.
- **The name field as a carrier.** `AuthDisplayName` (rewritten 2026-11-06, code points) refuses control,
  invisible and undisplayable characters, a leading mark and more than 30 marks in a row. What it still lets
  through, by design: one of FE00–FE0F after each base (4 hidden bits per letter), an ideographic selector after
  each CJK ideograph that has no such sequence, supplementary code points outside its listed ranges (common code has
  no categories there), characters newer than the JDK's or Kotlin/JS's Unicode tables. Measure each as a channel.
  Also homoglyphs and mixed scripts ("Аdmin" with a Cyrillic А), a name that looks like a URL or an instruction. Where the name shows (mails to others, admin screens, invitations): does any of it render as more
  than text?
- **Overlapping links.** For 30 minutes after a re-send the older links still work. An attacker who can trigger
  re-sends (anyone, after the delay) and read one old mail copy (a forwarded or scanned mailbox): how many live
  links can exist at once, and for how long? Two interleaved re-sends (ULTRA-00130's race) cap each other's link
  to 30 minutes: does a user ever end up with no live link?
- **The refusal reasons.** `WeakPassword` and `InvalidDisplayName` are answered before the token is looked at. Send
  a weak password with a used, an unknown and a live token: are the answers (body, status, timing) identical?

## Added by hashed one-shot tokens (ULTRA-00291, 2026-11-06)

- **A read of the auth records yields a live link?** With a copy of the auth-record collection (backup, read-only
  leak, admin tool): find any field that still works as an activation, cancel, reset or org-selection token. Only
  `tokenHash` (SHA-256, base64url) should be there; Session rows still hold the raw id (ULTRA-00136).
- **Cancel-link flooding.** Every re-send mints a cancel link; the cap (`maxSignUpCancelTokens`, 12) drops the
  oldest. Can an attacker who signs the address up again push the victim's only mail's link out of the cap faster
  than the growing delays allow? Can concurrent re-sends leave more than the cap, or none?

## Added by the re-send race fix (ULTRA-00130, 2026-11-06)

- **A burst at the slot.** When a re-send is due, fire 50-500 parallel sign-ups of the pending address, from many
  connections, against both backends: count the mails (one expected) and look for any 500. Repeat at every slot of the
  schedule; also mix in a cancel, a reset and an activation in the same instant: each must decide as if run alone.

## Added by the password length cap (ULTRA-00296, 2026-11-06)

- **Megabyte passwords.** Send passwords of 257 characters up to the largest body the server takes, to sign-in,
  activation, reset and password change: each must be refused without hashing (time it against a 10-character one),
  and sign-in must answer the same for a known and an unknown address.


## Added by queued auth mails (ULTRA-00391 gate, round 1, 2026-12-10)

- **FIFO timing through the shared queue.** Queue K jobs for a victim address V (resets, sign-ups), then one request
  for address A, and time when A's mail arrives: the delay tells how much of the queue was V's. One waiting job per
  mail and recipient collapses K requests for V into one; measure what is left, with distinct addresses for V.
- **Dedupe collisions.** Craft addresses whose job data share a 32-bit hash (e.g. "an" and "c0" in the local part)
  and check that a request for one never suppresses the other's mail.
- **Queue flood.** Reset requests for many distinct parseable addresses each store a job (7 days in the archive):
  measure queue growth and the delay it adds to real mails (rate bound pooled for the maintainer).
- **Other reset links outlive a reset (ULTRA-00391 gate, round 3, pre-existing).** Ask for two resets, complete one:
  the other link still sets a password. Likewise after a password change. Expected: a completed reset and a password
  change remove every recovery token of the owner.
