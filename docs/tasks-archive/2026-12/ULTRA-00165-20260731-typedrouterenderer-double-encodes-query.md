# ULTRA-00165: `TypedRouteRenderer` double-encodes query parameter values

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
>
> **Part of:** ULTRA-00257 (Kraft forms and components epic)

**Plan:** none — standalone defect, found during the Phase 2 review of the TypeScript SDK generator.
**Security-critical:** no.

## The defect

`TypedRouteRenderer.render` encodes each parameter value and then hands the result to `toUri`, which
encodes it **again**:

- `funktor/core/src/jvmMain/kotlin/broker/TypedRouteRenderer.kt:43`
  `converter.convert(...).encodeURLQueryComponent(encodeFull = true)`
- `funktor/core/src/jvmMain/kotlin/broker/TypedRouteRenderer.kt:60` → `toUri(queryParams)`
- `ultra/common/src/jvmMain/kotlin/strings.kt:33` — `URLEncoder.encode(v, "UTF-8")`

So a query value goes through two encodings. `?at=2026-07-30T10:15:30Z` renders as

```
at=2026%252D07%252D30T10%253A17%253A30Z
```

where `%25` is the re-encoded `%`. A server parsing that receives the literal text `%3A` rather than
`:`, so `MpInstant.parse` — and anything else strict — fails.

**Path parameters are NOT affected**: they are substituted into the pattern before `toUri` runs, so
they are encoded once.

## How it was found

While reviewing the generated SDK's `buildUrl`, whose KDoc claimed to mirror `TypedRouteRenderer`.
It does not, and should not: `buildUrl` is a faithful port of the Kotlin API CLIENT's builder
(`ultra/remote/src/commonMain/kotlin/helpers.kt:87` + `UriParamBuilder.kt`), which encodes once.
The generated TypeScript client is therefore **correct** and `TypedRouteRenderer` is the outlier.

That KDoc has been corrected (`3eff7c41`). This task is the defect it uncovered.

## Why it has not bitten

`TypedRouteRenderer` is a server-side LINK renderer — it builds URLs for templates and redirects, not
for API calls. Correction (review round 1, 2026-12-09): `encodeURLQueryComponent(encodeFull = true)` keeps
only letters and digits raw, so every other character was double-encoded, `-` and `_` included (`-` became
`%252D`). It did not bite inside funktor because `IncomingConverter` decoded every value a second time,
which undid the second encode (see Implementation notes).

## Spec

- [x] Confirm the double encode by execution, with a value containing `:`. Confirmed: `?q=2026-07-30T10:15:30Z`
      rendered as `?q=2026%252D07%252D30T10%253A15%253A30Z`.
- [x] Decide which layer should encode: `toUri`. The renderer no longer encodes query values.
- [x] Check every caller of `toUri` before changing it: `toUri` is unchanged (it is in `ultra/common`, outside
      this track), so its other callers are unaffected.
- [x] Regression test with a reserved character, asserting a single encoding round-trips.
- [x] `CsrfProtection` tokens: the `{csrf}` placeholder is now path-encoded; an invalid token answers 404.

## Implementation notes

**The write-up above was half the story.** The server decoded every route and query value TWICE:
`IncomingConverter` ran `URLDecoder.decode` on values Ktor had already decoded (a "work-around for a bug in
Ktor's test application calls", no longer true on Ktor 3.6). The renderer's double encode and the converter's
double decode cancelled out, which is why the renderer never visibly broke inside funktor. Every client that
encodes once (the browser, `ultra/remote`, the generated TypeScript SDK) was hit instead:

- a `+` in a path or query value arrived as a space (`a+b@x.com` became `a b@x.com`);
- a `%` in a path value (`100%`) made `URLDecoder` throw, which answered 404; in a query value of an optional
  param it was silently dropped to the param's default;
- a literal `%3A` in a value arrived as `:`.

Changes (in `funktor/core/src/jvmMain/kotlin/broker/` unless named):

- `TypedRouteRenderer.kt`: query values go to `toUri` unencoded (it encodes once); path values keep their
  single `encodeURLQueryComponent(encodeFull = true)`; the `{csrf}` token is `encodeURLPathPart()`-encoded.
- `IncomingConverter.kt`: the second `URLDecoder.decode` is gone; an invalid csrf token throws
  `NotFoundException` (404) instead of `error(...)` (500). Since review round 1 the csrf check also runs for
  routes without params (Unit/Any), before the Unit branch returns, with the renderer's salt (`kotlin.Unit`).
- Review round 2: `IncomingConverter.convert` takes the token as a parameter (`csrfToken`, default null)
  instead of reading `routeParams["csrf"]`, which held the merged query and path parameters (Ktor puts the
  query's first). `convertIncomingParameters` (`route.kt`) passes the `{csrf}` path value, and only when the
  route's pattern has `{csrf}`; a direct caller of `convert` that relied on the old read now has to pass it.
  Hardening after round 2 (coordinator): a `{csrf}` pattern without a path value passes "" as the token, so the
  check fails closed (404) instead of being skipped. No test: Ktor routing does not match a `{csrf}` pattern
  without that segment, so the branch is not reachable through a request.
- `funktor/rest/src/jvmMain/kotlin/routing.kt`: the three handlers that never converted params
  (`handlePlain`, the inline `handle(ApiRoute.Plain, body)`, `handleWithBody`) now call
  `convertIncomingParameters` after phase 1, so a `{csrf}` in their path is checked. Before, such a route
  accepted any token. The inline `handle(ApiRoute.Plain, body)` has no e2e (`ApiFeature` mounts through
  `handlePlain`); it carries the same line. Since review round 2 an e2e mounts a probe route through it on a
  host of its own (`probe.funktor.local`); `funktor/all` gained `ktor-server-test-host` as a jvmTest
  dependency for that (to reach the running test application).

`AppUnderTest` needed no change: it builds its URLs through `typedRouteRenderer`, which is now correct.

**`StatelessCsrfProtection` tokens never hold `/` or `+`:** they are base64 of ASCII text, and a base64 sextet
of 62 or 63 needs a byte of 0x80 or more, or one of `>?~` in the text, which the token text never has. Only
`=` padding occurs, which a path carries raw. The path encoding therefore guards other `CsrfProtection`
implementations; the e2e proves it with one whose tokens end in `/+ %?#%41`.

**Found on the way, not fixed (outside this track):** `FunktorConfig.security` defaults to
`UltraSecurityConfig(Redacted("CHANGE_ME"), 0L)`, a csrf ttl of 0. An app that does not configure
`funktor.security` issues `{csrf}` tokens that are expired when issued, so every such link fails (now with
404, before with 500). The first e2e attempt hit exactly this.

### QUESTIONs

- QUESTION: the `{csrf}` token uses `encodeURLPathPart()` (the maintainer's "path-encodes"), which leaves
  `+`, `=`, `:` and `@` raw; path params keep `encodeURLQueryComponent(encodeFull = true)`, which keeps only
  letters and digits raw. Both decode correctly in Ktor. Should the two be unified?
- QUESTION: dropping the second decode breaks every link the old renderer already issued (mails, bookmarks,
  stored URLs) whose query values hold anything but letters and digits: they now arrive as literal `%XX`.
  Listed as Breaking below; is "re-render such links" enough, or is a transition (decode twice when the
  value still holds `%XX`) wanted?
- QUESTION: the csrf ttl default of 0 (above): a follow-up ticket for `funktor/core` config?

### Proposed CHANGELOG entry

- **Breaking:** funktor route and query values are decoded once. Links the old `TypedRouteRenderer` already
  issued (mails, bookmarks, stored URLs) carry query values double-encoded for every character but letters
  and digits (`-` as `%252D`); they now arrive as the literal `%XX`: lookups fail, optional params fall back
  to their defaults, and `{csrf}` routes with such query params answer 404. Re-render such links.
- **Breaking:** a `+` in a path segment is no longer read as a space. Clients that form-encode path segments
  (`URLEncoder.encode`) must send a space as `%20`.
- **Breaking:** every `{csrf}` route whose params type is `Unit` or `Any` now checks its token: `ApiRoute.Plain`,
  `ApiRoute.WithBody`, `Sse<Unit>`, `WithParams<Unit>` and the `TypedRoute` handlers of funktor/core. They
  accepted any token before, so links that used to work now answer 404 when:
  - the app runs on the default `funktor.security` (ttl 0, secret `CHANGE_ME`): every such link;
  - the link was rendered for another user or IP (for example a mail sent from a background job);
  - the link is older than the csrf ttl;
  - a `TypedRoute<Any>` was rendered with an object that is not `Unit` (the server checks against the salt
    `kotlin.Unit`).
  An SSE route closes the stream instead of answering 404, because the response is already committed.
- **Breaking:** the csrf token is read from the `{csrf}` path segment only, and only on routes whose pattern
  has `{csrf}`. A `csrf` query parameter is ignored; before, it was checked (and could fail) on any route.
- **Fixes:** `TypedRouteRenderer` encodes query values once (ULTRA-00165); `?at=2026-07-30T10:15:30Z` renders
  as `?at=2026-07-30T10%3A15%3A30Z`.
- **Fixes:** a `+` or `%` in a route or query value sent by a once-encoding client (browser, `ultra/remote`,
  the TypeScript SDK) arrives unchanged; `+` was a space, a `%` in a path value answered 404 and in a query
  value of an optional param was dropped to its default.
- **Fixes:** the `{csrf}` route placeholder is path-encoded, and an invalid csrf token answers 404 instead of
  500.

### Follow-ups (noted for the maintainer, no code here)

- The csrf ttl default of 0 has a security side: with the default secret `CHANGE_ME` anyone can forge a token
  with a far-future ttl, because `validateToken` trusts the token's own ttl.
- Pre-existing: tail-card `{name...}` placeholders are never replaced by the renderer.
- A csrf route with an optional query param rendered as null or `""` versus its default gets a different
  salt (`toString` of the params object).
- Red team: the salt is not bound to the route, so a token is valid on every route sharing the params class;
  every Plain route shares one salt (`kotlin.Unit`).

### Docs

`grep` of `docs-site/src` for `TypedRoute`, `csrf`, `{csrf}` and encoding: no statement there is made false.

## Test evidence

- [x] End-to-end: `funktor/all/src/jvmTest/kotlin/RouteEncodingE2eSpec.kt` (own app = the funktor-all test
      app plus an echo feature and a `CsrfProtection` whose tokens hold `/+ %?#`; no storage, so no
      `MatrixTest2d`). 5 tests, all 5 RED before the change, each for its own reason:
  - "A rendered query value is encoded exactly once": got `q=2026%252D07%252D30T10%253A15%253A30Z`.
  - "Rendered path and query values with reserved characters arrive unchanged": path `a+b c` arrived as
    `a b c`.
  - "A query value encoded once by a plain client arrives unchanged": `a+b c` arrived as `a b c`.
  - "A rendered csrf token in the path is accepted, whatever characters it holds": 404 (raw `/` in the path).
  - "An invalid csrf token answers 404": 500, `IllegalStateException: Invalid csrf token`.
- [x] Mutation check (security-relevant: csrf), one mutant at a time, `cp` backup, `cmp` after restore;
      counts from the XML (5 tests each):
  | Mutant | Failures | Killed by |
  |---|---|---|
  | M1 invalid csrf back to `error(...)` | 1 | invalid csrf answers 404 |
  | M2 second `URLDecoder.decode` back | 2 | reserved characters arrive; plain client |
  | M3 csrf token not path-encoded | 2 | csrf accepted; invalid csrf 404 |
  | M4 query value encoded in the renderer again | 2 | encoded exactly once; reserved characters arrive |
  | M5 csrf validation result ignored (`&& false`) | 1 | invalid csrf answers 404 (token for other params) |
  | M6 path value not encoded | 1 | reserved characters arrive |
- [x] Review round 1 fixes: the spec has 9 tests; all 9 RED on the pre-ticket code (`f30701de`): the 4 new ones
      with a raw `+` read as a space, the csrf value `a+b c%/` refused, and the Plain and body-only `{csrf}`
      routes answering 200 to the token `AAAA`. Mutants (9 tests each, cp backup, cmp restore, counts from the
      XML):
  | Mutant | Failures | Killed by |
  |---|---|---|
  | M7 `handlePlain` without the csrf check | 1 | Plain csrf route |
  | M8 `handleWithBody` without the csrf check | 1 | body-only csrf route |
  | M9 Unit branch without the csrf check | 2 | both of the above |
  | M2b second decode back | 4 | reserved characters; plain client; raw `+`; csrf value with reserved characters |
  The `%41` in the token suffix does not catch M2b: the csrf param is read raw from `routeParams` and never went
  through the second decode.
- [x] Review round 2 (MINOR fixes): the spec has 11 tests. Mutants (cp backup, cmp restore, counts from the XML):
  | Mutant | Failures | Killed by |
  |---|---|---|
  | C1 token read from any `csrf` parameter (the merged ones) | 1 of 11 | csrf QUERY parameter is not taken for a token |
  | C3 inline `handle(ApiRoute.Plain)` without the csrf check | 1 of 11 | route mounted through the inline handle |
- [x] Module suites after the round-1 fixes, via wt-gradle, counts from the XML: `:funktor:core:jvmTest` 789
      tests, 0 failures (2 skipped); `:funktor:rest:jvmTest` 134, 0; `:funktor:all:jvmTest` 698, 0 (MongoDB up;
      StoredParamMigrationE2eSpec 10, ForeignIdLookupE2eSpec 127, RouteEncodingE2eSpec 9); `:funktor-demo:server:test`
      57, 0; `:ultra:codegen:test` 331, 0; `:funktor:codegen:test` 104, 0.

## Review record (filled by /feature-review)

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `funktor/core/src/jvmMain/kotlin/broker/IncomingConverter.kt:36`, `funktor/rest/src/jvmMain/kotlin/routing.kt` handlePlain | A `{csrf}` route whose params type is Unit/Any is never checked: the converter returns Unit before the csrf check and the Plain handlers never convert params, so any token is accepted | fix | verified by the coordinator; the change claims "an invalid token answers 404" |
| 1 | MAJOR | this ticket, Breaking entry | The old renderer double-encoded every query value except letters and digits, so already issued links (mails, bookmarks, stored URLs) with any other character now arrive as literal `%XX` | fix (text) | the spec's own evidence: `-` rendered as `%252D` |
| 1 | MINOR | this ticket, Breaking entry | A `+` in a path segment is no longer read as a space; form-encoding clients must use `%20` | fix (text) | follows from dropping the second decode |
| 1 | MINOR | this ticket, QUESTION 1 and Fixes | encodeFull keeps only alphanumerics raw; a query value with `%` was dropped to its default, not 404 | fix (text) | |
| 1 | MINOR | `RouteEncodingE2eSpec.kt` | missing cases: csrf route with reserved characters in its value; `%41` in the token suffix; raw `+` in a path segment; class KDoc wording | fix | |
| 1 | MINOR | `ultra/codegen/src/main/resources/ts/runtime/http.ts:125-132`, `funktor/codegen/src/main/kotlin/RestApiTsContributor.kt:266` | comments still describe the double encode / carry a line anchor | fix (coordinator decision: edit allowed) | |

| 2 | (clean) | | 0 CRITICAL, 0 MAJOR | | |
| 2 | MINOR | `IncomingConverter.kt` `checkCsrf` | The check fires on a `csrf` QUERY parameter (`call.parameters` merges query and path) | fix (coordinator decision) | check only when the pattern has `{csrf}`, read the token from the path only |
| 2 | MINOR | this ticket, Breaking | Name every newly checked route kind and who gets 404 (default security config, other user/IP, older than ttl, `TypedRoute<Any>` with a non-Unit object, SSE closes) | fix (text) | |
| 2 | MINOR | `routing.kt` inline `handle(ApiRoute.Plain, body)` | Its csrf line is untested | fix | probe route mounted through it, mutant |

Red-team note (no code, round 1): the csrf salt is not bound to the route, so a token is valid on every route
sharing the params class; every Plain route shares one salt.

## Maintainer decisions (2026-12-09)

- The `{csrf}` placeholder path-encodes the token; an invalid token answers 404 (not 500).

## History

- 2026-10-21: numbered ULTRA-00165 (was `docs/tasks/20260731-typedrouterenderer-double-encodes-query.md`).
- 2026-12-09: IN PROGRESS.
- 2026-12-09: implemented on wt/kraft-msg (track kraft-msg); IN REVIEW. Suites via wt-gradle, counts from the XML: `:funktor:core:jvmTest` 789 tests, 0 failures (2 skipped); `:funktor:rest:jvmTest` 134 tests, 0 failures; `:funktor:all:jvmTest` 307 tests, 35 failures, every one a `MongoTimeoutException` (17 specs; MongoDB was down and could not be started from the track). The Mongo-backed specs and `funktor-demo:server:test` still need a run with MongoDB up.
- 2026-12-09: review round 1 fixes (R1-1 to R1-6): csrf checked on routes without params, ticket text corrected, tests added, codegen comments; all suites green with MongoDB up.
- 2026-12-09: review round 2 MINORs (C1 to C3): csrf token from the `{csrf}` path segment only, Breaking text, inline-handle probe. Suites after round 2, counts from the XML: `:funktor:core:jvmTest` 789/0 (2 skipped), `:funktor:rest:jvmTest` 134/0, `:kraft:semanticui:jsTest` 31/0, `:kraft:core-tests:jsTest` 626/0; `:funktor:all:jvmTest` 701 tests, 34 failures, RouteEncodingE2eSpec 11/0: 31 of the failures are NoClassDefFoundError / ClassNotFoundException in funktor/auth and ultra/depot classes (another build in this worktree recompiled them during the run, twice), 2 follow from them (SessionRevocation `my-api-access` after a failed step), 1 is StartCheckInsightsEnvironmentE2eSpec failing on the uncommitted ULTRA-00124 `MessagingStartCheck` of the other implementer. A clean funktor-all run is still owed.
- 2026-12-09: round 2 clean, MINORs checked by the coordinator; hardening: a `{csrf}` pattern without a path value fails closed.
- 2026-12-10: DONE. merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
