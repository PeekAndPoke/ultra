# ULTRA-00299: funktor-rest: every POST needs Content-Type application/json, with a body or without

> **Status (2026-12-09): DONE.** IN REVIEW: implemented on wt/routes, waiting for the review gate
>
> **Part of:** ULTRA-00251 (Epic: Funktor framework)

## Maintainer decisions

- 2026-11-08: "Do we need the content-type check, when there is no body? If this is good practice, then we will do
  it." Answer: yes, it is (see below), so the gate is on the method.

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
- [x] Bodiless POST and DELETE pass. Kotlin: e2e through the real `ApiClient` against the app, and through the test
      harness. TS: ts-verify checks the request shape the SDK runtime sends (`application/json` and `{}`); the Kotlin
      e2e shows the server accepts exactly that shape. There is no TS e2e against a running server. (done)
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
    every method but GET, HEAD and OPTIONS sends `Content-Type: application/json`, and `{}` when there is no body.
    The `{}` is intentional: parity with the Kotlin `ApiClient`, which sends `body ?: "{}"`, so both clients put the
    same request on the wire. `http.ts` untouched.
  - Test harness `funktor/testing/src/jvmMain/kotlin/AppUnderTest.kt`: the typed `request(route)` for `Plain` and
    `WithParams` routes and the raw `request(method, url)` send `{}` as `application/json` on unsafe methods (before
    `setup`, which can override).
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

Round 1 (2026-12-09):

- `BodyContentTypeSpec` 20 (was 16). Each `bare` request asserts the Content-Type it really sent (header or body
  content), since the harness now declares JSON itself. Renamed or fixed: the PUT test now sends a `text/plain`
  body ("A PUT with a text/plain body is refused with 415"), plus "A bodiless PUT without Content-Type is refused
  with 415"; the signIn "ABSENT Content-Type" test now sends no body at all and asserts no Content-Type went out (a
  String body without a header went out as `text/plain` before). New:
  - "An anonymous text/plain POST to an auth-floored route is 401, not 415" (`ContentTypeAuthedProbeApi`,
    `authenticated()` floor);
  - "A route mounted through the inline handle(route) { } overload is gated too" (`ContentTypeInlineProbe`, mounted in
    `server.kt` through the inline overload): no header 415, `application/json` 200;
  - "The real Kotlin client passes on a bodiless POST to a plain route" (`ApiEndpoint.Post(...).invoke(body = null)`);
  - the harness test also drives the raw `request(HttpMethod.Post, url)` and asserts it sent `application/json`.
- Mutants (same protocol, `--tests io.peekandpoke.funktor.BodyContentTypeSpec`, 20 tests in the XML, restore
  verified with cmp):
  - S1 Content-Type check before the phase-1 rules → red (1: the 401-before-415 test)
  - S2 the inline overload drops `passesPreConversionGates` → red (1: the inline-overload test)
  - S3 the raw `request(method, url)` does not declare JSON → red (1: the harness test)
- The new 401-before-415 and inline tests pin behaviour that was already right, so they were not RED before the
  change; S1 and S2 show they can fail.

### Proposed CHANGELOG

- Breaking: funktor-rest: every request that is not GET, HEAD or OPTIONS must declare `Content-Type:
  application/json`, with a body or without; otherwise 415. Hand-written clients that send a bodiless POST, PUT,
  PATCH or DELETE without the header must add it. The Kotlin `ApiClient`, the generated TS SDK and `AppUnderTest`
  send it. (ULTRA-00299)
  - Regenerate the TS SDK and deploy frontends before or with the server: old bundles get 415 on bodiless unsafe
    requests, sign-out included, which then fails silently and leaves the server session alive.
  - A bodiless DELETE (and any bodiless unsafe request) now lists `content-type` in its CORS preflight: a
    cross-origin server needs `allowHeader(HttpHeaders.ContentType)`.
  - `multipart/form-data` and `application/x-www-form-urlencoded` POSTs to API routes, including third-party form
    callbacks, are refused with 415, with no opt-out. There are none in this repo.
- Fixes: funktor-rest: a plain (bodiless) POST route was reachable by a cross-site simple request with no CORS
  preflight. (ULTRA-00299)
- Features: funktor-testing: `AppUnderTest.client` is public; `AppUnderTest` requests (typed and the raw
  `request(method, url)`) declare `application/json` on every method but GET, HEAD and OPTIONS, and bodiless requests
  send `{}`, before `setup`, which can override. (ULTRA-00299)

### Docs statements

- None made false: no page or LLM mirror describes the Content-Type rule. The ticket's docs item (one paragraph on
  the rule and why in the funktor-rest page and `llms/funktor.md`) is for the docs follow-up.
- `ultra/codegen/src/main/resources/ts/runtime/client.ts` had the only statement ("Content-Type only with a body");
  rewritten.

### Red team

- Per the ticket, the scenario (cross-site bodiless POST with an ambient credential) goes into ULTRA-00058 or the
  red-team ticket ULTRA-00185 fed; decide on archive.

### Review ledger

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | ULTRA-00299 Proposed CHANGELOG | TS SDKs generated before this change (client.ts is copied into the app) send bodiless unsafe requests without the header and get 415, sign-out included, which the demo SDK ignores, so the server session stays alive silently; also the CORS preflight of a bodiless DELETE now lists content-type, and multipart/form POST routes and third-party form callbacks are refused with no opt-out | FIXED | Proposed CHANGELOG Breaking: deploy order (stale bundles get 415, sign-out fails silently), CORS `allowHeader(ContentType)`, form and multipart POSTs refused with no opt-out |
| 1 | MINOR | `funktor/testing/src/jvmMain/kotlin/AppUnderTest.kt:63` | The raw `request(method, url, setup)` should also declare JSON on unsafe methods before `setup`; CHANGELOG to say so | FIXED | `declareJsonWhenUnsafe()` before `setup` in the raw request; harness test asserts it; mutant S3 red; CHANGELOG Features states it |
| 1 | MINOR | `ultra/codegen/src/main/resources/ts/runtime/client.ts:65` | `body` KDoc says "Omitted entirely when undefined", now false for unsafe methods | FIXED | "Omitted when undefined on GET, HEAD and OPTIONS; other methods send `{}`." |
| 1 | MINOR | `funktor/rest/src/jvmMain/kotlin/routing.kt:98` | The `safeMethods` KDoc is wrong about OPTIONS (it is there so preflights pass) | FIXED | "Safe methods (GET, HEAD, and OPTIONS so preflights pass): no Content-Type needed." |
| 1 | MINOR | `funktor/all/src/jvmTest/kotlin/BodyContentTypeSpec.kt` | Test names claim what is not sent (PUT, "ABSENT Content-Type"); the 401-before-415 order, the inline `handle(route) { }` overload and a Kotlin-client bodiless POST to a Plain route are untested; Acceptance ticks overstate the TS side | FIXED | renames and sent-Content-Type assertions, 401-before-415, inline overload, Kotlin-client plain POST, Acceptance reworded; mutants S1, S2 red |
| 1 | MINOR | this ticket | The maintainer's go of 2026-11-08 is not in a Maintainer decisions section; the `{}` body of bodiless TS requests is not called intentional | FIXED | Maintainer decisions section; `{}` parity note in Implementation |
| 2 | - | - | All three charters: 0 CRITICAL, 0 MAJOR | CLEAN | Gate closed; MINORs M1 to M4 below |
| 2 | MINOR | `funktor/all/src/jvmTest/kotlin/BodyContentTypeSpec.kt:30` | The class KDoc sat above `sentContentType()`'s KDoc, so the class lost it | FIXED | `sentContentType()` moved above the class KDoc |
| 2 | MINOR | `funktor/testing/src/jvmMain/kotlin/AppUnderTest.kt:47` | "setup may override" is false for `header(ContentType, x)`, which appends and is dropped | FIXED | KDoc names the ways to override and the one that does not; behaviour unchanged |
| 2 | MINOR | ULTRA-00299 Proposed CHANGELOG | Features line says every unsafe request sends `{}`; typed body routes send their serialized body | FIXED | "bodiless requests send `{}`" |
| 2 | MINOR | ULTRA-00299 QUESTIONs | The 401 vs 415 wording ignores `public()` routes | FIXED | 401 on an auth floor, 415 on a `public()` route |

### QUESTIONs

- QUESTION: the gate runs AFTER the phase-1 auth rules (401 before 415), as the body gate did. On a route with an auth
  floor, a CSRF request with no credentials sees 401; on a `public()` route it sees 415. Either refuses it. Kept to avoid a second response shape for unauthorized
  callers.

## History

- 2026-11-08: created.
- 2026-12-09: implemented on wt/routes (gate on the method, TS client, test harness, e2e); IN REVIEW.
- 2026-12-09: review round 1 (1 MAJOR, 5 MINOR) fixed; IN REVIEW for round 2.
- 2026-12-09: review round 2 CLEAN; MINORs M1 to M4 fixed.
- 2026-12-09: DONE.
- 2026-12-09: merged to master (6f293441d), CHANGELOG entry written, archived. DOCS follow-up: proposed to the maintainer (a new ticket only after asking).
