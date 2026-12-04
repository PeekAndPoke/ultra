# ULTRA-00378: Password writes race a reset: setPassword writes after checking without re-checking

> **Status (2026-12-04): DONE.**
>
> **Part of:** ULTRA-00248 (Epic: Auth and sessions)

**Security-critical:** yes -> red-team scenario (to be filed with the ULTRA-00136 red-team ticket).

## Why this exists

Found by the ULTRA-00136 security review (round 2, 2026-12-02), pre-existing on master. The authenticated password
change (`funktor/auth/src/jvmMain/kotlin/provider/EmailAndPasswordAuth.kt` setPassword, ~:692-701) validates the
current password (reads the newest record, hashes), then hashes the new one and writes a new record, with nothing
re-checked in between (about two hash times). Sign-in validates only the newest record. A password reset (~:827-851)
writes its record the same way.

Scenario: an attacker who knows the old password and holds a live session loops `setPassword`. The victim's reset
writes its password, stamps the session cut-off and revokes. The attacker's in-flight request then writes ITS record
(now the newest) and ends sessions keeping its own (already deleted) one, which stamps a new cut-off and ends the
victim's fresh post-reset sessions. The attacker signs in with their password: the reset recovered nothing.

The maintainer (2026-12-02): "Separate ticket (Recommended)".

## Decide before implementing

- Conditional write ("only if the newest password record is still the one that was checked": compare-and-swap on a
  per-user password version or the record's key / revision) versus per-user serialisation of password writes (a lock).
  Prefer the conditional write if both backends support it cleanly (ULTRA-00300 / ULTRA-00111 rules apply).

## Decided (maintainer, 2026-12-02)

The maintainer asked whether locks or a lock-free design fits the auth timing races better ("I tend to lock-free").
Decided: "Counter in ULTRA-00378 (Recommended)": lock-free, ordered by the database, not by wall clocks:
- a per-user auth generation counter in the database, incremented atomically (Karango AQL UPDATE, Monko `$inc`) by
  password change, reset and retirement;
- a session row stores the generation read BEFORE the credential check; a session whose generation is below the
  current one is Ended (this replaces ULTRA-00136's wall-clock `SessionCutoff` and removes its clock-sync caveat);
- a password write is a conditional write on the generation it read (compare-and-swap); the loser of a race gets a
  clean error;
- no locks on the sign-in / refresh path; a lock stays acceptable only for multi-document invariants a single
  conditional write cannot express (e.g. the B2B last-owner check's per-org lock).
ULTRA-00136 lands first with the timestamp cut-off; this ticket replaces it.

## Re-confirmed (maintainer, 2026-12-04): "Build as described (Recommended)"

- Stored shape: a new auth record type holds the per-user generation; the session row gets a `generation` field.
  Sessions stored before count as generation 0 (valid until the next password change, then ended).
- `SessionCutoff` stays readable but unused for one release (its stored `session-cutoff` records still decode and
  expire by TTL); it is removed in a later release.
- A losing `setPassword` answers a clean "the password was changed meanwhile, try again" error. A losing reset
  re-reads the generation and writes again (bounded retries): the reset always wins.
- The session that changed the password is re-stamped with the new generation (as `keep` today).
- Strict gate (levels 2, 3, 3). The attack scenario goes into ULTRA-00380.

## The work

- setPassword and reset (and any other password-writing path) write only when the record they checked is still the
  newest; a lost race answers a clear error (the caller retries with the current password, or the reset token is
  re-issued: decide); the session cut-off / revocation follow the winning write only.

## Acceptance

- [x] An e2e on both backends that races a reset against a setPassword (deterministic: a gate between check and write)
      and shows the reset wins (the attacker's password is not usable, the victim's sessions survive). RED first.
- [x] Mutation-checked.

## Implementation notes (2026-12-04, decided before the code)

Stored shape:
- `AuthRecord.AuthGeneration` (`_type` `auth-generation`), one per realm and user, under the fixed `_key`
  `AuthGeneration.keyOf(realm, owner)` = `gen-` + base64url(SHA-256(realm NUL ownerId)) (valid as an Arango key and a
  Mongo `_id`). Fields: `generation: Long`, `password: String?` (the `_key` of the CURRENT password record),
  `keep: TokenHash?` (the session kept across the step to `generation`). Never expires (`expiresAt` null); a missing
  record is generation 0. `removeAllOfOwner` (retirement) leaves it in place on both backends, so a generation never
  goes back.
- `AuthRecord.Session.generation: Long = 0`: the generation read BEFORE the credential check. A row stored before has
  no field and decodes as 0.
- `AuthRecord.OrgSelectionToken.generation: Long? = null` replaces `credentialCheckedAt` (removed: Slumber ignores the
  field on a token written before; such a token counts as generation 0).
- `AuthRecord.SessionCutoff` stays decodable (and expires by TTL), KDoc deprecated; nothing writes or reads it.

Why the record also points at the password (an addition to the plan's record, not a change of it): with a separate
counter and password record, a CAS followed by the password insert leaves a window in which the OLD password still
validates while the generation has already moved. In it a second writer can check the old password, win the next CAS
and end up newest. Making the password current by the same atomic write as the generation step closes it: the record
is inserted first, inert, and the CAS sets `generation + 1` AND `password = <its key>` in one statement. Sign-in and
setPassword validate the record the pointer names; only a user without a generation record (written before) falls back
to the newest record, as today. A pointer to a removed record (SSO activation, a reset that lost the marker) means no
password.

Adoption (added during the work, found by the reverse-order e2e): for a user stored before generations (no record),
"the newest record counts" would make an inert record of a switch in flight current at once (a racing change then
failed its own old-password check against the reset's record). So before writing the inert record, `switchPassword`
adopts: a user without a generation record gets one at generation 0 naming the newest password
(`Adapter.adoptGeneration`, an insert that loses quietly on a taken key). From then on the pointer decides. A user
without any password (pending, SSO only) adopts nothing; there an in-flight reset's record is visible as newest
before its step, which only gives the resetting user their own new password early.

CAS per backend (`AuthRecordStorage.Adapter.advanceGeneration(realm, owner, expected, password, keep): Boolean`):
- `expected == 0`: insert under the fixed key with generation 1; a taken key (Arango 1210, Mongo 11000; an Arango
  insert race may also abort with 1200, re-run) falls through to the conditional update below, which steps a record
  adopted at 0 and loses against one already at 1.
- Karango: `FOR r IN coll FILTER r._key == @key && r._type == "auth-generation" && r.generation == @expected UPDATE r
  WITH { generation: r.generation + 1, password: @password, keep: @keep } IN coll COLLECT WITH COUNT INTO n RETURN n`,
  re-run on a write-write conflict (1200) like the other conditional writes; won when n == 1.
- Monko: `updateOne({ _id: key, _type: "auth-generation", generation: expected }, { $inc: { generation: 1 },
  $set: { password, keep } })` through `driver.sanitisingErrors`; won when matchedCount == 1.

Flows:
- setPassword: read the generation g, check the current password, hash, insert the new record (inert), CAS g -> g+1
  with the pointer and `keep` = the caller's session. Lost: the record is removed, `AuthError.passwordChangedMeanwhile()`
  ("Password changed meanwhile, try again"), answered like every set-password AuthError (400, the text in the
  envelope's info). Won: the caller's row is re-stamped to g+1, then the user's sessions BELOW g+1 but the kept one are
  revoked (so a late winner never ends sessions of a newer generation).
- Reset: insert the record; a pending account claims the marker first (lost: the record goes, nothing switched); then
  re-read and CAS in a loop (8 attempts): a reset always wins. Then every session below the new generation ends.
- Retirement: records removed (the generation record stays), the generation bumped by the same loop (no password),
  every session below it revoked.
- Session check (per request, cached): Ended when `row.generation < generation`, except the row named `keep` while it
  is exactly one generation behind (the moment between the CAS and the re-stamp). Created rows: generation re-read
  fresh after the row exists; behind: the row goes, `session_ended`. Refresh: fresh read, same rule.
- Sign-in learns the generation before the check through `AuthProvider.signInChecked` (new, default: `signIn`, then
  the generation read after it, right for a credential a password write does not replace, SSO);
  `EmailAndPasswordAuth` overrides it and reads after loading the user, before validating the password. Sign-up and
  activation read after the provider (a new or pending account: no password change can race it that matters).
- Cache: the user's generation record is cached per instance like the row, `sessionCacheTtl`, forgotten on this
  instance by every generation step and revoke, with the same in-flight epoch guard; another instance sees a step
  within `sessionCacheTtl` of it, the ULTRA-00136 window. A row ahead of a cached generation counts as live.
- No locks on sign-in / refresh: reads only, one conditional write per password step.

## Where it lives (commit 9c614b8c)

- `funktor/auth/src/jvmMain/kotlin/domain/AuthRecord.kt:257` `Session.generation`; `:280` `AuthGeneration`, `:299`
  `keyOf`, `:318` `ends` (the compare and the one-step keep window); `SessionCutoff` deprecated below it.
- `funktor/auth/src/jvmMain/kotlin/AuthRecordStorage.kt`: `Adapter.adoptGeneration` / `advanceGeneration` /
  `removeSessionsBelow`; storage `generationOf`, `adoptGeneration`, `advanceGeneration`, `findCurrentPassword`.
- `funktor/auth/src/jvmMain/kotlin/db/karango/KarangoAuthRecordsRepo.kt:327` adopt / insert (1210, 1200 re-run),
  `:341` `advanceGeneration` (`:364` the `generation == @expected` condition), `:392` `FILTER r.generation < @below`.
- `funktor/auth/src/jvmMain/kotlin/db/monko/MonkoAuthRecordsRepo.kt:324` adopt / insert (11000), `:335`
  `advanceGeneration` (`:360` `$inc`), `:379` (`$not $gte`).
- `funktor/auth/src/jvmMain/kotlin/AuthRealm.kt:65` `GENERATION_ATTEMPTS`, `:342` `authGenerationOf`, `:351`
  `advanceAuthGeneration`, `:367` `bumpAuthGeneration`, `:382` `endSessionsOf` (re-stamp, then `revokeBelow`),
  `:322` the per-request check, `:473-480` the check after a row is created, `:973` refresh, `:718` retirement.
- `funktor/auth/src/jvmMain/kotlin/provider/EmailAndPasswordAuth.kt:363` `signInChecked`, `:667` activation step,
  `:719` setPassword reads the generation before its check, `:733` `passwordChangedMeanwhile`, `:868` reset,
  `:911` `switchPassword` (adopt, write inert, claim, step, end sessions).
- `funktor/auth/src/jvmMain/kotlin/provider/AuthProvider.kt:66` `signInChecked` default (generation read after).
- `funktor/auth/src/jvmMain/kotlin/SessionStore.kt:84-128`, `:202-218` (Vault), `:319-362` (Cached),
  `:418` `GenerationEntry`.
- `funktor/auth/src/jvmMain/kotlin/AuthError.kt:36` `passwordChangedMeanwhile`.

Cache choice (SessionStore.Cached / SessionCache): the generation record is cached per instance for
`sessionCacheTtl` with the epoch guard of ULTRA-00136, and forgotten on this instance by every step
(`AuthRealm.advanceAuthGeneration` calls `sessionCache.forget`), every `revokeBelow` and every bump. A step on another
instance is seen within `sessionCacheTtl`: the ULTRA-00136 window, no longer. Refresh and the check after creating a
row read fresh. Pinned by `SessionStoreCachedSpec` ("a user's generation is cached ...", "... overtaken by a forget").

## Evidence

RED first, on the code before this change (PasswordRaceE2eSpec, XML): Karango tests=2 failures=2, Monko tests=2
failures=2. The read-gate test failed at "the attacker's password is not usable" (expected null, got a token: the
attacker's change landed after the reset); the write-gate test failed at "the victim's session after the reset
survives" (expected true, was false: the late change's cut-off ended it).

RED during the work: the reverse-order e2e ("A reset overtaken by a password change ...") failed on both backends
with the change answering 400 instead of 200: for a user without a generation record "the newest record counts" made
the reset's inert record current at once. Fixed by adoption (see the notes); the reset-vs-activation e2e was added for
the follow-on hole (a pointer left naming a removed sign-up password).

GREEN (XML counts, wt/auth-generation, 2026-12-04):
- `:funktor:auth:jvmTest`: 425 tests, 0 failures, 0 errors (28 classes).
- `:funktor:all:jvmTest`: 656 tests, 0 failures, 0 errors (45 classes); PasswordRaceKarangoE2eSpec and
  PasswordRaceMonkoE2eSpec 5 each.
- The Karango insert race ("steps racing from the same generation") failed once with 1200 on the first-step insert;
  fixed by re-running the insert on conflict; then 3 consecutive green runs of both SessionStoreVault specs.

## Mutants (cp backup, mutate, run, restore, cmp; all 16 restored, no compile errors)

| # | Mutant | Run | Result |
|---|--------|-----|--------|
| M1 | Karango CAS `r.generation == @expected` to `>=` | SessionStoreVaultKarangoSpec | killed, 3 of 23 fail |
| M2 | Monko CAS `Filters.eq(generation, expected)` to `gte` | SessionStoreVaultMonkoSpec | killed, 3 of 23 |
| M3 | Karango increment `+ 1` to `+ 0` | SessionStoreVaultKarangoSpec | killed, 4 of 23 |
| M4 | Monko `$inc 1` to `$inc 0` | SessionStoreVaultMonkoSpec | killed, 4 of 23 |
| M5 | Karango first-step insert: taken key counts as won | SessionStoreVaultKarangoSpec | killed, 3 of 23 |
| M6 | Monko first-step insert: duplicate key counts as won | SessionStoreVaultMonkoSpec | killed, 3 of 23 |
| M7 | `ends`: `row.generation < generation` to `< generation - 1` | AuthRealmSessionSpec | killed, 4 of 38 |
| M8 | keep window without `row.generation == generation - 1` | AuthRealmSessionSpec | killed, 1 of 38 |
| M9 | re-stamp of the kept session removed | AuthRealmSessionSpec | killed, 2 of 38 |
| M10a | `GENERATION_ATTEMPTS` 8 to 1 | AuthRealmSessionSpec | killed, 1 of 38 |
| M10b | same | PasswordRace e2e, both backends | killed, 2 of 10 (reverse order) |
| M11 | setPassword CAS on a fresh read instead of the pre-check one | PasswordRace e2e | killed, 4 of 10 |
| M12 | activation's generation step removed | PasswordRace e2e | killed, 2 of 10 |
| M13 | adoption before the inert write removed | PasswordRace e2e | killed, 2 of 10 |
| M14 | Karango revoke `<` to `<=` | SessionStoreVaultKarangoSpec | killed, 1 of 23 |
| M15 | Monko revoke `$not $gte` to `$not $gt` | SessionStoreVaultMonkoSpec | killed, 1 of 23 |

## Gate round 1 (strict, level 1): NOT CLEAN, 2 MAJOR; fixed in 8affd2c1

Paths are under `funktor/auth/src/jvmMain/kotlin/` unless named; lines as of 8affd2c1.

- MAJOR 1 (implementation, domain, security): only a fake provider pinned that the real sign-in reads the generation
  BEFORE its check. Done: e2e "A sign-in that read the generation before its check, overtaken by a reset after the
  check, gets no session" (PasswordRaceE2eSpec, both backends). A new gate setting (`PasswordGate.passwordReadsToSkip`)
  pauses the real sign-in after its re-check, a full reset runs through the API, then the sign-in answers 403 "Session
  ended" and leaves no session row. It is GREEN on the code (it pins existing behaviour); mutants N1 (read moved after
  the re-check) and N2 (override dropped, default read-after) are killed by it. Select-org through the real API is
  already pinned by SessionRevocationE2eSpec "A password reset between the sign-in's check and the org selection
  refuses the selection"; no new test for it.
- MAJOR 2 (domain), maintainer decision 2026-12-04 "Keep it, add API + docs (Recommended)": the pointer stays.
  - (a) `AuthRealm.setPasswordOf(userId, password): Long` (`AuthRealm.kt:431`): adopts (not a pending account),
    hashes, writes the record inert, steps with the pointer (`bumpAuthGeneration`, always lands, bounded), then ends
    EVERY session of the user, as a reset does (decided: code that sets a password is a reset; nobody's session is
    the "changing" one). No policy check. A step that fails or times out still ends the sessions and rethrows. E2e on
    both backends: a user with a generation (a directly created `Password` stays inert; `setPasswordOf` is current, the
    old password and the session end) and a user stored before generations.
  - (b) The four demo fixtures (`funktor-demo/server/src/main/kotlin/admin/AdminUsersRepo.kt`, `b2b/B2bUsersRepo.kt`,
    `b2b2c/B2b2cUsersRepo.kt`, `operator/OperatorUsersRepo.kt`) take `AuthSystem` and call
    `authSystem.getRealm(REALM).setPasswordOf(...)`; the demo tests that load all fixtures and sign in with the fixture
    password stay green.
  - (c) Docs page and LLM mirror: the current password is the one the generation names; set it with `setPasswordOf`,
    never by creating an `AuthRecord.Password`; a custom password provider overrides `signInChecked` and validates
    against `findCurrentPassword`; no rolling deploy or rollback across this release. KDoc on `AuthRecord.Password`
    and `AuthRecordStorage.findLatestRecordBy` points at the rule.
  - (d) The CHANGELOG proposal below has a "Breaking changes / stored shape" entry, including the new abstract adapter
    methods.
- MINOR 1: a reset of a pending account does not adopt (`adopt = marker == null`, `provider/EmailAndPasswordAuth.kt:888`;
  `setPasswordOf` likewise). Activation's write, claim, step and password clean-up run `NonCancellable`
  (`:667`), so a cancelled request cannot leave the marker gone with the sign-up password current. Not tested (no way
  to cancel deterministically in between); the adopt-skip is pinned (N14).
- MINOR 2: `AuthProvider.activateAccountChecked` (new, default reads after); `EmailAndPasswordAuth` answers its own
  step's generation (`:633`), `AuthRealm.activate` issues the session at it (`AuthRealm.kt:689`). E2e "An
  activation's session carries the generation its own step reached" RED before (a session survived the reset).
- MINOR 3: `SessionStore.restamp(realm, ownerId, sessionId, generation)` raises only the user's own row and only upward
  (`SessionStore.kt:216`); `AuthGeneration.ends` keeps a row only when owner and realm match (`domain/AuthRecord.kt:329`).
  RED before in AuthRealmSessionSpec (Bob's row was re-stamped to 1).
- MINOR 4: a cached row the generation judges ended is re-read fresh and judged again, permission version included
  (`AuthRealm.kt:326`). RED before: a kept session that changed the password twice was Ended on an instance holding
  its old row.
- MINOR 5: a step with `password = null` leaves the pointer (Karango `KarangoAuthRecordsRepo.kt:368`, Monko
  `MonkoAuthRecordsRepo.kt:363`). Retirement does not clear it: it removes every password record, and a pointer naming
  a removed record already means no password. RED before on both backends (the pointer became null).
- MINOR 6: adoption runs outside `bounded`, under its own `sessionWriteTimeout`; a failure or timeout rethrows (a
  timeout as an ordinary error), ends nothing, and logs that no password was written (`EmailAndPasswordAuth.kt:977`).
- MINOR 7: `findCurrentPassword` loads the named record by key (`Adapter.findByKey`, new) and answers it only when it
  is a `Password` of that realm and user (`AuthRecordStorage.kt:519`); storage test on both backends.
- MINOR 8: `RealmTokenConfig.sessionWriteTimeout` KDoc: each of adopt, write, step, session end, so up to four times,
  plus one for the session end after a failed write.
- MINOR 9: `switchPassword` KDoc names the orphan inert record of a user without pointer and without password.
- MINOR 10: `AuthState.requestSetPasswordResult` (new; `requestSetPassword` delegates) carries the envelope's first
  message; `ChangePasswordWidget` shows it on a refusal and keeps the form. jsTest `ChangePasswordWidgetSpec` (both
  messages, and success); RED by mutant N20.
- MINOR 11: mutated now, see the table.

Round 1 mutants (cp backup, mutate, run, restore, cmp; 23 mutants in 24 runs, all restored, cmp same):

| # | Mutant | Run | Result |
|---|--------|-----|--------|
| N1 | sign-in reads the generation after the re-check | PasswordRace e2e | killed, 2 of 18 |
| N2 | `signInChecked` override dropped (default read-after) | PasswordRace e2e | killed, 2 of 18 |
| N3 | `findCurrentPassword` ignores the pointer (newest) | SessionStoreVault K+M | killed, 4 of 48 |
| N4 | `findCurrentPassword` without the realm/owner check | SessionStoreVault K+M | killed, 2 of 48 |
| N5 | `Cached.generationOf` never serves the cached arm | SessionStoreCachedSpec | killed, 2 of 20 |
| N6 | `readGeneration` never caches | SessionStoreCachedSpec | killed, 2 of 20 |
| N7a | `readGeneration` caches without the epoch check | SessionStoreCachedSpec | SURVIVED (the take-back catches the tested forget) |
| N7b | take-back after the put removed | SessionStoreCachedSpec | SURVIVED (the first check catches the tested forget) |
| N7c | both removed | SessionStoreCachedSpec | killed, 1 of 20 |
| N8 | `createSession` ends check off | AuthRealmSessionSpec | killed, 3 of 40 |
| N9 | refresh ends check off | AuthRealmSessionSpec | killed, 1 of 40 |
| N10 | Karango `removeAllOfOwner` takes the generation too | SessionStoreVaultKarangoSpec | killed, 1 of 24 |
| N11 | Monko `removeAllOfOwner` takes the generation too | SessionStoreVaultMonkoSpec | killed, 1 of 24 |
| N12 | restamp without the owner check | SessionStoreVault K+M | killed, 2 of 48 |
| N13 | restamp without the upward check | SessionStoreVault K+M | killed, 2 of 48 |
| N14 | a pending account is adopted | PasswordRace e2e | killed, 2 of 18 |
| N15 | check re-reads the cached row instead of a fresh one | AuthRealmSessionSpec | killed, 1 of 40 |
| N16 | keep exemption without the owner check | AuthRealmSessionSpec | killed, 1 of 40 |
| N17a | Karango step writes a null password | SessionStoreVaultKarangoSpec | killed, 1 of 24 |
| N17b | Monko step writes a null password | SessionStoreVaultMonkoSpec | killed, 1 of 24 |
| N18 | activation's session re-reads the generation | PasswordRace e2e | killed, 2 of 18 |
| N19 | `setPasswordOf` without its step | PasswordRace e2e | killed, 4 of 18 |
| N20 | widget drops the server's message | `:funktor:auth:jsTest` | killed, 2 of 53 |

N7a / N7b: the window between the first epoch check and the put cannot be reached from a test without a hook in
`SessionCache`; each guard alone covers the tested interleaving, both removed are caught. Left as is. (A first N3
form, `val named: String? = null`, did not compile and is not counted.)

RED for the new tests, on the code of 9c614b8c (XML): AuthRealmSessionSpec 40 tests, 2 failures (MINOR 3, MINOR 4);
SessionStoreVaultKarangoSpec and ...MonkoSpec 24 tests, 1 failure each (MINOR 5); PasswordRace e2e 2 failures per
backend for the right reason (MINOR 1 adopt-skip, MINOR 2 activation generation). The sign-in e2e (MAJOR 1) failed
only on the expected status (401 assumed, the API answers 403) and was corrected; its RED is N1 / N2.

GREEN after 8affd2c1 (XML): `:funktor:auth:jvmTest` 429/0/0 (28 classes); `:funktor:all:jvmTest` 664/0/0 (45 classes,
PasswordRace 9 per backend); `:funktor:auth:jsTest` (jsBrowserTest) 53/0/0 (10 classes, ChangePasswordWidgetSpec 3);
`:funktor-demo:server:test` 57/0/0 (9 classes); docs-site `pnpm build` OK.

## Gate round 2 (strict, level 2): CLEAN on all three charters; final MINOR batch

The loop ends. The MINOR batch below is production code, so a delta review follows.

- MINOR 1 (failed write ends newer sessions): `AuthRealm.endSessionsAfterFailedSwitch(userId, keep, from)` (new,
  public; superseded: internal since the delta review, and it no longer re-stamps). `switchPassword` reads the generation before its write (`from`, with the adoption, under its bound). After a
  failed or timed-out write or step it ends the sessions below max(generation read now, from + 1), so a step landing
  later is covered and a later winner's sessions survive. Revoke-all only when that read fails or names no password.
  `setPasswordOf` uses the same. E2e "A password change whose step fails after a reset won" (P1).
- MINOR 2 (clean-up can take a later winner's record): `Services.removePasswordRecordsBefore(realm, owner, own)`
  (new) removes only records created before `own`, and never the one the generation names at clean-up time. Used
  by activation and by a reset of a pending account. Two e2e tests, one per guard (P2a, P2b).
- MINOR 3: `setPasswordOf` runs adoption, write and step `NonCancellable`, each bounded by `sessionWriteTimeout`.
- MINOR 4: activation bounds each write of its `NonCancellable` block by `sessionWriteTimeout`, and calls
  `endSessionsOf(owner, null, reached)` after its step. The session end has no test: a pending account cannot hold
  a session (sign-in is refused while pending), so no mutant was run on it.
- MINOR 5: `setPasswordOf` requires a non-blank password that is not `PasswordPolicy.isTooLong`, before hashing
  (IllegalArgumentException); KDoc says so, `PasswordPolicy.MAX_LENGTH` KDoc stays true. Unit test (P5).
- MINOR 6: `signOutOthers`, `listSessions` and `endSession` check the caller's row against the generation read fresh
  (`liveOwnSession`), as refresh does; `listSessions` lists no row behind it. `endSession` takes the caller's
  session id (`callerSessionId`, optional, passed by the API). Unit test (P6).
- MINOR 7: re-stamp is one conditional write on both backends: `Adapter.raiseSessionGeneration(id, owner,
  generation)` (new) filters owner and `generation < @new`. `updateSession` is back to `(id, lastSeenAt, expiresAt)`.
  The existing restamp storage test covers owner and upward (P7a to P7d).
- MINOR 8: unit fakes record how sessions ended (`below(n)` or `all`); "a won password change ends the sessions
  below the generation IT reached" plus e2e "A password change whose sessions end after a reset won" with a new
  `PasswordGate.afterGenerationStep` (P8a, P8b).
- MINOR 9: unit tests for an adoption that throws and one that hangs (P9a, P9b); e2e "setPasswordOf whose step fails
  still ends the user's sessions" (P3, P4).
- MINOR 10: the vault storage test steps from 1 with a non-null keep, reads it back, then a null keep clears it
  (P10a, P10b).
- MINOR 11: docs page and LLM mirror (activation carries its own step's generation; the inert rule qualified "once
  the user has a generation record naming a password"), `AuthRecord.Password` and `AuthGeneration.generation` KDoc,
  `removeAllOfOwner` KDoc, the sign-in marker-ordering comment, the test title.
- MINOR 12: CHANGELOG proposal extended below.

RED: the new tests were written after the fix; their RED is the mutants that put the old behaviour back (P1 old
revoke-all, P2a/P2b old clean-up, P5 no input check, P6 no generation check, P8 null generation, P10 keep dropped).

Round 2 mutants (17; each run alone in the worktree, restored and compared against a snapshot of the tree, all same):

| # | Mutant | Run | Result |
|---|--------|-----|--------|
| P1 | failed write ends every session (old behaviour) | PasswordRace e2e K+M | killed, 2 of 28 |
| P2a | clean-up without the created-before guard | PasswordRace e2e K+M | killed, 2 of 28 |
| P2b | clean-up without the currently-named guard | PasswordRace e2e K+M | killed, 2 of 28 |
| P3 | `setPasswordOf` ends no session after a failed step | PasswordRace e2e K+M | killed, 2 of 28 |
| P4 | failed-write end without the `from + 1` floor | PasswordRace e2e K+M | killed, 2 of 28 |
| P5 | `setPasswordOf` input check off | AuthRealmSessionSpec | killed, 1 of 42 |
| P6 | self-service generation check off | AuthRealmSessionSpec | killed, 1 of 42 |
| P7a | Karango re-stamp without the owner filter | SessionStoreVaultKarangoSpec | killed, 1 of 24 |
| P7b | Karango re-stamp without `generation < @new` | SessionStoreVaultKarangoSpec | killed, 1 of 24 |
| P7c | Monko re-stamp without the owner filter | SessionStoreVaultMonkoSpec | killed, 1 of 24 |
| P7d | Monko re-stamp without `$not $gte` | SessionStoreVaultMonkoSpec | killed, 1 of 24 |
| P8a | `switchPassword` ends sessions with `generation = null` | EmailAndPasswordAuthSpec | killed, 2 of 58 |
| P8b | same | PasswordRace e2e K+M | killed, 2 of 28 |
| P9a | adoption failure swallowed | EmailAndPasswordAuthSpec | killed, 1 of 58 |
| P9b | adoption timeout ignored | EmailAndPasswordAuthSpec | killed, 1 of 58 |
| P10a | Karango step drops `keep` on the update arm | SessionStoreVaultKarangoSpec | killed, 1 of 24 |
| P10b | Monko step drops `keep` on the update arm | SessionStoreVaultMonkoSpec | killed, 1 of 24 |

GREEN of record, each run once, alone in the worktree, with an emptied test-results dir, on the tree verified against
the snapshot (XML): `:funktor:auth:jvmTest` 434/0/0 (28 classes); `:funktor:all:jvmTest` 674/0/0 (45 classes,
PasswordRace 14 per backend); `:funktor-demo:server:test` 57/0/0 (9 classes); docs-site `pnpm build` OK.

Each mutant failed exactly the test written for it. Activation's new `endSessionsOf` after its step has no test and no
mutant (see MINOR 4).

## Delta review (after the round-2 batch): NOT CLEAN, 1 MAJOR

- MAJOR (all three charters): the failed-write path re-stamped the kept session to max(now, from + 1), a generation
  its step never reached, so the next reset spared it (both comparisons are `<`). Fixed: the failed path never
  re-stamps. `endSessionsAfterFailedSwitch` is now an internal extension in `AuthRealm.kt`, calling `revokeBelow` /
  `revokeAllForUser` directly (NonCancellable, bounded). If the step lands late, the generation record's own `keep`
  spares the session for that one step. RED on the committed tree (f1c37b63), both backends, 2 of 16 each, failing
  on "the reset ends the caller's session". Two e2e tests: a failed change and then a reset; a change failing between a
  reset's step and its session end. Unit fakes record re-stamps (`restamp(n)`). Mutant Q1.
- MINOR 1: the generation read in the failed path is bounded by `sessionWriteTimeout`; a timeout ends every session.
- MINOR 2: `setPasswordOf` logs the SECURITY line on a failed write (sessions ended or not), as the provider does.
- MINOR 3: clean-up is clock-free: `Services.findPasswordRecordIds` lists the owner's records before the own write,
  `removePasswordRecordsAmong` removes only those, never the one the generation names at clean-up time. The
  read-then-delete window is in its KDoc (fails safe: no password). Mutants Q2a (ignore the listing) and Q2b (no
  current guard) replace P2a / P2b.
- MINOR 4: `endSession(userId, sessionRowId, callerSessionId)` on `AuthRealm` and `AuthSystem`: required.
- MINOR 5: `listSessions` reads the caller's row, then the generation once. Mutant Q3 drops its filter.
- MINOR 6: CHANGELOG proposal extended (endSession parameter, self-service refusal and filtering, generationOfFresh;
  raiseSessionGeneration was already in the adapter entry).

Delta mutants (one at a time in the foreground, restored, files compared equal to the snapshot):

| # | Mutant | Run | Result |
|---|--------|-----|--------|
| Q1 | failed path re-stamps again (calls `endSessionsOf`) | PasswordRace e2e K+M | killed, 4 of 32 |
| Q2a | clean-up ignores the listing | PasswordRace e2e K+M | killed, 2 of 32 |
| Q2b | clean-up without the currently-named guard | PasswordRace e2e K+M | killed, 2 of 32 |
| Q3 | `listSessions` without its generation filter | AuthRealmSessionSpec | killed, 1 of 42 |
| Q4 | failed write ends every session (as P1, on the new code) | PasswordRace e2e K+M | killed, 2 of 32 |

GREEN of record after the delta fix, each run once, alone in the worktree, on the tree verified against the snapshot,
with an emptied test-results dir (XML): `:funktor:auth:jvmTest` 435/0/0 (28 classes); `:funktor:all:jvmTest` 678/0/0
(45 classes, PasswordRace 16 per backend); `:funktor-demo:server:test` 57/0/0 (9 classes); docs-site `pnpm build` OK.

## Round 4 (strict, level 2): CLEAN on all three charters; final MINOR batch

The loop ends; a delta review follows (production code).

- 1: `endSessionsAfterFailedSwitch` revokes through the realm's cached `sessions`, so this instance stops serving the
  ended rows at once. Unit test with the real Cached store (TTL 30 s): Live, failed switch, Ended. RED on 83c728f1.
  Mutant R1.
- 2: `switchPassword(expected = ...)`: `setPassword` passes the generation its step expects (read before the check) as
  `from`; reset and `setPasswordOf` keep their own read. E2e "A password change failing after a reset that landed past
  its check": RED on 83c728f1 on both backends (the victim's session was ended). Mutant R2.
- 3: `liveOwnSession` answers the generation it read; `signOutOthers` calls `revokeBelow(read + 1, except = caller)`.
  Unit test (a step and a sign-in after the check survive): RED on 83c728f1. Mutant R3.
- 4: `switchPassword`'s `claim()` and both `removeAuthRecord` run in `within`. One shared helper: `withinTimeout` and
  `Done` (internal, `AuthRealm.kt`) back the provider's `within` and `bounded` and `setPasswordOf`'s bound (the
  `listOf` trick is gone). Adoption keeps its own `withTimeoutOrNull` (a non-null Long).
- 5: unit tests for the failed path's read arms with a generation record naming a password: the read throws, the read
  hangs (bound 200 ms): `all`, caller spared. Mutants R4, R5. The test deps gained `initialGeneration` and
  `onGenerationRead`.
- 6: "a failed password write never re-stamps" now seeds generation 3 naming a password and asserts `below(4)`, caller
  spared, no re-stamp; the fakes record `except`. E2e asserts the caller live before the reset. Mutants R6 (e2e), R6b
  (unit).
- 7: e2e "A password change whose step landed but answered a failure spares its session for exactly that step"
  (PasswordGate(fail = true) on `afterGenerationStep`). It passed on 83c728f1 as well: it pins behaviour, it was not
  RED; R6 kills it.
- 8: activation's `endSessionsOf` after its step is best effort: caught, logged (SECURITY), the clean-up and the answer
  follow. No test.
- 9: `setPasswordOf` logs a SECURITY line when the session end fails after a won step, then rethrows. No test.
- 10: `Services.removePasswordRecords` is `@Deprecated` (KDoc says why); named in the CHANGELOG proposal.
- 11: `endSessionsOf` KDoc (the generation must be one the caller's step reached); `sessionWriteTimeout` KDoc counts
  the waits (up to five, two more after a failed write).
- 12: this section, the History count, round-2 MINOR 1 marked superseded, the CHANGELOG additions.
- 13: import order in `EmailAndPasswordAuth.kt`.

Round 4 mutants (one at a time in the foreground, restored, files compared equal to the snapshot):

| # | Mutant | Run | Result |
|---|--------|-----|--------|
| R1 | failed path through the raw store (`deps.sessions`) | AuthRealmSessionSpec | killed, 1 of 44 |
| R2 | `setPassword`'s `from` read after the check | PasswordRace e2e K+M | killed, 2 of 36 |
| R3 | `signOutOthers` revokes all | AuthRealmSessionSpec | killed, 1 of 44 |
| R4 | failed path's read: the throw arm gone | EmailAndPasswordAuthSpec | killed, 1 of 61 |
| R5 | failed path's read: unbounded | EmailAndPasswordAuthSpec | killed, 1 of 61 |
| R6 | failed path with `except = null` | PasswordRace e2e K+M | killed, 4 of 36 |
| R6b | same | EmailAndPasswordAuthSpec | killed, 2 of 61 |

GREEN of record after round 4, each run once, alone in the worktree, on the tree verified against the snapshot, with
an emptied test-results dir (XML): `:funktor:auth:jvmTest` 439/0/0 (28 classes); `:funktor:all:jvmTest` 682/0/0
(45 classes, PasswordRace 18 per backend); `:funktor-demo:server:test` 57/0/0 (9 classes); docs-site `pnpm build` OK.

## Round 5 (delta review, level 1): CLEAN on all three charters; last small batch

The coordinator checks this diff; no further review round.

- 1: `signOutOthers` revokes below max(generation read, the caller's own row's generation) + 1: the caller's row
  carries a generation its caller reached, so the round-3 invariant holds. Unit test (generation read answers none,
  rows at 2: the other session ends): RED on 525ed370. Mutant S1.
- 2: `switchPassword`'s `claim()` runs through `bounded`, as the write does: a claim that fails or times out may have
  landed, so the sessions end and a SECURITY line is logged. Unit test (a reset of a pending account whose claim
  throws): RED on 525ed370. Mutant S2.
- 3: KDoc of `signOutOthers` (AuthRealm and AuthSystem): except the caller's and sessions of a newer generation. The
  comment names the known limit: another change's kept session can be ended before its re-stamp (fails safe, as the
  old revoke-all).
- 4: unit test for activation's best-effort session end (a throwing `revokeBelow`: the activation succeeds and cleans
  up); it passed on 525ed370 (the catch came in round 4), mutant S3 kills it. `setPasswordOf`'s SECURITY line after a
  won step: no test (the unit fixture has no password hasher, so not a few lines), no mutant.
- 5: this section and History.

Round 5 mutants (one at a time in the foreground, restored, files compared equal to the snapshot):

| # | Mutant | Run | Result |
|---|--------|-----|--------|
| S1 | `signOutOthers` without the `maxOf` | AuthRealmSessionSpec | killed, 1 of 45 |
| S2 | claim through `within`, not `bounded` | EmailAndPasswordAuthSpec | killed, 1 of 63 |
| S3 | activation's session end not caught | EmailAndPasswordAuthSpec | killed, 1 of 63 |

GREEN of record after round 5, each run once, alone in the worktree, on the tree verified against the snapshot, with
an emptied test-results dir (XML): `:funktor:auth:jvmTest` 442/0/0 (28 classes); `:funktor:all:jvmTest` 682/0/0
(45 classes); `:funktor-demo:server:test` 57/0/0 (9 classes). Docs unchanged since round 4 (build OK there).

## Proposed CHANGELOG text (for the coordinator)

Under Unreleased, funktor auth (replaces the ULTRA-00136 cut-off wording):

- Password change, reset, activation and account retirement step a per-user auth generation stored in the database
  (`AuthRecord.AuthGeneration`), one atomic conditional write per backend. A session row carries the generation read
  before its credential check; one behind the user's generation is ended. No clocks are compared any more.
- A reset racing a password change always wins. A password change that lost to another change or a reset answers
  400 "Password changed meanwhile, try again" (`AuthError.passwordChangedMeanwhile`); `ChangePasswordWidget` shows the
  server's message on a refused change (`AuthState.requestSetPasswordResult`).
- New: `AuthRealm.setPasswordOf(userId, password)` (sets the current password, ends the user's sessions as a reset
  does), `AuthRealm.authGenerationOf`, `advanceAuthGeneration`, `bumpAuthGeneration`; `AuthProvider.signInChecked`
  and `activateAccountChecked`; `AuthRecordStorage.findCurrentPassword`, `adoptGeneration`; `SessionStore.revokeBelow`,
  `restamp`, `generationOf`, `generationOfFresh`; `AuthRecordStorage.generationOf`, `advanceGeneration`,
  `removeSessionsBelow`, `restampSession`; `AuthProvider.CheckedSignIn`; `AuthRealm.GENERATION_ATTEMPTS`.
- Admin code ending one session of a user: `realm.sessions.revokeOwned(realm.id, userId, rowId)`.
- Self-service sessions: `signOutOthers`, `listSessions` and `endSession` refuse a caller whose session is behind the
  user's auth generation with `AuthError.sessionEnded` (the API answers 403), read fresh; `listSessions` omits rows
  behind it. `signOutOthers` ends only the sessions of the generation it checked: a reset meanwhile and the sessions
  signed in after it survive.

Breaking changes / stored shape:

- The current password is the `AuthRecord.Password` the user's `AuthGeneration` names, not the newest record. Set a
  password with `AuthRealm.setPasswordOf`; a `Password` record created directly stays inert (a user without a
  generation record, stored before this release, is adopted on the first password write, naming the newest record).
- A custom password provider must override `AuthProvider.signInChecked` (read `AuthRealm.authGenerationOf` before its
  check) and validate against `AuthRecordStorage.findCurrentPassword`.
- No rolling deploy and no rollback across this release: an older instance validates the newest record and ignores
  the generation. Stop every instance, then start the new one.
- Custom storage adapters: `AuthRecordStorage.Adapter` and `Adapter.Vault.Repo` gain abstract `adoptGeneration`,
  `advanceGeneration`, `removeSessionsBelow` and `raiseSessionGeneration` (one conditional write: owner and
  `generation < new` in the filter); `Adapter` also `findByKey`.
- A custom adapter's `removeAllOfOwner` must spare the `AuthGeneration` record; `AuthRecordStorage.removeAllOfOwner`
  leaves it, `removeById(AuthGeneration.keyOf(...))` removes it.
- A custom `EmailAndPasswordAuth.Services` must answer, in `findLatestPasswordRecord`, the record the generation names
  (`AuthRecordStorage.findCurrentPassword`), and implements `findPasswordRecordIds` and `removePasswordRecordsAmong`
  (new).
- A custom `SessionStore.generationOf` must read from the auth record storage; answering null switches the generation
  check off.
- `AuthRealm.setPasswordOf` refuses a blank password or one longer than `PasswordPolicy.MAX_LENGTH`.
- Note for the maintainer, no change: each retired sign-up leaves one permanent auth-generation record.
- Changed (unreleased API of ULTRA-00136): `AuthRealm.issueSignIn(user, generation)` and `endSessionsOf(userId, keep,
  generation)`; `AuthRealm.endSession` and `AuthSystem.endSession` take a required `callerSessionId`, which must be
  live; `SessionStore.create(..., generation)` and `restamp(realm, ownerId, sessionId, generation)`;
  `cutoffOf` / `cutOff` removed; `OrgSelectionToken.credentialCheckedAt` replaced by `generation`.
- Deprecated: `EmailAndPasswordAuth.Services.removePasswordRecords` (it would also remove the password the
  generation names); use `removePasswordRecordsAmong`. Nothing calls it any more.
- Deprecated: `AuthRecord.SessionCutoff` is no longer written or read; stored ones still decode and expire by TTL.
  Removed in a later release.

## History

- 2026-12-02: created.
- 2026-12-02: filed at the maintainer's request (from the ULTRA-00136 security review).
- 2026-12-02: approach decided by the maintainer (per-user auth generation, conditional writes, no locks).
- 2026-12-02: DESIGNED.
- 2026-12-04: plan re-confirmed by the maintainer; IN PROGRESS on wt/auth-generation.
- 2026-12-04: IN PROGRESS.
- 2026-12-04: stored shape decided and written into the notes before the code.
- 2026-12-04: RED recorded (4 of 4 race tests on the old code); implemented (9c614b8c); adoption and the activation
  step added after the reverse-order e2e went RED; GREEN funktor auth 425/0/0, funktor/all 656/0/0; 16 of 16 mutants
  killed. Attack scenario 15 added to ULTRA-00380. Awaiting /feature-review and the coordinator's full suite.
- 2026-12-04: gate round 1 (strict, level 1) NOT CLEAN, 2 MAJOR + 12 MINOR; maintainer decided to keep the pointer
  and add `AuthRealm.setPasswordOf` with docs. All fixed in 8affd2c1; 21 of 23 mutants killed (N7a / N7b survive
  alone, killed together). Awaiting round 2.
- 2026-12-04: gate round 2 (strict, level 2) CLEAN on all three charters; the final MINOR batch is done (section "Gate
  round 2"). A delta review follows.
- 2026-12-04: incident during the batch. The first round-2 mutant runner ran in the background while I believed it had
  died (my process check cut its line off), and I ran PasswordRace e2e builds by hand in the same worktree at the same
  time. The builds collided (NoClassDefFoundError, no XML, failures caused by whatever mutant was in place), and one
  mutant (P2a, the created-before guard of the password clean-up) was left in the source until I found and reverted
  it. Those results were discarded. The pristine e2e was re-checked alone (28/0/0), every mutant was rerun one at a
  time alone, and GREEN was taken again sequentially; only those runs are recorded above.
- 2026-12-04: delta review NOT CLEAN, 1 MAJOR (the failed path re-stamped the kept session) + 6 MINOR (the seventh item was this ticket); all fixed (section
  "Delta review"); RED recorded on the committed tree, 5 delta mutants killed, GREEN of record retaken. Awaiting the
  next delta review.
- 2026-12-04: round 4 (strict, level 2) CLEAN on all three charters; the final MINOR batch (13 items) is done
  (section "Round 4"); RED recorded on 83c728f1 for the new tests that change behaviour, 7 mutants killed, GREEN of
  record retaken. Awaiting the delta review.
- 2026-12-04: round 5 (delta review, level 1) CLEAN; the last small batch is done (section "Round 5"); RED on
  525ed370 for items 1 and 2, 3 mutants killed, GREEN of record retaken. Awaiting the coordinator's diff check and
  full suite.
- 2026-12-04: DONE.

## Archive (2026-12-04)

Merged to master as 592daabc. Strict gate: round 1 (level 1) NOT CLEAN (2 MAJOR: the sign-in read order untested;
the password pointer's contract, decided by the maintainer: keep it, add `setPasswordOf` and docs); round 2 (level 2)
CLEAN; its MINOR batch's delta review (level 1) NOT CLEAN (1 MAJOR: the failed path re-stamped the kept session ahead
of the generation); round 4 (level 2) CLEAN; its MINOR batch's delta review (round 5, level 1) CLEAN; the last small
batch (4fc046ee) checked by the coordinator. Full suite green on the final tree (8681b960): 21056 tests, 0 failures,
0 errors, 4 skipped. Incident 2026-12-04: a mutant run collided with a hand-run build; those results were void and
retaken. Public API changed (setPasswordOf, the auth generation, adapter and Services contracts, the self-service
refusals): a DOCS follow-up is due once the API has settled; the docs page and LLM mirror were updated in this ticket,
and nothing in it looks likely to change next week, so the maintainer may decide whether a separate DOCS ticket is
still needed. The red-team scenario is ULTRA-00380 scenario 15.
