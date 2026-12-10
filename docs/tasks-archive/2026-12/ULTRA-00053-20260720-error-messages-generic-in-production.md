# ULTRA-00053: Error responses must not return `cause.message` in production

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (0390aaf88), gates clean, MINORs checked by the coordinator
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Plan:** none — from ULTRA-00054 (error response disclosure audit) (findings 1 + 2)
**Security-critical:** yes

> This is the first implementable slice of the architecture task (its sequencing step 2 + 3). The
> umbrella design is **decided, not open**: default-deny at the render boundary via
> `HasClientMessage`, `Throwable.message` never rendered, option **C** (identity-gated disclosure,
> degrading to correlation-id-only when there is no authenticated caller). Do not re-litigate it
> here.

## Spec

The production branch of `ApiStatusPages` returns the raw exception message
(`funktor/rest/src/jvmMain/kotlin/ApiStatusPages.kt:47-54`):

```kotlin
fun <T> ApiResponse<T>.withCause(call: ApplicationCall, cause: Throwable): ApiResponse<T> {
    val config = call.kontainerOrNull?.getOrNull(AppConfig::class)

    return when (exposesStackTraces(config)) {
        true -> this.withError(cause.stackTraceToString())
        else -> this.withError(cause.message ?: "")   // <-- production
    }
}
```

That is not safe, because exception messages in this stack carry internals. The worst offender is
`karango/core/src/main/kotlin/vault/KarangoDriver.kt:130-138`, verified verbatim:

```kotlin
throw KarangoQueryException(
    query = query,
    message = "Error while querying '${e.message}':\n\n${query.query}\nwith params [${
        vars.keys.joinToString(", ")
    }]",
    cause = e,
)
```

So a correctly-configured **production** app returns the full AQL source, collection names and
bind-variable names to the client on any uncaught query error. Reachable from unauthenticated
endpoints (e.g. sign-in, which does a user lookup). Also leaks via `FileNotFoundException` (paths),
`ConnectException` / `UnknownHostException` (internal host:port), kontainer `ServiceDefinition`
messages (service FQCNs) and Slumber awaker errors (JSON field paths).

Acceptance criteria:

- [ ] `HasClientMessage` exists in `ultra/common` commonMain and is the **only** way an exception's
      own text reaches a client
- [ ] `withCause` renders: `clientMessage` if the cause implements `HasClientMessage`, otherwise a
      fixed generic string; plus a correlation id in **every** environment
- [ ] `Throwable.message` is never passed to `withError`/`withInfo` at a render boundary in any
      environment — including the non-production branch, which now goes through the superuser gate
      instead of the environment gate
- [ ] `exposesStackTraces(config: AppConfig?)` is replaced by an identity check; the `AppConfig`
      lookup disappears from this path
- [ ] Correlation id is minted once per failure, returned to the client, and present on the matching
      `logInternalError` line
- [ ] `KarangoQueryException` carries `query` / bind-var **names** in structured fields; its
      `message` contains no AQL
- [ ] `CouldNotConvertException` implements `HasClientMessage` (see below) so 400s stay useful
- [ ] Log-only warning phase ships first (see "Staged rollout")

## Implementation notes

### 1. `HasClientMessage` — placement

Must be visible to both `funktor/rest` and `karango/core`. Their only common ancestor is
`ultra:common` (`funktor/core/build.gradle.kts:58` `api(project(":ultra:common"))`,
`karango/core/build.gradle.kts:33` `implementation(project(":ultra:common"))`). Put it in
`ultra/common/src/commonMain/kotlin/` so client-side Kotlin can also see it.

> **Build change required:** `karango/core` depends on `ultra:common` with `implementation` scope
> (`karango/core/build.gradle.kts:33`). Once `KarangoQueryException` implements `HasClientMessage`,
> the interface appears in a public supertype and the dependency must become `api`.

```kotlin
package io.peekandpoke.ultra.common

/**
 * Marks an exception whose [clientMessage] is safe to render to any caller, including anonymous
 * ones. It must contain no internals (queries, paths, hosts, FQCNs) and no echo of caller input.
 */
interface HasClientMessage {
    val clientMessage: String
}
```

### 2. Target implementation of `withCause` / `exposesStackTraces`

`exposesStackTraces(config: AppConfig?)` (`ApiStatusPages.kt:32-34`, currently
`config?.ktor?.isNotProduction == true`) is **deleted**, not fixed. Under option C the gate is
identity, not environment. Identity is available on the error path via the request kontainer:
`UserProvider` (`ultra/security/src/jvmMain/kotlin/user/UserProvider.kt:7-9`, `operator fun
invoke(): User`) and `User.permissions.isSuperUser`
(`ultra/security/src/commonMain/kotlin/user/UserPermissions.kt:9`). This is the same source
`AuthRule.CheckCtx` uses (`funktor/rest/src/jvmMain/kotlin/auth/AuthRule.kt:178-179`), so the
security property "you see internals iff you are a superuser" is checkable against one mechanism.

The identity lookup itself must not throw — `UserProvider` resolution goes through the kontainer and
`UserProvider.Lazy` (`UserProvider.kt:53-57`) evaluates a caller-supplied lambda on first access,
which can fail. Wrap it.

Replacement for `ApiStatusPages.kt:32-54`:

```kotlin
/** Rendered instead of any exception text that is not explicitly declared client-safe. */
const val GENERIC_ERROR_MESSAGE = "An internal error occurred. Please quote the error id when reporting this."

/**
 * Whether the current caller may see raw diagnostic detail inline.
 *
 * Identity-gated, not environment-gated: an unknown or unauthenticated caller must never see
 * internals, and a superuser may see them in every environment. Must never throw — the error path
 * is the one place where a secondary failure loses the original error.
 */
fun exposesDiagnostics(call: ApplicationCall): Boolean = try {
    call.kontainerOrNull?.getOrNull(UserProvider::class)?.invoke()?.permissions?.isSuperUser == true
} catch (_: Throwable) {
    false
}

fun <T> ApiResponse<T>.withCause(call: ApplicationCall, cause: Throwable, errorId: String): ApiResponse<T> {
    val clientText = when (cause) {
        is HasClientMessage -> cause.clientMessage
        else -> GENERIC_ERROR_MESSAGE
    }

    return this
        .withError(clientText)
        .withInfo("error-id: $errorId")
        .let {
            when (exposesDiagnostics(call)) {
                true -> it.withInfo(cause.stackTraceToString())
                else -> it
            }
        }
}
```

The `errorId` is minted once in the `on(CallFailed)` handler (`ApiStatusPages.kt:56`) and passed to
both `logInternalError` and `withCause`, so the log line and the response agree:

```kotlin
on(CallFailed) { call, cause ->
    val errorId = newErrorId()
    // ...
    call.logInternalError(message = "error-id: $errorId", cause = cause)
    call.apiRespond(
        ApiResponse.internalServerError<Any>()
            .withError("The request '${call.request.uri}' cause an internal server error")
            .withCause(call, cause, errorId)
    )
}
```

`logInternalError(message: String?, cause: Throwable?)` already takes a message parameter and
interpolates it into the log content (`funktor/core/src/jvmMain/kotlin/error_logging.kt:56-63`), so
no signature change is needed there — only the `CouldNotConvertException` and `NotFoundException`
branches (`ApiStatusPages.kt:65-78`) currently call no logger at all and need one if their error ids
are to be resolvable. Decide per branch; a 400 with a `HasClientMessage` cause arguably needs no id.

Note that `withError`/`withInfo` both append to `ApiResponse.messages`
(`ultra/remote/src/commonMain/kotlin/ApiResponse.kt:417-423`, `454-458`) — there is no separate
field for an error id. Using `withInfo` for the id is the zero-schema-change option; adding a typed
`errorId: String?` to `ApiResponse` would be cleaner but is a cross-platform serialisation change
and should be its own decision.

**Second boundary:** `funktor/rest/src/jvmMain/kotlin/respond.kt:48-69`
(`apiRespondUnauthorized`) still gates on `appConfig.ktor.isNotProduction` (line 57) to leak failed
auth-rule descriptions. It is not an exception boundary, so it is out of scope for `withCause`, but
it must switch to the same `exposesDiagnostics` predicate in this task or the environment gate
survives in the repo and the guard test below cannot assert its absence.

### 3. `KarangoQueryException` restructuring

Current definition — `karango/core/src/main/kotlin/exceptions.kt:6-17`:

```kotlin
open class KarangoException(message: String, cause: Throwable? = null) : Throwable(message, cause)

class KarangoQueryException(
    val query: AqlTypedQuery<*>,
    message: String,
    cause: ArangoDBException,
) : KarangoException(message, cause = cause)
```

Target:

```kotlin
open class KarangoException(message: String, cause: Throwable? = null) : Throwable(message, cause)

/** Thrown when an AQL query fails. Contains the [query] that caused the error. */
class KarangoQueryException(
    val query: AqlTypedQuery<*>,
    /** Names only — never values, which may contain user data or secrets. */
    val bindVarNames: List<String>,
    cause: ArangoDBException,
) : KarangoException(
    message = "AQL query failed: ${cause.message}",
    cause = cause,
), HasClientMessage {
    override val clientMessage: String = "The query could not be completed"

    /** Full diagnostic rendering — for logs and superuser-gated output only, never a response body. */
    fun describe(): String =
        "AQL query failed: ${cause?.message}\n\n${query.query}\nwith params [${bindVarNames.joinToString(", ")}]"
}
```

The `message` parameter is removed from the constructor entirely — that is what forces every call
site to stop concatenating. `cause.message` is an ArangoDB driver message; it stays in `message` for
the logs and is now unreachable by a client because `Throwable.message` is never rendered.

Call site — `karango/core/src/main/kotlin/vault/KarangoDriver.kt:129-139` becomes:

```kotlin
} catch (e: ArangoDBException) {
    throw KarangoQueryException(
        query = query,
        bindVarNames = vars.keys.toList(),
        cause = e,
    )
}
```

**Complete inventory** (`grep -rn "KarangoQueryException\|KarangoException" --include="*.kt"`,
excluding `build/`) — 4 non-import hits, all verified by reading:

| Site | Role | Action |
|---|---|---|
| `karango/core/src/main/kotlin/exceptions.kt:7,13-17` | definition | restructure as above |
| `karango/core/src/main/kotlin/vault/KarangoDriver.kt:130-138` | **only construction site** | drop the `message` argument, pass `bindVarNames` |
| `karango/core/src/main/kotlin/vault/EntityRepository.kt:332-333` | reads `e.query` (not `e.message`) into `RemoveResult(count = 0, query = e.query)` | unaffected by the change; see the `RemoveResult` note below |
| `funktor/cluster/src/jvmMain/kotlin/backgroundjobs/karango/KarangoBackgroundJobsQueueRepo.kt:142-151` | walks the `cause` chain for `ArangoDBException.errorNum == 1210` | unaffected — reads `errorNum`, not the message; the cause chain is preserved |

**No reader of `KarangoQueryException.message` exists outside the render boundary.** The change is
therefore behaviour-preserving for all in-repo consumers.

**`RemoveResult` open question resolved:** `ultra/vault/src/jvmMain/kotlin/results.kt:9` —
`data class RemoveResult(val count: Long, val query: TypedQuery<*>?)` is **not** `@Serializable`, and
neither is `TypedQuery`. kotlinx-serialization cannot emit it, so the success-path leak flagged in
the audit is not reachable through `ApiResponse` serialisation. It remains a footgun for any future
Jackson-based or reflective serialisation of the type; recommend leaving `RemoveResult` alone in
this task and noting it in the architecture doc as closed-for-now.

### 4. Which existing exceptions implement `HasClientMessage` immediately

| Type | Verdict | Justification |
|---|---|---|
| `CouldNotConvertException` (`funktor/core/src/jvmMain/kotlin/broker/exception.kt:14`) | **Yes — with a rewritten message** | It is the one type `ApiStatusPages` already special-cases into a 400 (`ApiStatusPages.kt:65-69`), so default-deny would silently turn every parse error into the generic string. But its five construction sites all echo caller input verbatim: `"Could not convert '$value'"` (`broker/vault/mpdatetime.kt:55`), `"Could not parse ZoneId '$value'"` / `"Could not parse LocalTime '$value'"` / `"Unknown date format '$value'"` / `"Could not parse '$value'"` (`broker/vault/javatime.kt:103,109,114,119`). The interface contract says no input echo. Implement `clientMessage` as a fixed `"A request parameter could not be parsed"`, or add a `field`/`format` property and build the message from those — not from `$value`. |
| `KarangoQueryException` | **Yes** | Covered above. Without it, DB errors become the generic string, which is the correct default anyway; declaring it explicitly makes the "no AQL" property greppable at the type. |
| `NoConverterFoundException`, `InvalidRouteParamsException` (`broker/exception.kt:9,19`) | **No** | Server-side wiring faults, not caller faults. Their messages name internal converter/route types. Generic string is correct. |
| `ConverterException` base (`broker/exception.kt:4`) | **No** | Marking the base would make the two above client-safe by inheritance. Mark leaves only — this is the reason for a marker interface rather than a base class. |
| `AuthError` (`funktor/auth/src/jvmMain/kotlin/AuthError.kt:3-31`) | **Not in this task** | Eight of its nine factories already read as user-facing (`"Invalid credentials"`, `"Weak password"`), but `userNotFound(user)` (line 12-13) and `providerNotFound(provider)` (line 6-7) interpolate identifiers and are exactly the account-enumeration vector owned by ULTRA-00051 (auth error account enumeration). Blanket-marking `AuthError` here would bless the enumeration leak. Coordinate: that task decides the per-factory client messages, this task provides the interface. |
| `AppStartException` (`funktor/core/src/jvmMain/kotlin/lifecycle/AppStartException.kt:9`) | **No** | Never reaches a request boundary. |
| Validation errors | **Unresolved** — see Open questions |

### 5. Correlation id — investigation result

Three candidates were checked. **Recommendation: mint a new one.**

| Candidate | Finding | Verdict |
|---|---|---|
| `TimingInterceptor` (`funktor/core/src/jvmMain/kotlin/coroutines/timing.kt:41-96`) | Read in full. Carries `start`, `activeNs`, `children`, `capturedContext` — **no identifier field of any kind**. It is a CPU-profiling context element. | Reject — nothing to reuse |
| Insights per-request file (`funktor/insights/src/jvmMain/kotlin/impl/InsightsFull.kt:39`) | `private val filename = "records-$date/$dateTime.json"`, derived from `LocalDateTime.now()` at construction (line 30). Already surfaced to clients as `ApiResponse.insights.detailsUri` via `RequestMetricsProvider.getRequestDetailsUri()` (`funktor/rest/src/jvmMain/kotlin/respond.kt:84`). **But:** the default binding is `InsightsConfig.Disabled` (`funktor/insights/src/jvmMain/kotlin/insights_module.kt:37`), which yields `InsightsSlim` whose `getRequestDetailsUri()` returns `null` (`impl/InsightsSlim.kt:8`); it also degrades to `InsightsSlim` when the repository or mapper is missing (`insights_module.kt:46-50`). So it is absent exactly in the production configuration where the correlation id matters most. It is also timestamp-derived, hence collision-prone under concurrency and not opaque. | Reject |
| MDC / Ktor `CallId` | `grep -rn "MDC\|callId\|CallId\|X-Request-Id\|correlationId"` over `*.kt`/`*.xml` outside `build/` returns **zero hits**. Nothing exists. | Nothing to reuse |

Mint a new one at the boundary: a random opaque token (e.g. 12 hex chars from
`kotlin.random.Random` — already imported at `ApiStatusPages.kt:19`, or `UUID.randomUUID()`). Keep
it short enough for a human to read over the phone and long enough not to collide. Do **not** derive
it from a timestamp, request URI, or user id — it must be opaque and unguessable so it cannot be
used to probe whether another request failed.

Scope: mint per **failure**, not per request. A request that fails once produces one id. This is
simpler than a request-scoped id and needs no new coroutine context element or plugin. If a
request-wide id is wanted later, it belongs in a `CallId`-style plugin, which is a separate change.

The id must appear in the response and in `logInternalError`'s output — both driven from the same
local in `on(CallFailed)`, so they cannot drift.

### 6. Staged rollout

Ship in two releases so downstream reliance is discovered before anything breaks.

**Phase 1 — log-only (no behaviour change for clients).** `withCause` keeps its current output, but
additionally logs a WARN whenever `cause !is HasClientMessage` at the boundary:

```
WARN client-message-audit: <cause::class.qualifiedName> reached the render boundary without
HasClientMessage; from <method> <uri>; error-id: <errorId>
```

This produces the real inventory of what downstream apps rely on. Two ways to be honest about it:
log the exception **class name** and the route, never the message, so the audit log does not become
a second copy of the leak. Run for at least one full release cycle in a real deployment.

**Phase 2 — enforce.** Flip `withCause` to the implementation in section 2 and delete
`exposesStackTraces`. The `KarangoQueryException` restructuring (section 3) can land in phase 1
independently — it is a pure improvement that removes the worst payload before the boundary change,
and it is the item worth back-porting if phase 2 slips.

Do **not** offer a config flag to re-enable the old behaviour. That reintroduces the fail-open
environment gate the architecture doc rejected as option A.

## Test evidence

Unit — `funktor/rest/src/jvmTest/kotlin/` (module already has a `jvmTest` source set):

- [ ] `withCause` + arbitrary `RuntimeException("secret internal detail")` + anonymous caller →
      body contains `GENERIC_ERROR_MESSAGE`, does not contain `"secret internal detail"`
- [ ] Same, but caller is a superuser (`UserProvider.static(permissions = UserPermissions.system)`)
      → body additionally contains the stack trace
- [ ] `withCause` + a `HasClientMessage` exception → body contains `clientMessage` and **not**
      `message`
- [ ] `withCause` when the kontainer has no `UserProvider` → generic string, no throw
- [ ] `exposesDiagnostics` when `UserProvider.Lazy` throws → returns `false`, does not propagate
- [ ] The same error id appears in the response and in the captured log output
- [ ] Parameterised over environment: identical output for production and non-production configs
      (this is the regression guard against the environment gate returning)

Karango — `karango/core/src/test/`:

- [ ] `KarangoQueryException.message` contains no `"FOR "`, no `"FILTER "`, no collection name
- [ ] `describe()` does contain the AQL (so the diagnostic path is not accidentally gutted)
- [ ] `bindVarNames` holds names only; no bind **value** appears in any field or in `message`
- [ ] `KarangoBackgroundJobsQueueRepo.tryInsertWithDedupe` still detects errorNum 1210 through the
      restructured exception (cause chain preserved) — `KarangoBackgroundJobsQueueRepo.kt:142-151`

End-to-end — `AppSpec`/`AppUnderTest` (`funktor/testing/src/jvmMain/kotlin/`):

- [ ] Force a failing repo call on a real route; assert the production response body contains
      neither the AQL nor `"Error while querying"` nor `"AQL query failed"`
- [ ] Same route, superuser caller → body does contain diagnostics
- [ ] Storage-touching cases run under `MatrixTest2d` against both DB backends
- [ ] Guard test over rendered bodies: no `java.`, no `io.peekandpoke.`, no `/` path separators
      outside the request URI, no AQL keywords — for the anonymous case in every environment

Commands:

- [ ] `./gradlew :funktor:rest:jvmTest :funktor:core:jvmTest :funktor:cluster:jvmTest :karango:core:test`

## Open questions

- **Validation errors.** The architecture doc names them as `HasClientMessage` candidates, but no
  validation exception type was located in this pass. `grep -rn "class .*ValidationException\|
  ValidationError"` over `*.kt` outside `build/` returned no server-side hit. Kraft's form
  validation (`kraft/core/src/jsMain/kotlin/forms/validation/`) is client-side and does not throw
  across this boundary. **Someone must confirm whether a server-side validation exception exists at
  all** before this bullet can be closed; if none exists, drop it from the spec.
- **Error id in `ApiResponse`.** Section 2 smuggles the id through `withInfo`. Whether to add a
  typed `errorId: String?` to `ApiResponse` (`ultra/remote/src/commonMain/kotlin/ApiResponse.kt:10-19`)
  is undecided — it is a client-visible schema change affecting every consumer and deserves its own
  call. `withInfo` is the shippable option; the typed field is the right one long-term.
- **`CouldNotConvertException` message shape.** Recommending "no input echo" is a contract call, but
  the five sites (`broker/vault/javatime.kt:103,109,114,119`, `broker/vault/mpdatetime.kt:55`) echo
  the value to help the caller fix their own request, and the value is the caller's own input.
  Whether the loss of that hint is acceptable has not been checked with a consumer of these 400s.
- **`NotFoundException` / `CouldNotConvertException` branches log nothing.** `ApiStatusPages.kt:65-78`
  — the 400 branch calls no logger (`logBadRequest` exists at `error_logging.kt:30` but is unused
  here). If those branches return an error id, it resolves to nothing. Not verified whether
  `logBadRequest` has any caller at all.
- **SSE boundary.** The architecture doc flags `funktor/rest/src/jvmMain/kotlin/routing.kt:164-181`
  as unproven. Not investigated in this pass — still open there, not here.

## Implementation (2026-12-10, wt/routes, together with ULTRA-00055)

Disclosure model C, enforced directly (decision "Rollout: enforce directly"); the staged rollout (section 6) is
SUPERSEDED, and so is the error id through `withInfo` (decision: typed field).

- `ultra/common/src/commonMain/kotlin/HasClientMessage.kt`: the marker, `val clientMessage: String`.
- `ultra/remote/src/commonMain/kotlin/ApiResponse.kt`: typed `errorId: String? = null` (last constructor parameter),
  `withErrorId(...)`; `map()` keeps it. Unknown keys checked first, as the decision asks: the TypeScript schema is a
  non-strict `z.object`, which drops keys it does not know; the demo Kotlin clients (`funktor-demo/*/api.kt`) and
  `DevtoolsResponseObserver` decode with `ignoreUnknownKeys = true`. `ApiClient` takes the app's own `Json`, and
  restCodec writes every key, so EVERY answer, 200s included, carries `"errorId": null`: a Kotlin client on an
  older ultra whose `Json` does not ignore unknown keys fails to decode every call, not only error answers. Deploy
  the clients first (Breaking CHANGELOG line below). `EmptyApiResponse`, the interceptors' view, has `errorId` too
  (round 1, m8).
- `ultra/codegen/src/main/resources/ts/runtime/apiResponse.ts`: `errorId` in the interface and the schema;
  `ApiResponseParitySpec` and `ts-verify/verifyRuntime.ts` follow. (`http.ts`, the kraft-msg track's, untouched.)
- `funktor/rest/src/jvmMain/kotlin/ApiStatusPages.kt`: `exposesStackTraces` and `errorDetail` deleted. New:
  `GENERIC_ERROR_MESSAGE`; `newErrorId()` (12 hex chars from `SecureRandom`, minted once per failure);
  `exposesDiagnostics(call)` (the call kontainer's `UserProvider`, `isSuperUser`; a throw is a no; no `AppConfig`
  lookup); `clientMessageOf(cause)` (`clientMessage` or the generic text, never `Throwable.message`); private
  `withDiagnostics(call, cause, errorId)` (sets `errorId`, and for a superuser adds the stack trace as an info
  message). The superuser lookup fails closed: a `UserProvider` that throws, or none in the call kontainer, is no
  superuser, and the answer is still the generic one (round 1, MAJOR A).
  - 500: the uri line, then `clientMessageOf(cause)`, the id, the trace for a superuser.
  - 400 (`CouldNotConvertException`): its `clientMessage`, the id, the trace for a superuser. Now logged
    (`logBadRequest`), so the id resolves.
  - 404: its one message and the id, NO stack trace for anyone. Decided here (see QUESTION): a 404 is no failure to
    diagnose, and its one-message shape is what clients key on (`InsightsSwitchOffSpec`, the ULTRA-00190
    `vue-verify` refusals). An earlier draft added the superuser trace to the 404 and broke `InsightsSwitchOffSpec`
    line 66 (coordinator's full run); fixed, and pinned by the new superuser 404 case.
- `funktor/rest/src/jvmMain/kotlin/respond.kt`: the 401's "Failed auth rules" info is gated by
  `ApiStatusPages.exposesDiagnostics(this)` instead of `appConfig.ktor.isNotProduction`. No environment gate is left
  on a render boundary.
- `funktor/core/src/jvmMain/kotlin/error_logging.kt`: `logNotFound`, `logBadRequest`, `logInternalError(message,
  cause)` take an optional `errorId` and write an `Error-Id: <id>` line. The 400 and the 500 log the throwable, so the
  entry the id finds holds the full trace (round 1, m7); the 404 logs the id and the message, no trace (maintainer,
  2026-12-10). The inspect logging UI searches the message, so the id finds the
  entry (tested through `LoggingApi.list(search = id)`).
- `funktor/core/src/jvmMain/kotlin/broker/exception.kt`: `CouldNotConvertException` implements `HasClientMessage`;
  optional constructor parameters `clientMessage` (default "A request parameter could not be parsed") and
  `expected`; factories `expecting(expected)` and `forParameter(name, cause)`. `forParameter` says "Parameter
  '<name>' must be <expected>", else "Parameter '<name>': <cause's clientMessage>" when the cause declared one,
  else "Parameter '<name>' could not be parsed" (round 1, m6).
- `funktor/core/src/jvmMain/kotlin/broker/vault/javatime.kt`: the four throws use `expecting(...)` with a fixed
  format text, the value is in no message; `mpdatetime.kt:55` names the type, not the value.
- `funktor/core/src/jvmMain/kotlin/broker/IncomingConverter.kt` (the kraft-msg track edits this file too): ONE added
  catch clause, new lines 59-61, `catch (e: CouldNotConvertException) { throw
  CouldNotConvertException.forParameter(k.first.name!!, e) }`. Nothing else in the file changed.
- `funktor/rest/src/jvmMain/kotlin/codec/SlumberRestCodec.kt`: private helper `bodyRejected`. The message (log,
  superuser trace) keeps the full `KType` and the reason; the client message names the SIMPLE type name
  (`(asType.classifier as? KClass<*>)?.simpleName`, fallback "the expected type") and a client-safe reason:
  Slumber's path, "the body is not valid JSON", the map text, or, when a constructor's `require`/`check` refused a
  value, the fixed `REJECTED_VALUE_REASON` "a value does not satisfy its type's constraints" (round 1, MAJOR B,
  coordinator decision, now the maintainer's; the app's `require` text may quote the caller's value). A body that is
  not JSON no longer chains kotlinx's `SerializationException`, whose message quotes the whole body: the cause is a
  new exception carrying the message up to "JSON input:", no cause (round 2 MAJOR). `routing.kt` not touched.
- `KarangoQueryException` restructuring (section 3): BLOCKED, `karango/core` is outside this track. Its message is
  never rendered any more, and ULTRA-00300 already took the values out; worth a small karango ticket.

### QUESTIONs

- QUESTION: a 404 carries the id but never a stack trace (see above). Model C says a superuser gets the trace; read
  as "of a failure", and a 404 has none worth showing. Keep?
- QUESTION: 401 answers get no `errorId`; "every error answer" read as every answer of the status pages (400, 404,
  500). Neither do the 415 (`funktor/rest/src/jvmMain/kotlin/routing.kt:160`), the "Endpoint not implemented"
  500s (`ApiRoute.kt:145, 290, 369, 443`) or handler-built answers (`ApiResponse.badRequest()` in a handler).
  Should they carry one?
- ANSWERED (maintainer, 2026-12-10: "Simple name, fixed"). QUESTION (answered provisionally by the coordinator,
  round 1): a body 400 named the Kotlin type as
  `KType.toString()`, an FQCN. Now every body 400 client text uses the simple name; the FQCN stays in the message
  (log, superuser trace). Keep?
- ANSWERED (maintainer, 2026-12-10: "Simple name, fixed"). QUESTION (coordinator decision, round 1, reversible): a
  body refused by a constructor's `require`/`check` answers
  "Could not convert request body to '<SimpleName>': a value does not satisfy its type's constraints" for every
  caller; the app's own `require` text is in the log and the superuser's trace only. This reverses ULTRA-00292's
  "input only if NOT prod", whose environment gate model C removed. An app wanting a specific text throws a
  `HasClientMessage` exception from its handler instead. Keep?
- QUESTION (round 3): an app's `require` text that quotes a body value goes to the INFO log and the superuser's
  trace, by decision. Is the log side meant too (the log is persisted and read by operators, not only superusers)?
- QUESTION (round 3, still open): does a superuser's 404 answer get a trace? Today no 404 has one (first QUESTION).
- QUESTION: the superuser's stack trace rides as an `info` message (the ticket's sketch), not a typed field.
- QUESTION: the superuser's trace of a URL-parameter 400 includes the java.time parser's message, which quotes the
  caller's own value. Acceptable for a superuser?
- QUESTION: 400 and 404 still log at INFO; the logging UI's default level filter is WARNING, so their ids show only
  after lowering it.
- Follow-ups noticed, not done: an unknown enum value in a URL parameter throws `NoConverterFoundException`
  (`broker/vault/primitive.kt:53`), a 500 for a client error; a malformed `MpInstant`/`MpLocalDate` URL parameter is
  a 404 (the `IllegalArgumentException` path).

### Test evidence

- `ErrorDisclosureE2eSpec` (funktor/all, new; `ErrorDisclosureProbeApi.kt` holds its public probe routes and app):
  run as `ErrorDisclosureProdE2eSpec` (`prod`) and `ErrorDisclosureTestE2eSpec` (`test`), 28 cases each, identical
  expectations (the regression guard against an environment gate). Anonymous and regular callers: a 500 (exact
  messages: the uri line and the generic text), a `HasClientMessage` 500 (its client message), a URL-parameter 400
  ("Parameter 'at' must be a time like '13:45' or '13:45:00'"), a 404 (its one message), a 401 (no failed rules),
  a body refused by a type's echoing `require` (400, "Could not convert request body to 'Ed0EchoBody': a value does
  not satisfy its type's constraints"), and a driver error on Karango and on Monko (`MatrixTest2d`). Every answer
  of the status pages (the 400s, the 404, the 500s) carries a 12-hex `errorId`; the 401 carries none (see
  QUESTION). Every one of these answers, the 400s and the 401 included (round 1, m4), holds in its whole body none
  of the seeded secret, `FOR d IN`, `FILTER`, `Error while querying`, `AQL query failed`,
  `/var/lib`, `java.`, `io.peekandpoke.`, `Exception`, a stack frame. Superuser: the 500, the 400 and both driver
  errors carry the trace (`IllegalStateException`, `CouldNotConvertException`, `KarangoQueryException`,
  `MonkoQueryException`), the body 400 the app's `require` text; the 401 names "Failed auth rules: Forbidden to
  everyone"; the 404 keeps its one message. No 401 carries an `errorId` (asserted null, round 2).
  The id is fresh per failure; for a 500, a 400 and a 404 it is on exactly one app-log line and the inspect logging
  API (`LoggingApi.list(search = id, minLevel = INFO)`) finds exactly that entry. The 500's and the 400's entry
  hold the trace naming the cause's class (round 1, m7); the 404's holds none (maintainer, "Id, no trace"). A body
  that is not JSON and carries the seeded secret gives a 400 whose app-log line (trace inline) and persisted entry
  (message and stack trace) hold nothing of it (round 2 MAJOR). The generic text is pinned as a literal once (m4).
- `ApiStatusPagesFailClosedSpec` (funktor/rest, new, round 1 MAJOR A): a `testApplication` whose call kontainer
  holds a `UserProvider` that throws, or none: a 500 is the two generic messages with a 12-hex `errorId` and no
  trace, a 401 names no failed rules and stays a 401 (nothing threw). Control: a superuser provider in the same app
  gets the trace and the failed rules.
- `ShowcaseWorkersDisclosureTest` (funktor-demo, new): a stored failed run with a seeded secret; the public
  `getWorkers` answers "failure" and no secret.
- Unit: `ApiStatusPagesSpec` (rewritten, 5): generic text, client message, the parameter 400 text, the
  `CouldNotConvertException` default, error-id shape and freshness. `IncomingConverterSpec` (+1),
  `IncomingJavaTimeConverterSpec` (+4 types x 2 inputs): the parameter and the format, no value.
  `SlumberRestCodecSpec`: the body 400's `clientMessage` names the simple type and Slumber's path, a refused
  `require` gives the fixed reason, an `EchoingBody` whose `require` quotes the value keeps it in the message only,
  and no `io.peekandpoke.` in the client message. `ApiStatusPagesSpec` (+2, m6): a parameter whose cause declares a
  client message but no format, and one that declares nothing. `EmptyApiResponseSpec` (+1, m8): reads `errorId`. `ApiResponseSpec` (+3): `withErrorId`,
  `map()`, kotlinx round trip, an envelope without the id, an old-shape reader with `ignoreUnknownKeys`.
  `ApiResponseParitySpec` and `ts-verify` (`apiResponse: keeps the errorId of an error answer`).
- RED before: against the old code every e2e case fails on the missing `errorId`; the cases' own claims are pinned
  by the mutants below.
- Mutation check (cp backup, mutate, run both ErrorDisclosure specs, restore, cmp), all RED, all restored:
  - M1 `exposesDiagnostics` always true: 24 of 46 failed (anonymous/regular see traces and failed rules)
  - M2 `exposesDiagnostics` always false: 10 of 46 (superuser cases)
  - M3 `clientMessageOf` renders `cause.message`: 14 of 46
  - M4 the 401 gate always open (the old `test` behaviour): 4 of 46
  - M5 `IncomingConverter` rethrows without `forParameter`: 4 of 46
  - M6 `logInternalError` without the id: 2 of 46 (log line, logging API)
  - M7 the 404 with the superuser trace (the `InsightsSwitchOffSpec` break): 2 of 46
  - M8 `withDiagnostics` sets no `errorId`: 34 of 46
  - M9 demo `getWorkers` back to `"failure: ${r.message}"`: `ShowcaseWorkersDisclosureTest` 1 of 1
- Round 1 mutants (same protocol, restored, cmp-identical), all RED:
  - M10 `exposesDiagnostics` catch answers `true`: funktor/rest 2 of 145 (the throwing-provider 500 and 401; the
    missing-provider cases cannot reach the catch, as expected)
  - M11 the `try` removed: funktor/rest 2 of 145 (same two)
  - M12 the refused body's client reason back to `rejected.message`: funktor/rest 2 of 145 (`SlumberRestCodecSpec`);
    M12e the same against the two ErrorDisclosure specs: 4 of 54 (the body 400, anonymous and regular, both envs)
  - M13 `logBadRequest` without the throwable: 2 of 54 (the 400's log entry has no trace)
  - M14 `logNotFound` without the throwable: 2 of 54 (the 404's). DROPPED in round 2: the maintainer decided the
    404 logs no trace, so this mutation is now the code itself; the 404 case asserts the absence instead.
  - M15 `forParameter` without the client-message branch: funktor/rest 1 of 145
- Round 2 mutant: M16 `parseBody` chains kotlinx's exception again: funktor/rest 1 of 145 (`SlumberRestCodecSpec`,
  the not-JSON case's trace check); M16e against the two ErrorDisclosure specs: 2 of 56 (the not-JSON log case, both envs).
- Green via `console/wt-gradle.sh` (counts from the XML): `:funktor:all:jvmTest` 751 / 0 failures / 0 errors;
  `:funktor-demo:server:test` 58 / 0 / 0; `:funktor:core:jvmTest` 805 / 0 / 0 (2 skipped); `:funktor:rest:jvmTest`
  136 / 0 / 0; `:ultra:remote:jvmTest` 170 / 0 / 0; `:ultra:codegen:test` 331 / 0 / 0; `:ultra:codegen:tsVerify`
  passed. The funktor/all run predates only the mutants (each restored, cmp-identical). No JS/native compile sweep
  for `ultra/remote` (the change is one defaulted common field).
- After the round-1 fixes, green via `console/wt-gradle.sh` (XML counts), all after the last mutant was restored:
  `:funktor:all:jvmTest` 759 / 0 / 0; `:funktor-demo:server:test` 58 / 0 / 0; `:funktor:rest:jvmTest` 145 / 0 / 0;
  `:funktor:core:jvmTest` 805 / 0 / 0 (2 skipped); `:ultra:remote:jvmTest` 171 / 0 / 0; `:ultra:codegen:test`
  331 / 0 / 0; `:ultra:codegen:tsVerify` passed. A first full funktor/all run failed 4 cases on an assertion of my
  own: the URL-parameter 400 body must not contain the value, but the insights head echoes the request url, the
  caller's own value with it. The assertion now checks the messages (with `shouldDiscloseNothing()` on the body).
- After the round-2 fixes, one run under the heavy-build lock, after the last mutant was restored (XML counts):
  `:funktor:all:jvmTest` 761 / 0 / 0; `:funktor-demo:server:test` 58 / 0 / 0; `:funktor:rest:jvmTest` 145 / 0 / 0;
  `:funktor:core:jvmTest` 805 / 0 / 0 (2 skipped); `:ultra:remote:jvmTest` 171 / 0 / 0; `:ultra:codegen:test`
  331 / 0 / 0; `:ultra:codegen:tsVerify` passed.

Round 3 fixes (2026-12-10): `parseBody` chains a fresh `SerializationException("Malformed JSON at offset N")`
(the offset only when kotlinx names one, digits only), never kotlinx's text; a body failure whose path goes
through a map (`[KEY]`/`[VAL]` anywhere in Slumber's message) chains a fresh `IllegalArgumentException` with the
fixed map text instead of the `AwakerException`. `SlumberRestCodecSpec`: the map case asserts the trace holds no
key; the not-JSON case asserts the cause's text is the fixed one. Mutants, all RED and restored (cmp): M16 cause is
kotlinx's exception (rest 1 of 145), M16e the same (e2e 2 of 56), M17 the cause keeps kotlinx's full message (rest 1
of 145), M18 the map failure chains the `AwakerException` (rest 1 of 145). Green (XML counts): `:funktor:rest:jvmTest`
145 / 0 / 0; under the heavy-build lock `ErrorDisclosureProdE2eSpec` and `ErrorDisclosureTestE2eSpec` 56 / 0 / 0.

### Proposed CHANGELOG

- Breaking: funktor-rest: a 500 shows "An internal error occurred. Please quote the error id when reporting it."
  (or the cause's `HasClientMessage.clientMessage`), never the exception's message; the stack trace is in an error
  answer only for a superuser caller, in every environment (dev and test callers no longer see it). (ULTRA-00053)
- Breaking: funktor-rest: the 401's "Failed auth rules" line is shown to superuser callers only, in every
  environment. (ULTRA-00053)
- Breaking: funktor-rest: `ApiStatusPages.exposesStackTraces` and `ApiStatusPages.errorDetail` are removed; use
  `exposesDiagnostics(call)` and `clientMessageOf(cause)`. (ULTRA-00053)
- Breaking, binary: JVM signatures changed for `logNotFound`, `logBadRequest`, `logInternalError`,
  `ApiStatusPages.logNotFoundWithHint` (new `errorId` parameter), the `ApiResponse` constructor (new `errorId`) and
  the `CouldNotConvertException` constructor; recompile against this version. (ULTRA-00053)
- Breaking: funktor-core: a 400 for a URL parameter names the parameter and, where the converter declares one, the
  expected format ("Parameter 'at' must be a time like '13:45' or '13:45:00'"), never the value. A `CouldNotConvertException` shows its
  `clientMessage` (default "A request parameter could not be parsed"), not its message. (ULTRA-00053)
- Breaking: funktor-rest: a request body refused by a type's `require`/`check` answers "Could not convert request
  body to '<SimpleName>': a value does not satisfy its type's constraints"; the `require` text is shown only in a
  superuser's trace and logged. Every body 400 names the simple type name, not the fully qualified one. (ULTRA-00053)
- Breaking: ultra-remote, wire: every answer, 200s included, carries `"errorId"` (null unless a status-page error
  answer). A Kotlin
  client on an older ultra whose `Json` does not ignore unknown keys fails to decode every call: deploy clients
  first. `ApiResponse.errorId`, `withErrorId`, `EmptyApiResponse.errorId`; the TS runtime's `ApiResponse` has
  `errorId`. (ULTRA-00053)
- Features: funktor-rest: every 400, 404 and 500 of the status pages carries `errorId` and logs it as
  `Error-Id: <id>`: the 400 and the 500 with the full trace, the 404 with its message only; search for it in the
  logging UI. (ULTRA-00053)
- Features: ultra-common: `HasClientMessage`, the one way an exception's own text reaches a client through the
  funktor-rest status pages (400, 500). Answers a handler builds itself are its own business (the auth endpoints
  answer fixed texts). (ULTRA-00053)

Proposed amendment of master's unreleased ULTRA-00052 bullet (the coordinator applies it at merge): in "every other
name (...) is production: no stack traces in error answers, no failed auth rules in 401s, no fixtures", replace
the part after the colon with "no fixtures. (Error answers no longer depend on the environment: stack traces and
failed auth rules go to superuser callers only, ULTRA-00053.)"

### Docs statements

- No docs page or LLM mirror says error answers carry stack traces, names `exposesStackTraces`/`errorDetail` or
  lists the envelope fields (grep of `docs-site/src`): nothing became false. Missing, for the docs follow-up:
  `errorId` and finding it in the logging UI, `HasClientMessage` for app exceptions, the superuser-only trace.
- DOCS follow-up note (round 2): an app exception implementing `HasClientMessage` must not take `clientMessage` as
  its only String constructor parameter: coroutine stack-trace recovery (debug JVMs) re-creates exceptions through
  such a constructor and passes the MESSAGE into it, so the internal message would become the client message.
  Also: kraft showing the `errorId` to users (round 1, m8).

## Review record (filled by /feature-review)

| Reviewer | Verdict | Confirmed findings |
|---|---|---|
| 1. Implementation & code style | | |
| 2. Domain expert | | |
| 3. Security | | |

Fixes applied: see the round ledger below.

### Round ledger

Written before the round-1 fixes. Verified against the code before acting (adversarial check per finding).

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `funktor/rest/src/jvmMain/kotlin/ApiStatusPages.kt` (`exposesDiagnostics`, catch) | The fail-closed branch (UserProvider throws, or is missing) is untested; a mutant turning the catch into `true` survives. Domain listed it MINOR. | FIXED | Confirmed: no test builds a call kontainer whose UserProvider throws or is absent; the e2e callers all resolve. |
| 1 | MAJOR | `funktor/rest/src/jvmMain/kotlin/codec/SlumberRestCodec.kt:139, :164-168` | The rejected-value branch declares `rejected.message` client-safe, but an app's `require` text interpolates input; ULTRA-00292's maintainer decision ("input only if NOT prod") rested on an environment gate model C removed. | FIXED (coordinator decision, reversible, goes to the maintainer as a QUESTION) | Confirmed: `bodyRejected` passes the message as `clientMessage` in every environment. Settled ULTRA-00292 NIT 1.6 reopens: its reason ("the developer's text", accepted under an env gate) is factually changed by model C. |
| 1 | MINOR m1 | `ultra/common/src/commonMain/kotlin/HasClientMessage.kt`, CHANGELOG | KDoc and CHANGELOG claim more scope than the status pages; the auth endpoints (ULTRA-00051) still echo messages. | FIXED | |
| 1 | MINOR m2 | ticket, CHANGELOG | The `errorId` wire change is Breaking: every answer, 200s included, carries `"errorId": null`; strict older Kotlin clients fail every call. "cannot read the new field" is wrong. ULTRA-00052's unreleased bullet is no longer environment-driven. | FIXED | |
| 1 | MINOR m3 | `KtorConfigSpec.kt:11-13, :30-31`, `DriverErrorsLeakE2eSpec.kt:218, :419`, `SlumberRestCodecSpec.kt:64` | Stale comments name the old environment gate. | FIXED | |
| 1 | MINOR m4 | `ErrorDisclosureE2eSpec` | 400 and 401 cases lack `shouldDiscloseNothing()`; the generic text should be a literal once; "every one" in the evidence overclaims. | FIXED | |
| 1 | MINOR m5 | ticket QUESTION | The 401 QUESTION should also list the 415 (`routing.kt:160`) and the "Endpoint not implemented" 500s (`ApiRoute.kt:145, 290, 369, 443`). | FIXED | |
| 1 | MINOR m6 | `funktor/core/src/jvmMain/kotlin/broker/exception.kt` (`forParameter`) | With no `expected` and a non-default cause `clientMessage`, the parameter text drops it. | FIXED | |
| 1 | MINOR m7 | `funktor/core/src/jvmMain/kotlin/error_logging.kt` | `logBadRequest`/`logNotFound` do not log the throwable, so the id finds no trace. | FIXED | |
| 1 | MINOR m8 | `ultra/remote` `EmptyApiResponse` | Lacks `errorId`. | FIXED | Kraft showing the id goes to the DOCS follow-up note. |
| 1 | MINOR m9 | `ApiStatusPages.withDiagnostics` | Should be private. | FIXED | |
| 1 | out of scope | karango, hostname | `KarangoQueryException` follow-up ticket; the hostname in every answer (S5). | NOT THIS TRACK | Coordinator takes both to the maintainer. |
| 2 | MAJOR | `funktor/rest/src/jvmMain/kotlin/codec/SlumberRestCodec.kt:165-169` (`parseBody`) | Impl MAJOR 1, domain D1, security S1 agree: the not-JSON 400 chains kotlinx's `SerializationException`, whose message quotes the raw body ("JSON input: ..."); since m7 the 400 log stores the cause chain, so a malformed sign-in body puts the password into the persisted log. | FIXED | Confirmed: `bodyRejected(asType, "the body is not valid JSON", e)` passes `e` as cause, and `logBadRequest` now logs the throwable. Round 1's m7 made a latent chain reach the log. |
| 2 | MINOR | `funktor/core/src/jvmMain/kotlin/error_logging.kt` (`logNotFound`) | Maintainer decision 2026-12-10 "Id, no trace": a 404 logs the id and the message, no throwable. | FIXED | The e2e 404 triple checks the id and no trace; mutant M14 dropped (it pinned the trace the decision removes). The 400 keeps its trace, now clean of the body. |
| 2 | MINOR | `ultra/common/src/commonMain/kotlin/HasClientMessage.kt` | KDoc should say "no fully qualified class names". | FIXED | |
| 2 | MINOR | `ErrorDisclosureE2eSpec`, `ApiStatusPagesFailClosedSpec` | The 401 evidence should assert `errorId` is null. | FIXED | |
| 2 | MINOR | DOCS follow-up note | An app exception must not take `clientMessage` as its only String constructor parameter: coroutine stack-trace recovery copies the message into it in debug JVMs. | FIXED (note in Docs statements) | |
| 2 | NIT | `ApiStatusPagesFailClosedSpec.kt:82`; `exception.kt` (`forParameter`); CHANGELOG | `"$name"` template; `forParameter` copies `expected` (remove if unread); wire bullet "null unless a status-page error answer"; Breaking half line on changed JVM signatures; pin "A request parameter could not be parsed" as a literal; 400 line "and, where the converter declares one, the expected format". | FIXED | |

| 3 | MINOR (all three) | `funktor/rest/src/jvmMain/kotlin/codec/SlumberRestCodec.kt:171` (`parseBody`) | `substringBefore("\nJSON input:")` fails open: if kotlinx rewords its message, the whole body is back in the 400 log. | FIXED | Confirmed: the cut depends on kotlinx's wording. The chained exception now carries fixed text only (and the offset number, when kotlinx names one). |
| 3 | MINOR (security) | `ultra/slumber/src/jvmMain/kotlin/builtin/collections/MapAwaker.kt:64-65`, `SlumberRestCodec.kt:140` | A body map KEY reaches the persisted 400 log and the superuser trace through the chained `AwakerException`, whose path holds the raw key. | FIXED | Confirmed: only the answer's text drops a map path; the cause is chained as is. A failure through a map now chains a fresh exception without the path. |
| 3 | NIT | ticket, CHANGELOG and QUESTIONs | Features bullet (the 404 logs its message only), body-400 bullet (the `require` text in the superuser trace too), Breaking-binary bullet (`CouldNotConvertException` constructor, `logNotFoundWithHint`), QUESTIONs 3 and 4 answered, the stale "until ULTRA-00051". | FIXED | |

Round 2 ran on reviewer-opus-high standing in for rung 2 (Fable unavailable until Dec 11 12:00); round 3 will be rung 2 on Fable. Two rounds without a clean one: the maintainer was asked and decided "Fix, round 3" (2026-12-10).

**Red-team follow-up**: ULTRA-00058 (redteam error disclosure)

## Maintainer decisions (2026-12-09)

- Disclosure model C (see ULTRA-00055): generic message plus error id for all; trace only for superuser callers.
- The error id is a typed nullable `errorId` field on `ApiResponse` (check first that the Kotlin and TypeScript clients ignore unknown keys).
- Rollout: enforce directly (production already shows nothing of a 500's cause since ULTRA-00292).
- A 400 for a bad URL parameter names the parameter and the expected format, never the caller's value.
- `HasClientMessage` lives in `ultra/common`.

## Maintainer decisions (2026-12-10)

- After two unclean rounds: "Fix, round 3".
- A 404 logs "Id, no trace": the error id and the message, no throwable.
- A body 400 names the "Simple name, fixed": the simple type name, and fixed words when a constructor's `require`
  refused a value (was the coordinator's round-1 decision and QUESTION 3; now settled).
- The hostname and url in the insights head of every answer: ULTRA-00390 on master (superuser only), not this batch.

## History

- 2026-10-21: numbered ULTRA-00053 (was `docs/tasks/20260720-error-messages-generic-in-production.md`).
- 2026-12-10: implemented on wt/routes with ULTRA-00055 (model C, typed `errorId`, enforced directly); IN REVIEW.
- 2026-12-10: IN PROGRESS. IN REVIEW: implemented on wt/routes, waiting for the review gate
- 2026-12-10: round 1 not clean (2 MAJOR, 9 MINOR); ledger written, all fixed on wt/routes; IN REVIEW for round 2.
- 2026-12-10: round 2 not clean (1 MAJOR: the not-JSON body in the 400 log); maintainer decisions recorded; fixed on wt/routes; IN REVIEW for round 3.
- 2026-12-10: round 3 (rung 2, Fable) CLEAN in all three charters; its MINORs and NITs fixed on wt/routes (the
  coordinator checks the diff, no new gate).
- 2026-12-10: DONE. merged into master 2026-12-10 (0390aaf88), gates clean, MINORs checked by the coordinator
