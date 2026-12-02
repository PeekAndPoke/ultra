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
A write always wins over a read that is still running.

- Write mark (round 2, against the race found by the gate's round 1): `NullableCache.writeMark()` and
  `putIfUnwritten(key, mark, value)` (`ultra/cache/src/commonMain/kotlin/NullableCache.kt:99`, `:105`). `put` and
  `clear` advance a counter; `putIfUnwritten` caches a READ only if its key was not put, and the cache not cleared,
  since the mark; it counts as no write itself. `EntityCache` gains both, abstract
  (`ultra/vault/src/jvmMain/kotlin/caching.kt:17`, `:23`): a custom cache must implement them or it would silently keep
  the race (coordinator, 2026-12-02). `NullEntityCache`: 0 / false.
- Read paths take the mark BEFORE the query is sent and put with `putIfUnwritten`: Karango in `KarangoDriver.query`
  (`karango/core/src/main/kotlin/vault/KarangoDriver.kt:119`), handed to `KarangoCursor.create` (new parameter
  `writeMark`, defaulted; `karango/core/src/main/kotlin/cursor.kt:51`, put `:68`), so a cursor collected after a remove
  does not put the removed document back; Monko in `findStored` (`monko/core/src/main/kotlin/MonkoDriver.kt:605`,
  `rememberRead` `:563`).
- Write paths put unconditionally: Karango insert, save and batchInsert after the query
  (`karango/core/src/main/kotlin/vault/EntityRepository.kt:311`, `:333`, `:593`; the cursor's own put of the result is
  a read put and would lose to an older read's); Monko `remember(collection, stored)` (`MonkoDriver.kt:552`), called
  by `insertOne<T>` `:425`, `replaceOne` `:444`, `replaceExisting` when it matched `:457`.
- Monko write puts are keyed by `"<collection>/<_key>"`, whatever `_id` the caller gave (a copy with that `_id` is
  cached): the driver is public, and `replaceOne(things, Stored(_id = "others/k"))` wrote things/k but cached others/k.
- Monko caches the object written, as it is; Karango the document the server returns (`NEW`). Not read back on Monko:
  documented instead.
- Removes: Karango `remove(idOrKey)` (and so `remove(entity)`) puts null under `"<name>/<key>"` after the query, also
  on 1202; not when it throws (`EntityRepository.kt:414`). Monko `deleteOne` (`MonkoDriver.kt:497`) and
  `MonkoRepository.remove(entity)` (`monko/core/src/main/kotlin/MonkoRepository.kt:267`), through `forget` (`:572`).
- Bulk remove and `removeAll` clear the cache in a `finally`, so also when they fail (some documents may be gone):
  Karango bulk `EntityRepository.kt:383`, `removeAll` `:432`; Monko `removeAll` `MonkoDriver.kt:544`. Bulk clears
  rather than null per id: with `ignoreErrors`, which documents went is not known.
- Every write put comes after the driver call returned, so a failed write (exception) puts nothing.
- Monko reads fill the cache: decided by the test (`READ_AFTER_OUTSIDE_WRITE` was RED on Monko only).
- `remember` and `rememberRead` skip a legacy Monko key with a slash: its id has two slashes, which a Ref never finds
  (ULTRA-00111).
- Concurrency: `NullableCache.put` also wins over a `getOrPutAsync` still loading (ULTRA-00140 C3), and `clear()`
  drops in-flight claims. The write mark closes the remaining gap: the real provider (`findById`) puts from inside
  itself (Karango cursor, Monko `findStored`), and that put used to overwrite a remove's null.
- Where the cache lives, unchanged: dynamic per kontainer (`ultra/vault/src/jvmMain/kotlin/vault_module.kt:45`), so
  one per request; `BackgroundJobs` clears it per job; `WorkersFacade` clones a kontainer per worker.
- Not covered, by design and documented: writes the repository does not see (raw AQL `UPDATE` / `REMOVE`, the Monko
  driver's `deleteMany(filter)` / `updateMany`). A raw AQL `REMOVE` whose `OLD` documents come back as `Stored`
  (through `find`) even puts the removed documents (pinned: `RAW_REMOVE_THROUGH_FIND`).
- Upper-case hex / 24-hex String keys: a note for ULTRA-00376 ("Decide before implementing"): the cache key must
  follow the id form chosen there. `RefCodec` untouched (another track).
- Docs: `docs-site/src/pages/ultra/vault/repository.astro` (EntityCache: interface, a list of what reads and writes
  do) and its mirror `docs-site/src/data/llms/vault.md`; `pnpm astro build` green.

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
- Round 1 suites, all green (counts from the XML): `:ultra:vault:jvmTest` 347, `:ultra:cache:jvmTest` 283, `:monko:core:test`
  332, `:karango:core:test` 1707 (KSP test caches cleaned, `--no-build-cache`), `:funktor:all:jvmTest` 444,
  `:funktor-demo:server:test` 57, `:funktor:saas:jvmTest` 58, `:funktor:auth:jvmTest` 326, `:funktor:cluster:jvmTest`
  168. Failures 0, errors 0, skipped 0 in each.

- Round 2 (the gate's MINOR batch, 2026-12-02). New e2e cases: SAVE_WITH_HOOK, INSERT_AUTO_KEY, REMOVE_DURING_FIND,
  REMOVE_DURING_REF, REMOVE_BETWEEN_FIND_AND_COLLECT (Karango), RAW_REMOVE_THROUGH_FIND (Karango, pinned limitation),
  REMOVE_ALL_FAILS, REMOVE_BULK_FAILS (Karango), FAILED_SAVE (unique index), DRIVER_REPLACE_FOREIGN_ID (Monko). 35
  cases. The REMOVE_DURING cases are deterministic: a profiler (on a clone of the request's kontainer) holds the
  reading thread right after it decoded the document and before the cache put, while a remove runs; the real
  `findById` / Ref path on both backends.
  - RED against the round-1 production code (HEAD versions swapped in after a cp backup, restored, cmp clean): XML
    tests=35 failures=9. KARANGO and MONKO REMOVE_DURING_FIND ("seeded -> seeded", expected "-> not found"),
    REMOVE_DURING_REF ("seeded -> seeded", expected "not found -> not found"), REMOVE_ALL_FAILS ("seeded -> seeded",
    expected "-> outside"); KARANGO REMOVE_BETWEEN_FIND_AND_COLLECT, REMOVE_BULK_FAILS; MONKO
    DRIVER_REPLACE_FOREIGN_ID ("seeded -> seeded | others: replaced"). Green before and after: SAVE_WITH_HOOK,
    INSERT_AUTO_KEY, FAILED_SAVE (pins), RAW_REMOVE_THROUGH_FIND.
  - A first RED run was RED for the wrong reason: the test's gate compared keys with
    `AtomicReference.compareAndSet`, which compares by identity, so it never held and the four REMOVE_DURING cases
    timed out (204). Fixed in the test; the RED run above is the rerun.
  - Green: tests=35 failures=0.
  - Mutants (cp backup, restored, cmp clean), each RED in exactly these cases:
    - E1 `NullableCache.putIfUnwritten` without its check: `NullableCacheWriteMarkSpec` (2), `EntityCacheSpec` (1).
    - D1 Karango cursor `put` instead of `putIfUnwritten`: KARANGO REMOVE_DURING_FIND, REMOVE_DURING_REF,
      REMOVE_BETWEEN_FIND_AND_COLLECT (3).
    - D3 Monko `rememberRead` as a plain `put`: MONKO REMOVE_DURING_FIND, REMOVE_DURING_REF (2).
    - D4 Monko write keyed by `stored._id`: MONKO DRIVER_REPLACE_FOREIGN_ID (1).
    - D5a / D5b / D5c the clear on success only (not in `finally`): KARANGO REMOVE_BULK_FAILS / KARANGO
      REMOVE_ALL_FAILS / MONKO REMOVE_ALL_FAILS (1 each).
    - D6 Monko insert cached under an upper-cased key: MONKO INSERT_AUTO_KEY, INSERT_AFTER_MISS (2).
    - D7m Monko `replaceOne` puts before the write: MONKO FAILED_SAVE (1). D7k Karango save puts before the query:
      KARANGO FAILED_SAVE (1).
  - Not killable here: the mark taken in `KarangoCursor.create` instead of before the query. The gate sits after
    `create`, so the window between the server's reply and `create` cannot be expressed; that the mark is taken before
    the query rests on reading the code. SAVE_WITH_HOOK has no natural mutant: a pin.
- Round 2 suites, all green (counts from the XML): `:karango:core:test` 1707 (KSP test caches cleaned,
  `--no-build-cache`), `:monko:core:test` 332, `:funktor:all:jvmTest` 460, `:ultra:vault:jvmTest` 350,
  `:ultra:cache:jvmTest` 289. Failures 0, errors 0, skipped 0 in each. Compile of funktor-demo:server, cluster, auth,
  saas and logging (main and test) clean; docs build green.

## Changelog text

```
### Breaking
- vault: `EntityCache` has two new abstract members, `writeMark()` and `putIfUnwritten(id, mark, value)`
  (ULTRA-00372). A custom entity cache must implement them; `DefaultEntityCache` and `NullEntityCache` do.

### Fixes
- vault / Karango / Monko: the request's entity cache follows the request's own writes on both backends
  (ULTRA-00372). A Ref resolved after a remove fails "not found" instead of returning the deleted entity; a bulk
  remove and removeAll clear the cache, also when they fail. On Monko, insert, save and finds now put what they
  return into the cache, as Karango's cursor does: a later Ref sees a save, and an id that was missing before an
  insert is found after it. A read that raced a remove or save (a Karango cursor collected later included) no longer
  puts its older result over the write.
```

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented on wt/entity-cache (e2e RED first, 12 mutants killed, docs). Review gate next.
- 2026-12-02: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); its MINOR batch applied: write mark against the read/remove
  race, Monko write keyed by collection and `_key`, clears in `finally`, docs, ULTRA-00376 note, 10 new e2e cases,
  11 mutants killed.
