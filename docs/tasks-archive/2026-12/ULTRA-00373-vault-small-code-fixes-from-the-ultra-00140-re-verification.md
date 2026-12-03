# ULTRA-00373: Vault small code fixes from the ULTRA-00140 re-verification

> **Status (2026-12-03): DONE.** Gate round 1 CLEAN; three delta reviews (the last two clean), the last small batch checked by the coordinator; merged into master (488e0255).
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
  **App start:** `EnsureRepositoriesOnAppStarting` failures were only logged and the start continued
  (`AppLifeCycleBuilder.runHooks` rethrows only `AppStartException`). Changed by the maintainer decision below.
  `AppSpec` calls `ensureRepositories()` / `recreateIndexes()` directly, so a failure fails a test spec.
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

## Maintainer decision (2026-12-02)

"Fail the start (Recommended)": `EnsureRepositoriesOnAppStarting` throws `AppStartException` when ensuring the
repositories fails (connection, collection creation), after trying all of them and logging each failure as it happens.
Index refusals inside a repository stay log-only, as decided in ULTRA-00141 / ULTRA-00142.

## Gate round 1: CLEAN on both charters; the MINOR batch (2026-12-02, after `git merge master`)

- M1 partial Monko `insertMany`: `MonkoDriver.insertMany` catches the `MongoBulkWriteException` inside
  `sanitisingErrors`, takes the written prefix (`0 until` the first write error's index, ids from
  `writeResult.inserts`), remembers it in the entity cache, hands it to the new `onPartialWrite`, then rethrows for
  sanitising. `MonkoRepository.insertMany` fires the after-save hooks of the prefix there.
- M2 a hook failure followed by caller cancellation (`Repository.kt` `runEachContained`): the failure is suppressed
  into the cancellation before the rethrow, and `runHookContained` passes the cancellation to its WARNING. Found on
  the way: `withContext` in `runHookInline` rethrows its own job's cancellation, not the block's, which dropped the
  suppressed failure on the Inline path; `runHookInline` now rethrows the block's `CancellationException`.
- M3 `Database.ensureRepositories` / `ensureIndexes` / `recreateIndexes(onFailure)`: an optional callback, told of
  each failure as it happens; every repository is still tried. `EnsureRepositoriesOnAppStarting.ensureOrThrow` logs
  each one (`Repository '<name>' could not be set up`) and then throws `AppStartException` (maintainer decision). The
  three CLI commands print each failure to stderr (`cli/failures.kt` `echoFailure`).
- M4 CLI KDocs: throws a `VaultException` after trying all repositories, the CLI exits non-zero, index refusals
  inside a repository are logged.
- M5 `exceptions.kt`: `writeErrors.firstOrNull()?.code ?: writeConcernError?.code ?: error.code`.
- M6 `VaultHookScope.runHook` KDoc: a failing block throws a `VaultException`, not an `Exception`; catch `Throwable`.
- M7 import order in `VaultHookScope.kt`.
- Docs: monko partial batch (page + mirror), app start (karango and monko pages + mirrors, funktor `core.astro` and
  a new "App start" section in `funktor.md`, which had no lifecycle section).

## Delta review of the MINOR batch: 1 MAJOR, 3 MINOR (2026-12-03)

The start-findings collector is ULTRA-00379 (maintainer, after these merges); the `AppStartException` path stays.

- M-1 (MAJOR) an unreachable Monko database did not stop the start: the index builder turned every exception into
  an `EnsureResult.Error` (only logged), and a Monko repository without indexes never talked to the server.
  (a) `MonkoIndexBuilder.refusalOrThrow`: only a `MongoServerException` (the server answered and refused) stays a
  logged result; a timeout, socket or authentication failure is thrown, in `create` and in `reCreate` (there after
  the attempt to put the dropped index back, the restore error suppressed). A restore failure that is not a refusal
  is thrown too. (b) `MonkoRepository.ensureRepository` creates the collection, tolerating 48 (NamespaceExists).
  `recreateIndexes` already failed (its `listIndexes` throws). Not covered by a test: the non-refusal branch of
  `reCreate` (needs a connection lost between the drop and the create).
- m-1 `KarangoDriver.ensureEntityCollection`: a 1207 (duplicate name) from `createCollection` after `exists()` is
  another instance's creation; accepted when `exists()` then says so.
- m-2 `Repository.kt` `runEachContained`: on caller cancellation after a hook failure, a fresh
  `CancellationException` per operation (cause: the caught one, the failure suppressed), no longer added to the
  caught instance, which other operations share. The test throws one shared instance itself: with stack-trace
  recovery on (tests run with `-ea`), coroutines copy the cancellation per resume, so two real child coroutines did
  not share it and a first version of the test passed on the defect.
- m-3 the partial-batch contract says "a write error"; on any other failure what was written is unknown (KDoc of
  `MonkoDriver.insertMany`, `MonkoRepository.insertMany`, monko page and mirror).
- Docs: monko app-start passages (both pages, both mirror places) say what the hook does (creates each collection,
  ensures its indexes) and name an unreachable database.
- e2e: `EnsureRepositoriesOnAppStartE2eSpec` now uses a Monko repository on a driver for a server that does not
  exist (127.0.0.1:1, `serverSelectionTimeoutMS=300`), chosen at kontainer build while a flag is set, so `AppSpec`'s
  own ensure still reaches the real database.

RED before these fixes: `MonkoUnreachableSpec` 2 of 3 ("Expected MongoTimeoutException but no exception was
thrown" for ensureRepository and ensureIndexes; recreateIndexes already failed), the karango race test (ArangoDBException
409 / 1207 duplicate name), the shared-cancellation test (the first operation's exception carried both failures). The
e2e on the unreachable driver: RED against mutant D1.

| ID | Mutation | Killed by |
|---|---|---|
| D1 | `MonkoRepository.ensureRepository` does nothing | `MonkoUnreachableSpec` (ensureRepository) and the e2e "an app whose Monko database cannot be reached does not start" |
| D2 | `refusalOrThrow` keeps every exception as a result | `MonkoUnreachableSpec` (ensureIndexes) |
| D3 | 1207 not tolerated | karango "two instances ensuring a new collection at the same time both succeed" |
| D4 | failure added to the caught cancellation (the old code) | "two operations cancelled with one shared cancellation each carry only their own hook failure" |
| D5 | fresh cancellation without the failure | that test and "a hook failure before the caller is cancelled still reaches the log" |

Suites after these fixes, counts from the XML, 0 failures / 0 errors: vault 388, cache 295, karango 1709 (KSP test
output deleted first, `--no-build-cache`), monko 345, funktor core 777 (2 skipped), funktor cluster 171, funktor all
473, funktor-demo server 57. Docs build green, 119 pages.

## Second delta review: CLEAN, 4 MINOR (2026-12-03)

Maintainer decision on m-A, verbatim: "Create only if missing (Recommended)".

- m-A `MonkoRepository.ensureRepository`: checks existence with `listCollectionNames().filter(eq("name", name))
  .authorizedCollections(true)` (the read role suffices) and creates only a missing collection, still accepting 48
  for the race. A read-only user with existing collections and indexes starts (the index it may not create is a
  logged 13 Unauthorized); a missing collection that cannot be created fails the ensure; unreachable still fails.
- m-B chose the Karango mirror: `protected open fun modifyCollectionCreationOptions(options: CreateCollectionOptions)`
  on `MonkoRepository`, used only when a missing collection is created. KDoc and monko docs (indexes-and-hooks page,
  mirror): a collection that needs options (capped, time-series, clustered, validator, collation) must exist before
  the first start or its repository overrides the hook; an existing collection is never changed.
- m-C `MonkoIndexBuilder.afterFailedReCreate` (extracted from `reCreate` so the failures can be given on cue): a
  refused new index whose restore then fails with a non-refusal throws a `MonkoException` "index X on Y was dropped
  and could not be put back" (cause: the restore error, the refusal suppressed). Both branches tested, which closes
  the coverage gap noted above.
- m-D `refusalOrThrow` also throws `MongoNotPrimaryException`, `MongoNodeIsRecoveringException` (91
  ShutdownInProgress included) and errors labelled `RetryableWriteError`; 13 Unauthorized stays a logged refusal. KDoc
  says exactly what is split, including client-side errors such as `CodecConfigurationException`. Docs and KDoc: a
  write concern error alone still throws, after the whole batch was written, cached and hooked.

RED before the fixes (with the extracted seam and the unused hook in place): monko 356 tests, 5 failed (existing
collection got a `create`; capped option missing; read-only user got 13 Unauthorized on `create`; `refusalOrThrow`
kept `MongoNotPrimaryException`; the restore failure threw the socket error instead of the naming `MonkoException`).

| ID | Mutation | Killed by |
|---|---|---|
| E1 | existence check dropped | "an existing collection is not created again", "a read-only user starts" |
| E2 | creation options ignored | "a missing collection is created, with the options of modifyCollectionCreationOptions" |
| E3 | restore failure thrown without the naming exception | "refused, and putting the old one back failed otherwise" |
| E4 | not-primary / recovering kept | "throws a failure that is not about the index" (at the not-primary case) |
| E5 | RetryableWriteError kept | same test (at the labelled case) |
| E6 | non-refusal thrown before the restore attempt | both "not a refusal" cases |

Suites, counts from the XML, 0 failures / 0 errors: vault 388, cache 295, karango 1709 (KSP test output deleted
first, `--no-build-cache`), monko 356, funktor core 777 (2 skipped), funktor cluster 171, funktor all 473,
funktor-demo server 57. Docs build green, 119 pages.

## Third delta review: CLEAN, 3 MINOR (2026-12-03)

- n-1 m-D did not reach the main path: not-primary, recovering and RetryableWriteError-labelled errors are
  `MongoCommandException`s, so `create` took them as "already exists". `create` now calls `refusalOrThrow` first in
  that branch, and the failed drop in `reCreate` goes through `afterFailedDrop` (27 fine, else `refusalOrThrow`).
  `create`'s decisions were extracted into `createWith(createIndex, listIndexes, reCreate)` to be tested on cue.
- n-2 the `MonkoException` of m-C and the restore error suppressed into a lost create carried raw driver text (an
  E11000 quotes the duplicate value). Both now suppress a stand-in, `MonkoQueryException.of(repo, "createIndexes",
  e)` (class and code only, ULTRA-00300); the tests assert the full stack trace text holds no errmsg value.
- n-3 `authorizedCollections(true)` tested with a custom role that may only `find` on the collection (no
  `listCollections`): the collection is found and no `create` is sent.

RED before the fixes (seams extracted first, behaviour unchanged): monko 364 tests, 6 failed (not-primary and the
others ran the already-exists logic and returned a result; the drop kept not-primary; both stack traces quoted the
secret; the two m-C tests that now expect the stand-in). n-3 is guarded by mutant G4 (the flag was already set).

| ID | Mutation | Killed by |
|---|---|---|
| G1 | `refusalOrThrow` dropped from the command-error branch of `create` | "not about the index (not primary, recovering, retryable): thrown before any already-exists logic" |
| G2 | `afterFailedDrop` keeps every error | "a drop ... not about the index: thrown" |
| G3 | the stand-in is the raw error | both ULTRA-00300 tests, both m-C suppression tests |
| G4 | `authorizedCollections(true)` dropped | "a user who may only find in the collection ... does not create it" |

Suites, counts from the XML, 0 failures / 0 errors: monko 364, funktor core 777 (2 skipped), funktor cluster 171,
funktor all 473, funktor-demo server 57. Vault, karango and the docs are untouched in this batch.

## Merge gate: wt/hex-ids (ULTRA-00376)

ULTRA-00376 changes how Monko writes `_id`: a 24-hex key (any case) is stored as ObjectId (lower-case hex) via
`MonkoDriver.storedId(key)`, an insert of a hex key first runs `requireNoLegacyStringId` and fails with 11000 when a
legacy String twin exists, the entity cache keys by the canonical key, and `toBsonId` / `bsonIdOf` are gone.
`MonkoDriver.insertMany` here sets `document["_id"] = key` like the old `insertOne`: it merges cleanly but would write
hex keys as Strings and skip the duplicate check. Before this ticket closes, after hex-ids is on master: `storedId` for
each key, one `$in` lookup over the String forms of all hex keys for the legacy check, `remember` keyed canonically,
and tests with hex keys (ObjectId stored, a legacy twin refused). Not on master at this batch (checked 2026-12-02).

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

MINOR batch, RED first (unchanged code, the new `onFailure` parameter added but not yet called): vault 387 tests, 5
failed (`DatabaseSpec` callback order; `RepositoryHooksSpec` warning without the hook class; `VaultSetupCommandsSpec`
3, nothing printed). Monko 342, 2 failed (write concern code -3, expected 64; partial batch: no hook for k0).
`EnsureRepositoriesOnAppStartingSpec`: compile error (`ensureOrThrow` new). The e2e
`EnsureRepositoriesOnAppStartE2eSpec` is RED against mutant R5. Two test-design defects found on the way and fixed: the
CLI helper `run()` was shadowed by `CliktCommand.run()`, and a hook calling `currentCoroutineContext().cancel()` under
`runHook` cancels only the `withContext` scope, not the caller (the test now cancels the caller's job). The e2e needs
one spec per start: a failed start leaves the spec's test application unusable.

| ID | Mutation | Killed by |
|---|---|---|
| R1 | failure not suppressed into the cancellation | "a hook failure before the caller is cancelled still reaches the log" |
| R2 | WARNING without the throwable | same |
| R3 | `runHookInline` rethrows withContext's cancellation | same |
| R4 | `onFailure` not called | `DatabaseSpec` callback test, `VaultSetupCommandsSpec` 3 |
| R10 | CLI prints nothing | `VaultSetupCommandsSpec` 3 |
| R6 | write concern fallback dropped | "takes the code of the write concern error" |
| R7 | `onPartialWrite` not called | partial batch test (hooks) |
| R8 / R8b | prefix empty / prefix the whole batch | partial batch test (R8b: `writeResult.inserts` lists the unwritten ids too, so the bound matters) |
| R9 | repository ignores the prefix | partial batch test (hooks) |
| R5 | `ensureOrThrow` swallows | `EnsureRepositoriesOnAppStartingSpec` and the e2e "an app whose repository cannot be ensured does not start" |

MINOR batch suites, on the branch with master merged again (c400cf45), counts from the XML, 0 failures / 0 errors:
vault 387, cache 295, karango 1708 (KSP test output deleted first, `--no-build-cache`), monko 342, funktor core 777
(2 skipped), funktor cluster 171, funktor all 473 (the two new e2e specs), funktor-demo server 57. Docs build green,
119 pages. The concurrency code (profiler, ATOMIC launch) is unchanged in this batch.

Suites on the final code, counts from the XML, all 0 failures / 0 errors: `:ultra:vault:jvmTest` 382,
`:ultra:cache:jvmTest` 290, `:karango:core:test` 1708 (KSP test output deleted first, `--no-build-cache`),
`:monko:core:test` 339, `:funktor:core:jvmTest` 777 (2 skipped, as before), `:funktor:cluster:jvmTest` 169,
`:funktor:all:jvmTest` 470, `:funktor-demo:server:test` 57. Under load (load average 12 to 17, other tracks building):
vault and cache rerun three times (`--rerun`), green each time; the stopwatch stress test is bounded at 60 s per thread.
Docs: `pnpm install --frozen-lockfile` and `pnpm astro build` green, 119 pages.

## Changelog text

```
Breaking
- funktor: an app no longer starts when its repositories cannot be ensured (unreachable database, a collection that
  cannot be created): EnsureRepositoriesOnAppStarting logs each failing repository as it fails, tries all, then throws
  AppStartException. A refused index is still only logged (ULTRA-00373)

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
  fails, then throw a VaultException naming those that failed; an optional onFailure callback hears of each failure
  as it happens, and the vault:repositories:ensure / vault:indexes:* commands print them (ULTRA-00373)
- vault: a hook failure followed by cancellation of the caller is no longer lost: the cancellation WARNING carries it
  (ULTRA-00373)
- funktor: fixtures fail when a batch insert answers with another number of results instead of inserting the rest a
  second time (ULTRA-00373)
- funktor: the Monko worker history writes a batch with one round trip (ULTRA-00373)
- monko: a database that cannot be reached fails ensureRepository() / ensureIndexes() instead of being logged as an
  index result; ensureRepository() creates the collection. A refused index is still only logged (ULTRA-00373)
- monko: ensureRepository() creates a collection only when it is missing (a read-only user starts on existing
  collections); new protected MonkoRepository.modifyCollectionCreationOptions() for the options of a new collection
  (ULTRA-00373)
- karango: two instances creating the same new collection at once both succeed (1207 tolerated) (ULTRA-00373)
- monko: a MonkoQueryException from a bulk write carries the code of the failed write (11000 for a duplicate key),
  or of the write concern error (ULTRA-00373)

Changed
- vault: TimestampedHook and TimestampedMillisHook refuse a withTimestamps() that returns another class with an
  IllegalStateException (ULTRA-00373)
- vault: QueryProfiler.StopWatch.Impl.entriesNs is a List copy, no longer a MutableList (ULTRA-00373)
- monko: new MonkoDriver.insertMany() and protected MonkoRepository.insertMany() for one-round-trip batch inserts;
  ordered, and on a failure part-way the entities written before it are cached and get their after-save hooks
  (ULTRA-00373)
```

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-12-02: IN PROGRESS.
- 2026-12-02: implemented on wt/vault-small-fixes, tests RED first, mutants killed, docs updated (hooks containment,
  saveIfModified, Database ensure behaviour, Monko batch insert); review gate next.
- 2026-12-02: gate round 1 CLEAN on both charters; the MINOR batch applied (M1 to M7, see above), plus the maintainer
  decision "Fail the start (Recommended)" for EnsureRepositoriesOnAppStarting, with an e2e. Merge gate recorded:
  insertMany follows wt/hex-ids once that is on master.
- 2026-12-03: delta review of the MINOR batch: M-1, m-1, m-2, m-3 fixed (see the delta review section).
- 2026-12-03: second delta review CLEAN (4 MINOR); maintainer decision on m-A "Create only if missing
  (Recommended)"; m-A to m-D applied.
- 2026-12-03: third delta review CLEAN (3 MINOR); n-1 to n-3 applied.
- 2026-12-03: n-1 to n-3 diff checked by the coordinator; full suite on the branch green (20 604 tests, 0 failures,
  0 errors, 4 skipped, from the XML); merged into master (488e0255). CHANGELOG written. Docs changed in the
  same branch: no DOCS follow-up. The insertMany adaptation for hex ids moves to ULTRA-00376. DONE.
- 2026-12-03: DONE.
