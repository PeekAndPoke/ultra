# ULTRA-00299: funktor-rest: every POST needs Content-Type application/json, with a body or without

> **Status (2026-12-09): IN PROGRESS.** IN REVIEW: implemented on wt/routes, waiting for the review gate
>
> **Part of:** ULTRA-00251 (Epic: Funktor framework)

**Plan:** none. Recorded as a residual in the archived ULTRA-00185 (rest content type enforcement).
**Security-critical:** yes (CSRF). Red team: the scenario goes into ULTRA-00058 (redteam error disclosure) or the
red-team ticket that ULTRA-00185 fed. Decide on archive.

## Why this exists, and why "no body" doesn't make it unnecessary

The gate in `funktor/rest/src/jvmMain/kotlin/routing.kt:125` (`passesBodyContentType`) is not about parsing the body.
It forces a **CORS preflight**. A browser sends a cross-site request without asking first only when it is a "simple
request":
- the method is GET, HEAD or POST;
- the Content-Type, if there is one, is `text/plain`, `application/x-www-form-urlencoded` or `multipart/form-data`;
- there are no custom headers.

Requiring `application/json` makes every request that passes the gate non-simple. So a foreign page has to pass the
preflight, which means the CORS allowlist, before it can reach the handler.

A POST **without a body** is the textbook simple request: `fetch(url, {method: "POST", credentials: "include"})` from any
site arrives with no preflight. The gate hangs only on the two body-reading handlers (`routing.kt:263,294`), so
`ApiRoutes.post(uri): ApiRoute.Plain` (`ApiRoutes.kt:307`) is ungated. No such route exists today, but nothing stops one.
Two things make it reachable:
- `public()` routes with side effects, today;
- any ambient credential (a cookie), later.

PUT, PATCH and DELETE always preflight, whatever their headers. POST is the only state-changing method at risk, but one
rule for every unsafe method is simpler to reason about and to test.

This is established practice: OWASP's CSRF cheat sheet lists a required custom request header for APIs, and a
required non-simple Content-Type works the same way.

## The work

- [x] Gate on the METHOD, not on the handler. For every request that is not GET, HEAD or OPTIONS, require exactly one (done)
      `Content-Type: application/json` header (same rules as now: one line, no comma, wildcards refused), body or no
      body. It must be structural, in the one place every API route passes through, so a new route kind cannot miss
      it.
- [x] Clients always send the header on those methods, even without a body: (done)
  - the Kotlin `ultra/remote` client (`RemoteRequestImpl.kt:55`);
  - the generated TS SDK runtime;
  - the Vue/TS contributors that call `fetch` directly, if any.
- [x] `ApiRoute.Plain` POSTs and bodiless PUT/DELETE in the tree keep working through those clients. (done)
- [ ] Docs: the funktor-rest page and `llms/funktor.md`, one paragraph on the rule and why. CHANGELOG (breaking for (CHANGELOG proposed; docs: follow-up)
      hand-written clients that omit the header).

## Acceptance

- [x] E2e: a bodiless POST without the header is 415; with it, it passes. The same for DELETE and PUT. GET is not (done)
      affected.
- [x] E2e through the real Kotlin client and through the TS SDK test harness: bodiless POST and DELETE pass. (done)
- [x] Mutation-checked: put the gate back on the body handlers only, and the bodiless test goes red; let a missing (done)
      header through, and it goes red.

## Implementation (2026-12-09, wt/routes)

- `funktor/rest/src/jvmMain/kotlin/routing.kt`: `passesPhase1` became `passesPreConversionGates`: the phase-1
  caller-only rules (401), then `passesContentType` (415). Every HTTP handler (`handlePlain`, the inline `handle`,
  `handleWithParams`, `handleWithBody`, `handleWithBodyAndParams`) starts there, so the gate is on the METHOD:
  every request that is not GET, HEAD or OPTIONS needs exactly one `Content-Type: application/json` line (same
  rules as before: no comma, no wildcard, parameters such as `charset` fine), body or no body. The two separate
  calls in the body handlers are gone. SSE routes are GET and unaffected. Order kept: an unauthorized caller gets
  401 before 415, and still no entity is loaded for a refused request.
- Clients:
  - Kotlin `ApiClient` / `RemoteRequestImpl` (ultra/remote): no change. POST, PUT and DELETE already send
    `body ?: "{}"` as `application/json`; a typed bodiless DELETE sends the header with no body, and the e2e below
    shows it passes.
  - TS SDK runtime `ultra/codegen/src/main/resources/ts/runtime/client.ts` (coordinator's go of 2026-12-09):
    every method but GET, HEAD and OPTIONS sends `Content-Type: application/json`, and `{}` when there is no body,
    like the Kotlin client. `http.ts` untouched.
  - Test harness `funktor/testing/src/jvmMain/kotlin/AppUnderTest.kt`: the typed `request(route)` for `Plain` and
    `WithParams` routes sends `{}` as `application/json` on unsafe methods (before `setup`, which can override).
    Without it every existing e2e of a bodiless POST or DELETE would get 415. Also `AppUnderTest.client` is now
    public (was private), so a spec can drive a real `ApiClient` against the app; funktor/all has no ktor
    server-test dependency of its own. Both are changes in funktor/testing beyond the R1-5 grant: flagged.
  - No other code calls `fetch` directly.
- `ApiRoute.Plain` POSTs and bodiless DELETEs keep working through all three clients (e2e below).

### Test evidence

- `funktor/all/src/jvmTest/kotlin/ContentTypeProbeApi.kt` (new, registered in `index_testJvm.kt`): public routes, one
  per kind: plain POST, plain GET, DELETE with path params, PUT with a body, POST with an `EmptyObject` body.
- `BodyContentTypeSpec` (16, was 6), new container "Every method but GET, HEAD and OPTIONS needs Content-Type
  application/json, body or no body":
  - bodiless POST: no header 415, `text/plain` 415, `application/json` 200;
  - bodiless DELETE: no header 415, `application/json` 200;
  - PUT with a body: no header 415, `application/json` 200;
    (the route DSL has no bodiless PUT kind, so PUT is gated through a body route; the gate itself does not look at
    the body, see Q1 to Q3)
  - GET without the header: 200;
  - through the test harness (`request(route)`): bodiless POST and DELETE 200;
  - through the real Kotlin client (`ApiClient` + `RemoteRequestImpl` over the test engine): typed bodiless DELETE
    and `EmptyObject` POST answer 200 with their data.
- ts-verify (`:ultra:codegen:tsVerify`): a bodiless GET sends no Content-Type; bodiless POST, PUT, PATCH and DELETE
  send `application/json` and `{}`; HEAD and OPTIONS send neither.
- RED before: the new 415 cases for bodiless POST and DELETE fail against the old body-only gate (mutant Q1).
- Mutation check (cp backup, mutate, run, restore, cmp), `--tests io.peekandpoke.funktor.BodyContentTypeSpec`
  (honoured: the XML held only that spec, 16 tests):
  - Q1 gate back on the body handlers only → red (3 failures: bodiless POST without header, with `text/plain`,
    bodiless DELETE without header)
  - Q2 a missing header let through → red (2 failures: bodiless POST and DELETE without header)
  - Q3 DELETE counted as a safe method → red (1 failure: bodiless DELETE without header)
  - Q4 the test harness does not declare JSON → red (1 failure: the harness test)
  - Q5 TS client declares JSON only with a body → red (ts-verify: 4 FAIL, bodiless POST/PUT/PATCH/DELETE)
- Green (one run, 2026-12-09, MongoDB up): `:funktor:core:jvmTest` 800 / 0 / 0 (2 skipped), `:funktor:rest:jvmTest`
  138 / 0 / 0, `:funktor:testing:jvmTest` 4 / 0 / 0, `:ultra:codegen:test` 331 / 0 / 0, `:ultra:codegen:tsVerify`
  passed (11 fixtures), `:funktor:all:jvmTest` 701 / 0 / 0, `:funktor-demo:server:test` 57 / 0 / 0.

### Proposed CHANGELOG

- Breaking: funktor-rest: every request that is not GET, HEAD or OPTIONS must declare `Content-Type:
  application/json`, with a body or without; otherwise 415. Hand-written clients that send a bodiless POST, PUT,
  PATCH or DELETE without the header must add it. The Kotlin `ApiClient`, the generated TS SDK and `AppUnderTest`
  send it. (ULTRA-00299)
- Fixes: funktor-rest: a plain (bodiless) POST route was reachable by a cross-site simple request with no CORS
  preflight. (ULTRA-00299)
- Features: funktor-testing: `AppUnderTest.client` is public. (ULTRA-00299)

### Docs statements

- None made false: no page or LLM mirror describes the Content-Type rule. The ticket's docs item (one paragraph on
  the rule and why in the funktor-rest page and `llms/funktor.md`) is for the docs follow-up.
- `ultra/codegen/src/main/resources/ts/runtime/client.ts` had the only statement ("Content-Type only with a body");
  rewritten.

### Red team

- Per the ticket, the scenario (cross-site bodiless POST with an ambient credential) goes into ULTRA-00058 or the
  red-team ticket ULTRA-00185 fed; decide on archive.

### QUESTIONs

- QUESTION: the gate runs AFTER the phase-1 auth rules (401 before 415), as the body gate did. A CSRF request with no
  credentials therefore sees 401, not 415; either refuses it. Kept to avoid a second response shape for unauthorized
  callers.

## History

- 2026-11-08: created.
- 2026-12-09: implemented on wt/routes (gate on the method, TS client, test harness, e2e); IN REVIEW.
