# ULTRA-00376: Monko: a String _id that looks like an ObjectId does not round-trip

> **Status (2026-12-03): DONE.** Gate CLEAN in round 3 (standard gate, two unclean rounds asked: the maintainer chose "Fix and round 3"); the batches after it checked by delta reviews (clean); merged into master (f48e254b).
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

Found by the ULTRA-00111 review (round 2, security reviewer, 2026-11-30), pre-existing, verified by the coordinator.
`insert(key = "<24 hex chars>", value)` stores the key as a String `_id` (`MonkoDriver.insertOne`), but `findById`,
`save` and `remove(entity)` turn any key that looks like an ObjectId into an ObjectId
(`monko/core/src/main/kotlin/MonkoDriver.kt:84-86`, `toBsonId`). So the lookup misses the document, and saving the
`Stored` a query returned upserts a SECOND document under an ObjectId `_id`: a silent duplicate. A key that came from
Mongo's own ObjectId still round-trips. `funktor/cluster/.../locks/monko/MonkoGlobalLocksRepo.kt:46-52` works around it
with its own `findById`. Keys at risk: anything hash- or hex-derived of exactly 24 hex characters.

The maintainer (2026-11-30): "File a ticket (Recommended)".

## Decide before implementing

- How the driver knows the stored type: keep it on the `Stored` (the cursor records whether `_id` was an ObjectId),
  or try both forms on lookup / write (two-form filter `{_id: {$in: [String, ObjectId]}}`), or never convert and
  store auto-generated ids as hex Strings from now on (then old ObjectId documents need the conversion). Pick the
  one that keeps both kinds of existing documents working.
- The entity cache key must follow the chosen id form (from ULTRA-00372, whose Monko driver now caches every read and
  write under `"<collection>/<_key>"`). With the two-form match, an upper-case hex id names the same document as its
  lower-case form: it is an alias, so normalise it to lower case where the Ref id is built or the cache is keyed, or a
  Ref by one form misses what was cached by the other. Note for the track that owns `RefCodec` (keys the cache by the
  Ref id verbatim): ULTRA-00372 did not touch it.

## Decided (maintainer, 2026-12-02)

**"Two-form match + duplicate check (Recommended)":** lookups, saves and removes match `_id` in both forms (the String
and, when the key is 24 hex characters, the ObjectId: `{_id: {$in: [key, ObjectId(key)]}}`); `toBsonId` becomes that
two-form filter in one place. A save that finds nothing inserts with the form a new document would get (a String for a
caller-given key, an ObjectId for a generated one). A documented query or validate report finds existing duplicates
(the same hex as String and ObjectId in one collection) for manual clean-up. The lock repo's workaround is removed.

## Decided (maintainer, 2026-12-02, second round)

On the open insert question, the maintainer, verbatim: "I think we should always try to convert the key into an
objectid. If possible use it as objectid..what do you think?" The coordinator agreed and proposed the details below as
the plan; no objection:

1. Canonical form for 24-hex keys = ObjectId: every WRITE path (insert with a given key, the save fallback that finds
   nothing, insertOne / replace upsert, and the new insertMany that wt/vault-small-fixes adds if it lands first)
   stores a 24-hex key (any case) as ObjectId(lower-case hex). Non-hex keys stay Strings. `_key` read back is the
   lower-case hex.
2. Reads, saves and removes keep matching both forms (legacy String hex documents written by the old code); the
   duplicate report stays.
3. Insert of a hex key: Mongo's unique _id now rejects an ObjectId twin natively (E11000 -> MonkoQueryException
   11000); additionally one indexed lookup for the legacy String form (any case) before inserting a hex key, failing
   the same way, so no new duplicate is ever created.

On the RefCodec question, the maintainer chose "Fix in this track (Recommended)":

4. `Repository.canonicalId(id)` in ultra/vault (identity by default), Monko overrides it (24-hex key: lower case; with
   item 1 that is the ObjectId's hex), RefCodec keys the entity cache through it; Karango keeps the default. E2e: an
   upper-case Ref after a save / delete in the same request sees the write.
5. Docs (Monko page + mirror): new hex keys are stored as ObjectIds; raw queries by the String form find only legacy
   documents; the duplicate report.

This supersedes the first implementation's "a save that finds nothing writes a String" and its lower-case String
writes.

## Decided (maintainer, 2026-12-02, after gate round 1)

Verbatim: "Keep stored spelling (Recommended)": legacy String `_id`s read back EXACTLY as stored (`_key` and `_id`,
any case); only the entity cache keys them canonically and keeps the value's `_id` / `_key` as read; new writes stay
ObjectId and read back lower case.

## Decided (maintainer, 2026-12-03, after gate round 2)

Two rounds without a clean one; asked the maintainer. Verbatim: "Fix and round 3 (Recommended)". On the mixed-case
trade-off, verbatim: "No cache for mixed case (Recommended)": a Ref with a mixed-case 24-hex id is never served from
the cache (RefCodec looks it up each time), and the driver never caches under a mixed-case key either. With it, the
round-2 MAJOR's fix: reads never cache a legacy hex-String document.

## Decided (maintainer, 2026-12-03, on the findById refinement)

Verbatim: "Accept refinement (Recommended)": queries (`findAll`, `find`) and `Cursor.cache()` never cache a legacy hex
String; the sorted `findById` still does, only the winning copy.

## The work

- The chosen round-trip for findById, save, remove(entity), deleteOne, the ULTRA-00111 legacy path
  (`replaceExisting`), and every direct driver use that filters by `_id`.
- Remove the lock repo's workaround once the default works.

## Acceptance

- [x] Tests both ways on a real Mongo: a String `_id` of 24 hex chars and an ObjectId `_id`: query, findById, save
      (no second document), remove. RED first.
- [x] Mutation-checked (persistence).

## Implementation notes (2026-12-02, wt/hex-ids, after the second decision)

- `monko/core/src/main/kotlin/MonkoDriver.kt:88-128`, public in the companion: `canonicalKey` (a 24-hex key in lower
  case, else as is: the cache spelling), `storedId` (`:94`, the write form: a 24-hex key in either case as its
  ObjectId, else the String), `idForms` (the String as given, lower and upper case, and the ObjectId), `idFilter`
  (`$in` over the forms, plain `eq` for one form), `DUPLICATE_KEY` (11000), `keyOf` (`:121`, the `_key` of a read
  `_id`: ObjectId as hex, a legacy all-lower or all-upper hex String in lower case, anything else as is) and `idNotIn`.
- `MonkoDriver.kt:449` `insertOne`: a given key is written as `storedId(key)`; before inserting a 24-hex key,
  `requireNoLegacyStringId` (`:511`) does one indexed `countDocuments(_id $in <String forms>, limit 1)` and throws
  `MonkoQueryException(code = 11000)` on a hit. An ObjectId twin is refused by the server's unique `_id` (E11000, the
  same exception through `sanitisingErrors`).
- `MonkoDriver.kt:534` `replace`: replaces through `idFilter` without an `_id` in the replacement (the matched document
  keeps its form); a key found in no form is then upserted under `eq(_id, storedId(key))` (`:556`): an ObjectId for a
  24-hex key. One form in the upsert filter, so two racing saves write one document.
- `MonkoDriver.kt:571` `deleteOne` deletes every form (`deleteMany(idFilter)`); `remove(entity)` likewise.
- `MonkoDriver.kt:634` `findIdFormDuplicates` (also `MonkoRepository.findIdFormDuplicates()`); `:660-686` the entity
  cache (`remember`, `rememberRead`, `forget`) keys by `"<collection>/<canonicalKey>"`; `:725` reads use `keyOf`.
- `ultra/vault/src/jvmMain/kotlin/Repository.kt:239` `canonicalId(id)` (identity by default);
  `slumber/RefCodec.kt:69` asks the entity cache under `repo.canonicalId(data)` (the Ref keeps the id as given);
  `MonkoRepository.kt:323` overrides it with `canonicalKey` on the key. Karango keeps the default.
- `funktor/cluster/.../locks/monko/MonkoGlobalLocksRepo.kt`: the `findById` workaround removed, `byKey` is `idFilter`.
- `funktor/auth/.../db/monko/MonkoAuthRecordsRepo.kt`: `bsonIdOf` removed; `removeAllByOwner(exceptId)` uses
  `idNotIn` (`:157`), `replaceIfClaimedBy` writes without `_id` (`:212`), `claimedBy` filters by `idFilter` (`:244`).
  Merge note for wt/sessions: its `updateSession` uses `Filters.eq("_id", bsonIdOf(key))`; after the merge that must
  be `MonkoDriver.idFilter(key)` (the compiler flags it).
- Found on the way: `funktor/cluster/.../workers/monko/MonkoWorkerHistoryRepo.kt:79` `removeAllButLastSuccessful`
  excluded the runs to keep by hex Strings against ObjectId `_id`s, so it deleted them too; now `idNotIn(keepIds)`,
  with `WorkerHistoryRepoSpec` (both backends). wt/vault-small-fixes touches the same file (`batchInsert`) and adds
  `MonkoDriver.insertMany`; that track has not landed on master (merged master at `c400cf45`), so `insertMany` is not
  adapted here: when it lands, its keyed documents must be written with `storedId(key)` and checked with
  `requireNoLegacyStringId` (or a batch form of it).
- Other `_id` users checked and left: `MonkoRandomCacheRepository` and `MonkoBackgroundJobsQueueRepo` read `_id` with
  `"" + doc["_id"]` (an ObjectId prints as its lower-case hex, so they agree with `keyOf` except for legacy upper-case
  Strings); the other Monko repos go through `MonkoRepository`.

## Choices made while implementing

- The first round's "a save that finds nothing writes a String" and the lower-case String writes are superseded by the
  second decision: both write paths now write the ObjectId.
- (Superseded by the maintainer's "keep stored spelling", see Gate round 1: a legacy String `_id` reads back exactly
  as stored.) A legacy String `_id` read back: all lower or all upper case was returned in lower case; a mixed-case
  one as it is.
- The legacy duplicate check covers the String forms `idForms` matches (as given, lower, upper), one indexed `$in`
  lookup. A mixed-case legacy String is caught only when the insert uses that same spelling.
- Remove by key removes every form, so a duplicate does not reappear after a remove.
- The Karango e2e pins that `canonicalId` stays the identity there: an upper-case Ref to a lower-case key finds
  nothing, before and after a save (Arango keys are case-sensitive).

## Test evidence (2026-12-02, second round)

Tests (real Mongo, worktree databases via `console/wt-gradle.sh`):

- `monko/core/.../MonkoHexIdSpec.kt` (49): per form (caller-given key, generated ObjectId, legacy String, legacy
  upper-case String): findById by key and id in both cases; a query returns the lower-case key and saving it updates
  in place; save of a hand-built Stored in both cases; modifyById; remove(entity); remove by key / id / upper-case key;
  insert under the key in either case fails with code 11000 and writes nothing; read cached under the lower-case id;
  save and remove through the upper-case key seen by the cache. Plus: save of a missing hex key (either case) writes
  one ObjectId; insert of a hex key (either case) writes its ObjectId and returns the lower-case key; insert over a
  legacy upper-case String fails as a duplicate; a generated ObjectId stays one through save; non-hex keys stay
  case-sensitive Strings, also through the save fallback; a mixed-case legacy String; `findIdFormDuplicates`; remove of
  a key stored in both forms removes both.
- `MonkoDriverIdFormsSpec.kt` (10): `storedId`, `idForms`, `canonicalKey`, `idFilter`, `idNotIn`.
- `ultra/vault/.../slumber/RefCodecSpec.kt`: the cache is asked under the repository's `canonicalId` (two spellings
  share the entry, no lookup); with the default it is asked under the id as given.
- `funktor/all/.../EntityCacheCoherenceE2eSpec.kt`: Monko matrix `EcHexForm` x `EcOp`, 6 forms (ObjectId and legacy
  String; each plain, with upper-case writes, and with upper-case Refs), 102 e2e cases through the app; each asserts
  `findIdFormDuplicates()` does not list the key. `FAILED_INSERT` now runs over every form (the insert fails as a
  duplicate). A new route `/{backend}/{op}/{key}/{refs}` spells the Refs in upper case. Plus one Karango case
  (upper-case Ref names another document).
- `funktor/auth/.../AuthRecordStorageBaseSpec.kt`: records under a caller-given 24-hex key reached by
  `removeAllByOwner(exceptId)`, `replaceIfClaimedBy`, `removeIfClaimedBy` (both backends).
- `funktor/cluster/.../workers/WorkerHistoryRepoSpec.kt` (2): `removeAllButLastSuccessful` on both backends.

RED:

- First round (String writes), against master: `MonkoHexIdSpec` 21 of 29 failed; auth test 1 failure on Monko;
  worker history 1 failure on Monko (4 deleted, 2 expected).
- Second round, the updated `MonkoHexIdSpec` against the first round's String writes (only `storedId` added, unused):
  7 failures: insert over a generated ObjectId and over a legacy upper-case String did not fail, a legacy upper-case
  key read back in upper case, the save fallback and the insert wrote Strings, insert over a legacy String in another
  case did not fail.
- `canonicalId` in RefCodec: RED shown by the mutant below (the code and the test landed together).

Mutants (cp backup in the scratchpad, restored and cmp-checked after each; all KILLED):

| Mutant | Suite | Failures |
|---|---|---|
| insert writes the lower-case String, not the ObjectId | monko:core | 2 |
| save fallback writes the lower-case String | monko:core | 2 |
| legacy String lookup before insert removed | monko:core | 3 |
| read key of a legacy upper-case String kept verbatim | monko:core | 1 |
| ObjectId form only | monko:core | 25 |
| String forms only | monko:core | 22 |
| no case variants in the forms | monko:core | 21 |
| `canonicalKey` = identity (not normalised) | monko:core | 9 |
| remove by key deletes one form only | monko:core | 1 |
| duplicate report case-sensitive | monko:core | 1 |
| read cached under the verbatim id | monko:core | 1, after adding the mixed-case test (it survived first: `keyOf` already lower-cases all-lower and all-upper keys, so only a mixed-case legacy key tells them apart) |
| RefCodec ignores `canonicalId` (`ultra/vault`) | vault RefCodecSpec 1; coherence e2e 24 (every upper-case-Refs case) |
| Monko `canonicalId` = identity | coherence e2e 24 (every upper-case-Refs case) |

First round, still valid for the lock repo: ObjectId-only filter fails both ObjectId-looking lock specs in
`MonkoGlobalLockProviderSpec` (the workaround's removal is covered).

Final run after merging master (`console/wt-gradle.sh --continue`, counts from the test-results XML):

| Task | Tests | Failures | Errors |
|---|---|---|---|
| `:monko:core:test` | 374 | 0 | 0 |
| `:ultra:vault:jvmTest` | 362 | 0 | 0 |
| `:funktor:all:jvmTest` | 574 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 170 | 0 | 0 |
| `:funktor:auth:jvmTest` | 328 | 0 | 0 |
| `:funktor:logging:jvmTest` | 14 | 0 | 0 |
| `:funktor-demo:server:test` | 57 | 0 | 0 |

`EntityCacheCoherenceE2eSpec` 143 (102 hex-form cases, 1 Karango case), `MonkoHexIdSpec` 49, `MonkoDriverIdFormsSpec`
10, `RefCodecSpec` 19. No compile sweep: `Repository.canonicalId` is a new member with a default body.

Docs: Monko "Entity Model" page and the LLM mirror: a given 24-hex key is stored as its ObjectId; `_key` reads back
in lower case; legacy String documents are still matched; inserting an existing key fails as a duplicate; raw queries
by the String form find only legacy documents (use `ObjectId(...)` or `MonkoDriver.idFilter`); the duplicate report and
its `mongosh` query. `pnpm astro build`: 119 pages, no errors.

## Gate round 1 (2026-12-02): fixes

Implementation charter CLEAN (7 MINOR, handed to the maintainer); domain and security NOT clean (1 MAJOR, 5 MINOR).
Fixed in `c33e024d`:

- MAJOR, the stale String copy won: of a key the old code duplicated (String S from an insert, ObjectId O from every
  later save), `$in` + `limit(1)` and `replaceOne` reached S first (BSON orders String before ObjectId). Now
  `MonkoDriver.idSort` (`_id` descending, index-served) puts O first: `MonkoRepository.findById` sorts by it when a key
  has several forms; `replace` uses `findOneAndReplace(idFilter, sort = idSort, projection = _id)`, which also tells
  which `_id` it wrote. A remove still removes every form. KDoc of `findIdFormDuplicates` and the docs say the
  ObjectId copy wins. Tests: `MonkoHexIdSpec` "the ObjectId copy wins" (findById in both cases, Refs, modifyById, save
  reach O; S keeps "old"; remove counts 2) and the e2e form `OBJECT_ID_WITH_STALE_STRING` (14 cases: the stale String
  is never written).
- Decision "keep stored spelling": `keyOf` returns a legacy String `_id` exactly as stored. `canonicalKey` lower-cases
  a 24-hex key only when it is all lower or all upper case; a mixed-case key keeps its own cache entry, because it may
  name a legacy String that the lower-case key does not reach (serving it under the lower-case entry let a save
  through a lower-case Ref insert a twin). `remember` keys a write by the `_id` it hit (`keyOf` of the written id),
  the value keeping its own `_key` and `_id`; `forget` clears the canonical entry and, for a 24-hex key, the
  lower-case one.
- MINOR 1: RefCodec resolves an entity found under another spelling with the Ref's own `_id` and key, so a save or
  remove through the Ref uses the Ref's key, which reaches the document. Tests: an upper-case Ref after a read, saved
  in place (all four forms); a mixed-case legacy document by its own spelling saved in place, by lower case not found,
  no twin; `RefCodecSpec` checks the Ref's `_id` and `_key`.
- MINOR 2: `findIdFormDuplicates` KDoc fixed. MINOR 5: `allowDiskUse(true)`.
- MINOR 3: `MonkoGlobalLockProviderSpec` seeds a lock under a raw String `_id` of 24 hex characters (found, heartbeat,
  removeIfHeld, removeIfUnchanged); `AuthRecordStorageMonkoSpec` seeds a raw legacy String record
  (`removeAllByOwner(exceptId)`, `replaceIfClaimedBy`, `removeIfClaimedBy`). Correction: since keys are written as
  ObjectIds, the shared `AuthRecordStorageBaseSpec` test with a caller-given 24-hex key exercises the ObjectId form
  only; the legacy String form of the auth repo is covered by the Monko-only test.
- MINOR 4: `MonkoHexIdSpec` "canonicalId keeps the collection part and lower-cases only an all-lower or all-upper
  24-hex key", and "Refs to two keys that are not 24 hex characters and differ in case name two documents".
- MINOR 6: `MonkoRandomCacheRepository` and `MonkoBackgroundJobsQueueRepo` read keys with `MonkoDriver.keyOf`.
- MINOR 7: the docs name "Monko 0.120.0 and earlier". MINOR 8: changelog text below.
- MINOR 9 (insertMany): waits for ULTRA-00373 on master.

RED: the new `MonkoHexIdSpec` tests against `dcb8ea12`: 10 failures (upper-case Refs lost their spelling, legacy
upper-case keys read back lower case, the mixed-case cases, `canonicalId`, the duplicate pair).

Mutants (cp backup, cmp after each; all KILLED):

| Mutant | Suite | Killed by |
|---|---|---|
| findById without `idSort` | monko:core; coherence e2e | duplicate-pair test; 13 `OBJECT_ID_WITH_STALE_STRING` cases |
| `findOneAndReplace` without `idSort` | monko:core | duplicate-pair test |
| `canonicalKey` lower-cases mixed case | monko:core | 3 mixed-case / canonicalId tests |
| `forget` clears only the canonical entry | monko:core | mixed-case spelling of an ObjectId key, remove |
| write cached under the Stored's key, not the hit `_id` | monko:core | mixed-case spelling of an ObjectId key, save |
| legacy keys read back lower case (old `keyOf`) | monko:core | 2 legacy upper-case tests |
| insert writes the String | monko:core | 2 |
| legacy String lookup before insert removed | monko:core | 3 |
| RefCodec without re-identification | vault + monko:core | `RefCodecSpec` 1, upper-case Ref tests 4 |
| lock `byKey` ObjectId only | funktor:cluster | the legacy String lock test |
| auth `claimedBy` ObjectId only | funktor:auth | the legacy String auth test |
| auth `removeAllByOwner` except ObjectId only | funktor:auth | the legacy String auth test |

Not changed (MINORs of the implementation charter are with the maintainer).

Suite after the fixes, before insertMany (`console/wt-gradle.sh --continue`, XML counts, 0 failures and 0 errors
each): `:monko:core:test` 383, `:ultra:vault:jvmTest` 362, `:funktor:all:jvmTest` 588 (coherence e2e 157),
`:funktor:cluster:jvmTest` 171, `:funktor:auth:jvmTest` 329, `:funktor:logging:jvmTest` 14,
`:funktor-demo:server:test` 57. Docs build: 119 pages, no errors.

## Gate round 2 (2026-12-03): fixes

Domain and security CLEAN (3 MINOR); implementation NOT clean (1 MAJOR, 5 MINOR). Fixed in `459ef2ac`:

- MAJOR (impl M1), a multi-document read cached the stale String: `findAll`, `find` and `Cursor.cache()` over both
  copies of an old duplicate put both under one id with one write mark, the last one winning; a later Ref got the
  String copy and a save through it overwrote the ObjectId one. Now reads never cache a document whose `_id` is a
  legacy hex String (`MonkoDriver.isLegacyHexString`): `findStored` skips `rememberRead` for it, and hands the
  `MonkoCursor` a `SkippingEntityCache` (`MonkoCursor.kt`) that skips those entries in `putIfUnwritten`, by identity
  (an entry and its ObjectId copy share the id string, so only the instance tells them apart). `Cursor.cache()` in
  ultra/vault is unchanged. A Ref to such a document does its own sorted `findById`.
- **Deviation from the decided fix, accepted by the maintainer ("Accept refinement (Recommended)"):** `findById` still caches a legacy hex String
  (`MonkoDriver.findStoredByKey`, `33c24ae5`). With "reads never cache it", the coherence e2e failed 3 cases
  (`LEGACY_STRING*` / `READ_AFTER_OUTSIDE_WRITE`): RefCodec's `getOrPutAsync` caches what the Ref's `findById` found
  anyway, and a later `findById` after a write outside the cache no longer refreshed that entry, so the second Ref
  read the stale value (an ULTRA-00372 guarantee lost). `findById` reads one copy, sorted and limited to one, the copy
  every lookup reads, so it cannot put a losing copy in the entry; queries (`findAll`, `find`) and `Cursor.cache()`
  still never cache one. Mutants: `findById` not caching legacy (2 monko:core tests, 3 e2e cases), queries caching
  legacy again (3 tests).
- Decision "No cache for mixed case": `MonkoDriver.canonicalKey` returns null for a mixed-case 24-hex key; the driver
  never caches under it (`cacheable` returns null), `forget` clears only the lower-case entry for it.
  `Repository.canonicalId` returns `String?`: null means "no shared entry", and RefCodec then calls `findById` on every
  resolve and caches nothing. Monko's override returns null for a mixed-case 24-hex key.
- sec 2: of String-only copies differing in case, the lower-case one wins: `idSort` (descending) orders it first,
  since lower-case letters sort after upper-case ones. Documented and tested ("Of String copies of one key in
  different case, the lower-case one wins").
- sec 3: verified (webq, mongodb.com findAndModify page): "Starting in version 7.1, you do not need to provide the
  shard key or _id field in the query specification." The docs say a save of a 24-hex key on a sharded collection
  needs MongoDB 7.1 or later.
- impl m2: `MonkoAuthRecordsRepo.replaceIfClaimedBy` and `removeIfClaimedBy` use `findOneAndReplace` /
  `findOneAndDelete` with `MonkoDriver.idSort`; test with a seeded pair in `AuthRecordStorageMonkoSpec`.
- impl m3, m4: KDocs of `idSort`, `findIdFormDuplicates`, `canonicalKey`, `MonkoRepository.canonicalId` and
  `Repository.canonicalId` state the rules; docs likewise. impl m5: import order fixed; a mixed-case value in the
  `canonicalKey` unit test.

RED (against `d04a013d`): `:monko:core:test` 7 failures (the duplicate read: the Ref got "old"; the mixed Ref was
served "seeded" after a save; legacy reads cached; `canonicalKey` and `canonicalId` not null for mixed case). The auth
pair test against the previous `MonkoAuthRecordsRepo`: 1 failure. The lower-case-String test was green before (the
order already held); it pins it.

Mutants (cp backup, cmp after each; all KILLED):

| Mutant | Killed by |
|---|---|
| reads cache legacy hex Strings again | 3 tests (legacy forms' read-cache test, the duplicate read) |
| `Cursor.cache()` guard off (`MonkoCursor` gets the plain cache) | the duplicate read, `find then cache()` variant |
| mixed-case key cached (`canonicalKey` returns the key) | 3 (mixed Ref current, `canonicalKey`, `canonicalId`) |
| RefCodec caches a null canonical id under the id | `RefCodecSpec` null case; mixed Ref always current |
| auth `findOneAndReplace` without `idSort` | auth pair test |
| auth `findOneAndDelete` without `idSort` | auth pair test |

Suite after the fixes (`console/wt-gradle.sh --continue`, XML counts, 0 failures and 0 errors each):
`:monko:core:test` 390 (`MonkoHexIdSpec` 65), `:ultra:vault:jvmTest` 363, `:funktor:all:jvmTest` 588 (coherence e2e
157), `:funktor:cluster:jvmTest` 171, `:funktor:auth:jvmTest` 330, `:funktor:logging:jvmTest` 14,
`:funktor-demo:server:test` 57. Docs build: 119 pages, no errors. insertMany (round-1 MINOR 9) still waits for
ULTRA-00373 on master.

## Gate round 3 (2026-12-03): CLEAN, MINORs fixed

Both charters CLEAN (0 CRITICAL, 0 MAJOR). The MINOR batch, in `bb3d7a09` and `034a714e`:

1. Saves without findAndModify for ordinary documents (domain M2): `MonkoDriver.replace` saves a 24-hex key first with
   `replaceOne(eq("_id", ObjectId))`, plain `_id` equality as before ULTRA-00376 (the ObjectId copy wins anyway); only
   on a miss `findOneAndReplace` over the String forms (lower case first by `idSort`), then the upsert. The 7.1 note in
   the docs now covers legacy String documents only. Test: a command listener sees one `update` whose `q` is
   `{_id: ObjectId(...)}` for the save of an ObjectId document.
2. Auth conditional writes judge the winner (both reviewers): `MonkoAuthRecordsRepo.recordIdOf` reads the `_id` of the
   copy findById reads (`idFilter`, `idSort`, projection, limit 1); `replaceIfClaimedBy` and `removeIfClaimedBy` then
   write with plain `_id` equality on it (`replaceOne` / `deleteOne`). A remove that wins also deletes the record's
   other copies, so no copy is left to be read as the record (chosen over "fail cleanly"). Test: O claimed, S
   unclaimed: a claim expecting unclaimed loses, a remove expecting unclaimed loses (nothing removed); a remove
   expecting the claim wins and leaves no copy. `EmailAndPasswordAuth.removeAuthRecord`: `count >= 1L` (a remove by
   id also takes legacy copies); test with a pair.
3. The refinement's cost is pinned: a query after a write outside the cache does not refresh what findById / a Ref
   cached for a legacy String (a later findById does). Docs: a Ref resolved before a query keeps what it read.
4. `canonicalKey`, `storedId`, `idForms`, `DUPLICATE_KEY` are internal; the changelog line says so.
5. Orphans: a Breaking line in the changelog text, and in the docs the review query before upgrading
   (`db.<collection>.find({_id: /^[0-9a-fA-F]{24}$/})`, inspect each, delete the ones whose record was removed).
6. Comments: `MonkoHexIdSpec` ("A mixed-case key is never cached"), the `findStoredByKey` KDoc (unless its key is
   mixed-case), the auth comments.

RED (against `3ad40837`): the command-listener test (a `findAndModify` was sent), the auth claimed/unclaimed pair test
and the `removeAuthRecord` pair test (count 2 reported as not removed): 1 failure in monko:core, 2 in funktor:auth.

Mutants (cp backup, cmp after each):

| Mutant | Result |
|---|---|
| replace without the plain ObjectId step | KILLED: 3 tests (command listener, duplicate pair, duplicate read) |
| the String step's `$in` also holding the ObjectId | SURVIVED, equivalent: it runs only after the ObjectId step missed |
| auth condition over every copy (`$in` of the winner and its String) | KILLED: both auth pair tests |
| auth remove leaves the other copies | KILLED: both auth pair tests |
| `removeAuthRecord` back to `count == 1L` | KILLED: the `removeAuthRecord` pair test |

Suite (`console/wt-gradle.sh --continue`, XML counts, 0 failures and 0 errors each): `:monko:core:test` 392
(`MonkoHexIdSpec` 67), `:ultra:vault:jvmTest` 363, `:funktor:all:jvmTest` 588 (coherence e2e 157),
`:funktor:cluster:jvmTest` 171, `:funktor:auth:jvmTest` 332, `:funktor:logging:jvmTest` 14,
`:funktor-demo:server:test` 57. Docs build: 119 pages, no errors.

## Delta look of round-3 fixes (2026-12-03): CLEAN, 6 MINORs fixed

Fixed in `baec1a4a`:

- D1: `replace` step 2 runs `findOneAndReplace` over every form (`idFilter`, sorted by `idSort`), not the String forms
  only. The round-3 mutant "step 2 also holding the ObjectId" was equivalent only sequentially: an ObjectId copy that
  appears between step 1 and step 2 (an old instance in a rolling deploy writing one, or an insert through the lower
  case while only a mixed-case String exists) must still win. Not testable deterministically; recorded here.
- D2: the String-case pair test also saves (through the upper-case spelling) and runs `modifyById`, with raw
  assertions: the lower-case copy is written, the upper-case one untouched. Mutant "step 2 without sort": KILLED.
- D3: `AuthRealm.selectOrg` single-use check is `count < 1L` (a remove also takes legacy copies, as in
  `EmailAndPasswordAuth.removeAuthRecord`). Test: an org-selection token stored in both forms passes the check (the
  realm reaches `loadById`) and no copy is left. RED before (the count was 2); mutant back to `!= 1L`: KILLED.
- D4 (coordinator's decision): the auth conditional writes go ObjectId-first: for a 24-hex key the `replaceOne` /
  `deleteOne` runs on `eq("_id", ObjectId)` first, with no read; only when it writes nothing, on the `_id` that
  `recordIdOf` reads (an ObjectId copy that fails the condition fails it again there). Public helper chosen:
  `MonkoDriver.objectIdOrNull(key): ObjectId?` (narrow; `storedId` stays internal). The pair cleanup's non-atomic
  window is one sentence in the code comment. Mutant "no fallback after the ObjectId attempt": KILLED (the legacy
  String auth test). The saved read is not observable in a test here (no command listener in the auth kontainer).
- D5: the 7.1 note says "a save of a 24-hex key that is not stored as an ObjectId (a legacy String document, or a key
  that does not exist yet)", in both docs, the changelog text and the code comment.
- D6: the shadowing `val id` is gone (the lambda parameter is `recordId`).

Suite (XML counts, 0 failures and 0 errors each): `:monko:core:test` 392, `:ultra:vault:jvmTest` 363,
`:funktor:all:jvmTest` 588, `:funktor:cluster:jvmTest` 171, `:funktor:auth:jvmTest` 333, `:funktor:logging:jvmTest`
14, `:funktor-demo:server:test` 57. Docs build: 119 pages, no errors.

## ULTRA-00373 merged; insertMany adapted (2026-12-03)

- `2e397ee1`: master merged (ULTRA-00373, merge `488e0255`). One conflict, `MonkoRepository.kt` imports: both kept;
  `kotlinx.coroutines.flow.firstOrNull` restored for master's collection-exists check (this track had dropped it).
- `17d88360`: `MonkoDriver.insertMany` writes each key as `storedId` (a 24-hex key in either case as its ObjectId);
  before anything is sent, one `$in` lookup over the String forms of every 24-hex key of the batch
  (`requireNoLegacyStringIds`, shared with `insertOne`) fails the batch with `MonkoQueryException` code 11000. What
  was written is cached under the lower-case key (the ObjectId's hex; never a mixed-case key). The partial-write
  prefix is unchanged: ids from `writeResult.inserts` cut at the first write error, ObjectIds read back as hex.
- Tests (`MonkoInsertManySpec`, "MonkoDriver.insertMany with keys of 24 hex characters"): keys in either case written
  as ObjectIds and cached in lower case (not under the upper-case spelling); a mixed-case key read back in lower case;
  a legacy upper-case String clash refused with 11000 and no insert command sent; a batch failing at a key stored as
  an ObjectId keeps (and hands on, and caches) the hex document before it. RED: 4 failures against the merged code.
- Mutants (cp backup, cmp after each; all KILLED): keys written as given (3 tests); the legacy lookup removed from
  insertMany (1); the lookup checking only the key as given, not its case forms (4, insertOne and insertMany).
- Checked the merged `MonkoIndexBuilder` and `MonkoRepository.ensureRepository` code: no raw `_id` filters (only the
  `_id_` index name).
- Docs: `insertMany` named among the write paths.

Suite after the merge (`console/wt-gradle.sh --continue`, XML counts, 0 failures and 0 errors each):
`:monko:core:test` 428, `:ultra:vault:jvmTest` 391, `:funktor:all:jvmTest` 590, `:funktor:cluster:jvmTest` 174,
`:funktor:auth:jvmTest` 333, `:funktor:logging:jvmTest` 14, `:funktor-demo:server:test` 57, `:karango:core:test` 1709,
`:funktor:core:jvmTest` 777 (2 skipped, not from this track). Docs build: 119 pages, no errors.

## ULTRA-00136 merged; sessions adapted (2026-12-03)

- `3c9ba3f4`: master merged (ULTRA-00136, merge `e2532d04`). One conflict, `MonkoAuthRecordsRepo.kt`: this track's
  two-form writes kept (`idNotIn`, ObjectId-first conditional writes, `recordIdOf`), `bsonIdOf` removed (none left
  in the repo). The new `updateSession` goes through the same helper, renamed `onWinningCopy` (was
  `whereClaimedBy`): the ObjectId of a 24-hex key first, then the copy findById reads, by plain `_id` equality, with
  `_type == Session` inside the update statement; `updateOne` without upsert; true only when one row matched; the TTL
  date copy still moves with `expiresAt`.
- `2ce6bace`: `SessionStore.Vault.revokeOwned` accepts a remove count of at least one (a remove also takes a row's
  legacy copies), like `removeAuthRecord` and `selectOrg`.
- Checked the other `_id` uses ULTRA-00136 added: `bumpSessionVersions` and `removeAllOfOwner` filter by owner and
  type, not `_id`; `revokeAllForUser` excepts through `removeAllByOwner` (`idNotIn`, every form); the session reads go
  through `findAllByOwner` / `findByTokenHash` / `findById` (two-form); the `(ownerId, _type)` index does not involve
  `_id`; `SessionStore` compares `_id` / `_key` strings of rows it read (stored spelling). The test helper
  `SessionStoreVaultMonkoSpec.checkTtlCopy` reads ObjectIds for hex keys, as sessions are generated.
- Tests (`AuthRecordStorageMonkoSpec`): `updateSession` on a legacy String session (moved, TTL date moved), on a pair
  (only the ObjectId copy moves), on another record type under the id (untouched, false), on a missing id (false,
  nothing written); `revokeOwned` of a pair (true, no copy left). RED: the merged code did not compile against this
  track (`bsonIdOf` gone), so RED is shown by mutants.
- Mutants (cp backup, cmp after each; all KILLED): update over every copy (`idFilter` in `updateOne`); `_type`
  condition removed; TTL date not moved (also `SessionStoreVaultMonkoSpec`); no fallback after the ObjectId attempt;
  `revokeOwned` back to `== 1L`.

Suite after the merge (`console/wt-gradle.sh --continue`, XML counts, 0 failures and 0 errors each):
`:monko:core:test` 428, `:ultra:vault:jvmTest` 391, `:funktor:all:jvmTest` 640, `:funktor:cluster:jvmTest` 174,
`:funktor:auth:jvmTest` 405, `:funktor:logging:jvmTest` 14, `:funktor-demo:server:test` 57, `:karango:core:test` 1709,
`:funktor:core:jvmTest` 777 (2 skipped, not from this track), `:funktor:saas:jvmTest` 60, `:ultra:codegen:test` 331.
Docs build: 119 pages, no errors.

## Final delta review (2026-12-03): CLEAN, 2 MINORs fixed

- E1: changelog text: "a batch insert" in the first Breaking line, `objectIdOrNull` in the public helper list.
- E2: the legacy String lookup of `insertMany` ran as one `$in` over 2 to 3 Strings per 24-hex key, which a batch of
  about 200 000 hex keys would push past MongoDB's 16 MB command limit. It now runs per `LEGACY_CHECK_CHUNK_KEYS`
  (10 000) keys and stops at the first hit; `insertOne` keeps its single lookup. Test (`MonkoInsertManySpec`): with
  `legacyCheckChunkKeys = 2`, a legacy clash in the second chunk is found (11000), two lookups ran, no insert was
  sent. Mutant "first chunk only": KILLED.

`:monko:core:test` 429, `:funktor:all:jvmTest` 640 (XML counts, 0 failures and 0 errors). The first run hit a Kotlin
incremental-compilation error in `:funktor:auth:compileKotlinJvm` (classpath snapshot); the rerun compiled clean.

## Changelog text

```
### Fixes
- Monko: a key of 24 hex characters names one document. findById, save, remove, modifyById and Refs match its _id
  as the ObjectId or as a legacy String (as given, lower or upper case); saving a Stored that a query returned no
  longer writes a second document. Where several copies exist, lookups and saves reach the ObjectId one, else the
  lower-case String; queries never cache a legacy String copy. (ULTRA-00376)
- Monko: MonkoRepository.findIdFormDuplicates() lists keys stored in more than one form, for a clean-up by hand; the
  Monko docs show the same query for mongosh. (ULTRA-00376)
- Vault: a Ref spelled differently from the id its repository caches under (Monko: an upper-case hex key) sees a
  write of the same request, and keeps its own spelling. RefCodec keys the entity cache by Repository.canonicalId; an
  id without a shared entry (Monko: a mixed-case hex key) is looked up on every resolve. (ULTRA-00376)
- funktor cluster: the Monko worker history kept none of the newest successful runs in
  removeAllButLastSuccessful (it compared ObjectId _ids with hex Strings); it keeps them now. (ULTRA-00376)

### Breaking
- Monko: a given key of 24 hex characters (either case) is stored as its ObjectId, by insert, by a batch insert and by
  a save that finds no document; it reads back as the lower-case hex. Documents written before keep their String _id
  and read back exactly as stored. Raw queries by the String form ({_id: "5f2b..."}) find only those older documents;
  use ObjectId("5f2b...") or MonkoDriver.idFilter(key).
- Monko: upgrade all instances together. During a rolling deploy an old instance still writes String hex ids next to
  the new ObjectIds (for example two holders of one hex-keyed lock); findIdFormDuplicates() finds what that left.
- Monko: inserting a 24-hex key that exists as an ObjectId or as a legacy String fails as a duplicate
  (MonkoQueryException, code 11000).
- Monko: remove by key removes the document in every _id form, so the count can be 2 for a duplicate.
- Vault: Repository.canonicalId(id): String? is new (identity by default; null: no shared cache entry); a
  repository whose ids have several spellings overrides it.
- Monko: MonkoDriver.toBsonId (internal) is replaced by the public idFilter, idSort, idNotIn, keyOf and
  objectIdOrNull (storedId, idForms and canonicalKey are internal).
- Monko: on a sharded collection, a save of a 24-hex key that is not stored as an ObjectId (a legacy String document,
  or a key that does not exist yet) needs MongoDB 7.1 or later (findOneAndReplace with _id $in); a save of an ObjectId
  document is a plain _id equality, as before.
- Monko: a remove by key used to delete only the ObjectId form, so String copies of removed documents may exist and
  are found again by their key after the upgrade. Before upgrading, review them:
  db.<collection>.find({_id: /^[0-9a-fA-F]{24}$/}), and delete the ones whose record was removed.
```

## History

- 2026-11-30: created.
- 2026-12-02: note from ULTRA-00372 (cache key follows the id form) added to "Decide before implementing".
- 2026-11-30: filed at the maintainer's request (from the ULTRA-00111 review).
- 2026-12-02: decided by the maintainer (two-form match + duplicate check).
- 2026-12-02: DESIGNED.
- 2026-12-02: IN PROGRESS.
- 2026-12-02: implemented on wt/hex-ids (two-form match, lower-case 24-hex keys, duplicate report, lock workaround
  removed, worker history fix); RED, mutants and counts recorded; two open questions above. Review gate next.
- 2026-12-02: second maintainer decision (24-hex keys written as ObjectIds, insert duplicate check,
  Repository.canonicalId) recorded and implemented; master merged; RED, mutants and counts recorded. Review gate next.
- 2026-12-02: gate round 1 fixed (MAJOR: the ObjectId copy wins; maintainer: keep stored spelling; MINORs 1-8);
  insertMany (MINOR 9) waits for ULTRA-00373 on master.
- 2026-12-03: gate round 2 fixed (MAJOR: reads never cache a legacy hex String; maintainer: "Fix and round 3",
  "No cache for mixed case"; MINORs). insertMany still waits for ULTRA-00373 on master.
- 2026-12-03: the maintainer accepted the findById refinement ("Accept refinement (Recommended)").
- 2026-12-03: gate round 3 CLEAN; its MINOR batch fixed (plain _id saves, auth judges the winner, orphans,
  refinement pinned). insertMany still waits for ULTRA-00373 on master.
- 2026-12-03: delta look CLEAN; its 6 MINORs fixed. insertMany waits for ULTRA-00373, updateSession for
  ULTRA-00136.
- 2026-12-03: master merged (ULTRA-00373); insertMany adapted. updateSession waits for ULTRA-00136.
- 2026-12-03: master merged (ULTRA-00136); updateSession and revokeOwned adapted to the two-form rules.
- 2026-12-03: final delta review CLEAN; E1 (changelog text) and E2 (chunked legacy lookup in insertMany) fixed.
- 2026-12-03: E2 diff checked by the coordinator; full suite on the branch green (20 947 tests, 0 failures,
  0 errors, 4 skipped, fresh XML); merged into master (f48e254b). CHANGELOG written. Docs changed in the same
  branch (Monko entity model page and mirror): no DOCS follow-up. DONE.
- 2026-12-03: DONE.
