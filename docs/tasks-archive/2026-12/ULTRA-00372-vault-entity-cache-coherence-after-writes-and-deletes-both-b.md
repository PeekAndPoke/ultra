# ULTRA-00372: Vault entity cache coherence after writes and deletes (both backends)

> **Status (2026-12-02): DONE.** Gate CLEAN in rounds 1 and 2; the last batch and two follow-ups checked by delta reviews (clean); merged into master (93639c2a, follow-up 4f102054).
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

- Write mark (round 2, against the race found by the gate's round 1; round 3 for older reads):
  `NullableCache.writeMark()` and `putIfUnwritten(key, mark, value)`
  (`ultra/cache/src/commonMain/kotlin/NullableCache.kt:106`, `:113`). One clock ticks on every `put`, `clear` and `writeMark()`, so marks order writes and the starts of reads.
  `putIfUnwritten` caches a READ only if, since its mark, its key was not put, the cache not cleared, and no read with
  a newer mark was cached for the key (`readAt`, round 3: an older cursor collected later no longer overwrites a newer
  read, even with no write in this cache between them); it counts as no write itself. `EntityCache` gains both, abstract
  (`ultra/vault/src/jvmMain/kotlin/caching.kt:17`, `:23`): a custom cache must implement them or it would silently keep
  the race (coordinator, 2026-12-02). `NullEntityCache`: 0 / false.
- Read paths take the mark BEFORE the query is sent and put with `putIfUnwritten`: Karango in `KarangoDriver.query`
  (`karango/core/src/main/kotlin/vault/KarangoDriver.kt:119`), handed to `KarangoCursor.create` (new parameter
  `writeMark`, required since round 3: a default taken in `create` is after the server's reply;
  `karango/core/src/main/kotlin/cursor.kt:52`, put `:69`), so a cursor collected after a remove does not put the
  removed document back; Monko in `findStored` (`monko/core/src/main/kotlin/MonkoDriver.kt:605`, `rememberRead`
  `:563`).
- `Cursor` gains `writeMark` (round 3; `ultra/vault/src/jvmMain/kotlin/Cursor.kt:65`): `KarangoCursor` and
  `MonkoCursor` carry the mark of their query (a required constructor parameter on `MonkoCursor`), the in-memory
  cursors 0. `cache()` puts with `putIfUnwritten` (`Cursor.kt:272`), so `findAll(); remove(x); cursor.cache()` no
  longer puts the removed x back. Its KDoc (`Cursor.kt:270`) was rewritten to say so by the KDoc track (83035c2c).
- A lookup through the cache's own provider (`getOrPutAsync`, `getOrPut`: a Ref resolving) counts as a read too
  (round 4): its claim takes a mark, and the result it caches, nothing found included, sets `readAt`
  (`ultra/cache/src/commonMain/kotlin/NullableCache.kt`, `cacheRead`). Before, a Ref that found nothing after a delete
  behind the cache's back was overwritten by an older Karango cursor collected later.
- The provider's result wins over a read cached while it ran unless that read is newer than the claim, or a write
  landed (round 5): an older read that landed during the provider's run no longer beats a provider that found
  nothing (`NullableCache.kt`, `getOrPutAsync`, `newerLanded`). The sync `getOrPut` runs its provider under the
  cache's lock, so nothing can land meanwhile there: not reachable, unchanged.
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
  do), `docs-site/src/pages/ultra/vault/cursor.astro` (`cache()`), and the mirror `docs-site/src/data/llms/vault.md`;
  `pnpm astro build` green.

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
  - The mark taken in `KarangoCursor.create` instead of before the query was called not killable here; wrong: the
    profiler's `measureQuery` wraps only the query, so a gate on it holds between the server's reply and `create`
    (REMOVE_DURING_QUERY, round 3, mutant N2). SAVE_WITH_HOOK has no natural mutant: a pin.
- Round 2 suites, all green (counts from the XML): `:karango:core:test` 1707 (KSP test caches cleaned,
  `--no-build-cache`), `:monko:core:test` 332, `:funktor:all:jvmTest` 460, `:ultra:vault:jvmTest` 350,
  `:ultra:cache:jvmTest` 289. Failures 0, errors 0, skipped 0 in each. Compile of funktor-demo:server, cluster, auth,
  saas and logging (main and test) clean; docs build green.

- Round 3 (the gate's round-2 batch, 2026-12-02). New e2e cases: REMOVE_DURING_QUERY (Karango: a gate on
  `measureQuery` holds after the server's reply, before `create`), OLDER_READ_COLLECTED_LATER (Karango: a cursor read
  before a newer read, collected after it), CACHE_AFTER_REMOVE (both: `cursor.cache()` after a remove). 39 cases.
  Unit: `NullableCacheWriteMarkSpec` (older mark loses to a newer read; equal marks both get in; the pin of the old
  behaviour inverted), `CursorExtensionsSpec` (`cache()` after a remove).
  - RED against the round-2 code (HEAD versions swapped in after a cp backup, restored, cmp clean): XML tests=39
    failures=3: KARANGO OLDER_READ_COLLECTED_LATER ("seeded -> seeded", expected "-> outside"), KARANGO and MONKO
    CACHE_AFTER_REMOVE ("seeded -> seeded", expected "-> not found"). REMOVE_DURING_QUERY was green there (the mark
    was already taken before the query); it is for mutant N2.
  - The first fix (`readAt` alone) left OLDER_READ_COLLECTED_LATER RED: marks advanced only on writes, so two reads
    with no write in this cache between them had equal marks. `writeMark()` now ticks the clock too.
  - Green: tests=39 failures=0.
  - Mutants (cp backup, restored, cmp clean), each RED in exactly these cases:
    - N1a no `readAt` check: KARANGO OLDER_READ_COLLECTED_LATER; unit "a read with an older mark does not overwrite
      one with a newer mark".
    - N1b `writeMark()` does not tick: the same two.
    - N2 the mark taken at `create` (after the reply): KARANGO REMOVE_DURING_QUERY.
    - N3 `cache()` with a plain `put`: KARANGO and MONKO CACHE_AFTER_REMOVE; unit "cache does not put back an entity
      removed after the cursor's query was sent".
- Round 4 (the delta review of 2d170ed9, 2026-12-02): e2e OLDER_READ_AFTER_EXTERNAL_DELETE (Karango; a cursor sent
  before the document was deleted behind the cache's back, collected after a Ref found nothing); unit cases for
  `getOrPutAsync` and `getOrPut` finding nothing, then an older `putIfUnwritten`. `NullEntityCache.writeMark` KDoc:
  "Always 0: nothing is cached".
  - RED against the merged round-3 code: e2e tests=40 failures=1 (KARANGO OLDER_READ_AFTER_EXTERNAL_DELETE: "not
    found -> seeded", expected "not found -> not found"); unit tests=292 failures=2 (both new cases).
  - Green: e2e tests=40 failures=0.
  - Mutants (cp backup, restored, cmp clean): R1 `getOrPutAsync` caches without `readAt`: the e2e case and the
    `getOrPutAsync` unit case RED; R2 `getOrPut` caches without `readAt`: the `getOrPut` unit case RED.
  - Suites, all green (counts from the XML): `:ultra:cache:jvmTest` 292, `:ultra:vault:jvmTest` 360,
    `:karango:core:test` 1707 (KSP test caches cleaned, `--no-build-cache`), `:monko:core:test` 332,
    `:funktor:all:jvmTest` 471 (master's own additions included). Failures 0, errors 0, skipped 0 in each. Docs build
    green.
- Round 5 (the check of c123da31, 2026-12-02): KDoc of the clock and `readAt`; the provider-precedence rule above.
  Unit cases with a gated provider (`NullableCacheWriteMarkSpec`): an older read lands while the provider runs and
  finds nothing (the provider wins); a write lands (the write wins); a newer read lands (the read wins).
  - RED against c123da31: `:ultra:cache:jvmTest` tests=295 failures=1 (the older-read case).
  - Green: tests=295 failures=0.
  - Mutants (cp backup, restored, cmp clean): P1 the old rule (`entries[key] ?:`): the older-read case RED. P2 the
    provider always wins: the write and newer-read cases and `NullableCacheClearSpec` "a put while a provider runs
    wins" RED.
  - Suites, all green (counts from the XML): `:ultra:cache:jvmTest` 295, `:ultra:vault:jvmTest` 360,
    `:karango:core:test` 1707 (KSP test caches cleaned, `--no-build-cache`), `:monko:core:test` 332,
    `:funktor:all:jvmTest` 471. Failures 0, errors 0, skipped 0 in each.
- Round 3 suites, all green (counts from the XML): `:ultra:cache:jvmTest` 290, `:ultra:vault:jvmTest` 351,
  `:karango:core:test` 1707 (KSP test caches cleaned, `--no-build-cache`), `:monko:core:test` 332,
  `:funktor:all:jvmTest` 464. Failures 0, errors 0, skipped 0 in each. Docs build green.

## Changelog text

```
### Breaking
- vault: `EntityCache` has two new abstract members, `writeMark()` and `putIfUnwritten(id, mark, value)`
  (ULTRA-00372). A custom entity cache must implement them; `DefaultEntityCache` and `NullEntityCache` do.
- vault: `Cursor` has a new abstract member `writeMark` (ULTRA-00372); a custom cursor must provide it (0 when it has
  no entity cache). Karango: `KarangoCursor.create` takes a required `writeMark`. Monko: the `MonkoCursor`
  constructor takes a required `writeMark`.

### Fixes
- vault / Karango / Monko: the request's entity cache follows the request's own writes on both backends
  (ULTRA-00372). A Ref resolved after a remove fails "not found" instead of returning the deleted entity; a bulk
  remove and removeAll clear the cache, also when they fail. On Monko, insert, save and finds now put what they
  return into the cache, as Karango's cursor does: a later Ref sees a save, and an id that was missing before an
  insert is found after it. A read that raced a remove or save (a Karango cursor collected later included) no longer
  puts its older result over the write, nor over a newer read; `Cursor.cache()` no longer puts back an entity removed
  after the cursor's query was sent.
```

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented on wt/entity-cache (e2e RED first, 12 mutants killed, docs). Review gate next.
- 2026-12-02: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); its MINOR batch applied: write mark against the read/remove
  race, Monko write keyed by collection and `_key`, clears in `finally`, docs, ULTRA-00376 note, 10 new e2e cases,
  11 mutants killed.
- 2026-12-02: gate round 2 CLEAN; its last batch applied: older reads no longer overwrite newer ones (a ticking mark
  clock and `readAt`), `KarangoCursor.create` without a default mark, `Cursor.writeMark` for `cache()`, KDoc fix; 4 new
  e2e cases, 4 mutants killed; master merged.
- 2026-12-02: merged to master (93639c2a). Delta review CLEAN with 3 MINORs, applied: a provider's result (a Ref,
  nothing found included) counts as a newer read; ticket references; `NullEntityCache.writeMark` KDoc.
- 2026-12-02: check of c123da31 CLEAN with 2 MINORs, applied: KDoc of the clock and `readAt`; a provider's result wins
  over an older read that landed while it ran.
- 2026-12-02: merged into master (93639c2a) after a full suite on the branch (20 310 tests, 0 failures; one Karma run
  failed on a /tmp directory of another user, rerun green, see _incidents.md). The last batch was merged before
  its delta review; the review followed on master (clean, 3 MINOR), the follow-ups c123da31 and cc4d297b were
  checked (clean) and merged (4f102054) with the cache, vault, karango, monko and funktor-all suites green.
  CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. DONE.
- 2026-12-02: DONE.
