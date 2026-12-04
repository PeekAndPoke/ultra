# ULTRA-00379: Start-findings collector: every startup check reports into one service, one gate stops the start

> **Status (2026-12-04): IN PROGRESS.**
>
> **Part of:** ULTRA-00251 (Epic: Funktor framework (boot, requests, messaging, cluster))

## Why this exists

A Funktor app start hook stops the start only when it throws `AppStartException`
(`funktor/core/src/jvmMain/kotlin/lifecycle/AppLifeCycleBuilder.kt`); anything else is logged and the app starts. Found
twice on 2026-12-02: ULTRA-00136's session start check never stopped an app until it was wrapped, and the duplicate-realm
check (`AuthSystemAppHooks.validateRealms`, an `AuthError`) still does not (ULTRA-00136 delta review, D2). Each check
also stops at its first problem, so an operator fixes one, redeploys and meets the next.

The maintainer (2026-12-02): "It would be nice if the startup checks could all contribute to a set shared findings.
Probably a stateful service. And after all hooks are run this service checks if there is anything preventing the app to
start. Why? So the user can see all issues at once and we would have a single place coupled to the App start
exception." Then "New ticket after merges (Recommended)": build it after ULTRA-00136, 00373 and 00376 merge.

## Design (agreed in principle, 2026-12-02)

- A stateful start-findings service (kontainer singleton for the app's life): `error(source, message)`,
  `warning(source, message)`; messages carry names, never stored values (ULTRA-00300).
- Checks only report; they never throw for a finding.
- One gate runs after all `OnAppStarting` hooks and before anything serves or works (servers, workers,
  `OnAppStarted`): it throws ONE `AppStartException` listing every error; warnings are logged once in a summary.
- A hook with side effects (e.g. ensuring repositories) may ask whether blocking findings exist so far and skip its work.

## Re-confirmed (maintainer, 2026-12-04)

Build as described:

1. A start-findings service in funktor core (kontainer singleton): `error(source, message)`, `warning(source, message)`;
   messages carry names, never stored values.
2. One gate after all `OnAppStarting` hooks, before servers, workers and `OnAppStarted`: one `AppStartException`
   listing every error; warnings logged once in a summary.
3. A hook that throws `AppStartException` itself still stops the start (apps' own hooks keep working).
4. Moved onto it: repository hook check (ULTRA-00103), session store check (ULTRA-00136), duplicate realm
   (ULTRA-00136 D2), repository ensure failures (ULTRA-00373), and the checks that throw today:
   `InsightsEnvironmentCheck`, `CollectorKeyUniquenessCheck`, route validation (`ValidateRoutesOnAppStarting`,
   `RouteBootCheck`). Every other start hook is audited: reports a finding or is documented as log-only on purpose.
5. Ensuring repositories skips its writes when errors already exist.
6. Standard review gate.

## The work

- The service and the gate in funktor core; lifecycle ordering pinned.
- Move onto it: the repository hook check (ULTRA-00103), the session start check (ULTRA-00136), the duplicate-realm check
  (ULTRA-00136 D2, moved here), repository ensure failures (ULTRA-00373), and an audit of every other app start hook in
  the repo (each either reports a finding or is documented as log-only on purpose).

## Acceptance

- [x] An e2e app with several problems at once (duplicate realm, no session store, a repo missing its hook, an
      unreachable repository) fails to start with one AppStartException naming all of them. RED first. *(Names the
      three check errors; the unreachable repository is not named, because item 5 skips the ensure when errors exist.
      See "Open question" below.)*
- [x] Each moved check has its own e2e (the app does not start; a warning-only finding starts).
- [x] Docs: the start-up checks and how an app adds its own.

## Implementation (2026-12-04, wt/start-findings)

### What was built

- `AppStartFindings` (funktor core, `lifecycle/AppStartFindings.kt`): `error(source, message)`,
  `warning(source, message)`, `hasErrors()`, `errors`, `warnings`. Registered as a kontainer singleton in
  `Funktor_Core`. Thread-safe (one lock).
- The gate (`AppLifeCycleBuilder.runStartingHooks`): after the last `OnAppStarting` hook, before the other four phases
  are subscribed and before the app's module code (routing, servers, workers) runs. One `AppStartException`:
  `The app cannot start, N error(s) found at start:` then `  - [source] message` per error, continuation lines
  indented. Warnings are logged once, at WARN, in one summary, also when the start goes on.
- A hook that throws `AppStartException` itself (decision): the run stops at once, as before (no later hook runs); its
  message joins the findings as an error with the hook's class name as source, and the gate throws ONE exception
  listing the earlier findings plus that one, with the hook's exception as cause. Any other throwable of a hook is
  still only logged (unchanged).
- `ExecutionOrder.StartChecks` (50000, above `ExtremelyEarly`): every report-only check runs at it, so
  `EnsureRepositoriesOnAppStarting` (`ExtremelyEarly`) runs after all of them by declaration, not by accident.
- `register(hooks)` gained a `findings` parameter with a default; `register(kontainer)` takes the kontainer's
  singleton.

Moved onto the findings (none throws for a finding any more):

| Check | Source | Was | Now |
|---|---|---|---|
| `ValidateRepositoryHooksOnAppStarting` | `Repository hook check` | one throw, all errors; warnings logged | one error per item, warnings as warnings; a check that throws is an error (fail closed) |
| `AuthSystemAppHooks`, session store | `Auth` | `AppStartException` | error |
| `AuthSystemAppHooks`, duplicate realm | `Auth` | `AuthError`, only logged: the app started (bug) | error; both checks always run, neither hides the other; a throwing realm check is an error |
| `EnsureRepositoriesOnAppStarting` | `Repositories` | one throw after all repositories | one error per failing repository (name + exception class); skips all writes and reports a warning when errors exist |
| `InsightsEnvironmentCheck` | `Insights` | `AppStartException` | error (route set-up still throws, it runs after the gate) |
| `CollectorKeyUniquenessCheck` | `Insights collectors` | `AppStartException` | error |
| `ValidateRoutesOnAppStarting` (+ `RouteBootCheck`s) | `Route validation` | one aggregated throw | one error per route message |

API changes (public): `ValidateRepositoryHooksOnAppStarting.validateOrThrow(log)` is now `validate(log)`;
`EnsureRepositoriesOnAppStarting.ensureOrThrow(log)` is now `ensure(log)`; `ValidateRoutesOnAppStarting.validateOrThrow()`
is now `validate(): List<String>`; the constructors of the moved checks take `AppStartFindings`;
`AuthSystem.findDuplicatedRealmIds()` is new (`validateRealms()` kept).

### Audit of every other `OnAppStarting` hook in the repo

| Hook | Decision |
|---|---|
| `VaultHookScopeBinder` (core) | No finding possible (binds a scope). Comment added. |
| `RepairManOnAppStartingHook` (core) | Log-only on purpose: repairs are best effort, `RepairMan` logs each failure. Comment added. |
| `GlobalLocksCleanupOnAppStarting` (cluster) | Log-only on purpose: housekeeping. Comment added. |
| `JwtSigningKeyOnAppStarting` (rest) | Log-only on purpose: announces the signing key, nothing to refuse. Comment added. |
| `EnsureOrganisationOnAppStarting` (saas) | Log-only on purpose: a failure is logged by the lifecycle. Comment added. See open question 2. |

No `OnAppStarting` hook exists outside `funktor/` (grep over the repo, incl. `funktor-demo`). `IntrospectionApi`
only lists hooks.

### RED evidence

`StartFindingsE2eSpec` (the acceptance) was written against base 3cdd1d9f first: the core changes were moved aside
(`cp` to the scratchpad; the base versions written with `git show 3cdd1d9f:<path>`), the spec run, the changes put
back and compared. RED for the right reason: `StartFindingsE2eSpec.kt:161`, "the session store check": the message
named only the repository hook check (base stops at the first throwing hook). XML: tests=1 failures=1. A first RED run
failed earlier, on the "one exception" count: coroutine stack-trace recovery copies an exception with the original as
cause, so the spec now counts distinct messages; noted, then re-run RED as above.

### Mutants (each in the foreground, `cp` backup, mutate, run, restore, `cmp`; counts from the XML)

| # | Mutant | Killed by (failures from the XML) |
|---|---|---|
| M1 | gate not run (final `findings.gate` removed) | `AppStartFindingsSpec` 2/5, `StartFindingsE2eSpec` 1/1, `StartCheckDuplicateRealmE2eSpec` 1/1 |
| M2 | gate moved into the `OnAppStarted` handler, after the hooks | `AppStartFindingsSpec` 1/5 ("the module code after the lifecycle did not run": expected 0, was 1) |
| M3 | only the first error reported (`errors.take(1)`) | `AppStartFindingsSpec` 2/5, `StartFindingsE2eSpec` 1/1 |
| M4 | ensure does not skip when errors exist | `EnsureRepositoriesOnAppStartingSpec` 1/4, `StartFindingsE2eSpec` 1/1 ("neither collection was created") |
| M5a | repository hook check drops its errors | `ValidateRepositoryHooksOnAppStartingSpec` 1/3, `RepositoryHookCheckE2eSpec` 1/1, `StartFindingsE2eSpec` 1/1 |
| M5b | session store check drops its error | `AuthRealmSessionSpec` 1/45, `SessionsStartCheckE2eSpec` 1/1, `StartFindingsE2eSpec` 1/1 |
| M5c | duplicate realm check drops its error | `AuthRealmSessionSpec` 1/45, `StartCheckDuplicateRealmE2eSpec` 1/1, `StartFindingsE2eSpec` 1/1 |
| M5d | ensure drops its per-repository error | `EnsureRepositoriesOnAppStartingSpec` 1/4, `EnsureRepositoriesOnAppStartE2eSpec` 1/1 |
| M5e | insights environment check drops its error | `InsightsEnvironmentSpec` 1/10, `StartCheckInsightsEnvironmentE2eSpec` 1/1 |
| M5f | collector key check drops its error | `CollectorKeyUniquenessCheckSpec` 1/3, `StartCheckCollectorKeyE2eSpec` 1/1 |
| M5g | route validation drops its errors | `ValidateRoutesOnAppStartingSpec` 1/6, `StartCheckRouteValidationE2eSpec` 1/1 |
| M6 | ensure ordered before the checks (`StartChecks + 1`) | `EnsureRepositoriesOnAppStartingSpec` 1/4, `StartFindingsE2eSpec` 1/1 |
| M7 | a hook-thrown `AppStartException` does not join the findings | `AppStartFindingsSpec` 1/5 |

All 13 killed, none survived. Every file restored and `cmp`-equal.

### GREEN of record (each module task once, sequentially, results dir emptied, verified tree)

JVM compile sweep (`compileKotlinJvm compileTestKotlinJvm compileKotlin compileTestKotlin --continue`): no `e:`.

| Task | Suites | Tests | Skipped | Failures | Errors |
|---|---|---|---|---|---|
| `:funktor:core:jvmTest` | 11 | 782 | 2 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 15 | 176 | 0 | 0 | 0 |
| `:funktor:auth:jvmTest` | 28 | 442 | 0 | 0 | 0 |
| `:funktor:insights:jvmTest` | 17 | 119 | 0 | 0 | 0 |
| `:funktor:rest:jvmTest` | 17 | 133 | 0 | 0 | 0 |
| `:funktor:saas:jvmTest` | 8 | 60 | 0 | 0 | 0 |
| `:funktor:all:jvmTest` | 51 | 688 | 0 | 0 | 0 |

Docs: `docs-site/src/pages/ultra/funktor/core.astro` (Start-up checks) and `docs-site/src/data/llms/funktor.md`
(App start); `pnpm build` in docs-site: 119 pages, complete.

### Open questions

1. **The acceptance and item 5 conflict.** With a duplicate realm, no session store and a repo missing its hook, errors
   exist before `EnsureRepositoriesOnAppStarting` runs, so it skips (item 5) and never meets the unreachable
   repository: the one exception names three problems, not four. Built: item 5 as binding; the acceptance e2e asserts
   the three, and that neither a Karango nor a Monko collection was created; the unreachable repository alone is named
   by `EnsureRepositoriesOnAppStartE2eSpec`. Alternative if the maintainer wants all four: on errors, ensure runs a
   read-only probe per repository instead of skipping (`validateIndexes()` reads; but Karango answers 404 for a
   collection not created yet, so it needs care). Not built.
2. **Other writers at start.** `EnsureOrganisationOnAppStarting`, `GlobalLocksCleanupOnAppStarting` and `RepairMan`
   still write when errors exist (they run after ensure and before the gate). Should they also skip on
   `hasErrors()`? Not in this ticket's scope; kept as before.
3. A non-`AppStartException` throwable of a hook is still only logged (unchanged by design). A check that wants to
   fail closed catches and reports, as the moved checks do.

### Proposed CHANGELOG

**Breaking**
- Funktor start-up checks report into `AppStartFindings` instead of throwing; one `AppStartException` after all
  `OnAppStarting` hooks lists every error. Renamed: `ValidateRepositoryHooksOnAppStarting.validateOrThrow` to
  `validate`, `EnsureRepositoriesOnAppStarting.ensureOrThrow` to `ensure`, `ValidateRoutesOnAppStarting.validateOrThrow`
  to `validate()` (returns the messages). The constructors of the moved checks take `AppStartFindings`. A kontainer
  built without `funktorCore` must register `singleton(AppStartFindings::class)`.

**New**
- `AppStartFindings` (`error`, `warning`, `hasErrors`) and `ExecutionOrder.StartChecks`: an app adds its own start
  check and sees every start-up problem at once.
- `AuthSystem.findDuplicatedRealmIds()`.

**Fixes**
- A duplicate auth realm id now stops the start (it was an `AuthError`, which the lifecycle only logged).
- `EnsureRepositoriesOnAppStarting` writes nothing when a start-up check found an error, and runs after every check by
  declared order.

## History

- 2026-12-03: created.
- 2026-12-04: plan re-confirmed by the maintainer; IN PROGRESS on wt/start-findings.
- 2026-12-04: IN PROGRESS.
- 2026-12-04: implemented on wt/start-findings: service, gate, seven checks moved, audit, RED, 13 mutants killed, GREEN of record per module. Review gate pending.
