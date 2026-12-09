# ULTRA-00165: `TypedRouteRenderer` double-encodes query parameter values

> **Status (2026-12-09): IN PROGRESS.** IN REVIEW: implemented on wt/kraft-msg, waiting for the review gate.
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
for API calls. Values used there are typically identifier-shaped (`[A-Za-z0-9_-]`), which survives
double encoding unchanged. It breaks for anything containing a reserved character: timestamps,
emails, paths, search strings.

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
- a `%` in a value (`100%`) made `URLDecoder` throw, which answered 404 (or dropped an optional param);
- a literal `%3A` in a value arrived as `:`.

Changes (all in `funktor/core/src/jvmMain/kotlin/broker/`):

- `TypedRouteRenderer.kt`: query values go to `toUri` unencoded (it encodes once); path values keep their
  single `encodeURLQueryComponent(encodeFull = true)`; the `{csrf}` token is `encodeURLPathPart()`-encoded.
- `IncomingConverter.kt`: the second `URLDecoder.decode` is gone; an invalid csrf token throws
  `NotFoundException` (404) instead of `error(...)` (500).

`AppUnderTest` needed no change: it builds its URLs through `typedRouteRenderer`, which is now correct.

**`StatelessCsrfProtection` tokens never hold `/` or `+`:** they are base64 of ASCII text, and a base64 sextet
of 62 or 63 needs a byte of 0x80 or more, or one of `>?~` in the text, which the token text never has. Only
`=` padding occurs, which a path carries raw. The path encoding therefore guards other `CsrfProtection`
implementations; the e2e proves it with one whose tokens end in `/+ %?#`.

**Found on the way, not fixed (outside this track):** `FunktorConfig.security` defaults to
`UltraSecurityConfig(Redacted("CHANGE_ME"), 0L)`, a csrf ttl of 0. An app that does not configure
`funktor.security` issues `{csrf}` tokens that are expired when issued, so every such link fails (now with
404, before with 500). The first e2e attempt hit exactly this.

### QUESTIONs

- QUESTION: the `{csrf}` token uses `encodeURLPathPart()` (the maintainer's "path-encodes"), which leaves
  `+`, `=`, `:` and `@` raw; path params keep `encodeURLQueryComponent(encodeFull = true)`, which encodes
  everything but unreserved characters. Both decode correctly in Ktor. Should the two be unified?
- QUESTION: dropping the second decode is visible to callers that compensated for it by encoding twice by
  hand: they now receive the literal `%XX`. I know of none in this repo. Listed as Breaking below.
- QUESTION: the csrf ttl default of 0 (above): a follow-up ticket for `funktor/core` config?

### Proposed CHANGELOG entry

- **Breaking:** funktor route and query values are decoded once. A client that encoded a value twice to get
  past the old double decode now receives the literal `%XX`.
- **Fixes:** `TypedRouteRenderer` encodes query values once (ULTRA-00165); `?at=2026-07-30T10:15:30Z` renders
  as `?at=2026-07-30T10%3A15%3A30Z`.
- **Fixes:** a `+` or `%` in a route or query value sent by a once-encoding client (browser, `ultra/remote`,
  the TypeScript SDK) arrives unchanged; `+` was a space and `%` answered 404.
- **Fixes:** the `{csrf}` route placeholder is path-encoded, and an invalid csrf token answers 404 instead of
  500.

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
- [ ] Module suites: core and rest green; funktor-all green except the Mongo-backed specs, not yet run with
      MongoDB up (History line of 2026-12-09).

## Review record (filled by /feature-review)

| Reviewer | Verdict | Confirmed findings |
|---|---|---|
| 1. Implementation & code style | | |
| 2. Domain expert | | |
| 3. Security | | |

## Maintainer decisions (2026-12-09)

- The `{csrf}` placeholder path-encodes the token; an invalid token answers 404 (not 500).

## History

- 2026-10-21: numbered ULTRA-00165 (was `docs/tasks/20260731-typedrouterenderer-double-encodes-query.md`).
- 2026-12-09: IN PROGRESS.
- 2026-12-09: implemented on wt/kraft-msg (track kraft-msg); IN REVIEW. Suites via wt-gradle, counts from the XML: `:funktor:core:jvmTest` 789 tests, 0 failures (2 skipped); `:funktor:rest:jvmTest` 134 tests, 0 failures; `:funktor:all:jvmTest` 307 tests, 35 failures, every one a `MongoTimeoutException` (17 specs; MongoDB was down and could not be started from the track). The Mongo-backed specs and `funktor-demo:server:test` still need a run with MongoDB up.
