# ULTRA-00379: Start-findings collector: every startup check reports into one service, one gate stops the start

> **Status (2026-12-04): DONE.**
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
- A hook that throws (as of gate rounds 2 and 3): in the band (`StartChecks` or above) any throwable is a finding
  (an `AppStartException` with its message, anything else as "The hook could not run (<class>), see the log") and the
  band goes on; the first `AppStartException` is the gate's cause, later ones are suppressed in it. Below the band an
  `AppStartException` is recorded, so every later hook is skipped and logged; any other throwable is only logged.
- `ExecutionOrder.StartChecks` (50000, above `ExtremelyEarly`): every report-only check runs at it, so
  `EnsureRepositoriesOnAppStarting` (`ExtremelyEarly`) runs after all of them by declaration, not by accident.
- `register(hooks)` became `register(hooks, findings)`, `findings` required (gate round 1); `register(kontainer)` takes
  the kontainer's singleton.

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
`AuthSystem.findDuplicatedRealmIds()` is new and internal; `validateRealms()` is deprecated (gate round 1).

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
| M4 | ensure does not skip when errors exist | `EnsureRepositoriesOnAppStartingSpec` 1/4, `StartFindingsE2eSpec` 1/1 ("neither collection was created"). *Stale since gate round 1: the runner's skip now keeps ensure from running after a failed check, which masks the e2e; only `EnsureRepositoriesOnAppStartingSpec:52` ("with errors already reported, no repository is touched") guards the ensure skip itself.* |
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

1. **The acceptance and item 5.** Decided by the coordinator in gate round 1: the ensure skip wins, the acceptance
   names three problems; kept as built. (With errors before ensure, it skips and never meets the unreachable
   repository; that one alone is named by `EnsureRepositoriesOnAppStartE2eSpec`.)
2. **Other writers at start.** The round-0 text said they were "kept as before"; that was wrong: with the checks moved
   to `StartChecks` and no longer throwing, `RepairMan`, `GlobalLocksCleanupOnAppStarting`,
   `EnsureOrganisationOnAppStarting` and app hooks ran before the gate on un-ensured repositories. Fixed in gate
   round 1 (MAJOR 1): hooks below `StartChecks` do not run once an error exists.
3. Superseded by gate round 2 item 1: a check (in the band) that throws is a finding, so it fails closed without a
   try/catch; below the band any other throwable is still only logged.

### Proposed CHANGELOG

**Breaking**
- Funktor start-up checks report into `AppStartFindings` instead of throwing; one `AppStartException` after all
  `OnAppStarting` hooks lists every error. Renamed: `ValidateRepositoryHooksOnAppStarting.validateOrThrow` to
  `validate`, `EnsureRepositoriesOnAppStarting.ensureOrThrow` to `ensure`, `ValidateRoutesOnAppStarting.validateOrThrow`
  to `validate()` (returns the messages). The constructors of the moved checks take `AppStartFindings`. A kontainer
  built without `funktorCore` must register `singleton(AppStartFindings::class)`.

- The repository hook check, the auth checks, the two insights checks and route validation now run at
  `ExecutionOrder.StartChecks` (they ran at `ExtremelyEarly + 1`, `Normal` and `VeryEarly`).
- Hooks below `StartChecks` (repairs, lock clean-up, `ensureOrganisation`, an app's own) no longer run when a start
  check found an error; the start stops after the checks.
- A hook that throws `AppStartException` no longer propagates it as is: the gate's `AppStartException` lists it with
  the other findings (new message); the first one thrown is the cause, later ones are suppressed in it.
- `AppLifeCycleBuilder.register(hooks)` is now `register(hooks, findings)`, `findings` required.
- `AuthSystem.validateRealms()` is deprecated: duplicate realm ids are reported at start into `AppStartFindings`.
- The band rule: a hook at `StartChecks` or above that throws is a finding (an `AppStartException` with its message,
  anything else as "The hook could not run (<class>), see the log") and the other checks still run; below the band an
  `AppStartException` stops every later hook and any other throwable is only logged. An app hook at a custom order of
  50000 or more is now in the band.
- Changed message texts (no compile signal): every start error now reads
  `The app cannot start, N error(s) found at start:` then `  - [<source>] <message>`. The old texts were:
  - repository hook check: `Repository hook check failed, the app cannot start until each item below is fixed:` and
    `Repository hook check could not run`; now one `[Repository hook check]` item per error.
  - ensure: `Repositories could not be set up, the app cannot start: <VaultException message>`; now one
    `[Repositories] Repository '<name>' could not be set up (<class>)` per repository.
  - route validation: `Route validation failed`, a dash, then `the app cannot start until every item below is
    resolved (each line states its fix):`; now one `[Route validation]` item per message.
  - session store: the bare `SessionStore.Unconfigured.MESSAGE`; now `[Auth] <MESSAGE>`.
  - duplicate realm: `Found duplicated authentication realms: [...]` as a logged `AuthError`; now `[Auth]` with the
    same text.
  - insights environment and collector keys: the same texts, now under `[Insights]` and `[Insights collectors]`.

**New**
- `AppStartFindings` (`error`, `warning`, `hasErrors`) and `ExecutionOrder.StartChecks`: an app adds its own start
  check and sees every start-up problem at once.

**Fixes**
- A duplicate auth realm id now stops the start (it was an `AuthError`, which the lifecycle only logged).
- The session store, realm, collector key and route checks fail closed: a check that throws is logged and is an error.
- `EnsureRepositoriesOnAppStarting` writes nothing when a start-up check found an error, and runs after every check by
  declared order.

## Gate round 1 (level 1, 2026-12-04): NOT CLEAN, one MAJOR; the batch

Coordinator ledger, each finding and what was done:

| # | Sev | Finding | Done |
|---|---|---|---|
| 1 | MAJOR | Writers (RepairMan, GlobalLocksCleanup, EnsureOrganisation, app hooks) ran before the gate on un-ensured repositories when a check had found an error (on master the throwing hook check had stopped them) | FIXED in the runner: every hook at `StartChecks` or above runs; below it, once `findings.hasErrors()`, each remaining hook is skipped (one WARN line per skipped hook, by class name) and the gate throws. The ensure skip stays as a second line. RED first (below). KDoc of `AppStartFindings`, `EnsureOrganisationOnAppStarting`, the docs and open question 2 corrected |
| 2 | MINOR | `register(hooks, findings = AppStartFindings())` default | FIXED: `findings` required |
| 3 | MINOR | DSL `lifeCycle { onAppStarting {} }` runs after the gate, undocumented | FIXED: KDoc on the DSL `onAppStarting` and in `AppStartFindings`; docs say so too |
| 4 | MINOR | Realm check's fail-closed catch untested | FIXED: unit case `realms = lazy { error("x") }` gives ONE `[Auth]` error; mutant R4 |
| 5 | MINOR | Ensure's "failure outside the repositories" arm untested | FIXED: unit case `Database.of { error("x") }`; mutant R5 |
| 6 | MINOR | Warning summary log untested | FIXED: a capturing `Logger` (a `java.lang.reflect.Proxy`) asserts one WARN line naming every warning; mutant R6 |
| 7 | MINOR | Session store check lost the throwable | FIXED: the check reads `deps.sessions` directly; a throw is logged with the exception and reported "(<class>), see the log"; unit case; mutant R7 |
| 8 | MINOR | Route validation and collector key check fail open on a throwable | FIXED: both catch, log, report "could not run (<class>), see the log"; unit case each; mutant R8 (routes). `ValidateRoutesOnAppStarting.report(log)` is the hook's entry (internal since gate round 2) |
| 9 | MINOR | `AuthSystem.validateRealms()` has no caller and throws an `AuthError` the lifecycle swallows | Released API (since before v0.99.0): DEPRECATED, pointing to the findings route. `findDuplicatedRealmIds` made internal |
| 10 | MINOR | Docs quote the old message; order range | FIXED: `vault/repository.astro` and llms `vault.md` show the real text; `core.astro` "(StartChecks, then ExtremelyEarly through ExtremelyLate)". Repo-wide grep for the old texts: none left outside archived tickets |
| 11 | MINOR | CHANGELOG proposal incomplete | FIXED: (a) to (e) added under Breaking |
| 12 | MINOR | ULTRA-00092 names `validateOrThrow` | FIXED: names `validate`, and where the formatting lives now |

Decision on open question 1: the ensure skip wins, the acceptance names three (coordinator); kept as built.

**RED of MAJOR 1** (tests written first, run on dfbfcd29 + the new tests): `AppStartFindingsSpec` 2 of 7 failed ("no
hook after the checks ran: expected 0, was 1"; "an error reported after the checks skips every hook after it":
`[check, ensure, repairs, organisation]`), `StartCheckSkipsWritersE2eSpec` 1 of 1 failed ("the hook at Normal did not
run: expected 0, was 1"). The core spec's older cases were reworded to the new rule (checks at `StartChecks + n`).

**Mutants of the batch** (foreground, `cp` + `cmp`, counts from the XML), all killed:

| # | Mutant | Killed by |
|---|---|---|
| R1 | drop the skip (`skip = { false }`) | `AppStartFindingsSpec` 2/7, `StartCheckSkipsWritersE2eSpec` 1/1 |
| R4 | realm check's catch reports nothing | `AuthRealmSessionSpec` 1/47 ("a realm check that cannot run is ONE error") |
| R5 | ensure's outer arm body dropped | `EnsureRepositoriesOnAppStartingSpec` 1/5 |
| R6 | the warning summary not logged | `AppStartFindingsSpec` 1/7 ("the warnings are logged once") |
| R7 | session store check's catch reports nothing | `AuthRealmSessionSpec` 1/47 |
| R8 | route validation's catch reports nothing | `ValidateRoutesOnAppStartingSpec` 1/7 |

**GREEN of record after the batch** (each module task once, sequentially, results dir emptied, verified tree):

JVM compile sweep: no `e:`.

| Task | Suites | Tests | Skipped | Failures | Errors |
|---|---|---|---|---|---|
| `:funktor:core:jvmTest` | 11 | 784 | 2 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 15 | 177 | 0 | 0 | 0 |
| `:funktor:auth:jvmTest` | 28 | 444 | 0 | 0 | 0 |
| `:funktor:insights:jvmTest` | 17 | 120 | 0 | 0 | 0 |
| `:funktor:rest:jvmTest` | 17 | 134 | 0 | 0 | 0 |
| `:funktor:saas:jvmTest` | 8 | 60 | 0 | 0 | 0 |
| `:funktor:all:jvmTest` | 52 | 689 | 0 | 0 | 0 |

Docs: `pnpm build` in docs-site, 119 pages, complete.

## Gate round 2 (level 2, 2026-12-04): CLEAN on all three charters; the final MINOR batch

| # | Finding | Done |
|---|---|---|
| 1 | Band decision (coordinator): a check that throws stopped the band, hiding the later checks | DONE in the runner: a hook at `StartChecks` or above that throws is a finding and the band goes on. `AppStartException`: its message, source the hook class; anything else: logged with its stack and reported "The hook could not run (<class>), see the log"; a `CancellationException` is rethrown only when the coroutine is no longer active (as `Database.forEachRepository`). The first `AppStartException` is the gate's cause. Below the band unchanged (an `AppStartException` ends the run at once, recorded; others only logged; the skip). The double gate and the `rethrow`/`skip` plumbing of `runHooks` are gone. KDoc (`AppStartFindings`, `AppStartException`) and docs say a check needs no try/catch and "only logged" holds below the band only. The per-check catch blocks stay (better messages) |
| 2 | Band boundary not pinned | DONE: the first core case has writers at `StartChecks - 1` and `ExtremelyEarly` that must not run; mutant B3 |
| 3 | `requireSessionsConfigured()` and the hook had two homes for the predicate | DONE: internal `AuthSystem.sessionsUnconfigured()` used by the hook; `requireSessionsConfigured()` deprecated, then deleted in round 3 (unreleased); the `AuthRealmSessionSpec` test "no session store chosen does not start; an explicit opt-out does" now goes through `AuthSystemAppHooks.check` |
| 4 | `ValidateRoutesOnAppStarting.report(log)` public | DONE: internal |
| 5 | `AppStartFindings` lifetime | DONE: KDoc "one start per instance: nothing resets it" |
| 6 | Ticket | DONE: M4 row marked stale (above), the band rule and the changed message texts in the CHANGELOG proposal. `CHANGELOG.md` untouched (the coordinator amends the ULTRA-00373 lines at merge) |

Tests: "a check that throws AppStartException is a finding, the other checks still run, the first is the cause"
(replaces "stops at once"; `ThrowingHook` at `StartChecks + 1`, a later band check at `StartChecks` runs and
reports), "a check that throws anything else is a finding too, a timeout inside it as well" (`IllegalStateException`;
`withTimeout` firing in an active coroutine gives `TimeoutCancellationException`), "below the checks, a hook that
throws AppStartException ends the run at once".

**Mutants** (foreground, `cp` + `cmp`, counts from the XML), all killed:

| # | Mutant | Killed by |
|---|---|---|
| B1 | the band rethrows/ends at an `AppStartException` (`break` always) | `AppStartFindingsSpec` 1/9 ("a check that throws AppStartException is a finding, the other checks still run") |
| B2 | the band only logs any other throwable | `AppStartFindingsSpec` 1/9 ("a check that throws anything else is a finding too") |
| B3 | band boundary at `ExtremelyEarly` (skip only below it) | `AppStartFindingsSpec` 2/9 (the first case: the writer at `ExtremelyEarly` ran) |

**GREEN of record after round 2** (each module task once, sequentially, results dir emptied, verified tree):

JVM compile sweep: no `e:`.

| Task | Suites | Tests | Skipped | Failures | Errors |
|---|---|---|---|---|---|
| `:funktor:core:jvmTest` | 11 | 786 | 2 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 15 | 177 | 0 | 0 | 0 |
| `:funktor:auth:jvmTest` | 28 | 444 | 0 | 0 | 0 |
| `:funktor:insights:jvmTest` | 17 | 120 | 0 | 0 | 0 |
| `:funktor:rest:jvmTest` | 17 | 134 | 0 | 0 | 0 |
| `:funktor:saas:jvmTest` | 8 | 60 | 0 | 0 | 0 |
| `:funktor:all:jvmTest` | 52 | 689 | 0 | 0 | 0 |

Docs: `pnpm build` in docs-site, 119 pages, complete.

## Round 3 (delta review, level 1, 2026-12-04): CLEAN on all three charters; the last small batch

| # | Item | Done |
|---|---|---|
| 1 | `validateRealms()` deprecation text | "an AuthError thrown from a start hook below the checks is only logged" |
| 2 | `requireSessionsConfigured()` is unreleased (ULTRA-00136) | Deleted; `sessionsUnconfigured()` is the one home (its KDoc carries the reason). Its deprecation line and the "report(log) is internal" line left the CHANGELOG proposal |
| 3 | The below-band `break` | Dropped: a below-band `AppStartException` is recorded, so the skip logs every hook that did not run (one rule). Test: the later below-band hook did not run AND a "Skipping" WARN names it (a capturing logger via `testApplication { environment { log = ... } }`) |
| 4 | Later band `AppStartException`s | Each after the first is logged with its stack and `addSuppressed` on the first. Test: two band exceptions; the cause chain holds the first by identity and not the second; `first.suppressed == [second]` |
| 5 | Below-band other throwable | Test: a hook at Normal throwing `IllegalStateException` is only logged, a later Late hook runs, no error, the app starts |
| 6 | Optional: a check that cancels the start | Test: a band check cancels its own job and suspends: the start ends with the `CancellationException`, no finding, no gate |
| 7 | Ticket | Lines on the throwing hook and on `register` rewritten; open question 3 marked superseded; the CHANGELOG proposal (first exception the cause, later suppressed; a custom order of 50000 or more is in the band) |

**Mutants** (foreground, `cp` + `cmp`, counts from the XML), all killed:

| # | Mutant | Killed by |
|---|---|---|
| C3 | the below-band `break` put back | `AppStartFindingsSpec` 1/12 ("every later hook is skipped and logged") |
| C4 | `cause = e` unconditionally | `AppStartFindingsSpec` 1/12 ("the first is the cause and the later ones are suppressed") |
| C5 | the below-band "only logged" block deleted | `AppStartFindingsSpec` 1/12 ("any other throwable is only logged: the later hooks run and the app starts") |

**GREEN of record after round 3** (each module task once, sequentially, results dir emptied, verified tree):

JVM compile sweep: no `e:`.

| Task | Suites | Tests | Skipped | Failures | Errors |
|---|---|---|---|---|---|
| `:funktor:core:jvmTest` | 11 | 789 | 2 | 0 | 0 |
| `:funktor:auth:jvmTest` | 28 | 444 | 0 | 0 | 0 |
| `:funktor:all:jvmTest` | 52 | 689 | 0 | 0 | 0 |

Docs: `pnpm build` in docs-site, complete.

## History

- 2026-12-03: created.
- 2026-12-04: plan re-confirmed by the maintainer; IN PROGRESS on wt/start-findings.
- 2026-12-04: IN PROGRESS.
- 2026-12-04: implemented on wt/start-findings: service, gate, seven checks moved, audit, RED, 13 mutants killed, GREEN of record per module. Review gate pending.
- 2026-12-04: gate round 1 NOT CLEAN (one MAJOR, eleven MINOR); batch applied: writers skipped after a failed check, MINORs 2 to 12; RED, 6 mutants killed, GREEN of record. Round 2 pending.
- 2026-12-04: gate round 2 CLEAN; final MINOR batch: band rule (a throwing check is a finding, the band goes on), boundary pinned, session predicate, report internal; 3 mutants killed, GREEN of record. Delta review pending.
- 2026-12-04: round 3 (delta review) CLEAN; last batch: below-band break dropped, later band exceptions suppressed, `requireSessionsConfigured` deleted; 3 mutants killed, GREEN of record.
- 2026-12-04: full suite on 6de4002b: 14 failures in :funktor:logging (its test kontainer is built without funktor core, so `AppStartFindings` was missing); fixture fixed like the auth one. Audited every test kontainer built from the rest, cluster, auth or insights modules: only the logging one lacked it (codegen and funktor-demo use funktor core). :funktor:logging:jvmTest: 2 suites, 14 tests, 0 failures, 0 errors.
- 2026-12-04: DONE.

## Archive (2026-12-04)

Merged to master as 7017ee83. Standard gate: round 1 (level 1) NOT CLEAN (1 MAJOR, found by security and domain:
writers below the checks ran before the gate on an erroring app; fixed in the runner); round 2 (level 2) CLEAN; the
MINOR batch's delta review (level 1) CLEAN, including the coordinator's band rule (every check runs, any throwable in
the band is a finding), which all three round-2 reviewers recommended; the last small batch (38a0bf3b) checked by the
coordinator. The first full suite on 6de4002b failed 14 tests in `:funktor:logging` (its test kontainer lacked
`AppStartFindings`, the documented breaking requirement; no module run by the track covered it); fixed in cb6080e6
with a repo-wide audit; the rerun was green: 21082 tests, 0 failures, 0 errors, 4 skipped. Maintainer decisions taken
by the coordinator and reported: the ensure skip wins over the acceptance line (three problems named, not four); the
band rule. Follow-ups not filed: none needed for code. Public API changed (AppStartFindings, StartChecks, renamed
check methods, register's required findings): the docs pages and LLM mirror were updated in this ticket; the API
looks settled, so whether a separate DOCS ticket is still needed is the maintainer's call.
