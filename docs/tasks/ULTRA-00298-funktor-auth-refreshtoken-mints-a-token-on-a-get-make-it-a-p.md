# ULTRA-00298: funktor-auth: RefreshToken mints a token on a GET; make it a POST

> **Status (2026-11-08): DESIGNED.** The maintainer, 2026-11-08: "This should not be a GET request then." No
> decisions open; goes with or after ULTRA-00299 (every POST needs Content-Type application/json).
>
> **Part of:** ULTRA-00248 (Epic: Auth and sessions)

**Plan:** none. Recorded as a residual in the archived ULTRA-00185 (rest content type enforcement).
**Security-critical:** yes (CSRF hardening). Red team: the scenario goes into ULTRA-00187 (redteam sdk auth).

## Why this exists

`AuthApiClient.RefreshToken` is a `TypedApiEndpoint.Get` (`funktor/auth/src/commonMain/kotlin/api/AuthApiClient.kt:95`),
mounted in `AuthUserApi.kt:47`. It issues a fresh token. A GET should be safe: browsers send it cross-site without a
preflight, `SameSite=Lax` cookies ride along on top-level GETs, and caches and logs treat GET responses as shareable.
Today it is harmless, because the call needs an `Authorization` header that a foreign page cannot set. It stops being
harmless the day any ambient credential appears (a cookie, a proxy that injects auth).

## The work

- [ ] `RefreshToken` becomes a POST. Either it gets a body (an empty request object), or it stays bodiless once
      ULTRA-00299 gates bodiless POSTs. Without ULTRA-00299, a bodiless POST would bypass the Content-Type gate.
- [ ] Callers follow: `AuthApiClient.kt:152`, `AuthState.doRefreshToken` (`jsMain/AuthState.kt:398`), the generated TS
      SDK's auth runtime (regenerate, and diff the generated tree), and the docs, `llms/funktor.md` and the CHANGELOG
      (breaking).
- [ ] Audit: any other GET in funktor that changes state or issues a credential. List what was checked, even when
      nothing is found.

## Acceptance

- [ ] E2e: POST refreshes; GET on the same path no longer does (405 or 404, whichever the router gives; pin it).
- [ ] The Kraft `AuthState` refresh test still passes, and the TS SDK test does too.
- [ ] Mutation-checked: put back the GET mount, and the e2e goes red.

## Triage and plan summary for the maintainer (2026-12-10, routes track)

### Against master (a17b0c955)

| Item | State | Evidence |
|---|---|---|
| `RefreshToken` is a GET | OPEN | `funktor/auth/src/commonMain/kotlin/api/AuthApiClient.kt:99` (`TypedApiEndpoint.Get`, `/{realm}/refresh-token`); mounted at `AuthUserApi.kt:60`; client call `AuthApiClient.kt:181` |
| Precondition ULTRA-00299 (bodiless POSTs gated) | DONE (archived) | a bodiless POST without `Content-Type: application/json` answers 415; the clients always send the header |
| Callers | unchanged | `AuthState.kt:421` (`doRefreshToken`), the TS SDK's refresh runtime (`AuthTsContributor.kt:44`, `TsRuntime.Module.Refresh`), docs `llms/funktor.md:541` |
| Line references in this ticket | STALE | `:95`, `:152`, `AuthUserApi.kt:47`, `AuthState.kt:398` moved to the lines above |
| The audit of other state-changing GETs | OPEN | not done; part of the work |

The maintainer's decision stands ("This should not be a GET request then"). Since ULTRA-00136, a refresh also
recovers a stale token (`AuthUserApi.kt:66-67`), so the call matters more than when the ticket was written: it is the
one way a client gets a token with changed permissions.

### Decisions, the expensive-to-reverse first

**D1. What deployed clients see (expensive: a browser tab keeps an old bundle for hours or days).**
Example: an SPA loaded yesterday calls `GET /auth/{realm}/refresh-token` after the server moved to POST; the call
fails, the token runs out, the user is signed out mid-work.
- A: POST only, at once. Clean; old bundles fail until reloaded. Fine if no app is deployed yet (pre-1.0, 0.120.0).
- B: POST, and the GET kept for one release, deprecated, with a log line per use; removed in the next minor.
- Recommendation: A while no app is live; B as soon as one is. The first SaaS app is not live yet, so A.

**D2. Body (cheap).** Bodiless POST, now that ULTRA-00299 gates bodiless POSTs. Recommendation: bodiless.

**D3. The audit scope (cheap).** Every GET in funktor's API clients (16 `Get` endpoints in `commonMain`) checked for
state changes or issued credentials; the list goes into the ticket even when nothing is found.

What breaks: the wire path's method (CHANGELOG Breaking), the Kotlin client keeps its function name, the TS SDK is
regenerated; the docs table row (`llms/funktor.md:541`) and the docs page change (DOCS follow-up).

## History

- 2026-11-08: created.
- 2026-12-10: triage (still a GET; ULTRA-00299 done, so bodiless POST works; line refs updated) and plan summary
  (D1 deployed clients: POST at once while no app is live).
