# ULTRA-00372: Vault entity cache coherence after writes and deletes (both backends)

> **Status (2026-11-30): IN PROGRESS.**
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

From the ULTRA-00140 re-verification against master d76f8dd0 (2026-11-30, read-only reviewer, spot-checked by the coordinator). Finding C4, wider than written.

- Karango: the remove paths (`karango/core/src/main/kotlin/vault/EntityRepository.kt` remove / bulk remove /
  removeAll) never touch the request's entity cache: a `Ref` to a row deleted earlier in the same request still
  resolves to the deleted entity instead of failing.
- Monko never WRITES to the entity cache at all (checked: only `RefCodec.kt:45` fills it; `MonkoDriver` insertOne /
  replaceOne / deleteOne / findStored skip it). So on Monko a save is stale too: resolve `Ref<Org>`, save the org, a
  later `Ref<Org>` in the same request returns the old value; with negative caching a miss cached before an insert
  stays "not found". Karango refreshes on insert / save because the result comes back through its cursor
  (`cursor.kt:64-65`). The two backends disagree.

## The work

- After a remove: `codec.entityCache.put(id, null)` (a later resolve fails "not found"); bulk remove and `removeAll`:
  null per id, or `clear()`.
- Monko insert / save: `put(stored._id, stored)`; Monko reads (findStored) fill the cache as Karango's cursor does,
  if that is what makes the backends agree (decide by the test below, keep both backends alike).

## Acceptance

- [x] `MatrixTest2d` e2e: resolve a Ref, save / delete / insert, resolve another Ref with the same id: the second
      sees the write, on both backends. RED first.
- [x] Mutation-checked (persistence).

## Implementation notes

The rule, alike on both backends: every `Stored` a read or write of the repository returns is put into the request's
entity cache; a remove puts null under its id (a later Ref fails "not found"); a bulk remove and `removeAll` clear it.

- Karango `remove(idOrKey)` (and so `remove(entity)`): null under `"<name>/<key>"` after the query, also on 1202
  (already gone); not when it throws. `karango/core/src/main/kotlin/vault/EntityRepository.kt:405`
- Karango bulk `remove(entities)`: `clear()`, not null per id. It runs with `ignoreErrors`, so which documents went is
  not known; a null for one that stayed would make an existing document "not found", while a clear only costs a
  reload. `EntityRepository.kt:372`
- Karango `removeAll()`: `clear()`. `EntityRepository.kt:418`
- Karango insert / save / batchInsert / finds: unchanged, the cursor puts (`karango/core/src/main/kotlin/cursor.kt:64`).
- Monko: two helpers, `remember(stored)` and `forget(collection, key)` (`monko/core/src/main/kotlin/MonkoDriver.kt:548`,
  `:557`). `insertOne<T>` `:424`, `replaceOne` `:442`, `replaceExisting` when it matched `:455`, `deleteOne` `:495`,
  `removeAll` clears `:536`, `findStored` puts each row as Karango's cursor does `:606`; `MonkoRepository.remove(entity)`
  forgets `monko/core/src/main/kotlin/MonkoRepository.kt:267`. Every put comes after the driver call returned, so a
  failed write (exception) puts nothing.
- Monko reads fill the cache: decided by the test. Without it, a read after a write the request did not make (another
  request, a raw driver write) refreshed the cache on Karango and not on Monko (`READ_AFTER_OUTSIDE_WRITE` was RED on
  Monko only).
- `remember` skips a legacy Monko key with a slash: its id has two slashes, which a Ref never finds (ULTRA-00111); put
  under that id, a read or save of the legacy document would have let a Ref find it (`LEGACY_SLASH_KEY`).
- Concurrency: `NullableCache.put` wins over a `getOrPutAsync` still loading (ULTRA-00140 C3), so a resolve that
  loaded the row before a remove cannot overwrite the null; `clear()` drops in-flight claims, so a load from before a
  clear is not cached. Pinned for the null put in `ultra/vault/src/jvmTest/kotlin/EntityCacheSpec.kt`.
- Where the cache lives, unchanged: dynamic per kontainer (`ultra/vault/src/jvmMain/kotlin/vault_module.kt:45`), so
  one per request; `BackgroundJobs` clears it per job; `WorkersFacade` clones a kontainer per worker.
- Not covered, by design: writes the repository does not see (a raw AQL `REMOVE` / `UPDATE` without RETURN, the Monko
  driver's `deleteMany(filter)` / `updateMany`) leave the cache as it was. Documented.
- Docs: `docs-site/src/pages/ultra/vault/repository.astro` (EntityCache) and its mirror
  `docs-site/src/data/llms/vault.md`; `pnpm astro build` green (119 pages).

## Test evidence

- E2e `funktor/all/src/jvmTest/kotlin/EntityCacheCoherenceE2eSpec.kt`: `MatrixTest2d` backend x operation, each in
  ONE real request (`GET /_/e2e/entity-cache/{backend}/{op}/{key}`, the request's kontainer): resolve a Ref, do the
  operation, resolve a fresh Ref with the same id. Operations: SAVE, INSERT_AFTER_MISS, REMOVE_ID, REMOVE_KEY,
  REMOVE_ENTITY, REMOVE_BULK (Karango), REMOVE_ALL, FAILED_INSERT, READ_AFTER_OUTSIDE_WRITE, DRIVER_REPLACE_EXISTING
  (Monko), LEGACY_SLASH_KEY (Monko). 19 cases.
- RED before the fix (master 963c0ec4, 18 cases then): XML tests=18 failures=12. Karango REMOVE_ID / REMOVE_KEY /
  REMOVE_ENTITY / REMOVE_BULK / REMOVE_ALL: "seeded -> seeded", expected "seeded -> not found". Monko SAVE ("seeded ->
  seeded"), INSERT_AFTER_MISS ("not found -> not found"), REMOVE_ID / REMOVE_KEY / REMOVE_ENTITY / REMOVE_ALL,
  READ_AFTER_OUTSIDE_WRITE ("seeded -> seeded"). Green before and after: FAILED_INSERT and LEGACY_SLASH_KEY on their
  backends, Karango SAVE / INSERT_AFTER_MISS / READ_AFTER_OUTSIDE_WRITE (the cursor). DRIVER_REPLACE_EXISTING was added
  after the fix; mutant M3 shows it RED without the put.
- After the fix: tests=19 failures=0.
- Mutants (cp backup, restored, cmp clean), each RED in exactly the expected cases, all others green:
  - K1 no null in Karango `remove(idOrKey)`: KARANGO REMOVE_ID, REMOVE_KEY, REMOVE_ENTITY (3 failures).
  - K2 no clear in Karango bulk remove: KARANGO REMOVE_BULK (1).
  - K3 no clear in Karango `removeAll`: KARANGO REMOVE_ALL (1).
  - M1 no put in Monko `insertOne`: MONKO INSERT_AFTER_MISS (1).
  - M2 no put in Monko `replaceOne`: MONKO SAVE (1).
  - M3 no put in Monko `replaceExisting`: MONKO DRIVER_REPLACE_EXISTING (1).
  - M4 no null in Monko `deleteOne`: MONKO REMOVE_ID, REMOVE_KEY (2).
  - M5 no null in `MonkoRepository.remove(entity)`: MONKO REMOVE_ENTITY (1).
  - M6 no clear in Monko `removeAll`: MONKO REMOVE_ALL (1).
  - M7 no put in Monko `findStored`: MONKO READ_AFTER_OUTSIDE_WRITE (1).
  - M8 no slash-key guard in `remember`: MONKO LEGACY_SLASH_KEY (1).
  - M10 Monko insert puts the attempted value BEFORE the write: MONKO FAILED_INSERT (1).
  - N1 `NullableCache.getOrPutAsync` lets the loaded value overwrite a put: `EntityCacheSpec` null-put case (1).
- Suites, all green (counts from the XML): `:ultra:vault:jvmTest` 347, `:ultra:cache:jvmTest` 283, `:monko:core:test`
  332, `:karango:core:test` 1707 (KSP test caches cleaned, `--no-build-cache`), `:funktor:all:jvmTest` 444,
  `:funktor-demo:server:test` 57, `:funktor:saas:jvmTest` 58, `:funktor:auth:jvmTest` 326, `:funktor:cluster:jvmTest`
  168. Failures 0, errors 0, skipped 0 in each.

## Changelog text

```
### Fixes
- vault / Karango / Monko: the request's entity cache follows the request's own writes on both backends
  (ULTRA-00372). A Ref resolved after a remove fails "not found" instead of returning the deleted entity; a bulk
  remove and removeAll clear the cache. On Monko, insert, save and finds now put what they return into the cache, as
  Karango's cursor does: a later Ref sees a save, and an id that was missing before an insert is found after it.
```

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented on wt/entity-cache (e2e RED first, 12 mutants killed, docs). Review gate next.
