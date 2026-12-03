# ULTRA-00136: Session revocation — wire the JWT half

> **Status (2026-12-03): DONE.** Gate CLEAN (round 3, strict gate); the batches after it checked by delta looks (all clean); merged into master (e2532d04). Red team: ULTRA-00380. The password write races go to ULTRA-00378.
>
> **Earlier status (2026-11-30): IN PROGRESS.** All open questions decided by the maintainer on 2026-11-30 (section below); built after wt/vault-small and ULTRA-00371. Decided 2026-11-06: session ids are stored hashed. The storage half exists; the JWT integration does not.
>
> **Part of:** ULTRA-00248 (Auth and sessions epic)

**Plan:** none (follow-up from ULTRA-00001 (code review observations))
**Security-critical:** yes → red-team follow-up required

## What exists today

Built, tested, and unused:

- `AuthRecord.Session` — `token` (the session id, mirrored as the row `_key`), `deviceFingerprint`
  (hash of userAgent + ipAddress), `userAgent`, `ipAddress`, `lastSeenAt`, `expiresAt`.
- `SessionStore` — `create` / `getById` / `touch` / `listForUser` / `revoke` /
  `revokeAllForUser(except)`, with `Null`, `Vault` and `Cached` implementations.
  `SessionStoreCachedSpec` and `SessionStoreVaultBaseSpec` cover them.
- TTL index on `expiresAt` in both `KarangoAuthRecordsRepo` and `MonkoAuthRecordsRepo`, so expired
  rows are pruned by the database.
- `RealmTokenConfig` carries the in-memory TTL for `SessionStore.Cached`.

## Why this is now the highest-value auth item (added 2026-08-01)

Key rotation shipped (ULTRA-00176 (jwt kid key rotation)) and, in the course of it, the
maintainer pointed out what it does NOT buy: **rotation cannot contain a compromised key, because
refresh launders a token onto the new one.** An attacker holding a forged token calls `refreshToken`
during the grace window and gets a replacement signed with the *new* key; dropping the old key then
achieves nothing. Verified by reading `AuthRealm.refreshToken`
(`funktor/auth/src/jvmMain/kotlin/AuthRealm.kt:389`) — it authenticates on the token alone, and
re-derives user and permissions from the DB but never asks whether this session is still allowed to
exist.

So today the only revocation this system has is "remove the key", whose granularity is *every user*.
That is what this task fixes, and it is why it outranks any further work on the JWT machinery itself.

It also reframes rotation honestly: a hygiene operation on a schedule, not an incident response.

## What is missing

- `withSessionId()` and `sessionIdClaim()` (`SessionJwtClaims.kt`) have **no callers**.
- No production wiring registers a `SessionStore` — only tests construct one.
- `SessionStore.Vault.touch()` is an explicit no-op ("Phase 1").

So: no JWT carries a session id, no middleware checks one, and `lastSeenAt` never updates. Revocation
works at the storage layer and has no effect on a live token.

## Spec

- [ ] Create a session row on successful sign-in and attach its id via `withSessionId`
- [ ] Resolve `sessionIdClaim()` in the auth middleware through `SessionStore.Cached`; reject when the
      row is gone
- [ ] Register a `SessionStore` in the funktor auth builder, defaulting sensibly (see the open
      question on `Null` below)
- [ ] Implement the debounced `touch()` so `lastSeenAt` is useful without a write per request
- [ ] e2e: sign in, revoke the row, confirm the next request is refused **before** the JWT expires
- [ ] e2e: `revokeAllForUser(except = current)` leaves the calling session alive
- [ ] Mutation-test the middleware check — deleting it must fail a test

## Open questions (from the code review, 2026-07-28)

These are design decisions, not implementation details. Settle them before building.

1. **Default when unconfigured.** If an app installs auth but registers no store, is the default
   `Null` (no revocation, JWT-only — today's behaviour, no migration) or `Vault` (revocation on by
   default, but every app suddenly writes a session row per sign-in)? `Null` silently disables a
   security control, which is the pattern this repo usually rejects.
2. **Device list.** `deviceFingerprint` is `hash(userAgent + ipAddress)`. That changes when the user's
   IP changes — mobile networks, VPNs — so it identifies a *connection*, not a device. If "your
   devices" is a user-facing feature, the fingerprint needs a stable client-generated id instead.
3. **Session reuse per device.** Without reuse, every sign-in adds a row; TTL prunes them eventually,
   but a user signing in daily accumulates a long list in the UI. Reuse by fingerprint, or show only
   the most recent per fingerprint?
4. **Who may revoke.** Self-service only, or also org admins and super users? Cross-org revocation
   touches tenant isolation, so it needs the same treatment as any other cross-org operation.
5. **`expiresAt` vs JWT expiry.** Two lifetimes now exist. Which wins, and does refresh extend the
   session row or only the JWT?

## Decided by the maintainer (2026-11-06)

- **Session ids are stored hashed** ("Yes i think session ids should be stored hashed too"). The row keeps
  `tokenHash = TokenHash.of(sessionId)` and `token = null`, like the one-shot tokens; the raw id lives only in the JWT
  claim. The `_key` no longer mirrors the raw id: the lookup is `findByTokenHash` (indexed), which ULTRA-00291 built.

## Decided by the maintainer (2026-11-30)

Asked one at a time; the plan as a whole confirmed ("Plan OK, build it (Recommended)"):

0. **Coupling** ("C: permission version (Recommended)"): the session row carries a permission version; the JWT
   carries `funktor:sid` (session id) and `funktor:sv` (the version it was minted with). Every permission change bumps
   that user's version on their session rows. The cached per-request check answers 401 `session_stale` on a version
   mismatch (the client refreshes; `refreshToken` re-derives memberships from the DB and refuses org access that is
   gone) and 401 `session_ended` when the row is gone, revoked or expired.
1. **Default store** ("Vault by default (Recommended)"): `Vault` for every app using funktor auth; `Null` only for
   tests or an explicit opt-out. ULTRA-00371 (Monko TTL) is sequenced before this, so session rows expire on Monko.
2. + 3. **Devices** ("No devices, one row per sign-in (Recommended)"): `userAgent` / `ipAddress` kept as information;
   `deviceFingerprint` loses its device meaning (removed or unused); one row per sign-in, no reuse; a list sorts by
   `lastSeenAt`. A real device feature gets its own ticket.
4. **Who revokes** ("Self-service + on password change (Recommended)"): sign out, sign out everywhere else, list own
   sessions, end one own session; a password change or reset revokes all the user's other sessions. Admin /
   super-user revocation: own ticket later.
5. **Lifetimes** (the maintainer: "I think this might be cumbersome to the user when the session expires on normal
   usage of an app. I would recommend extending the session." Then "Sliding + optional cap, off (Recommended)"):
   each successful refresh extends the row to now + `sessionLifetime` (30 days default); an optional absolute cap
   `RealmTokenConfig.sessionMaxLifetime` (null = off by default) caps it per realm. Refresh needs a live, unrevoked
   row with the current version (this is what blocks laundering a token after a key compromise). `touch` updates
   `lastSeenAt` only, debounced by `sessionTouchInterval`.

The plan:
1. Sign-in creates a session row (id stored hashed) and the JWT carries `funktor:sid` + `funktor:sv`.
2. The middleware resolves the row on every request, cached per instance (30 s): gone / revoked / expired ->
   401 `session_ended`; a newer version on the row -> 401 `session_stale`.
3. Version bumps: the library bumps on org member add, remove and role change (funktor/saas `OrgMembersStorage`);
   retiring an account revokes all its sessions; a password change or reset revokes all the user's other sessions.
   Apps call `AuthSystem.permissionsChanged(realm, userId)` for their own permission changes (documented).
4. Refresh: live, unrevoked row with the current version; re-derives memberships from the DB; extends the row
   (sliding, optional cap).
5. Self-service endpoints: sign out, sign out everywhere else, list own sessions, end one own session.
6. Clients (Kraft `AuthState`, the TS SDK): on `session_stale` refresh once and retry the request; on
   `session_ended` sign out.
7. Default store `Vault`; API keys and other callers unaffected. B2bMembersApi keeps its DB checks as an immediate
   second layer (no cache window).
8. Sequence: wt/vault-small merges first (OrgMembersStorage, B2b); ULTRA-00371 before this; then this track, strict
   gate, red-team scenarios. A version bump reaches other instances within the 30 s cache (documented).

## Decided by the maintainer after gate round 1 (2026-12-02), verbatim

- "Bump members on org change (Recommended)": OrgsStorage changes to what the token carries about an org (plan,
  status, anything in the org claims) bump every member's sessions through the same listener; tested on both
  backends.
- "Sessions-valid-after stamp (Recommended)": a per-user cut-off written by password change / reset (and retirement);
  a session whose row was created before it is Ended; a sign-in (and every other session-creating path: SSO,
  activation, select-org) whose credential check ran before the cut-off cannot create its row. Cached like the row;
  one comparison in the check.
- "Cap 50, evict LRU (Recommended)": RealmTokenConfig.maxSessionsPerUser (default 50, null = no cap) per user and
  realm; a sign-in beyond it revokes that user's least recently used session (lastSeenAt); tested on both backends.

## Questions from the implementer (2026-11-30, before building), decided 2026-12-02

Found while reading the code; the decisions above did not settle them.

**Decided by the maintainer (2026-12-02), verbatim:**
- Q1: "A: addClaims in ultra/security (Recommended)". `JwtGenerator.addClaims(token, claims)` verifies the realm's
  token, adds the claims, refuses to overwrite a claim already there, re-signs; the auth library applies it after
  every `generateJwt`. `ultra/security` is in this track's areas for this one method, with its tests (verify fails:
  refuse; overwrite refused; the original claims unchanged in meaning; key rotation: signs with the current signing
  key, as `createJwt` does).
- Q2: "Refuse (Recommended)". A token without `funktor:sid` gets 401 `session_ended`; the seven `funktor/all` specs
  get a test helper that issues a session-backed token; the upgrade note says every user signs in once after the
  upgrade.
- The listed choices below are accepted. One condition on "a refused session falls through to anonymous": the client
  must still receive the code. A protected route answering 401 after the fall-through carries `session_ended` /
  `session_stale` (not a generic 401), and a public route reached with a refused token does not act as the user;
  both pinned by e2e cases.

**Q1. How the session claims get into the token.** Every app writes its own `AuthRealm.generateJwt(user, selectedOrg)`
(`funktor/auth/src/jvmMain/kotlin/AuthRealm.kt:261`; the four demo realms, the test realms), so the library never
builds the token itself. `JwtBuilder` can only add string, boolean and string-array claims, and `JwtGenerator.sign`
is internal (`ultra/security/src/jvmMain/kotlin/jwt/JwtGenerator.kt:276`). Options:
- **A (recommended):** an additive method in `ultra/security`, e.g. `JwtGenerator.addClaims(token, claims)`: verifies
  the realm's token, adds `funktor:sid` / `funktor:sv` (and the realm, see below), refuses to overwrite any claim the
  token already has, re-signs. No app changes. Touches `ultra/security`, which is outside this track's list.
- B: `generateJwt(user, selectedOrg, session: JwtBuilder.() -> Unit)`: a breaking change for every realm; a realm
  that forgets to apply it mints tokens without `funktor:sid`, which Q2 then refuses (fails closed, but late).
- C: the realm re-mints with `createJwt(extractUser, extractPermissions) { copy claims }`: loses any numeric or
  object claim an app adds. Not recommended.

**Q2. A token without `funktor:sid`.** Refusing it is the stronger choice: with a compromised key an attacker
would otherwise forge sid-less tokens with any expiry and bypass revocation altogether, which is the case this
ticket exists for. But it breaks a test fixture design: seven `funktor/all` specs mint tokens directly with
`jwt.createJwt(...)` against an app that installs funktor auth (`StoredParamMigrationE2eSpec`,
`InsightsVaultBindValuesSpec`, `DriverErrorsLeakE2eSpec`, `ForeignIdLookupE2eSpec`,
`InsightsDatabaseGraphBackendsSpec`, `OrgIsolationE2eSpec`, `GlobalLocksE2eSpec`). It also refuses any token an app
mints outside its realms, and every token live at the upgrade (users sign in once more). Options:
- **Refuse (recommended)**: those specs get a helper that issues a session-backed token (a session row plus the
  claims), and the upgrade note says every user signs in once more.
- Accept until it expires, refuse only on refresh: no forced sign-in, but no containment of a key compromise.

**Choices of the implementer** (accepted by the maintainer 2026-12-02):
- The JWT also carries the realm (`funktor:realm`), so the per-request check looks the row up per realm, as
  `SessionStore` already does. The row's owner must equal the token's user.
- The per-request check sits inside `jwtCaller` (`funktor/rest`, `auth/jwtCaller.kt`), after `validate`, through an
  optional kontainer seam that funktor auth fills; so custom `validate` lambdas are covered too. API keys untouched.
  A refused session falls through to anonymous as today; a 401 then carries the reason.
- The 401 carries the reason twice: an error message whose text is exactly `session_ended` or `session_stale` in the
  `ApiResponse` envelope (both clients read the body; the TS `HttpResponse` has no headers, and a cross-origin
  header needs `Access-Control-Expose-Headers` in every app), and `WWW-Authenticate: Bearer error="invalid_token",
  error_description="session_ended"` for other clients.
- A stale (not ended) session is still accepted on refresh and sign-out only (a route attribute), so the client can
  recover or leave.
- The session row is created BEFORE memberships are read, and refresh reads the row's version before re-deriving
  them, so a bump that lands in between makes the new token stale instead of being lost.
- The bump seam: an interface in `funktor/core` that `OrgMembersStorage` calls on add, remove and save, filled by
  funktor auth; saas keeps no dependency on auth. The bump is one update per user over all their session rows
  (Karango one AQL `UPDATE`, Monko one `updateMany` with `$inc` through `driver.sanitisingErrors`).
- User agent and IP reach `issueSignIn` through a coroutine context element set by the auth API handlers, so no
  public signature changes for them.
- The cache and the touch debounce live in a zero-dependency singleton (kontainer: a singleton with a dynamic
  dependency is rebuilt per request).

## Implementation notes (2026-12-02)

Server:
- `ultra/security/src/jvmMain/kotlin/jwt/JwtGenerator.kt:276` `addClaims(token, claims)`: verifies, refuses an
  overwrite, signs with the current key (Q1).
- `funktor/auth/src/jvmMain/kotlin/SessionJwtClaims.kt`: `funktor:sid`, `funktor:sv` (JSON number), `funktor:realm`;
  `SessionClaims.of(payload)` null when any is absent or malformed.
- `funktor/auth/src/jvmMain/kotlin/domain/AuthRecord.kt` `Session`: `tokenHash` (non-null), `token` null,
  `permissionVersion: Long = 0`, `deviceFingerprint` removed (an old row carrying it loads: Slumber ignores the field).
- `funktor/auth/src/jvmMain/kotlin/SessionStore.kt`: `create` returns the raw id plus the row; `getById` hashes
  (`findByRawToken`); `getFresh` bypasses the cache; `touch(session, now, interval)`; `extend`; `revokeOwned`
  (looked up among the owner's rows only); `bumpPermissionVersion`; `Null.isEnabled = false` means sessions off.
  `SessionCache` is the dependency-free singleton (cache entries, touch debounce, pruning past 10 000 entries).
- Bump write (recorded choice): one statement per user over all their session rows, realm optional:
  `KarangoAuthRecordsRepo.kt:237` AQL `UPDATE r WITH { permissionVersion: r.permissionVersion + 1 }`;
  `MonkoAuthRecordsRepo.kt:246` `updateMany` + `$inc` through `driver.sanitisingErrors`. Touch and extend are partial
  updates (`:259` / `:263`), never a whole-row save, so a cached row written back cannot undo a bump; Monko's extend
  moves the `_ttl` Date copy with `expiresAt`.
- `funktor/rest/src/jvmMain/kotlin/auth/JwtSessionCheck.kt:21` the optional hook; `jwtCaller.kt:56` runs it after any
  `validate`; refused -> falls through, verdict in `call.refusedSession`; stale accepted only on routes with
  `AcceptsStaleSessionKey` (refresh, sign-out). `respond.kt:61`: the 401 names the code first in the envelope and in
  `WWW-Authenticate: Bearer error="invalid_token", error_description="<code>"`.
- `AuthSystem.kt:173` `checkSession` (sessions off: Live; no claims or unknown realm: Ended); `AuthRealm.kt:295`
  (row missing or another user's: Ended; version differs: Stale; Live: debounced touch, failures only logged).
- `AuthRealm.kt:361` `createSession` before memberships are read; `:384` `withSession` revokes the row when no
  session results (OrgSelectionRequired, an error); `:999` claims added after `generateJwt`.
- `AuthRealm.kt:808` refresh: row read fresh, owner checked, cap checked, version read before re-deriving
  memberships, row extended to min(now + sessionLifetime, createdAt + sessionMaxLifetime). `RealmTokenConfig`
  gains `sessionMaxLifetime: Duration? = null`.
- `AuthSystem.kt:187` `permissionsChanged(realm?, userId)`; `funktor/core/.../security/PermissionsChangedListener.kt`
  filled by `AuthPermissionsChangedListener`; `OrgMembersStorage.kt:74,107,116` call it after save / add / remove.
- `EmailAndPasswordAuth.kt:701` set password ends the other sessions (the caller's from `AuthCallContext`), `:851`
  reset ends all; `AuthRealm.kt:573` retirement ends all (and drops them from the cache).
- `AuthCallContext.kt`: user agent, IP and the caller's session id via the coroutine context, set in the auth API.
- `AuthUserApi.kt`: `DELETE /auth/{realm}/session` (stale accepted), `DELETE /auth/{realm}/sessions/others`,
  `GET /auth/{realm}/sessions`, `POST /auth/{realm}/sessions/end`; the token's realm must equal the URL's.
- `index_jvm.kt:76` `withoutSessions()`; `useKarango()` / `useMonko()` switch Vault sessions on (`:81`).

Clients:
- Kraft `funktor/auth/src/jsMain/kotlin/AuthSessionPlugin.kt` `FunktorAuthSession` (ktor client plugin; only for the
  session's own token; resend once; never for the refresh request) and `AuthState.refreshStaleSession` (one shared
  refresh; 401/403 ends the session, transport errors change nothing), `sessionEnded`, `signOut()` (server too).
  Demo apps install it.
- TS `ultra/codegen/src/main/resources/ts/runtime/auth.ts` `sessionRefusal`, `authTransport(inner, session,
  { refresh, onSessionEnded })`. Recorded choice: on `session_ended` the default is `session.signOut()` (the server
  ended the session; this is not a guess about app policy, unlike a failed scheduled refresh, which `refresh.ts`
  still leaves to the app); an `onSessionEnded` callback replaces it. Demo `sdkgen-app/src/sdk.ts` wired.

Tests and evidence:
- RED first: `JwtAddClaimsSpec` (compile RED: no `addClaims`), TS verify (compile RED: no `sessionRefusal`, no third
  `authTransport` argument). The other new specs were written against the new API (no old code to be RED against);
  each guard was proven by a mutant instead.
- Mutants (each RED for the named test, restored with cp + cmp, `git status` clean of them):
  addClaims overwrite check removed / verify skipped; jwtCaller check removed; stale-route acceptance removed;
  realm version comparison removed; realm owner check removed; refresh not checking the row; refresh owner check
  removed; cap ignored; `permissionsChanged` not dropping the cache; TS dedupe / generation check / ended handling
  removed; Kraft stale branch / ended branch / dedupe / own-token check removed.
- Database run (2026-12-02, after the databases came back). Fixes, each from a test that failed for its reason:
  - `FunktorApiSpec` (shared by twenty specs) minted tokens with `realm.generateJwt`: no session, 401. Now through
    `realm.issueSignIn` (a sign-in, as production).
  - `B2bMembersApiTest`: the stale-token cases got 401 `session_stale` instead of reaching B2bMembersApi's own
    database checks. They now model a change on ANOTHER instance (database bump, this instance's cached row still
    warm: `otherInstance` + `prime`), so the second layer is still what refuses them inside the cache window; after
    the window the token is 401 `session_stale` (new assertion). A self-removal on this instance is `session_stale`.
  - Session e2e: a user of two orgs gets `OrgSelectionRequired` (helper now selects the org); lifetime assertions
    were exact to the second against a running clock (one flaky failure on Monko): now a before..after range, the
    cap against the row's own `createdAt` (also in `AuthRealmSessionSpec`).
  - Storage spec: expiry tested with a row expired at birth (the storage reads the kontainer's clock, not the spec's).
  - New e2e: the self-service endpoints act only in the token's realm (list, end one, sign out others: 403).
- Database mutants (each RED for the named tests, restored by cp + cmp, `git status` clean):
  - bump not written (Karango `+ 0`, Monko `$inc 0`): storage bump / touch / extend tests on both backends, e2e
    membership and `permissionsChanged` tests on both;
  - Vault `revokeOwned` ignoring the owner: storage revokeOwned test, e2e "another user's session id ends nothing";
  - end-session API realm check removed: e2e "act only in the token's realm" on both;
  - touch / extend overwriting the version (both backends): the two "never undoes a bump" tests;
  - Monko `_ttl` not moved with `expiresAt`: the Monko extend test;
  - `revokeAllForUser` ignoring `except`: the storage except test on both;
  - the `jwtCaller` check removed: 14 of 20 e2e cases per backend.
- XML counts against the databases (clean runs after all fixes): funktor/auth jvm 347/0/0 (28 specs, incl.
  SessionStoreVault Karango 11 + Monko 11); funktor/all jvm 465/0/0 (37 specs, incl. SessionRevocation Karango 20 +
  Monko 20); funktor/saas jvm 58/0/0; funktor/cluster jvm 168/0/0; funktor-demo/server 57/0/0; funktor/rest jvm
  132/0/0; funktor/auth js 44/0/0. Karango and Monko module suites not run: their code is untouched.
- Open point 1, `OrgMembersStorage.Vault` per request: checked against ultra/kontainer/CLAUDE.md. It holds no state of
  its own (the repo singleton and the listener list), so the promotion to semi-dynamic is correct and costs one small
  object per request that uses it; noted in its KDoc. Kept as is.
- Open point 2, the Kraft plugin against a real server: not possible in the Karma setup (no module starts a JVM
  server for browser tests; the demo apps have no browser tests). The body reading is a property of the ktor client
  pipeline (the default SaveBody plugin saves the body for every engine), which the MockEngine spec runs in a real
  browser; `the body stays readable for the caller after the plugin read it` pins it.
- XML counts (clean runs, 2026-12-02, see History for the database run): ultra/security jvm 223/0/0; funktor/rest jvm 132/0/0 (JwtSessionCheckSpec 6);
  funktor/auth js 44/0/0 (AuthSessionPluginSpec 7); funktor/auth jvm DB-free specs AuthRealmSessionSpec 10/0/0,
  SessionStoreCachedSpec 10/0/0; TS verify all passed (21 new session checks). Compile sweep (JVM + JS) clean.
- Docs: `auth.astro` (Sessions and revocation, lifetimes, own sessions, upgrade), `rest.astro`, mirror
  `funktor.md`; `pnpm astro build`: 119 pages, no errors.

## Gate round 1 fixes (2026-12-02)

| # | Sev | Finding | Fix | Test (RED first, or the mutant that kills it) |
|---|---|---|---|---|
| 1 | MAJOR | `Cached.getById` never replaced a dead entry: after 30 s every request read the database | dead entry removed, the read caches anew (`SessionStore.kt`, `getById`) | Cached spec: positive and negative third lookup from memory (RED first) |
| 2 | MAJOR | a token refreshed elsewhere judged Stale by an older cached row | token newer than the cached row: `getFresh` (which replaces the cached row); Stale only when row > token; token > fresh row: Ended (`AuthRealm.checkSession`) | unit: two instances sharing the store (mutants R5, R6, R7) |
| 3 | MAJOR | the realm-less bump scanned the auth records | persistent index (`ownerId`, `_type`) on both backends; a NEW index, created by ensure at start (one statement per user kept) | existing bump tests on both backends (no behaviour to mutate) |
| 4 | MINOR | a concurrent miss re-cached a revoked or pre-bump row | `SessionCache` forget epoch, per owner and per key, read before the database read, checked before the put | Cached: overtaken read by a bump / by a revoke (RED first; R2) |
| 5 | MINOR | a member bump lost on cancellation | listener under `NonCancellable` (members and org saves) | not mutation-testable without a cancellation seam; noted |
| 6 | MINOR | TS: a stale answer to the refresh itself deadlocked | the refresh's own request is never refreshed or ended | TS (RED first; T1) |
| 7 | MINOR | TS: ended / stale not checked against the token sent | generation and token captured before the send; a late stale answer is resent with the current token of the same user, no refresh | TS (RED first; T2, T5, T6) |
| 8 | MINOR | TS: `onSessionEnded` twice | once per session generation | TS (RED first; T3) |
| 9 | MINOR | TS: any non-2xx refresh ended the session | only 401 / 403 | TS (RED first; T4) |
| 10 | MINOR | Kraft: a late stale answer not resent | resent with the current token when the sent one was this session's (former tokens kept per user only, cleared on sign-out and user change) | Karma (RED first; K1, K2) |
| 11 | MINOR | sessions silently off with a custom adapter or Deps | `SessionStore.Unconfigured` (module default, and the Deps default) stops an app WITH REALMS at start with a clear message; `withoutSessions()` opts out; `Deps.sessionCache` defaults to one process-wide cache. An app without realms is not asked (it issues no sessions; `funktor()` always installs auth) | unit (R15) |
| 12 | MINOR | `sessionChecked` failed open without a kontainer | refused (Ended) | rest spec (R16) |
| 13 | MINOR | ordering guards untested | org fixture realm bumping while memberships are read: the token minted at sign-in and at refresh is Stale | unit (R8: version re-read at mint; R9: row created after the memberships) |
| 14 | MINOR | KDoc on oversized ids false | length checked in `Cached` too | Cached (RED first; R3) |
| 15 | MINOR | touch debounce recorded before the write | recorded after `inner.touch` returns | Cached (RED first; R4) |
| 16 | MINOR | `origin.remoteHost` | `origin.remoteAddress`; behind a proxy the client's only with ktor's forwarded-headers plugin (KDoc) | none (information only) |
| D1 | decision | org changes | `OrgsStorage.Vault.save` bumps every live member through the listener | e2e both backends (R17) |
| D2 | decision | sessions-valid-after stamp | `AuthRecord.SessionCutoff` (newest counts, lives `sessionLifetime`), cached like the row; written BEFORE revoking by password change / reset (`endSessionsOf`), after the record sweep by retirement; checked per request (row created at or before it and not the kept one: Ended), at refresh, and after a new row exists (credential checked at or before it: the row goes, the sign-in is refused); credential times: sign-in, sign-up, activation (before the provider), select-org (the sign-in's check time on the selection token since round 2; its creation in round 1, which missed a reset in between) | unit (R10, R11, R12, R13); storage both backends (newest, scoped, expired) |
| D3 | decision | cap | `RealmTokenConfig.maxSessionsPerUser = 50`; after a sign-in that issued a session, the user's least recently used (`lastSeenAt`) beyond the cap end, never the new one | unit (R14); e2e both backends (R18) |

Counts after round 1 (XML, clean runs): funktor/auth jvm 367/0/0; funktor/auth js 46/0/0; funktor/rest jvm 133/0/0;
funktor/saas jvm 58/0/0; funktor/cluster jvm 168/0/0; funktor/all jvm 469/0/0 (session e2e 22 + 22);
funktor-demo/server 57/0/0; TS verify all passed (28 session checks). Docs: page and mirror (cut-off, cap, org changes,
cache window, upgrade notes); `pnpm astro build` 119 pages, no errors.

Red-team additions (round 3): an app wired without a store or opt-out (it must not start); a cancelled password
change or reset (the stamp must follow the write); an org save racing another save (the lost-update residue).

Red-team additions: the reset / password-change race (a sign-in whose credential check ran before the change) is now
closed by the cut-off; scenarios to try: a sign-in, SSO or select-org racing a reset on two instances; a cut-off
inside the 30 s window of another instance; evicting another user's session through the cap; a stale answer to the
refresh request; a late answer after the user switched account on the same browser.

## Gate round 2 (2026-12-02)

Implementation NOT clean (1 MAJOR, 9 MINOR), security CLEAN (12 MINOR). Two rounds without a clean one; the maintainer:
"Fix all, round 3 (Recommended)": the MAJOR and every MINOR with a clear fix in one batch, then round 3 at the top
level. Security finding #2 (the setPassword race) becomes its own ticket at the maintainer's request: ULTRA-00378
(password writes race a reset); NOT fixed here.

Master merged first (ULTRA-00372 entity-cache write marks, ULTRA-00374, ULTRA-00103), no conflicts. Entity cache and the
hand-written statements: the only reader of the per-request entity cache is `RefCodec` (Ref resolution,
`getOrPutAsync`); `findById`, the cursors and Monko `findStored` only put into it. Every session and cut-off read
(`findByTokenHash`, `findAllByOwner`, `getFresh`, `cutoffOfFresh`) is a find that queries the database, and no auth
record is reached through a `Ref`. On Karango the hand-written `UPDATE ... RETURN NEW` even refreshes the entry. Pinned
by `SessionStoreVaultBaseSpec` "after the hand-written writes, every session read in the same kontainer sees them" on
both backends (the row is in the entity cache before the writes).

| # | Finding | Fix | Test / mutant |
|---|---|---|---|
| M1 (impl M1, sec 1) | select-org used the selection token's creation time | `OrgSelectionToken.credentialCheckedAt` (written by the sign-in, threaded through `resolveSignIn`), used by `selectOrg`; old rows fall back to `createdAt` | unit (check T0, reset T1, token T2: refused) + e2e both backends via a memberships hook (S1, S1e) |
| m1 (sec 3) | `<` in the cut-off comparisons | `<=` in `SessionCutoff.ends` and at sign-in; KDoc and docs: only as tight as the instances' clocks agree (next to the 30 s window) | unit "at the very instant" (S2, S3) |
| m2 (sec 6) | the stamp could be cancelled away from the password write | `endSessionsOf` directly after the password write (set and reset), under `NonCancellable`; a failed stamp still revokes, then rethrows | unit (S4) |
| m3 (sec 7) | refresh ignored a failed extend | `sessionEnded()` when `extend` answers false | unit (S5) |
| m4 (sec 7) | orphan rows | the row goes when the stamp read throws; eviction failures logged and swallowed; the OrgSelectionRequired revoke under `NonCancellable` | unit (S6, S7) |
| m5 (sec 9) | every org save bumped, one by one | only when a token-carried field changed (all but name, slug, stamps); one statement for all members (`ownerId IN`), one cache pass (`SessionStore.bumpPermissionVersion(realm, Set)`, `PermissionsChangedListener(Set)`); listeners continue past a failure and rethrow the first; `OrgsStorage.Vault` with listeners and no members repo FAILS at construction (`require`) | e2e rename (S8); batch bump on both backends |
| m6 (sec 12) | check-then-put race | re-checked after the put, the entry taken back | no deterministic test (a race between two map calls); not mutation-checked |
| m7 | retirement e2e | asserts the cut-off exists | e2e |
| m8 (sec 4) | cut-off races untested per path | a provider that stamps while it checks: sign-in refused, sign-up and activation sign nobody in; select-org via the memberships hook; two cut-off cases in the Cached spec (forget, TTL replacement) | unit; Cached |
| sec 5 | optional credential time | `issueSignIn(user, credentialCheckedAt)` required | compiler |
| sec 8 | `Unconfigured` relied on the start check | fails closed on its own: `isEnabled = true`, `create` throws the start-up message, tokens Ended | unit (S9) |
| m9 (sec 10) | Kraft: late scheduled refresh, lost refresh | `refreshScheduled` drops an answer for a session that changed; after `refreshStaleSession` the request is resent whenever the current token differs from the one sent and was this session's | Karma (RED first; K3, K6) |
| sec 11 | Kraft handler twice; absent user ids; refresh KDoc | custom `onSessionExpired` once per session; two absent user ids are not one user (Kraft and TS); KDoc: the refresh must send before its first `await` | Karma, TS (RED first; K4, K5, T7) |
| sec 12 | session ids rendered | `Created` and `SessionClaims` `toString` without the id; the Cached revoke KDoc corrected | unit (S10) |
| style | | `SessionCache.clear()` internal; imports sorted in `AuthSystem.kt` and both repos | |

Mutants round 2 (each RED for the named test, restored by cp + cmp): S1 select-org on the token's creation time (unit,
e2e both backends); S2 / S3 `<` instead of `<=` (sign-in, `ends`); S4 a failed stamp skips the revocation; S5 refresh
ignores a failed extend; S6 orphan row on a failed stamp read; S7 eviction failure fails the sign-in; S8 every org save
bumps (e2e rename, both backends); S9 `Unconfigured` off; S10 claims render the id; K3 scheduled refresh not dropped; K4
custom handler on every answer; K5 / T7 absent user ids as one user; K6 no resend after a lost refresh. Not
mutation-checked: m6 (no deterministic seam for the race between two map calls).

Counts after round 2 (XML, clean runs after the mutants): funktor/auth jvm 383/0/0, js 50/0/0; funktor/rest 133/0/0;
funktor/saas 58/0/0; funktor/cluster 168/0/0; funktor/all 518/0/0 (session e2e 24 + 24, EntityCacheCoherence 39);
funktor-demo/server 57/0/0; TS verify all passed. Repo-wide compile sweep (JVM + JS): no errors. Docs build: 119 pages.

## Gate round 3 (2026-12-02): CLEAN; the last batch

Round 3 CLEAN on both charters (0 CRITICAL, 0 MAJOR). Maintainer, verbatim: "Start check for every app (Recommended)":
drop the realms condition from the start check; every app with funktor auth must configure a session store or call
`withoutSessions()`; a realm-less app fails at start with the message.

| # | Finding | Fix | Test / mutant |
|---|---|---|---|
| N2 / sec 1 | start check only with realms | `requireSessionsConfigured` for every app; `SessionStore` KDoc line on `Unconfigured` corrected (sec 2) | e2e: a realm-less app without a store does not start and names the message; with `withoutSessions()` it starts and its own tokens work (U1) |
| found | the start check never stopped an app | the new e2e was RED against the round-2 code: the lifecycle only LOGS a failing `OnAppStarting` hook ("hook failed!") and starts anyway, unless it throws `AppStartException`. `AuthSystemAppHooks` now wraps the check's failure in `AppStartException`. The round-1 and round-2 claims "does not start" were true only of `requireSessionsConfigured` itself, not of the app (the duplicate-realm check beside it has the same shape: ULTRA-00379, start-findings collector, makes it stop the start) | e2e (RED first; U0) |
| N1 | password write and stamp separable | one `withContext(NonCancellable)` around the password write and `endSessionsOf`, in set and reset | no cancellation seam; not mutation-checked |
| N3 / sec 3 | org bump compared with the caller's value only | compares the row read before the save with the row read back after it; KDoc on the lost-update residue | no deterministic seam for the concurrent save; not mutation-checked |
| N4 | one Karango statement for every member | chunks of 200 owners per statement, each with its own conflict retries; continues past a failing chunk and rethrows the first | storage: 450 owners (U6) |
| sec 3 | the Karango bump decoded every bumped row | `COLLECT WITH COUNT INTO n RETURN n`: a count, no rows, no entity-cache traffic | storage: the count (U5) |
| N5 | the stamping provider did not catch a late check time | it advances the clock after the stamp as well | U2 sign-in, U3 sign-up, U4 activation: check time taken after the provider, each RED |
| N6 | TS: no resend after a lost refresh | after a false `refreshOnce`, resend once when the token changed and the user is the same non-null user (as Kraft) | TS (RED first; T8) |
| sec 3 | the `OrgsStorage` `require` runs per request in custom wiring | said in its KDoc (kept at construction) | |

Mutants of the last batch (each RED for the named test, restored by cp + cmp): U0 the start check only logged; U1 the
start check only with realms (both the realm-less e2e); U2 / U3 / U4 the check time taken after the provider for
sign-in, sign-up, activation; U5 the Karango bump counting nothing; U6 only the first chunk bumped; T8 no resend after a
lost refresh. Not mutation-checked: N1 (no cancellation seam), N3 (no deterministic concurrent-save seam).

Counts after the last batch and the second master merge (7e187155; XML, clean runs): funktor/auth jvm 385/0/0, js
50/0/0; funktor/rest 133/0/0; funktor/saas 58/0/0; funktor/cluster 168/0/0; funktor/all 521/0/0 (incl.
SessionsStartCheck 1, SessionsOptOut 1); funktor-demo/server 57/0/0; TS verify all passed; compile sweep (JVM + JS) no
errors. Docs build: 119 pages.

## Delta review of the last batch (2026-12-03): CLEAN, 4 MINOR, fixed

The maintainer decided a start-findings collector, ULTRA-00379: every startup check reports into one service and one gate
throws one `AppStartException`; the duplicate-realm check moves there.

| # | Finding | Fix | Test / mutant |
|---|---|---|---|
| D1 | a partly failed bump left this instance's cache | `AuthSystem.permissionsChanged`: `try { bump } finally { forget }`; `OrgsStorage.Vault` KDoc: a failed bump is thrown, not retried, and is repaired with `authSystem.permissionsChanged(null, memberIds)`, not by saving again | unit (V3) |
| D2 | the session start check could be hidden | it runs FIRST and wraps any `Throwable` (cancellation rethrown) in `AppStartException`; KDoc: the duplicate-realm check is only logged today, ULTRA-00379 makes it stop the start | unit: duplicate realms and no store still stop the start (V4) |
| D3 | the non-cancellable blocks were unbounded | `RealmTokenConfig.sessionWriteTimeout` (30 s) around the password write with its session end and inside `endSessionsOf`; `PERMISSIONS_CHANGED_TIMEOUT` (30 s) per listener in the saas storages; past the bound an ordinary error | unit: a hung cut-off write (V1); saas: a hung listener, and every listener hears past a failing one (V2) |
| D4 | an over-long KDoc line in `OrgsStorage` | wrapped | |

Delta mutants (each RED for the named test, restored by cp + cmp): V1 `endSessionsOf` unbounded; V2 listeners unbounded;
V2b listeners stop at the first failure; V3 no forget after a failed bump; V4 the duplicate-realm check first. Counts
(XML, clean runs): funktor/auth jvm 388/0/0; funktor/saas 60/0/0 (PermissionsChangedNotifySpec 2); funktor/all 521/0/0;
funktor-demo/server 57/0/0.

## Short check of aec078e0 (2026-12-03): CLEAN, 3 MINOR on the timeouts, fixed

| # | Finding | Fix | Test / mutant |
|---|---|---|---|
| E1 | set and reset had two budgets (outer around write + end, inner in `endSessionsOf`): up to twice the bound, and a slow success reported as "took longer" | one budget per step: `writePasswordAndEndSessions` bounds the password write alone, `endSessionsOf` keeps its own bound; a slow success is a success | unit: write 700 ms + end 700 ms with a 1 s bound succeeds (RED first; W1) |
| E2 | the bound on the password write untested | a hung write fails within the bound; the sessions are ended anyway (the write may still land), and a `SECURITY:` line says whether that worked ("NOT ended (operator action: end them)" otherwise), no secrets | unit: hung write (RED first; W2, W3) |
| E3 | validation and visibility | `sessionWriteTimeout` must be positive (init); `PERMISSIONS_CHANGED_TIMEOUT` internal and fixed (30 s, not configurable), its KDoc: a bump that needs longer fails part-way and is repaired with `permissionsChanged` | unit (validation) |

Counts (XML, clean runs): funktor/auth jvm 391/0/0; funktor/saas 60/0/0; funktor/all 521/0/0; funktor-demo/server
57/0/0.

## Quick look of 56ab61e8 / 2bcbe642 (2026-12-03): CLEAN, 4 MINOR, fixed

| # | Finding | Fix | Test / mutant |
|---|---|---|---|
| F1 | a written password whose session end then fails or times out was rethrown without a word: the certain case, worse than the maybe | a `SECURITY:` line "the password was written, and the user's sessions were NOT ended (operator action: end them)" with the cause, then rethrow | unit: write ok, cut-off fails (RED first); mutant: drop the line, RED |
| F2 | `sessionWriteTimeout` KDoc did not say the bound is per step | it applies to EACH of the password write and the session end; a password change can take up to twice the value | KDoc only |
| F3 | only a timed-out write ended the sessions; any other failure of the write may land just the same | any failure of the write ends the sessions (the kept one kept), logs whether that worked, and rethrows the original untouched (a cancellation, not expected under `NonCancellable`, too, after the sessions end). The helper's KDoc names the residue: a write that lands after the cut-off, while a sign-in with the old password between the cut-off and the landing keeps its session; ULTRA-00378 (auth generation, conditional writes) removes it | unit: write fails with a non-timeout error, sessions end, error rethrown (RED first); mutant: no session end on that path, RED |
| F4 | the log lines were untested | a capturing log: the hung-write test asserts "were ended"; a hung write whose session end fails asserts "were NOT ended (operator action: end them)" | unit; mutant: swap the ended / NOT ended message, 3 tests RED |

Counts (XML, clean runs): funktor/auth jvm 394/0/0 (391 + 3 new); funktor/saas 60/0/0; funktor/all 521/0/0;
funktor-demo/server 57/0/0. Mutants restored from a backup, checked with cmp.

## Delta look of ae593d77 (2026-12-03): CLEAN, 2 MINOR, fixed

| # | Finding | Fix | Test / mutant |
|---|---|---|---|
| G1 | the hash ran inside the write lambda: a failing hasher ended sessions and logged "may be written" | set and reset hash BEFORE the helper; only the insert is inside the write | unit for set and for reset: a failing hasher ends no session and writes nothing (RED first); mutants: the hash back inside, for set and for reset, each RED |
| G2 | `endSessionsOf` can fail on the stamp after a successful revoke, so "were NOT ended" may be untrue | the wording is "may NOT have been ended (operator action: end them)"; tests expect it | unit (RED first on the old wording) |

Counts (XML, clean runs): funktor/auth jvm 396/0/0 (394 + 2 new); funktor/all 521/0/0; funktor-demo/server 57/0/0
(funktor/saas does not touch the password flows). Mutants restored from a backup, checked with cmp.

## Full suite on 695660cf (2026-12-03): 1 failure, fixed

`TsRuntimeSpec` "every declared requirement matches what the module actually imports > Auth": `auth.ts` imported
`login.ts` (for `SignInResult`) and `apiResponse.ts`, but `TsRuntime.Module.Auth.requires` declared only `Http`, so an
SDK asking for Auth without Login would not compile. The full suite run was the RED.

Fix (the preferred route): `SignInResult` and `OrgChoice` move to `auth.ts`, which already owns `SignedIn`; `login.ts`
re-exports them, so imports from `login.ts` keep working. `auth.ts` no longer imports `login.ts` (no Auth to Login
cycle); `Auth.requires` is `Http, ApiResponse` (the envelope types the refresh call, type only), still deliberately not
Client.

Counts (XML, clean run): ultra/codegen 331/0/0 (TsRuntimeSpec 48/0/0); TS verify all passed (11 fixtures). funktor
auth and Kraft auth not rerun: the change is in the codegen TS runtime only.

The track's regular test runs: funktor/auth jvm (and js when Kraft auth changes), funktor/rest, funktor/saas,
funktor/all, funktor-demo/server, ultra/security, and from now on `:ultra:codegen:test` with `:ultra:codegen:tsVerify`.

## Proposed red-team scenarios (for the auth red-team ticket)

1. Forge with a stolen signing key: a token without `funktor:sid`, with a guessed sid, with a sid of another realm.
2. Take Alice's sid claims into a token for Bob (owner check), or into a token for another realm.
3. Launder: refresh a token whose session was revoked, expired, capped, or belongs to another user; refresh via
   another realm's URL.
4. Race a bump: change membership between sign-in's row creation and minting, and between refresh's row read and
   minting; the token must end stale.
5. Cache window: revoke on instance A, use the token on instance B inside and after `sessionCacheTtl`.
6. Stale abuse: use a stale token on every route type (SSE, plain ktor routes using `call.user`, public routes).
7. End-session IDOR: end another user's session by `_key`, by `_id`, by a foreign collection id.
8. Touch and extend writes racing a bump or a revoke (lost update, resurrected row).
9. Session list disclosure: does the list ever leak the id or hash, or other users' rows.
10. Client loops: a server answering stale to refresh; concurrent stale storms; a refresh landing after sign-out.

## Changelog text

Breaking:
- funktor auth: sessions are revocable. Every sign-in creates a session row; the JWT carries `funktor:sid`,
  `funktor:sv` and `funktor:realm`. A token without a session id is refused (401 `session_ended`): every user signs in
  once after the upgrade, and tokens an app mints itself with `createJwt` are refused (use a sign-in, or
  `withoutSessions()`).
- funktor auth: `AuthRecord.Session` stores `tokenHash` only and has no `deviceFingerprint`; `SessionStore` API
  reshaped (`create` returns `Created`, `touch(session, now, interval)`, `extend`, `revokeOwned`,
  `bumpPermissionVersion`, `getFresh`).
- funktor auth: `AuthSystem.Deps` gains `sessions` and `sessionCache` (with defaults); `refreshToken` takes the
  session id; `issueSignIn` requires the credential check time.
- funktor core: `PermissionsChangedListener.permissionsChanged` takes a set of user ids; `SessionStore`
  `bumpPermissionVersion` too.
- funktor auth: an app with funktor auth and no session store (no `useKarango()` / `useMonko()`, a custom
  `AuthSystem.Deps` without a store), realms or not, does not start; `withoutSessions()` opts out.
- funktor auth: a new index on the auth records (`ownerId`, `_type`), created at start.

New:
- `JwtGenerator.addClaims(token, claims)` in ultra security.
- funktor rest: `JwtSessionCheck` runs in `jwtCaller` after `validate`; a 401 names `session_ended` or
  `session_stale` in the envelope and in `WWW-Authenticate`.
- funktor auth: `AuthSystem.permissionsChanged(realm, userId)`; saas membership changes and org saves call it.
- funktor auth: a sessions-valid-after cut-off on password change, reset and retirement: older sessions end, and a
  sign-in whose credential was checked before it creates no session.
- funktor auth: `RealmTokenConfig.maxSessionsPerUser` (default 50): a sign-in beyond it ends the least recently used
  session.
- funktor auth: `RealmTokenConfig.sessionWriteTimeout` (30 s) bounds the writes that end sessions.
- funktor auth: endpoints to sign out, sign out everywhere else, list own sessions, end one own session.
- funktor auth: `RealmTokenConfig.sessionMaxLifetime` (null = off); `withoutSessions()`.
- Kraft: `FunktorAuthSession` ktor client plugin; `AuthState.signOut()` ends the server session.
- TypeScript SDK: `authTransport(inner, session, { refresh, onSessionEnded })`, `sessionRefusal`.

Changed:
- funktor auth: refresh needs a live session, slides it by `sessionLifetime`, and mints the session's current
  permission version. A password change ends the user's other sessions, a reset all of them.


## Recommendations on the open questions (2026-11-06, for the maintainer)

1. **Default: `Vault`**, revocation on. A security control that is silently off is what this repo rejects, and no
   app is live, so the extra row per sign-in costs nothing to migrate. `Null` stays for tests.
2. **Device list: none for now.** Keep `userAgent` and `ipAddress` as information on the row; drop the "device"
   meaning of `deviceFingerprint` (keep or remove the field). A real "your devices" feature needs a client-generated
   id and gets its own ticket when wanted.
3. **No reuse:** one row per sign-in, pruned by the TTL. A list, when one exists, sorts by `lastSeenAt`.
4. **Self-service only:** a user revokes their own sessions ("sign out", "sign out everywhere else"). Revoking for
   others (org admins, super users) touches tenant isolation and gets its own ticket.
5. **Two lifetimes, the row wins:** the row's `expiresAt` is an absolute session lifetime (new
   `RealmTokenConfig.sessionLifetime`, default 30 days); the JWT stays short. `refreshToken` refuses when the row is
   gone or expired, which is what stops a refresh from laundering a token; it never extends the row. `touch` updates
   `lastSeenAt` only, debounced by `sessionTouchInterval`.

## Notes

- `AuthRecord.Session`'s KDoc and `SESSION_ID_CLAIM`'s were corrected on 2026-07-28 — both previously
  described this feature in the present tense as though it were wired.
- The `Cached` layer means a revocation is not instant: worst case is one cache TTL. That is a
  deliberate trade and should be documented wherever revocation is exposed to users.

## Note from ULTRA-00291 (2026-11-06)

The one-shot tokens are now stored as `tokenHash` (SHA-256, `domain/TokenHash.kt`) and looked up with
`AuthRecordStorage.findByRawToken`. `AuthRecord.Session` was left out on purpose: its `token` is the raw session id,
mirrored as the row's `_key`. When sessions are issued, decide whether the id is stored hashed as well (then the
`_key` cannot be the raw id), and use the same seam.

## History

- 2026-10-21: numbered ULTRA-00136 (was `docs/tasks/20260728-session-revocation-wiring.md`).
- 2026-11-30: coupling (permission version), default, devices, revocation and lifetimes decided by the maintainer;
  plan confirmed. Sequenced after wt/vault-small and ULTRA-00371.
- 2026-11-30: DESIGNED.
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implementer stopped before building: Q1 (how the claims reach an app-minted token) and Q2 (tokens
  without `funktor:sid`, which breaks seven `funktor/all` fixtures if refused) need a decision.
- 2026-12-02: maintainer decided Q1 (addClaims) and Q2 (refuse); built on wt/sessions (server, clients, docs).
  Database-backed specs not run: databases down. Status IN PROGRESS; strict gate next.
- 2026-12-02: databases back; all suites run, fixes and the database mutants recorded above. Still IN PROGRESS: strict
  gate next.
- 2026-12-02: gate round 1 (implementation 2 MAJOR, security 1 MAJOR, 13 MINOR): maintainer decided org-change bumps,
  the sessions-valid-after cut-off and the session cap; all fixed, mutation-checked, suites green. Round 2 next.
- 2026-12-02: gate round 2 (impl 1 MAJOR 9 MINOR, security clean 12 MINOR); maintainer: fix all, round 3 at the top
  level; the setPassword race goes to its own ticket. Master merged; all fixed in one batch.
- 2026-12-02: gate round 3 CLEAN on both charters; maintainer: start check for every app. Last batch done, master
  merged; delta review next.
- 2026-12-03: delta review CLEAN (4 MINOR), fixed; the duplicate-realm start check moves to ULTRA-00379.
- 2026-12-03: short check CLEAN with 3 MINOR on the timeouts, fixed (one budget per step).
- 2026-12-03: quick look CLEAN with 4 MINOR (F1 to F4: any failed password write ends the sessions, a failed
  session end after a written password is logged), fixed.
- 2026-12-03: delta look CLEAN with 2 MINOR (G1 hash before the write, G2 wording), fixed.
- 2026-12-03: full suite on 695660cf: TsRuntimeSpec found an undeclared Auth to Login import; the sign-in wire types
  move to auth.ts, `:ultra:codegen:test` joins the track's test runs.
- 2026-12-03: G1/G2 and the codegen fix checked by the coordinator; full suite on 695660cf 20 681 tests,
  1 failure (the codegen one, fixed in d65c7081: codegen 331 and tsVerify green); master merged into the
  branch, then funktor core / cluster / auth / saas / all, demo, codegen and monko green on the result
  (2 skipped); merged into master (e2532d04). CHANGELOG written. Red team: ULTRA-00380. Docs changed in the
  same branch (funktor auth and rest pages): no DOCS follow-up; ULTRA-00378 will change the cut-off
  internals, not the public API. DONE.
- 2026-12-03: DONE.
