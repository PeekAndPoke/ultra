# ULTRA-00059: Routes without auth rules must not silently be public

> **Status (2026-12-10): IN REVIEW.** Gate round 2 CLEAN. Open: the pooled questions (refuse an empty chain at mount,
> since a route that never passed `addRoute` and is mounted through a public mount function is served to anonymous
> callers; `estimateAccess`; the `AuthChainBootCheck` message). The finding ("a route with no rules is silently
> public") is closed for every route registered through `ApiRoutes` and every route of an injected `ApiFeature`, but
> NOT by the startup hook this doc designs. The auth-hardening quartet (archived: ULTRA-00087 (apiroutes auth floor)
> and its index) made `authFloor` a mandatory, default-less `ApiRoutes` constructor parameter (`ApiRoutes.kt:50`), so
> a group cannot be written without a floor; `addRoute`, the registration point of `ApiRoutes`, prepends it and
> refuses an empty combined chain (`ApiRoutes.kt:226-231`); and `AuthChainBootCheck` (`AuthChainBootCheck.kt:19`,
> run by `ValidateRoutesOnAppStarting` over the routes of every injected `ApiFeature`) re-checks them at start.
> Intentionally public groups declare `authFloor = { public() }`. The `ValidateRouteAuthOnAppStarting` class sketched
> in section 4 was never built, and section 4's rejection of option (b) ("compile-time enforcement would need a
> different shape") is exactly what the floor turned out to be.
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Still open (rewritten 2026-12-10):**
- The `estimateAccess` question (Acceptance, last item) is pooled for the maintainer; recommendation: keep `Granted`.
- **A route that never passed `addRoute` is served to ANONYMOUS callers and never start-checked** (round 1 MAJOR).
  Such a route comes from a public `ApiRoute` constructor with its default `authRules = emptyList()`, from
  `copy(authRules = ...)`, or from the public `ApiRoutes.routeBuilder` (`ApiRoutes.kt:65`) or the public constructor of
  `RouteBuilder` (`ApiRoutes.kt:258`). Mounted through any of the seven public mount functions (`Route.handle`
  `routing.kt:65`, `handlePlain` :201, the inline `Route.handle(route: ApiRoute.Plain<RESULT>, body)` :223 with its
  own `passesPreConversionGates` and `dispatchPhase2` at :237-244, `handleWithParams` :252, `handleWithBody` :277,
  `handleWithBodyAndParams` :307, `handleSse` :345), an empty chain fails no rule and is granted: `dispatchPhase2`
  (`routing.kt:192`, `failed.isEmpty() -> onGranted()`), and SSE inline (`routing.kt:365`). The start checks see only
  the routes of injected `ApiFeature`s. Code fix pooled for the maintainer: refuse an empty chain in all seven public
  mount functions, or at the shared request-time point (`passesPreConversionGates`, `routing.kt:87`, plus the inline
  SSE path), recommended. Section 4's reason against option (c)
  (a runtime 401 instead of a start failure) no longer holds: the floor gives every legitimate route a rule, so only a
  route that bypassed `addRoute` would be refused.
- Routes mounted outside `ApiFeature`s are never start-checked at all (any check, not only auth): ULTRA-00094's
  S-M4, recorded as "Routes outside ApiFeatures" in ULTRA-00095 (widened on master in 2a88a02b3). Example: the repo's
  own test server mounts `ContentTypeInlineProbe.inlinePost` outside any feature
  (`funktor/all/src/jvmTest/kotlin/server.kt:70`); that route is public-floored (`ContentTypeProbeApi.kt:79-83`) and
  passed `addRoute`, so it shows the unchecked mount path, not an empty chain.
- Raw Ktor handlers outside `ApiRoutes` (demo `ApiApp.kt:52` `/_/ping`, `:70` `/_/appinfo`) and the `TypedRoute`
  helpers of `funktor/core` (`broker/route.kt:48-79`) are a separate matter: they have no auth concept and are
  invisible to the route registry by construction.
- `AuthChainBootCheck`'s message ("has no auth rules even though its group declares a floor") is false for a
  hand-built route that has no group; reword pending the maintainer's answer on the mount-time fix (recorded only).

**Plan:** none — from ULTRA-00054 (error response disclosure audit) (finding 6)
**Security-critical:** yes

## Spec

### 1. The mechanism — confirmed

`ApiRoute` is a sealed class with **five** subclasses, not three. Every one of them defaults
`authRules` to `emptyList()`:

| Subclass | default `authRules` | `checkAccess` |
|---|---|---|
| `ApiRoute.Plain` | `funktor/rest/src/jvmMain/kotlin/ApiRoute.kt:84` | `ApiRoute.kt:97-99` |
| `ApiRoute.Sse` | `ApiRoute.kt:144` | `ApiRoute.kt:159-161` |
| `ApiRoute.WithParams` | `ApiRoute.kt:205` | `ApiRoute.kt:218-220` |
| `ApiRoute.WithBody` | `ApiRoute.kt:272` | `ApiRoute.kt:285-287` |
| `ApiRoute.WithBodyAndParams` | `ApiRoute.kt:334` | `ApiRoute.kt:347-349` |

(The original spec text listed only `84,144,205` / `97-99,159-161,218-220`. `WithBody` and
`WithBodyAndParams` — i.e. every POST/PUT/DELETE-with-body route — have the same defect and must be
covered by the fix.)

**Where the allow decision is made.** Three hops, all verified:

1. `funktor/rest/src/jvmMain/kotlin/ApiRoute.kt:97-99` (and the four siblings):
   `AuthResult(failedRules = authRules.filter { !it.check(ctx) })`. With `authRules == emptyList()`,
   `filter` on an empty list returns an empty list. No rule is consulted because there is no rule.
2. `funktor/rest/src/jvmMain/kotlin/auth/AuthResult.kt:7`: `fun isSuccess() = failedRules.isEmpty()`.
   Empty ⇒ `true`. **This line is the actual allow decision** — it conflates "no rule objected" with
   "a rule approved".
3. `funktor/rest/src/jvmMain/kotlin/routing.kt:38-41` (`handlePlain`), and identically at
   `routing.kt:63-66`, `routing.kt:87-90`, `routing.kt:118-121`, `routing.kt:153-156`,
   `routing.kt:179-182` (SSE): `when (authResult.isSuccess()) { true -> route.handler(...) ... }`.
   The handler runs.

The routes are mounted inside `authenticate(AUTH_JWT, AUTH_ANON)`
(`funktor-demo/server/src/main/kotlin/api/ApiApp.kt:71`), so an anonymous caller is admitted to the
route by Ktor and then waved through by step 2. No exception, no log, no CI signal.

**Second-order effect (not in the original finding).** `ApiRoute.estimateAccess`
(`ApiRoute.kt:71-75`) folds over `authRules` starting from `ApiAccessLevel.Granted`. An empty rule
list therefore folds to `Granted`, so the introspection API-access matrix
(`funktor/inspect/src/jvmMain/kotlin/introspection/services/ApiAccessDescriptor.kt:26,75`) reports a
rule-less route as *granted to everyone* rather than flagging it. The one tool that could have
surfaced this agrees with the bug.

**`public()`** is `funktor/rest/src/jvmMain/kotlin/auth/AuthRuleBuilder.kt:33-38` — an `AuthRule`
whose check is `{ true }`, described `"Public to everyone"`, estimating `ApiAccessLevel.Granted`. It
is behaviourally identical to declaring nothing; its entire value is that it is *written down*. That
is exactly what makes enforcement cheap: intentionally-public routes already say so.

### 2. Audit of mounted routes — done, result is CLEAN

Method: every `ApiRoutes` subclass under `funktor/` and `funktor-demo/` (18 classes), every `mount`
call site, checked for an `.authorize { … }` in the same builder chain and the first rule inside it
read. **83 routes found, 83 declare rules, 0 rely on the empty default.**

Registration paths were checked for completeness first, so the `mount` scan is exhaustive:
`ApiRoutes` collects routes only via `addRoute` (`ApiRoutes.kt:159-161`), called from the `mount`
overloads (`ApiRoutes.kt:53-160`) and from `route { }` (`ApiRoutes.kt:47-49`). Grep found **zero**
uses of `route { }` and **zero** direct `addRoute(` calls outside `ApiRoutes.kt`, so `mount` is the
only path in use.

**Answer to the question that gated the design: no, the demo app has no route relying on the empty
default. A startup check would not break it today.** It would start green on first run.

| Route group / class                                                              | Route (file:line)                                                                                                                                                                                                                   | Rules declared                                                          |
|----------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------|
| `AuthLoginApi` (`funktor/auth/.../api/AuthApi.kt`)                               | `getRealm` :23                                                                                                                                                                                                                      | `public()`                                                              |
|                                                                                  | `signIn` :40                                                                                                                                                                                                                        | `public()`                                                              |
|                                                                                  | `selectOrg` :62                                                                                                                                                                                                                     | `public()` (comment at :68 notes the selection token is the credential) |
|                                                                                  | `setPassword` :84                                                                                                                                                                                                                   | `authenticated()`                                                       |
|                                                                                  | `signUp` :111                                                                                                                                                                                                                       | `public()`                                                              |
|                                                                                  | `activateAccount` :132                                                                                                                                                                                                              | `public()`                                                              |
|                                                                                  | `recoverAccountInitPasswordReset` :153                                                                                                                                                                                              | `public()`                                                              |
|                                                                                  | `RecoverAccountValidatePasswordResetToken` :176                                                                                                                                                                                     | `public()`                                                              |
|                                                                                  | `RecoverAccountSetPasswordWithToken` :199                                                                                                                                                                                           | `public()`                                                              |
|                                                                                  | `refreshToken` :221                                                                                                                                                                                                                 | `authenticated()`                                                       |
|                                                                                  | `getMyApiAccess` :240                                                                                                                                                                                                               | `authenticated()`                                                       |
| `OrgsApi` (`funktor/saas/.../api/OrgsApi.kt`)                                    | `list` :19, `get` :31, `create` :45, `update` :83                                                                                                                                                                                   | `isSuperUser()` (all 4)                                                 |
| `LoggingApi` (`funktor/logging/.../api/LoggingApi.kt`)                           | `list` :33, `get` :49, `execBulkAction` :63, `execAction` :80                                                                                                                                                                       | `isSuperUser()` (all 4)                                                 |
| `IntrospectionApi` (`funktor/inspect/.../introspection/api/IntrospectionApi.kt`) | `getLifecycleHooks` :22, `getConfigInfo` :60, `getCliCommands` :82, `getFixtures` :105, `getRepairs` :127, `getAllEndpoints` :141, `getAuthRealms` :169, `validatePassword` :196, `getAppLifecycle` :218, `getApiAccessMatrix` :240 | `isSuperUser()` (all 10)                                                |
| `BackgroundJobsApi` (`funktor/cluster/.../backgroundjobs/api/`)                  | `listQueued` :34, `getQueued` :55, `listArchived` :71, `getArchived` :93                                                                                                                                                            | `isSuperUser()` (all 4)                                                 |
| `DepotApi` (`funktor/cluster/.../depot/api/`)                                    | `listRepositories` :18, `browse` :34                                                                                                                                                                                                | `isSuperUser()`                                                         |
| `GlobalLocksApi` (`funktor/cluster/.../locks/api/`)                              | `listServerBeacons` :15, `listGlobalLocks` :39                                                                                                                                                                                      | `isSuperUser()`                                                         |
| `RandomCacheStorageApi` (`funktor/cluster/.../storage/api/`)                     | `list` :21, `get` :43                                                                                                                                                                                                               | `isSuperUser()`                                                         |
| `RandomDataStorageApi` (`funktor/cluster/.../storage/api/`)                      | `list` :20, `get` :43                                                                                                                                                                                                               | `isSuperUser()`                                                         |
| `VaultApi` (`funktor/cluster/.../vault/api/`)                                    | `listRepositories` :13                                                                                                                                                                                                              | `isSuperUser()`                                                         |
| `WorkersApi` (`funktor/cluster/.../workers/api/`)                                | `list` :16, `get` :30                                                                                                                                                                                                               | `isSuperUser()`                                                         |
| `FunktorConfApi` (`funktor-demo/server/.../api/funktorconf/`)                    | `listEvents` :28, `getEvent` :41, `listSpeakers` :127, `getSpeaker` :140, `listAttendees` :224, `getAttendee` :237                                                                                                                  | `public()`                                                              |
|                                                                                  | `createEvent` :56, `updateEvent` :80, `deleteEvent` :107, `createSpeaker` :155, `updateSpeaker` :178, `deleteSpeaker` :204, `createAttendee` :252, `updateAttendee` :274, `deleteAttendee` :299                                     | `isSuperUser()`                                                         |
| `AuthShowcaseApi` (`funktor-demo/server/.../api/showcase/`)                      | `getAuthRuleChecks` :13                                                                                                                                                                                                             | `public()`                                                              |
| `ClusterShowcaseApi` (same dir)                                                  | `getQueuedJobs` :55, `getArchivedJobs` :79, `getDepotRepos` :105, `getDepotFiles` :127, `getStorageEntries` :173, `getActiveLocks` :223, `getWorkers` :271                                                                          | `public()`                                                              |
|                                                                                  | `queueJob` :33, `uploadToDepot` :151, `saveStorageEntry` :198, `acquireLock` :245                                                                                                                                                   | `isSuperUser()`                                                         |
| `CoreShowcaseApi` (same dir)                                                     | `postRetryDemo` :14                                                                                                                                                                                                                 | `public()`                                                              |
| `MessagingShowcaseApi` (same dir)                                                | `getSentMessages` :49, `getEmailSenderInfo` :77                                                                                                                                                                                     | `public()`                                                              |
|                                                                                  | `sendTestEmail` :20                                                                                                                                                                                                                 | `isSuperUser()`                                                         |
| `RestShowcaseApi` (same dir)                                                     | `getPlain` :21, `getEcho` :40, `postTransform` :59, `putItem` :85                                                                                                                                                                   | `public()`                                                              |
| `SseShowcaseApi` (same dir)                                                      | `sseClock` :18, `sseMetrics` :38                                                                                                                                                                                                    | `public()`                                                              |

**Routes with NONE: none.** The finding stands as a framework-default defect and a downstream-app
risk, not as a live vulnerability in this repo — which upgrades the fix from "urgent remediation"
to "cheap, zero-migration hardening we should land while it is still free". The window closes the
moment someone adds route 84.

Out of scope of any registry-based check: the demo mounts raw Ktor handlers outside `ApiRoutes` —
`/_/ping` (`ApiApp.kt:~30-57`) and `/_/appinfo` (`ApiApp.kt:59-63`) — which are unauthenticated by
construction and invisible to `ApiRoute` machinery. Not a regression, but note it so the check is
not mistaken for total coverage.

### 3. Route registry at startup — confirmed walkable

A startup validator **is** implementable as described. The registry is the same object graph the
mounting code uses:

- `ApiFeature.getRouteGroups(): List<ApiRoutes>` — `funktor/rest/src/jvmMain/kotlin/ApiFeature.kt:17`
- `ApiRoutes.all: List<ApiRoute<*>>` — `funktor/rest/src/jvmMain/kotlin/ApiRoutes.kt:43`
- `ValidateRoutesOnAppStarting` already walks exactly this —
  `funktor/rest/src/jvmMain/kotlin/ValidateRoutesOnAppStarting.kt:22-33` — via injected
  `features: Lazy<List<ApiFeature>>`, throwing `AppStartException` at :35-38.
- It is registered as `singleton(ValidateRoutesOnAppStarting::class)` in
  `funktor/rest/src/jvmMain/kotlin/index_jvm.kt:41`.
- `AppStartException` (`funktor/core/src/jvmMain/kotlin/lifecycle/AppStartException.kt`) is
  documented as *not* caught by the lifecycle builder — it propagates and prevents startup.
- Mounting walks the identical traversal: `funktor-demo/server/src/main/kotlin/api/ApiApp.kt:72`
  (`features.flatMap { it.getRouteGroups() }.flatMap { it.all }`) and
  `funktor/all/src/jvmTest/kotlin/server.kt:37-40`. **Registry set == mounted set**, so the check
  has no false negatives against what is actually served.

One correctness detail that makes this safe: `ApiRoute` subclasses are `data class`es and
`authorize` returns a `copy` (`ApiRoute.kt:105-109` etc.). Registration happens *after* the builder
chain — `.block().apply { addRoute(this) }` (`ApiRoutes.kt:58-62`) — so the registered instance is
the final copy carrying the rules, not a pre-`authorize` original. A validator reading
`route.authRules` sees the real value.

### 4. Enforcement options — recommendation

**(a) Startup validation hook — RECOMMENDED.**
- *What breaks:* nothing in this repo (see audit: 0 offenders). Downstream apps with a rule-less
  route fail to boot on upgrade — loudly, at deploy time, with the offending routes named.
- *Migration cost:* one line per offending route (`.authorize { public() }` or a real rule). No
  signature change, no recompile of callers, source- and binary-compatible.
- *Loudness:* maximum useful. Fails at boot, before traffic, in every environment including the
  developer's first run — not at 3am on an unauthenticated request nobody logs.
- *Weakness (state it honestly):* runs at startup, not compile time, so a rule-less route can be
  merged and reach CI before it fails — it fails at the first app boot, which for this repo means
  the `AppSpec`/`AppUnderTest` suite, i.e. still in CI.

**(b) Non-defaulted `authRules`.**
- *What breaks:* every direct `ApiRoute.*(...)` construction, including the five factory helpers in
  `ApiRoutes.RouteBuilder` (`routePlain` :330, `routeSse` :340, `routeParams` :349, `routeBody` :359,
  `routeParamsBody` :370) — none of which can know the rules, since `authorize` is applied later in
  the chain. So (b) does not actually work as stated without restructuring the whole builder DSL:
  the constructor genuinely cannot have the rules yet. Making the parameter required would just
  force every factory to pass `emptyList()` explicitly and buy nothing.
- *Verdict:* rejected on mechanism, not merely on cost. Compile-time enforcement would need a
  different shape (e.g. an unauthorized-route type that only `authorize` can convert into a
  mountable route) — a large DSL redesign, out of proportion to the risk. Worth recording as a
  possible future direction, not as this task.

**(c) Default-deny inside `checkAccess`.**
- *What breaks:* silently and remotely. A downstream app that today serves a rule-less route keeps
  booting fine and starts returning 401 to real users at runtime. The failure surfaces as a
  production outage with no startup signal, and the diagnostic (`failedRules` is empty, because
  there are no rules to report) is actively misleading —
  `apiRespondUnauthorized(..., authResult.failedRules)` at `routing.kt:40` would render an empty
  rule list.
- *Migration cost:* same one-line fix, but discovered by users rather than by the deploy.
- *Loudness:* the worst of the three — quiet at deploy, loud in production, unhelpful message.
- *Verdict:* rejected. Same security outcome as (a), strictly worse failure mode. It is the option
  that trades a boot failure for an outage.

**Recommendation: (a).** It is the only option that is both implementable against the current DSL
and fails at a time and place where the fix is obvious. Optionally revisit (b)-as-redesign later;
(c) should not be done even as a belt-and-braces addition, because it converts a would-be startup
failure into a runtime 401 with an empty explanation.

#### Sketch

```kotlin
package io.peekandpoke.funktor.rest

import io.ktor.server.application.Application
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks.ExecutionOrder
import io.peekandpoke.funktor.core.lifecycle.AppStartException

/**
 * Fails app startup when a mounted route declares no authorization rules.
 *
 * A route with an empty rule list passes [io.peekandpoke.funktor.rest.auth.AuthResult.isSuccess]
 * vacuously and is therefore reachable by anonymous callers. Intentionally public routes must say
 * so with `authorize { public() }`.
 */
class ValidateRouteAuthOnAppStarting(
    private val features: Lazy<List<ApiFeature>>,
) : AppLifeCycleHooks.OnAppStarting {

    override val executionOrder: ExecutionOrder = ExecutionOrder.VeryEarly

    override suspend fun onAppStarting(application: Application) {
        val offenders = features.value.flatMap { feature ->
            feature.getRouteGroups().flatMap { group ->
                group.all
                    .filter { it.authRules.isEmpty() }
                    .map { "${feature.name} / ${group.name}: ${it.method.value} ${it.pattern.pattern}" }
            }
        }

        if (offenders.isNotEmpty()) {
            throw AppStartException(
                buildString {
                    append("Route authorization validation failed: ")
                    append("${offenders.size} mounted route(s) declare no authorization rules.\n")
                    append("A route without rules is reachable by ANONYMOUS callers.\n")
                    append("Fix each route below by adding either a real rule or an explicit\n")
                    append("`authorize { public() }` if it is intentionally public:\n")
                    offenders.forEach { append("  - $it\n") }
                }
            )
        }
    }
}
```

Registered next to the existing hook in `funktor/rest/src/jvmMain/kotlin/index_jvm.kt:41`:

```kotlin
singleton(ValidateRoutesOnAppStarting::class)
singleton(ValidateRouteAuthOnAppStarting::class)
```

Exact failure-message format (every offending route named, one per line):

```
Route authorization validation failed: 2 mounted route(s) declare no authorization rules.
A route without rules is reachable by ANONYMOUS callers.
Fix each route below by adding either a real rule or an explicit
`authorize { public() }` if it is intentionally public:
  - Showcase / showcase-rest: GET /api/showcase/plain
  - FunktorConf / funktor-conf: POST /api/funktor-conf/events
```

Identifier choice, and its limit: at runtime the only stable identifiers available are
`ApiFeature.name` (`ApiFeature.kt:8`), `ApiRoutes.name` (`ApiRoutes.kt:35`), `ApiRoute.method`
(`ApiRoute.kt:26`) and `ApiRoute.pattern` (`ApiRoute.kt:29`). **The message cannot print a
`file:line`** — routes carry no source location. `feature / group: METHOD uri` is the most specific
locator obtainable and is enough to grep for. For SSE routes `method` is hardcoded `Get`
(`ApiRoute.kt:152`), so an SSE offender prints as `GET`; if that proves confusing, use
`(route as? ApiRoute.Sse)?.let { "SSE" } ?: route.method.value`.

### Acceptance criteria

Rewritten 2026-12-10 for the mechanism that was built (the auth floor of ULTRA-00087), not the startup hook sketched
in section 4, which was never built.

- [x] A group cannot be written without auth: `authFloor` is a mandatory constructor parameter without default
      (`ApiRoutes.kt:50`); an empty floor aborts group construction (`FloorAuthRuleBuilderSpec`, "an empty floor
      aborts group construction", "an empty floor forAny{} aborts group construction").
- [x] Every registered route gets the floor and a non-empty chain: `addRoute` (`ApiRoutes.kt:214`), the single
      registration point for all five `ApiRoute` subclasses (generic over `ApiRoute`), prepends the floor and refuses
      an empty combined chain (`ApiRoutes.kt:226-231`); routes from the low-level `route {}` path are floored too
      (`FloorAuthRuleBuilderSpec`, "a route created via the low-level route{} path is also floored").
- [x] The start re-checks every route of an injected `ApiFeature`: `AuthChainBootCheck.kt:19` reports a rule-less
      route, run by `ValidateRoutesOnAppStarting`; the message names the route as `Route 'METHOD uri'`. Not covered:
      a route mounted outside any feature, above all one that bypassed `addRoute` (see Still open). Direct test since
      2026-12-10 (`ValidateRoutesOnAppStartingSpec`, "AuthChainBootCheck flags a route with no auth rules at all").
- [x] Intentionally public routes declare it on the group: `authFloor = { public() }` (e.g. `AuthLoginApi.kt:25`;
      `FloorAuthRuleBuilderSpec`, "a public floor makes routes public without any per-route authorize").
- [x] Audit existing mounted routes across `funktor/*` and `funktor-demo`: DONE, see section 2 (83 of 83 declared
      rules; the floor now makes the question moot).
- [ ] Decide whether `estimateAccess` (`ApiRoute.kt:94-97`) should stop folding an empty rule list to `Granted`
      (pinned by `ApiRouteEstimateAccessSpec.kt:96`). Pooled for the maintainer 2026-12-10; recommendation: keep
      `Granted` (it matches the runtime decision, `AuthResult.kt:7`). A rule-less route of an injected `ApiFeature`
      cannot start; a route that bypassed `addRoute` outside a feature can, but the access matrix walks features only
      (`ApiAccessDescriptor.kt`), so the fold never shows it.

## Implementation notes

- Home: a second `AppLifeCycleHooks.OnAppStarting` participant beside `ValidateRoutesOnAppStarting`
  (`funktor/rest/src/jvmMain/kotlin/ValidateRoutesOnAppStarting.kt`), registered in
  `funktor/rest/src/jvmMain/kotlin/index_jvm.kt:41`. Separate class rather than folding into the
  existing one: different concern, and a distinct error message is the whole point.
- `ExecutionOrder.VeryEarly` matches the existing validator
  (`ValidateRoutesOnAppStarting.kt:19`), so both fail before anything expensive boots.
- Keep it a hard `AppStartException` with no config switch. An opt-out flag is how this class of
  check dies — someone flips it during an incident and it never comes back. If a downstream app
  needs an escape hatch, the escape hatch is `authorize { public() }`, which is auditable.
- Superseded note from the original draft: "SUSPECTED in the audit rather than confirmed" — now
  resolved. Confirmed as a real framework defect (§1) with zero current offenders (§2).

## Test evidence

Rewritten 2026-12-10 for the built mechanism.

- [x] Unit, floor: `funktor/rest/src/jvmTest/kotlin/auth/FloorAuthRuleBuilderSpec.kt` (empty floor, constant-mixing
      floor, public floor, floor prepended, low-level `route {}` path floored, healthy group passes the boot validator).
- [x] Unit, `addRoute`: `ValidateRoutesOnAppStartingSpec` ("a route whose own rules bury a constant is rejected at
      construction (addRoute)", "a route added with no rules of its own still gets the floor (non-empty) and passes").
- [x] Unit, start check on an empty chain (2026-12-10): `ValidateRoutesOnAppStartingSpec`, "AuthChainBootCheck flags
      a route with no auth rules at all, which would serve PUBLIC (ULTRA-00059)", a hand-built `ApiRoute.Plain` with
      `authRules = emptyList()` outside any group, exact message. Mutant Z1 (the `isEmpty` branch disabled): rest 1 of
      157 fails, only this test (so the branch was untested before); restored, cmp-identical.
- [x] E2e, 401 at the floor: `funktor/all/src/jvmTest/kotlin/OrgsApiSpec.kt`, `ClusterApiSpec.kt`.
- [x] No storage involvement; no `MatrixTest2d` run needed.
- [x] Suite: `:funktor:rest:jvmTest` under the flock, XML counts in History.

## Open questions

- Downstream apps outside this repo cannot be audited from here. Unknown how many rule-less routes
  exist there, i.e. the real blast radius of the boot failure on upgrade. Needs a CHANGELOG entry
  with the one-line fix, and argues for shipping this in a minor-version bump, not a patch.
- Not read: `funktor-demo/adminapp`, `ops-app`, `console`, `common`. Assumed to contain no JVM
  `ApiRoutes` because the `: ApiRoutes(` grep over `funktor-demo` returned hits only under
  `server/`, but their build configs were not inspected to confirm they have no JVM server target.
- Whether `ValidateRoutesOnAppStarting` is actually reached in every app's boot path was inferred
  from its `singleton(...)` registration at `index_jvm.kt:41` plus the `AppStartException` contract.
  The lifecycle runner that invokes `onAppStarting` and its exception handling were not read.
- `AuthRuleBuilder` was read only to line 60 — `isSuperUser()` is referenced throughout the audit
  but its definition was not read; it is assumed to be a genuine restriction and not a no-op. Worth
  one confirming read before relying on the audit's "all 83 are protected" framing.
- The audit classifies rules by the *first* rule inside each `authorize { }` block. A block
  combining rules (e.g. `forAny(...)`, `ApiRoutes.kt` DSL) would be summarised by its first line
  only. This affects the descriptive accuracy of the table's right-hand column, **not** the
  emptiness check, which is what this task turns on.
- Whether `estimateAccess`'s `Granted`-seeded fold should change is left open above; changing it
  affects the admin access-matrix UI and may need its own task.

## Review record (filled by /feature-review)

### Round 1 ledger (2026-12-10; rung 1; commit 47ca920c5; NOT clean: 1 MAJOR)

| Sev | Finding | Verified | Action |
|---|---|---|---|
| MAJOR (all three charters) | An `ApiRoute` that never passed `addRoute` (public constructor with the default `emptyList()`, `copy(authRules = ...)`, the public `ApiRoutes.routeBuilder`) mounted through the public `Route.handle` is served to anonymous callers and never start-checked; the repo's test server mounts a route outside any feature | CONFIRMED by the coordinator (`routing.kt:65`; `authRules` defaults; `dispatchPhase2` `failed.isEmpty() -> onGranted()` at `routing.kt:192`) | text only: a Still open bullet; code fix (refuse an empty chain at mount) pooled for the maintainer |
| MINOR | S-M4 described as raw Ktor handlers; it is routes mounted outside `ApiFeature`s | CONFIRMED | corrected; raw handlers kept as their own bullet |
| MINOR | Status header and Acceptance item 3 claim "every route" | CONFIRMED | narrowed to routes registered through `ApiRoutes` and routes of injected `ApiFeature`s; header rewrapped |
| NIT | the empty-chain check is at `ApiRoutes.kt:226-231` | CONFIRMED | cited |
| NIT | `AuthChainBootCheck`'s message says "its group declares a floor", false for a hand-built route | CONFIRMED | recorded; reword pending the maintainer |

No finding against the new test or mutant Z1.

### Round 2 (2026-12-10; rung 2; CLEAN in all three charters)

0 CRITICAL, 0 MAJOR on 2b6cbc4d3. MINOR batch from the coordinator, text only, no further gate (the coordinator
checks the diff): the seventh public mount function (inline `Route.handle`, `routing.kt:223`) and the shared
request-time point in the pooled fix; the `server.kt:70` example moved to the S-M4 bullet (public-floored, passed
`addRoute`); Acceptance item 3 and the triage row scoped to routes of injected `ApiFeature`s; the `estimateAccess`
reason (the access matrix walks features only); the stale "review record is empty" line deleted; NITs (SSE grants
inline at `routing.kt:365`; `ApiRoutes.kt:226-231`; S-M4 named as ULTRA-00094's; `TypedRoute` helpers beside the raw
handlers; `RouteBuilder`'s public constructor).

**Red-team follow-up**: ULTRA-00058 (redteam error disclosure)

## Triage against master (2026-12-10, routes track)

Read-only check against master e551ec134. The finding is closed in code; three small leftovers and one stale text.

| Item | State | Evidence |
|---|---|---|
| A group cannot be written without a floor | DONE | `ApiRoutes.kt:50` (`authFloor` without default), `:63` builds it; `FloorAuthRuleBuilderSpec.kt:88` |
| `addRoute` refuses an empty combined chain | DONE | `ApiRoutes.kt:226-231` (`check(withAuto.authRules.isNotEmpty())`) |
| The start re-checks every route of an injected `ApiFeature` | DONE | `AuthChainBootCheck.kt:19` (empty chain is an error), run by `ValidateRoutesOnAppStarting` |
| A direct test of the empty-chain branch | OPEN | no test feeds a rule-less route to `AuthChainBootCheck`: `ValidateRoutesOnAppStartingSpec.kt:74-82` builds through `groupWith`, which prepends the floor. One unit test with a hand-built `ApiRoute.Plain(authRules = emptyList())` plus a mutant (drop the `isEmpty` branch) closes it. |
| `estimateAccess` folds an empty list to `Granted` | NEEDS DECISION | `ApiRoute.kt:94-97`; pinned by `ApiRouteEstimateAccessSpec.kt:96`. See below. |
| Raw Ktor handlers outside `ApiRoutes` | separate, no auth claim (corrected in round 1: S-M4 is routes outside `ApiFeature`s, see Still open) | demo `ApiApp.kt:52` (`/_/ping`), `:70` (`/_/appinfo`); any `Route.handle` outside an `ApiFeature` is invisible to every start check |
| Acceptance boxes and Test evidence describe the never-built `ValidateRouteAuthOnAppStarting` | STALE | rewrite them for the built mechanism (floor, `addRoute`, `AuthChainBootCheck`) when closing |

**The `estimateAccess` question.** A rule-less route of an injected `ApiFeature` cannot start
(`AuthChainBootCheck.kt:19`); a route that bypassed `addRoute` outside a feature can, but the access matrix walks
features only (`ApiAccessDescriptor.kt`), so the fold never shows it. It matters only for a hand-built route in a test
or a tool.
- Option A, keep `Granted`: matches the runtime decision (`AuthResult.kt:7`, no failed rule is success), so
  `estimate` and `check` keep agreeing, which phase 1 relies on (`ApiRoute.kt:107`). Rename the test to say why.
- Option B, fold an empty list to `Denied`: the matrix flags the route, but `estimate` and `check` disagree for it.
- Recommendation: A. No served route reaches the matrix with an empty chain; agreement of estimate and check is the
  stronger invariant.

**Can it close?** Yes, after the one test (OPEN above), the decision on `estimateAccess`, and the rewrite of the stale
boxes. Round 1 added the mount-time gap (Still open), which keeps it open until the maintainer answers.

## History

- 2026-10-21: numbered ULTRA-00059 (was `docs/tasks/20260720-route-auth-default-deny.md`).
- 2026-12-10: triage against master: mechanism done; leftovers: one empty-chain unit test, the `estimateAccess`
  decision (recommendation: keep `Granted`), stale acceptance text; then it can close.
- 2026-12-10: direct unit test of the empty-chain branch of `AuthChainBootCheck` (mutant Z1 RED); acceptance and test
  evidence rewritten for the built mechanism; raw Ktor handlers pointed to ULTRA-00095 (S-M4); `estimateAccess` left
  open (pooled). rest 157/0/0 (19 result files). IN REVIEW (small change, gate next).
- 2026-12-10: round 1 (rung 1) NOT clean (MAJOR: routes bypassing `addRoute` mounted through `Route.handle`); ledger
  recorded; text fixed (Still open, S-M4 corrected, scope of the claims narrowed); code fix pooled. Round 2 next.
- 2026-12-10: round 2 (rung 2) CLEAN; the coordinator's text-only MINOR batch done. Still IN REVIEW: open are the
  pooled questions (mount-time fix, `estimateAccess`, the `AuthChainBootCheck` message).
