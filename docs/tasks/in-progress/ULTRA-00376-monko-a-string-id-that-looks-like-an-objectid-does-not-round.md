# ULTRA-00376: Monko: a String _id that looks like an ObjectId does not round-trip

> **Status (2026-12-02): IN PROGRESS.**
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

## The work

- The chosen round-trip for findById, save, remove(entity), deleteOne, the ULTRA-00111 legacy path
  (`replaceExisting`), and every direct driver use that filters by `_id`.
- Remove the lock repo's workaround once the default works.

## Acceptance

- [x] Tests both ways on a real Mongo: a String `_id` of 24 hex chars and an ObjectId `_id`: query, findById, save
      (no second document), remove. RED first.
- [x] Mutation-checked (persistence).

## Implementation notes (2026-12-02, wt/hex-ids)

- `monko/core/src/main/kotlin/MonkoDriver.kt:86-107`: `toBsonId` is gone. In its place, public in the companion:
  `canonicalKey` (a 24-hex key in lower case, any other key as it is), `idForms` (a 24-hex key: the String as given,
  in lower and upper case, and the ObjectId; any other key: the String), `idFilter` (`$in` over the forms, plain `eq`
  for a single form, so non-hex queries read as before) and `idNotIn` (`$nin` over every form of several keys).
- `MonkoDriver.kt:425` `insertOne`: a caller-given key is written as `canonicalKey(key)`, a String.
- `MonkoDriver.kt:485` `replace` (behind `replaceOne` and `replaceExisting`): replaces through `idFilter` WITHOUT an
  `_id` in the replacement, so the matched document keeps its own `_id` form; with upsert, a key found in no form is
  then upserted under `eq("_id", canonicalKey(key))`, a String. Two steps because Mongo cannot upsert through a
  multi-value `$in` (it would generate an ObjectId), and a replacement whose `_id` differs from the matched one is
  refused. The second step matches one form only, so two racing saves write one document.
- `MonkoDriver.kt:522` `deleteOne`: `deleteMany(idFilter(key))`, so a key stored in both forms is removed in both (the
  count says 2). `MonkoRepository.remove(entity)` (`MonkoRepository.kt:269`) already used `deleteMany`, now with
  `idFilter`.
- `MonkoDriver.kt:585` `findIdFormDuplicates(collection)` and `MonkoRepository.findIdFormDuplicates()`
  (`MonkoRepository.kt:323`): aggregation over `_id`s that are ObjectIds or 24-hex Strings, grouped by
  `$toLower($toString(_id))`, count > 1; returns the lower-case keys, sorted. Same query documented for `mongosh`.
- `MonkoDriver.kt:611-637` entity cache: `remember`, `rememberRead` and `forget` key by
  `"<collection>/<canonicalKey(_key)>"` (`cacheable` builds the cached `Stored` with that `_id` and `_key`).
- `MonkoRepository.kt:205` `findById`: `idFilter`.
- `funktor/cluster/.../locks/monko/MonkoGlobalLocksRepo.kt`: the `findById` override (workaround) removed; `byKey`
  (`:84`) is `MonkoDriver.idFilter`.
- `funktor/auth/.../db/monko/MonkoAuthRecordsRepo.kt`: `bsonIdOf` removed. `removeAllByOwner(exceptId)` uses
  `idNotIn` (`:157`), `replaceIfClaimedBy` writes without `_id` (`:212`) and `claimedBy` filters by `idFilter`
  (`:244`). Merge note for wt/sessions: its new `updateSession` uses `Filters.eq("_id", bsonIdOf(key))`; after the
  merge that must become `MonkoDriver.idFilter(key)` (the compiler flags it, `bsonIdOf` no longer exists).
- Found on the way, same defect class: `funktor/cluster/.../workers/monko/MonkoWorkerHistoryRepo.kt:79`
  `removeAllButLastSuccessful` excluded the runs to keep with `nin("_id", <hex strings>)`, but runs are inserted
  without a key, so their `_id`s are ObjectIds: nothing was excluded and the kept runs were deleted as well. Now
  `idNotIn(keepIds)`. No test existed; `WorkerHistoryRepoSpec` (both backends) added.
- Other `_id` users checked and left: `MonkoRandomCacheRepository` and `MonkoBackgroundJobsQueueRepo` only read
  `_id` into a key; the remaining Monko repos go through `MonkoRepository`.

## Choices made while implementing

- **A save that finds nothing writes a String.** In `save` the key always comes from the caller's `Stored`; Monko
  only generates a key in `insert` without one. So "the form a new document would get" is the form
  `insert(key, value)` gives a key: a String. The one case where the key was once generated is re-saving a
  `Stored` whose document was deleted meanwhile: it comes back as a String `_id` (before: an ObjectId). Every lookup
  matches both forms, so only raw queries and the `_id` sort order can tell.
- **Upper-case hex is the same id as lower case, by normalising writes and matching both cases.** New writes
  (`insert`, the save fallback) store a 24-hex key in lower case, so `insert(New(_key = "5F2B..."))` returns
  `_key "5f2b..."` (a visible change, see Changelog). Lookups match the key as given, lower and upper case and the
  ObjectId, so legacy upper-case String documents are still found, by either case. A mixed-case legacy String
  `_id` is found only by its own spelling or the ObjectId, as before. Reads return the `_key` the document has (a
  legacy upper-case one stays upper case), so saving it always matches that document.
- **Remove by key removes every form** (`deleteMany`), so a duplicate does not reappear after a remove.

## Open questions (for the coordinator / maintainer)

1. **`insert` does not look for the ObjectId form.** `insert(New(_key = <hex of an existing generated id>))` writes
   a String `_id` beside the ObjectId one: a new duplicate, which the decision does not cover (it covers lookups,
   saves and removes). Documented as is. Option: before inserting a 24-hex key, check the ObjectId form and fail as
   a duplicate key (one indexed lookup per such insert; racy only against an ObjectId inserted by hand). The e2e
   matrix skips `FAILED_INSERT` over an ObjectId for this reason (`EcHexForm.runs`).
2. **RefCodec keys the cache by the Ref id verbatim** (`ultra/vault/.../slumber/RefCodec.kt:66`). The Monko driver
   keys by the lower-case id, so a Ref spelled in upper case resolves but does not see a later write of the same
   request. Closing it needs a per-repository canonical id in `ultra/vault` (Karango keys are case-sensitive), which
   is outside this track. Documented on the Monko page.

## Test evidence (2026-12-02)

Tests (real Mongo, worktree databases via `console/wt-gradle.sh`):

- `monko/core/.../MonkoHexIdSpec.kt` (34): per form (String `_id` of 24 hex, generated ObjectId, legacy upper-case
  String): findById by key and id in both cases, query then save in place (same `_id`, one document), save of a
  hand-built Stored in both cases, modifyById, remove(entity), remove by key / id / upper-case key, read cached under
  the lower-case id, save and remove through the upper-case key seen by the entity cache. Plus: save of a missing hex
  key writes one String `_id` (twice saved, still one), missing upper-case key written lower case, insert of an
  upper-case key stores and returns lower case, a generated ObjectId stays an ObjectId through save, a non-hex key is
  case-sensitive and untouched, `findIdFormDuplicates`, remove of a key stored in both forms removes both.
- `monko/core/.../MonkoDriverIdFormsSpec.kt` (8): `idForms`, `canonicalKey`, `idFilter`, `idNotIn` (replaces the
  `toBsonId` specs: `MonkoDriverToBsonIdSpec.kt` deleted, the `toBsonId` block of `MonkoDriverSpec.kt` removed).
- `funktor/all/.../EntityCacheCoherenceE2eSpec.kt`: new Monko matrix `EcHexForm` x `EcOp` (66 cases, e2e through
  the app, Ref resolve before and after each write): String, ObjectId, and both with upper-case writes and lower-case
  Refs; each case also asserts `findIdFormDuplicates()` does not list the key. `writeOutside` and `CACHE_AFTER_REMOVE`
  now use `idFilter`; Refs use the lower-cased key (computed in the test, not with `canonicalKey`), writes the key as
  given; `FAILED_SAVE` builds its `_id` from the key it saves.
- `funktor/auth/.../AuthRecordStorageBaseSpec.kt`: records under a caller-given 24-hex key are reached by
  `removeAllByOwner(exceptId)`, `replaceIfClaimedBy` (in place) and `removeIfClaimedBy` (both backends).
- `funktor/cluster/.../workers/WorkerHistoryRepoSpec.kt` (2): `removeAllButLastSuccessful` on both backends.

RED before the fix:

- `MonkoHexIdSpec` against the unchanged master code: 29 tests, 21 failures. The String forms miss in findById, save
  writes a second document, remove counts 0; the ObjectId form fails only the upper-case cache cases (cached under
  the upper-case id); save of a missing hex key wrote an ObjectId; insert kept the upper case. The ObjectId-form
  basics passed, as expected (they worked before).
- Auth test against the old `MonkoAuthRecordsRepo` (restored from HEAD for the run, then from a cp backup, cmp
  clean): Monko 1 failure (`removeAllByOwner` removed the excepted record), Karango green.
- Worker history test with the old `nin("_id", keepIds)` line: Monko 1 failure (deleted 4, expected 2), Karango green.

Mutants (cp backup in the scratchpad, restored and cmp-checked after each; all KILLED):

| Mutant (`MonkoDriver.kt`) | Suite | Failures |
|---|---|---|
| one form: ObjectId only (old behaviour) | monko:core | 23 |
| one form: ObjectId only | funktor:all EntityCacheCoherence | 32 (all String forms, plus 2) |
| one form: ObjectId only | funktor:cluster | 2 (both ObjectId-looking lock specs: the removed workaround is covered) |
| one form: Strings only, no ObjectId | monko:core | 16 |
| no case variants (key + ObjectId only) | monko:core | 13 |
| upper case not normalised (`canonicalKey` = identity) | monko:core | 10 |
| upper case not normalised | funktor:all EntityCacheCoherence | 23 (all upper-case-writes cases) |
| save fallback inserts an ObjectId | monko:core | 2 |
| remove by key deletes one form only (`deleteOne`) | monko:core | 1 |
| duplicate report case-sensitive (no `$toLower`) | monko:core | 1 |
| read cached under the verbatim id | monko:core | 1 |

The first run of the not-normalised mutant on the e2e killed only 7: the test computed the Ref key with
`canonicalKey`, the function under test, so the oracle followed the mutant. Fixed (lower-cased in the test), rerun: 23.

Final run (`console/wt-gradle.sh --continue`, counts from the test-results XML, all files from this run):

| Task | Tests | Failures | Errors |
|---|---|---|---|
| `:monko:core:test` | 357 | 0 | 0 |
| `:funktor:all:jvmTest` | 536 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 170 | 0 | 0 |
| `:funktor:auth:jvmTest` | 328 | 0 | 0 |
| `:funktor:logging:jvmTest` | 14 | 0 | 0 |
| `:funktor-demo:server:test` | 57 | 0 | 0 |

Docs: Monko "Entity Model" page and the LLM mirror (`docs-site/src/data/llms/monko.md`) gain "Keys of 24 hex
characters" (both forms, letter case, the cache note, the insert gap, `findIdFormDuplicates` and the `mongosh`
query). `pnpm install --frozen-lockfile` and `pnpm astro build`: 119 pages, no errors.

## Changelog text

```
### Fixes
- Monko: a key of 24 hex characters now names one document whether its _id is stored as the String or as the
  ObjectId. findById, save, remove, modifyById and Refs match both forms (and either letter case); saving a Stored
  that a query returned no longer writes a second document. (ULTRA-00376)
- Monko: MonkoRepository.findIdFormDuplicates() (and MonkoDriver.findIdFormDuplicates) lists keys stored in more
  than one form, for a clean-up by hand; the Monko docs show the same query for mongosh. (ULTRA-00376)
- funktor cluster: the Monko worker history kept none of the newest successful runs in
  removeAllButLastSuccessful (it compared ObjectId _ids with hex Strings); it keeps them now. (ULTRA-00376)

### Breaking
- Monko: insert with a key of 24 hex characters stores and returns it in lower case ("5F2B..." becomes "5f2b...").
- Monko: a save whose document is missing writes a String _id (before: an ObjectId for a 24-hex key).
- Monko: remove by key removes the document in every _id form, so the count can be 2 for a duplicate.
- Monko: MonkoDriver.toBsonId (internal) is replaced by the public MonkoDriver.idForms, idFilter, idNotIn and
  canonicalKey.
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
