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

- [ ] A test per item, RED first; mutation-checked where it touches persistence or hooks.

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-12-02: IN PROGRESS.
