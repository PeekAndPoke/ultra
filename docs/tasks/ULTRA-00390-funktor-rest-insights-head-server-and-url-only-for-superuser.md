# ULTRA-00390: funktor-rest: insights head server and url only for superusers

> **Status (2026-12-10): DESIGNED.** 
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Every API answer, anonymous error answers included, carries an insights head with the server's hostname
(`InetAddress.getLocalHost().hostName`, `NetworkUtils.kt`) and the full request URL with port
(`funktor/rest/src/jvmMain/kotlin/respond.kt`, `enrichApiResponseWithInsights`). A pod or host name helps an attacker
map the cluster. Red-team scenario 35 in ULTRA-00161; confirmed by the ULTRA-00053 gate (security S5).

## Maintainer decisions (2026-12-10)

- "Superuser only": the insights head's `server` and `url` fields go only to a superuser caller, by the same check
  as the stack trace (`ApiStatusPages.exposesDiagnostics`, disclosure model C of ULTRA-00055). Every other caller
  gets neither.

## Decide before implementing

## Plan summary for the maintainer (2026-12-10, routes track; to agree before any code)

Today (master e551ec134): `respond.kt:89-101` adds `ApiResponse.Insights(ts, method, url, server, status,
durationMs)` to every answer; `server` is the host name (`NetworkUtils.kt:21-22`), `url` the full request URL with
scheme, host and port. `Insights` is `@Serializable` in `ultra/remote` (`ApiResponse.kt:23-30`) with `url: String` and
`server: String`, no defaults; the head itself is optional (`insights: Insights? = null`, `ApiResponse.kt:18`). No
code in this repo reads `insights.url` or `insights.server`.

**D1. The wire shape for a non-superuser (expensive: clients already deployed decode it).**
An old client decodes `Insights` with kotlinx; a missing or `null` `server` is a decoding error for it, so the
answer as a whole fails to decode.
- A: make `url` and `server` nullable with a `null` default and leave them out. Clean model, but every client built
  before the change fails on every answer from a new server, until it is rebuilt.
- B: keep both non-null and send an empty string to non-superusers. Wire compatible; the type keeps implying a value.
- C: send no insights head at all to non-superusers (`insights` is already optional). Wire compatible; they also lose
  `ts`, `method`, `status`, `durationMs`, which nothing in this repo reads.
- Recommendation: C. It meets the decision ("every other caller gets neither"), needs no type change in
  `ultra/remote`, and old clients keep working. If the timing fields matter to some app, B.

**D2. The check (cheap).** `ApiStatusPages.exposesDiagnostics(call)` (`ApiStatusPages.kt:41`), the stack-trace rule:
superuser only, in every environment, never throws. Applies to every answer through `apiRespond`, error answers and
401s included.

**D3. Scope (cheap).** Only the REST insights head; the insights module's own records (superuser API, development
only) are unaffected.

Tests the work will need: e2e (one backend, no storage): an anonymous and a normal caller get no `server`/`url`
(under C: no head), a superuser gets both; an error answer and a 401 likewise; a mutant that drops the check.
CHANGELOG: Breaking (behaviour) for clients reading the head.

## The work

## Acceptance

## History

- 2026-12-10: created.
- 2026-12-10: plan summary written for the maintainer (D1 wire shape, recommendation C: no head for non-superusers);
  still DESIGNED.
