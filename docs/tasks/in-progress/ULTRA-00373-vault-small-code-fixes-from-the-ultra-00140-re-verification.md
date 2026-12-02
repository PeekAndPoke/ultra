# ULTRA-00373: Vault small code fixes from the ULTRA-00140 re-verification

> **Status (2026-12-02): IN PROGRESS.**
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

From the ULTRA-00140 re-verification against master d76f8dd0 (2026-11-30, read-only reviewer, spot-checked by the coordinator). Small code fixes that need no decision; one track.

## The work

- C10 (`ultra/vault/src/jvmMain/kotlin/Repository.kt:89-100`): one throwing after-save / after-delete hook stops the
  later ones, and the log names the repository. Contain each hook inside `applyOnAfter*Hooks` and log the hook's class
  name; keep a single `runHook` per operation (per-operation ordering under Deferred).
- C12 (`Repository.kt:315-318`): `saveIfModified(New(x)) { it }` returns a `Stored(_id = "")` never written. A `New`
  always saves.
- C5 (`VaultHookScope.kt` deferred launch): a scope cancelled between the `isActive` check and the launch drops the
  hook without a log. `bound.launch(Dispatchers.IO + next, start = CoroutineStart.ATOMIC)` so the body always enters
  `runHookContained`, which logs the cancellation.
- `DefaultQueryProfiler.entries` (`DefaultQueryProfiler.kt:18`) not volatile, `StopWatch.Impl.entriesNs` read without
  the lock: a deferred hook recording while insights collects can throw ConcurrentModificationException. `@Volatile`
  and reads under the lock.
- `Database.recreateIndexes()` / `ensureRepositories()` / `ensureIndexes()` (`Database.kt`): per-repository try/catch
  and a summary, so one failing repository does not leave the rest untouched.
- `TimestampedMillisHook`: registered (`vault_module.kt`) but untested; a test like `TimestampedHook`'s (also needed by
  ULTRA-00103's registry; overlaps ULTRA-00120).
- C15 (decided extra): a cheap runtime check in `TimestampedHook` that the returned value has the input's class.
- funktor: `RepoFixtureLoader.kt:186-190` zips results with inputs without a size check: `check(results.size ==
  batchable.size)`.
- funktor/cluster: `MonkoWorkerHistoryRepo.batchInsert` (`MonkoWorkerHistoryRepo.kt:95-99`) does one insert per item
  against the "single round trip" promise of `repository_extensions.kt:6-7`; a failure mid-loop loses the rest of a
  cleared buffer. Add `MonkoDriver.insertMany` (through `sanitisingErrors`, ULTRA-00300) or soften the KDoc; prefer
  insertMany.

## Acceptance

- [x] A test per item, RED first; mutation-checked where it touches persistence or hooks.

## Implementation notes (2026-12-02, branch wt/vault-small-fixes from master ee1d57b9)

Drift against the 2026-11-30 path:line, re-read on the current code: C10 unchanged (`Repository.kt:89-100`); C12 moved
(`saveIfModified` was at `Repository.kt:329-338`, the cited 315-318 is `save(storable, modify)`); C5 at
`VaultHookScope.kt:148` with ULTRA-00060's `+ next`; `DefaultQueryProfiler.kt:18` unchanged; `StopWatch.Impl` at
`QueryProfiler.kt:33-66`; `Database.kt` ensure methods at 55-59 / 91-106 (ULTRA-00103's `validateHooks` beside them,
untouched); `RepoFixtureLoader.kt:186-190` and `MonkoWorkerHistoryRepo.kt:95-99` unchanged.

- C10 `ultra/vault/src/jvmMain/kotlin/Repository.kt:98,110,120`: `applyOnAfterSaveHooks` / `applyOnAfterDeleteHooks`
  run each hook through `runEachContained`: a failing hook does not stop the later ones; afterwards one
  `VaultException` "The after-save hook <class> of repository '<name>' failed" is thrown, later failures suppressed in
  it, and the scope's `runHookContained` logs it as before. Still one `runHook` per operation (ordering under Deferred
  kept). Cancellation of the caller (`!isActive`) is rethrown at once and stops the rest (ULTRA-00140 Q5); a hook's own
  `CancellationException` (its `withTimeout`) is a contained failure. Logging stays in the scope because `Hooks` has
  no `Log`; the hook class is in the error's message. Found on the way: coroutines' stack-trace recovery (on in tests
  with `-ea`) hands the log a copy of the error whose cause is the original, so the suppressed list sits one level
  down; real loggers print causes and suppressed. `VaultException` KDoc (`exception.kt`) names the new uses.
- C12 `Repository.kt:381`: `saveIfModified` inserts a `New` always.
- C5 `VaultHookScope.kt:133,153`: `launch(Dispatchers.IO + next, start = CoroutineStart.ATOMIC)` (opt-in to
  `DelicateCoroutinesApi`); the `+ next` depth re-attachment and the cancellation semantics unchanged.
- Profiler `profiling/DefaultQueryProfiler.kt:19` `@Volatile entries`; `profiling/QueryProfiler.kt:37`
  `StopWatch.Impl` keeps a private list, `entriesNs` returns a copy taken under the lock, `totalNs` / `count` read under
  it. `Impl.entriesNs` is now `List<Long>`, was a public `MutableList<Long>` (no caller mutated it).
- `Database.kt:63,101,114,125`: `ensureRepositories` / `ensureIndexes` / `recreateIndexes` go through
  `forEachRepository`: every repository is tried, then one `VaultException` names the failed ones ("recreateIndexes
  failed for 1 of 2 repositories: 'a'. The others completed."), the first error as cause, the rest suppressed.
  Caller cancellation rethrown at once. Index rules of ULTRA-00141/00142 live in the repositories, untouched.
  **App start:** `EnsureRepositoriesOnAppStarting` failures were already logged and the start continued
  (`AppLifeCycleBuilder.runHooks` rethrows only `AppStartException`); that stays. `AppSpec` calls
  `ensureRepositories()` / `recreateIndexes()` directly, so a failure still fails a test spec.
- C15 `hooks/TimestampedHook.kt:37`, and the same in `hooks/TimestampedMillisHook.kt:38` (same unchecked cast, same
  risk): `check(value::class.java.isInstance(stamped))`, else `IllegalStateException` naming both classes, before the
  write. Instance-of rather than class equality: the cast to `X` only needs that. KDoc of `Timestamped` /
  `TimestampedMillis` updated.
- `funktor/core/src/jvmMain/kotlin/fixtures/RepoFixtureLoader.kt:190`: `check(results.size == batchable.size)`.
  Without it a short answer left a fixture unmatched and the info loop inserted it a second time, one by one.
- `monko/core/src/main/kotlin/MonkoDriver.kt:441` new `insertMany(collection, values: List<Pair<String?, T>>,
  beforeWrite)`: one `insertMany` through `sanitisingErrors` (ULTRA-00300), ordered, results in input order, each
  `remember`ed in the entity cache (ULTRA-00372), empty list sends nothing. Builds documents like `insertOne`
  (`document["_id"] = key`): the wt/hex-ids track must apply its `_id` change here too.
  `monko/core/src/main/kotlin/exceptions.kt:41`: a `MongoBulkWriteException` carries code -3, so
  `MonkoQueryException.of` takes the code of its first write error (11000 / DUPLICATE_KEY for a duplicate).
  `MonkoRepository.kt:233` new protected `insertMany(values: List<New<X>>)`: ids checked first, before-save hooks,
  `withTtlDate` (ULTRA-00371), after-save hooks, as `insert` does each.
  `funktor/cluster/.../MonkoWorkerHistoryRepo.kt:97` `batchInsert` uses it (no TTL index on that collection; the copy
  step is a no-op there).

## Test evidence

RED before the fix (unchanged code, 2026-12-02):

- `:ultra:vault:jvmTest` 382 tests, 15 failed, each for its item: `RepositoryHooksSpec` 4 (later hook not run / class
  not named / own timeout stopped the rest), `RepositorySpec` 1 (New not inserted), `VaultHookScopeSpec` 1 (raced
  hook never logged: timeout), `QueryProfilerSpec` 3 (snapshot changed 1 -> 2, reader thread got a
  `ConcurrentModificationException`, field not volatile), `DatabaseSpec` 4 (second repository untouched),
  `TimestampedHooksSpec` 2 (no exception for another class).
- `:funktor:core:jvmTest` `RepoFixtureLoaderSpec` 1 (no exception for a short answer).
- `:monko:core:test` `MonkoInsertManySpec`: compile error, `insertMany` missing (new API); then the duplicate-key case
  RED with code -3 until `exceptions.kt` mapped the bulk error.
- `:funktor:cluster:jvmTest` `MonkoWorkerHistoryRepoSpec` 1: five `insert` commands for five runs, expected one.
- New coverage without a RED-first (the code worked): `TimestampedHooksSpec` stamping cases and the karango e2e
  `E2E-Crud-OnBeforeSave-TimestampedMillis-Spec` (new `testdomain/testTimestampedMillis.kt`, registered in
  `e2e/common.kt`); proven by mutants V13, V14, KM1.

Mutants (cp backup, `cmp` equal after restore; scratchpad `vault-small-fixes/mutate.py`), all killed for the named
reason:

| ID | Mutation | Killed by |
|---|---|---|
| V1 | `runEachContained` rethrows at once | RepositoryHooksSpec 4 |
| V2 | hook class dropped from the message | RepositoryHooksSpec 3 (first run survived: the log rendered stack frames, which name the hook class; the capture now renders messages only) |
| V2c | later failures not suppressed | "every failing after-save hook is reported" |
| V3 | caller cancellation not rethrown | "a cancelled caller stops the remaining after-save hooks" |
| V4 | `stored is New` dropped | "saveIfModified inserts a New even when modify changes nothing" |
| V5 | ATOMIC dropped | "Deferred logs a hook whose scope was cancelled between the activity check and the launch" |
| V6a | `entriesNs` returns the live list | snapshot test + stress test |
| V6b | `totalNs` without the lock | stress test (reader got a CME) |
| V7 | `@Volatile` dropped | volatile field test |
| V8 | `forEachRepository` rethrows at once | DatabaseSpec 4 |
| V9 | caller cancellation not rethrown | "a cancelled caller stops recreateIndexes at once" |
| V10 | later failures not suppressed | "recreateIndexes reports every failed repository" |
| V11 / V12 | C15 check disabled (each hook) | the matching "refuses a withTimestamps() that returns another class" |
| V13 | millis hook does not stamp | TimestampedHooksSpec 3 |
| V14 | millis hook stamps createdMs always | "moves only updatedMs of a stored entity" |
| KM1 | as V14 | karango `E2E-Crud-OnBeforeSave-TimestampedMillis-Spec` |
| F1 | size check `<=` | "a batch insert that answers with fewer results" |
| MK1 | empty-list guard dropped | "sends nothing for an empty list" |
| MK2 | key not set | order test, repository test (no doc "a") |
| MK3 | `beforeWrite` not called | beforeWrite test, repository test (`_ttl`) |
| MK4b | entity cache keyed elsewhere | cache test (MK4 was a syntax error, rewritten) |
| MK5 | results mapped in reverse | order test |
| MK6 | `sanitisingErrors` dropped | duplicate-key test |
| MK7 | bulk code mapping dropped | duplicate-key test (code -3) |
| MK8 / MK9 / MK10 | repository: no before-save hooks / no after-save hooks / no TTL copy | repository test, at its own assertion each |
| MK11 | repository: ids not checked | "refuses an id of another collection" |
| MK12 | repository: one `insertOne` per value | repository test (2 inserts) |

The worker history RED run is the "loop" mutant of that fix.

Suites on the final code, counts from the XML, all 0 failures / 0 errors: `:ultra:vault:jvmTest` 382,
`:ultra:cache:jvmTest` 290, `:karango:core:test` 1708 (KSP test output deleted first, `--no-build-cache`),
`:monko:core:test` 339, `:funktor:core:jvmTest` 777 (2 skipped, as before), `:funktor:cluster:jvmTest` 169,
`:funktor:all:jvmTest` 470, `:funktor-demo:server:test` 57. Under load (load average 12 to 17, other tracks building):
vault and cache rerun three times (`--rerun`), green each time; the stopwatch stress test is bounded at 60 s per thread.
Docs: `pnpm install --frozen-lockfile` and `pnpm astro build` green, 119 pages.

## Changelog text

```
Fixes
- vault: a throwing after-save / after-delete hook no longer stops the later hooks of the same write; the log names
  the failing hook's class (ULTRA-00373)
- vault: saveIfModified() inserts a New even when modify changes nothing; it returned an unsaved Stored with an empty
  id (ULTRA-00373)
- vault: a deferred hook whose application scope is cancelled just as it is launched is logged instead of dropped
  silently (ULTRA-00373)
- vault: the query profiler can be read while a deferred hook still records into it (no
  ConcurrentModificationException in insights) (ULTRA-00373)
- vault: Database.ensureRepositories(), ensureIndexes() and recreateIndexes() go through every repository when one
  fails, then throw a VaultException naming those that failed (ULTRA-00373)
- funktor: fixtures fail when a batch insert answers with another number of results instead of inserting the rest a
  second time (ULTRA-00373)
- funktor: the Monko worker history writes a batch with one round trip (ULTRA-00373)
- monko: a MonkoQueryException from a bulk write carries the code of the failed write (11000 for a duplicate key)
  (ULTRA-00373)

Changed
- vault: TimestampedHook and TimestampedMillisHook refuse a withTimestamps() that returns another class with an
  IllegalStateException (ULTRA-00373)
- vault: QueryProfiler.StopWatch.Impl.entriesNs is a List copy, no longer a MutableList (ULTRA-00373)
- monko: new MonkoDriver.insertMany() and protected MonkoRepository.insertMany() for one-round-trip batch inserts
  (ULTRA-00373)
```

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-12-02: IN PROGRESS.
- 2026-12-02: implemented on wt/vault-small-fixes, tests RED first, mutants killed, docs updated (hooks containment,
  saveIfModified, Database ensure behaviour, Monko batch insert); review gate next.
