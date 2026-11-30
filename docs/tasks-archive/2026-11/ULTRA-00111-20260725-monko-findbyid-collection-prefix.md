# ULTRA-00111: Monko `findById` silently coerces a foreign-collection `_id` — Karango does not

> **Status (2026-11-30): DONE.** Strict gate: round 1 not clean (1 MAJOR, decided by the maintainer), round 2 CLEAN on both charters; merged into master (dbdd2dcb); full suite on the merged branch 20 439 tests, 0 failures.
> **not exploitable today** (see the guards below).
>
> **Part of:** ULTRA-00254 (Persistence epic)

## The asymmetry

`ultra/vault/src/jvmMain/kotlin/helpers.kt` —
```kotlin
val String.ensureKey get() = if (contains('/')) split('/')[1] else this
```

- **Monko** (`monko/core/src/main/kotlin/MonkoRepository.kt`, `findById`) applies `ensureKey`, so it
  STRIPS any collection prefix. `b2b2cUsers.findById("b2b_users/K")` happily resolves the
  `b2b2c_users` document with key `K` — a DIFFERENT entity than the caller asked for.
- **Karango** (`karango/core/src/main/kotlin/vault/EntityRepository.kt`) issues
  `DOCUMENT(collection, id)`; ArangoDB's two-argument form validates the collection prefix, so the
  same call returns nothing.

So the two supported backends disagree on what a cross-collection `_id` means. Any code that passes
a realm-qualified `_id` to the "wrong" repository is silently wrong on Mongo and correctly empty on
Arango.

## Why it matters (and why it is not urgent)

The exposed shape is: **realm comes from the URL, user id comes from the caller's token.**
`AuthUserAdapter.loadById` is a bare `repo.findById(id)` in all four demo realms, and both
`AuthRealm.refreshToken` and `EmailAndPasswordAuth.setPassword` are reachable that way.

Three independent guards currently hold, which is why this is an idea and not a bug report:
1. `refreshToken` re-validates `expectedUserType` against the freshly minted token.
2. `setPassword` re-derives `ownerId` from the LOADED `user._id`, and still requires the victim's
   current password.
3. `B2bMembersApi.b2bUserOf` has an explicit round-trip guard: `findById(x)?.takeIf { it._id == x }`.

Note that only #3 is explicit about the hazard. The others hold for unrelated reasons, which is a
fragile way to be safe.

## Options

1. **Align Monko with Karango (preferred):** `findById` rejects (returns null for) an id whose
   collection prefix is present and ≠ this repo's `name`. Framework-wide behaviour change — needs its
   own gated feature + a `MatrixTest2d` differential test asserting both backends agree.
2. **Type the boundary:** give `AuthUserAdapter.loadById` a `UserId` parameter and have adapters do
   `findById(id.value)?.takeIf { it._id == id.value }`, making the round-trip guard the default
   everywhere instead of a one-off in the demo.
3. Do nothing; keep it as a red-team probe (ULTRA-00112 (redteam value class userid)
   §3 and §4 cover it).

Option 1 and 2 are complementary — 1 fixes the framework, 2 makes the call sites self-documenting.

## Also worth folding in

`ensureKey` uses `split('/')[1]`, i.e. the segment after the FIRST slash — a key that itself contains
a slash is silently truncated. Decide whether that is a documented constraint or a latent bug.

## Decided (maintainer, 2026-11-30)

**"Align Monko + strict keys (Recommended)":** Monko's id lookups (`findById` and every lookup that uses `ensureKey`)
return null for an id whose collection prefix is present and is not this repository's name, as Karango does; an id
with more than one slash is refused on both backends (null on lookup, an error on write); a `MatrixTest2d`
differential test shows both backends agree. The auth adapters need no change.

**Corrected premise:** Karango did NOT validate the prefix. Its `DOCUMENT(repo, id)`
(`karango/core/src/main/kotlin/aql/functions_document.kt`) built `"${repo.name}/${id.ensureKey}"` and has done so since
Karango was added; it never used ArangoDB's two-argument form. The RED run showed `findById("others/k")` returning
things/k, and `remove("others/k")` deleting things/k, on BOTH backends. (`ensureKey` was also already
`substringAfter('/')` since c4379183: "a/b/c" gave "b/c", not "b".)

**Confirmed after the correction (maintainer, 2026-11-30): "Both backends, writes + DSL too (Recommended)".** The
lookup and remove change on BOTH backends stands, and additionally a foreign collection prefix is refused on writes and
in the DSL.

**Gate round 1 MAJOR (legacy Monko slash keys), maintainer decision (2026-11-30): "Consistent Stored accepted
(Recommended)":**
- save and remove(entity) (both backends, incl. the auth records' replaceIfClaimedBy if it takes a Stored) accept a
  Stored whose `_id` is exactly "<this repo name>/" + `_key` and address it by `_key` verbatim, even when the key
  contains a slash (legacy Monko data). A Stored whose halves do not match (`_id = "things/a"`, `_key = "b"`, or a
  foreign prefix) is refused (IllegalArgumentException, no id in the message); this also closes the security
  reviewer's MINOR 3 (save wrote `_key`, remove targeted `_id`). Lookups by id string and writes from strings
  (insert(key, ...), remove(idOrKey)) keep the strict rules. A New with a `_key` from a caller keeps the strict rules
  (no new slash keys are written).
- CHANGELOG text and docs (Monko entity-model page + mirror, the "A key never contains a slash" sentence becomes true
  for new data and names the legacy case): existing Monko documents with a slash in `_id` can be read by query and
  saved / removed through the Stored the repository returned, but not found by id; detection
  `db.<coll>.find({_id: /\//})`; re-keying advised.
- Test: seed a raw Mongo document with a slash `_id` (driver insert), then: query loads it, findById(its _id) null,
  save(stored) works and updates it, remove(stored) removes it; a mismatched Stored refused on both backends.

Readings of mine where the decision is silent (ACCEPTED by gate round 2, 2026-11-30):
- A Stored with a BARE `_id` (`_id = "k"`, `_key = "k"`) is not `"<repo>/<_key>"`, so save and remove(entity) refuse
  it, and so do the DSL `INSERT` / `UPSERT ... INTO` (they check the entity with the same rule). No caller in the repo
  builds one for a write (full suite green).
- "No new slash keys are written" also covers save: Monko's save is an upsert, so a consistent Stored with a slash key
  of a document that does not exist would have created one. Monko therefore updates a slash-key document in place
  (`replaceExisting`, upsert off) and throws IllegalArgumentException when there is none. Karango refuses a slash key
  on save outright (ArangoDB forbids one, so no legacy document has it); before, ArangoDB answered with a
  KarangoQueryException.
- An empty `_key` (`_id = "things/"`) matches the decision's rule, so remove(entity) gives count 0 as before (pinned by
  `E2E-Crud-RemoveErrors-Spec`); only save refuses it, on both backends (Monko would upsert the document `_id ""`).

## Implementation notes

Contract, on Karango and Monko alike:
- A bare key, or `<repo name>/<key>`, names a document of a repository.
- Lookups (`findById`, Karango `findByIds`, the `Stored<T>` route param through `findById`): an id of another
  collection, or with more than one slash, finds nothing.
- Removes by id string (`remove(idOrKey)`, the auth `removeIfClaimedBy`): an id of another collection removes nothing
  (count 0); one with more than one slash throws.
- Writes from strings (`insert`, `insert(key, value)`, `batchInsert`, `batchInsertPairs`): a key with a slash, or an id
  with more than one slash or of another collection, throws.
- A `Stored` handed to `save`, `remove(entity)` or the auth `replaceIfClaimedBy` must be one of the repository: `_id`
  exactly `"<repo>/<_key>"`, else IllegalArgumentException. The `_key` is used verbatim (legacy Monko slash keys).
  Save also refuses an empty `_key`; Monko updates a slash key in place only; Karango refuses a slash key on save and
  answers count 0 on `remove(entity)` (ArangoDB cannot hold such a key). (Round-1 text "remove(entity) of a foreign
  id gives count 0" is SUPERSEDED: it is refused.)
- Karango DSL: `DOCUMENT(repo, id)` and `DOCUMENT(type, collection, ids)` refuse an id of another collection or with
  several slashes; `REMOVE(entity) IN repo`, `INSERT(entity) INTO repo` and `UPSERT_*(entity) INTO repo` apply the
  Stored rule plus a non-empty key without a slash (`requireArangoIds`), all when the query is built. A `REMOVE` of an
  empty-key entity is refused, not "count 0": a statement cannot leave its REMOVE out. Monko's query DSL takes no ids
  (checked: `monko/core/src/main/kotlin/lang` has no `_id` / `_key` handling).
- The exception is `IllegalArgumentException` (via `require`, as `VaultConfig.maxHookDepth` does), not `VaultException`,
  which extends `Throwable` and slips past `catch (e: Exception)`. No message carries any part of the id (ULTRA-00300).

Where (path:line):
- `ultra/vault/src/jvmMain/kotlin/helpers.kt`: `:11` `ensureKey` throws for more than one slash; `:24` `keyIn` (lookups);
  `:40` `keyInForRemove` (removes); `:52` `requireKeyIn` (writes, DSL); `:64` `Storable.requireValidIds(collection)`.
- `ultra/vault/src/jvmMain/kotlin/Repository.kt:259` `insert(key, new)` via `requireKeyIn(name)` for every backend
  (Karango's own override, which only dropped the prefix, is removed; Monko stored `"coll/k"` as a key). KDoc of
  `findById`, `insert`, `save`, `remove(idOrKey)`.
- `ultra/vault/src/jvmMain/kotlin/repository_extensions.kt:47` `batchInsertPairs` via `requireKeyIn` when the batch
  repository is a `Repository` (all are).
- `monko/core/src/main/kotlin/MonkoRepository.kt`: `:171` `findById` via `keyIn`; `:181` / `:198` insert and save
  `requireValidIds(name)`; `:217` `remove(entity)` by `_id`, as Karango (was `_key`, so an entity of another collection
  was removed here); `:259` `insert(key, value)` through `insert(key, new)`.
- `monko/core/src/main/kotlin/MonkoDriver.kt:451` `deleteOne` via `keyInForRemove`.
- `karango/core/src/main/kotlin/vault/EntityRepository.kt`: `:297` / `:316` / `:540` insert, save, batchInsert
  `requireValidIds(name)`; `:375` `remove(idOrKey)` via `keyInForRemove`; `:452` `findById` via `keyIn`; `:474`
  `findByIds` drops what `keyIn` refuses (Monko has no `findByIds`).
- `karango/core/src/main/kotlin/aql/functions_document.kt:33` / `:66` `DOCUMENT` via `requireKeyIn`;
  `aql/remove.kt:23` `REMOVE(entity)` checks the entity's `_id` against the repository it is removed `IN` (the
  pre-stage now builds its expression per repository); `aql/insert.kt:50` and `aql/upsert.kt:53` `INTO` call
  `requireValidIds(repo.name)`.
- `funktor/auth/src/jvmMain/kotlin/db/monko/MonkoAuthRecordsRepo.kt`: `:159` `removeAllByOwner(exceptId)` excepts only
  an id of this collection (was `substringAfterLast("/")`, so `others/k` kept this k; Karango compares the full `_id`,
  so both now except nothing for a foreign id); `:209` `replaceIfClaimedBy` `requireValidIds(name)`; `:229`
  `removeIfClaimedBy` via `keyInForRemove` (was `substringAfterLast("/")`).
- `funktor/auth/src/jvmMain/kotlin/db/karango/KarangoAuthRecordsRepo.kt`: `:213` `replaceIfClaimedBy`
  `requireValidIds(name)`; `:224` `removeIfClaimedBy` via `keyInForRemove` (was `substringAfterLast("/")`).
- `funktor/cluster/src/jvmMain/kotlin/locks/monko/MonkoGlobalLocksRepo.kt:51` its own `findById` via `keyIn`. The lock
  repos' other writes (`heartbeat`, `removeIfHeld`, `removeIfUnchanged`) take bare lock keys from the provider (cleaned
  to `[a-zA-Z0-9-]`) and match `_key` / `_id` exactly; their inserts go through `insert(key, new)`.
- `funktor-demo/server/src/main/kotlin/b2b/B2bMembersApi.kt` `b2bUserOf`: KDoc made true; the round-trip guard stays (a
  BARE key `x` still resolves as `b2b_users/x`).
- `RefCodec`: KDoc only. A ref picks the repository by its own prefix, so a foreign prefix there is a reference to
  that collection; an id with several slashes is "not found". The entity cache is keyed by the full id, unchanged.
- Legitimate keys: Arango forbids `/` in `_key`; Monko generates ObjectId hex; lock keys are cleaned; depot key records
  use SHA-256 hex; no fixture or test uses a key with a slash.
- Gate round 1 (Stored rule and MINORs):
  - `ultra/vault/src/jvmMain/kotlin/helpers.kt:70` `requireValidIds`: a `Stored` must have `_id` exactly
    `"<collection>/<_key>"` (the `_key` verbatim, slash allowed); a `New` keeps the strict rule. Both saves also
    refuse an empty `_key`. `:52`
    `requireKeyIn` also refuses `"collection/"` (no auto key from an id without a key). `:86` internal
    `keyPartOrNull`, never throwing.
  - `ultra/vault/src/jvmMain/kotlin/Repository.kt:338` default `remove(entity)` checks the Stored rule.
  - `monko/core/src/main/kotlin/MonkoRepository.kt:209` save of a slash key goes through
    `MonkoDriver.replaceExisting` (`MonkoDriver.kt:433`, upsert off) and throws when nothing matched; `:229`
    `remove(entity)` deletes by the `_key` verbatim after the Stored rule.
  - `karango/core/src/main/kotlin/vault/EntityRepository.kt:318` save refuses a slash key; `:340` `remove(entity)`
    checks the Stored rule.
  - Auth `replaceIfClaimedBy` gets the Stored rule through `requireValidIds` (Monko addresses `_key` verbatim, upsert
    off, so a legacy record works there too).
  - MINOR 1: `funktor/auth/src/jvmMain/kotlin/AuthUserAdapter.kt` `loadById` KDoc made true.
  - MINOR 2: `slumber/StoredAwaker.kt:31` returns null for an `_id` with several slashes and no `_key` (as for a
    missing `_id`; a given `_key` is kept verbatim); `domain.kt:282` `Ref._key` is `""` for such an id, never throws.
  - MINOR 3: `repository_extensions.kt:48` `batchInsertPairs` on a non-`Repository` refuses anything with a slash
    (no more `ensureKey` fallback).
  - MINOR 5: `KarangoAuthRecordsRepo.kt:155` `removeAllByOwner(exceptId)` compares `_key` with `exceptId.keyIn(name)`
    (no filter when null), so a bare key works as on Monko.
  - MINOR 6: `insert(key = "things/")` throws (via `requireKeyIn`).
- Karango `insert` / `save` check in the repository AND in the DSL `INTO` they build: the repository check runs before
  the before-save hooks. Hence the designed survivor M12 below.

## Test evidence

- `funktor/all/src/jvmTest/kotlin/ForeignIdLookupE2eSpec.kt` (AppSpec, `matrixTest2d`, both backends, 99 tests):
  - backend x id shape (own prefix, bare key, foreign prefix, foreign prefix with a key that exists here, several
    slashes) for `findById`, `findByIds` (Karango), the `Stored<T>` route param over HTTP (200 / 404, id
    URL-encoded), `remove(idOrKey)`, `remove(entity)`, Ref resolution through the driver codec;
  - backend x write: slash key and several-slash id (insert, insert(key), save, batchInsert), foreign id (insert(key),
    insert(New), save, batchInsert, batchInsertPairs), and own id accepted (insert(key), save); asserting
    `IllegalArgumentException`, nothing written here and nothing in the other repository;
  - Karango DSL x id shape: `DOCUMENT` one and many, `REMOVE(entity) IN`, `INSERT(entity) INTO`,
    `UPSERT_REPLACE(entity) INTO`: refused at build time, nothing touched; accepted for own id and bare key.
- `funktor/auth/src/jvmTest/kotlin/AuthRecordStorageBaseSpec.kt` (Karango and Monko): `removeIfUnclaimed` of a foreign
  id removes nothing, of a several-slash id throws; `replaceIfUnclaimed` of a foreign entity throws; `removeAllByOwner`
  with a foreign `exceptId` excepts nothing.
- `ultra/vault/src/jvmTest/kotlin/HelpersSpec.kt`: `ensureKey`, `keyIn`, `keyInForRemove`, `requireKeyIn`,
  `requireValidIds`; messages carry no part of the id.
- `funktor/cluster/src/jvmTest/kotlin/locks/VaultGlobalLocksProviderSpecBase.kt`: the lock repos' `findById` (Karango,
  Monko, the in-memory double, which now honours the contract).
- `karango/core/src/test/kotlin/e2e/crud/E2E-Crud-RemoveErrors-Spec.kt` "(1203) remove(entity)": removed a persons
  entity through a repository of another name, which round 1 answered with count 0 (SUPERSEDED: such an entity is now
  refused); it now removes an entity of that repository.

Round 1 (lookups, removes, strict keys):

RED before the fix (unchanged code, new e2e spec): 64 tests, 22 failures, all for the right reason: foreign prefix
with a local key found / removed on BOTH backends (findById, findByIds, route param 200, remove count 1); Monko
`remove(entity)` of a foreign entity removed the local one; several slashes not refused on remove (both); writes:
Karango threw `KarangoQueryException` (not `IllegalArgumentException`), Monko wrote the slash key silently; Monko
`insert(key = "things/k")` stored the key `things/k`.

Mutants (each from a cp backup, restored, `cmp` clean):

| Mutant | Result |
|---|---|
| M1 Monko `findById` prefix check removed (`substringAfter('/')`) | RED: Monko foreign-prefix-local-key findById, route param |
| M2 several slashes accepted (`hasAtMostOneSlash() = true`) | RED: 6 HelpersSpec cases; remove(idOrKey), remove(entity) on both backends |
| M3 Monko `findById` compares with the entity type, not the repo name | RED: Monko own prefix findById, route param, refs |
| M4 Karango `findById` prefix check removed | RED: Karango foreign-prefix-local-key findById, route param |
| M5 Monko `remove(entity)` back to `_key` | RED: Monko remove(entity) foreign prefix, foreign local key, several slashes (expectations SUPERSEDED in gate round 1: refused, not count 0) |
| M6 Karango `findByIds` without `keyIn` | RED: Karango findByIds foreign local key, several slashes |
| M7 Monko insert without `requireValidIds()` | RED: Monko INSERT_NEW_SLASH_KEY |
| M8 Monko `deleteOne` prefix check removed | RED: Monko remove(idOrKey) / remove(entity), foreign local key and several slashes |
| M9 Karango save without `requireValidIds()` | RED: Karango SAVE_SLASH_KEY |
| M10 `MonkoGlobalLocksRepo.findById` prefix check removed | RED: the new lock-repo case (and it showed the in-memory double ignored the contract) |

Survivors, by design: under M1 and M2 a lookup with several slashes stays null (no key with a slash exists to find);
the write cases still throw under M2 because `requireValidIds` checks the key too.

Round 2 (writes and DSL refuse a foreign prefix), RED before: the new tests against the merged tree's code before the
change (HEAD versions of the changed main files put in place from a cp backup, restored and `cmp` clean): e2e spec 99
tests, 20 failures (every foreign-prefix write on both backends; every DSL builder for the foreign shapes, INSERT and
UPSERT also for several slashes); auth 324 tests, 2 failures (Karango and Monko: `removeIfUnclaimed("other/k")` removed
THIS collection's record, a real cross-collection delete).

| Mutant | Result |
|---|---|
| M11 Monko save without `requireValidIds` | RED: Monko SAVE_SLASH_KEY, SAVE_FOREIGN_ID |
| M12 Karango save without `requireValidIds` | SURVIVES by design: the `UPSERT_REPLACE ... INTO` check refuses the same |
| M12b M12 plus the `UPSERT ... INTO` check removed | RED: Karango SAVE_SLASH_KEY, SAVE_FOREIGN_ID, UPSERT_ENTITY x3 |
| M13 `insert(key, new)` back to `ensureKey` | RED: INSERT_KEY_FOREIGN_PREFIX on both backends |
| M14 Karango batchInsert without `requireValidIds` | RED: BATCH_INSERT_SLASH_KEY, BATCH_INSERT_FOREIGN_ID |
| M15 DSL `DOCUMENT(repo, id)` without the check | RED: DOCUMENT_ONE foreign, foreign local key, several slashes |
| M16 DSL `DOCUMENT(type, collection, ids)` without the check | RED: DOCUMENT_MANY x3 |
| M17 DSL `REMOVE(entity)` ignoring the repository | RED: REMOVE_ENTITY x3 |
| M18 DSL `INSERT ... INTO` without the check | RED: INSERT_ENTITY x3 |
| M19 / M20 auth `removeIfClaimedBy` back to `substringAfterLast` (Monko / Karango) | RED: the auth case on that backend |
| M21 Monko auth `removeAllByOwner` except back to `substringAfterLast` | RED: the auth case, Monko |
| M22 / M23 auth `replaceIfClaimedBy` without the check (Karango / Monko) | RED: the auth case on that backend |

Gate round 1 fixes. RED against mutants (the "old" behaviour put back), each from a cp backup, restored, `cmp` clean:

| Mutant | Result |
|---|---|
| N1 Stored rule replaced by the strict rule (the code before this round) | RED: the legacy Monko test (the MAJOR), 2 HelpersSpec cases, bare-`_id` remove(entity) both backends, SAVE_MISMATCHED / SAVE_BARE / REMOVE_MISMATCHED both backends, DSL INSERT / UPSERT bare |
| N2 Monko `remove(entity)` back to `remove(entity._id)` | RED: the legacy Monko test |
| N3 Stored rule checks the prefix only, not the halves | RED: SAVE_MISMATCHED and REMOVE_MISMATCHED both backends, Monko remove(entity) several slashes, DSL INSERT / UPSERT several slashes |
| N4 Monko save of a slash key upserts | RED: Monko SAVE_SLASH_KEY, the legacy test ("never creates") |
| N5 StoredAwaker back to `id.ensureKey` | RED: the awaker case (throws instead of null) |
| N6 `Ref._key` back to `_id.ensureKey` | RED: the Ref case |
| N7 `requireKeyIn` without the empty-key check | RED: INSERT_KEY_EMPTY both backends |
| N8b Karango auth `removeAllByOwner` back to `r._id NE exceptId` | RED: the bare-key case, Karango |
| N9 `batchInsertPairs` fallback back to `ensureKey` | RED: BatchInsertRepositorySpec |
| N10 Karango save without the slash-key check | RED: Karango SAVE_SLASH_KEY (ArangoDB's KarangoQueryException instead) |
| N11 / N12 Monko / Karango save without the empty-key check | RED: SAVE_EMPTY_KEY on that backend |

(A first N8 mutant, `exceptId?.substringAfterLast(" ")`, broke a different path and killed two older cases instead; N8b
is the true old behaviour.)

A first full run had one failure: `E2E-Crud-RemoveErrors-Spec` "an empty key gives count 0" removes
`Stored(_id = "test-persons/")`, which an extra non-empty rule of mine refused. The decision's rule accepts it, so the
non-empty check moved to save only (above).

New tests this round: `ForeignIdLookupE2eSpec` now 113 (SAVE_MISMATCHED_ID, SAVE_BARE_ID, REMOVE_MISMATCHED_ID,
SAVE_EMPTY_KEY, INSERT_KEY_EMPTY on both backends; Monko's positional `insert(key, value)` with several slashes, foreign and own
prefix; the legacy Monko document test; remove(entity) now refused for every shape but own id);
`AuthRecordStorageBaseSpec` bare-key except (both backends); `HelpersSpec`, `StoredAwakerSpec`, `StorableSpec` (Ref),
new `ultra/vault/src/jvmTest/kotlin/BatchInsertRepositorySpec.kt`.

Gate round 2 fixes (merged master 3f360e1b, ULTRA-00371 Monko TTL, in 81f943f9: `beforeWrite` threaded through
`MonkoDriver.replace` / `replaceExisting`, `withTtlDate` in both arms of Monko save). RED against mutants, cp backup,
restored, `cmp` clean:

| Mutant | Result |
|---|---|
| K1 `requireArangoIds` without the slash check | RED: Karango SAVE_SLASH_KEY; DSL INSERT / UPSERT / REMOVE with a slash key |
| K2 `requireArangoIds` without the empty-key check | RED: Karango SAVE_EMPTY_KEY; DSL INSERT / UPSERT / REMOVE with no key |
| K3 Karango `remove(entity)` without the slash-key count 0 | RED: Karango REMOVE_SLASH_KEY_MISSING |
| K4 DSL `REMOVE(entity)` back to the strict id rule (no Stored rule) | RED: REMOVE bare, foreign, foreign local key, several slashes; slash and empty key |
| T1 Monko legacy save arm without `withTtlDate` | RED: MonkoTtlSpec "save of a legacy document ... writes the Date copy too" |

Where: `karango/core/src/main/kotlin/vault/storable_checks.kt` (new, `requireArangoIds`), used by
`EntityRepository.save`, `aql/insert.kt` `INTO`, `aql/upsert.kt` `INTO`, `aql/remove.kt` `REMOVE(entity)`;
`EntityRepository.remove(entity)` count 0 for a slash key; `MonkoDriver.replace` / `replaceExisting` take
`beforeWrite`; new tests: `MonkoTtlSpec` legacy save, `ForeignIdLookupE2eSpec` (REMOVE_SLASH_KEY_MISSING on both
backends, DSL slash-key and empty-key Stored for INSERT / UPSERT / REMOVE, REMOVE(entity) bare now refused).

Suites on the merged tree after gate round 2 (counts from the test-results XML), all 0 failures, 0 errors:

| Module | Spec files | Tests |
|---|---|---|
| `:ultra:vault:jvmTest` | 26 | 333 |
| `:karango:core:test` | 150 | 1707 |
| `:monko:core:test` (incl. MonkoTtlSpec) | 32 | 332 |
| `:funktor:cluster:jvmTest` | 11 | 165 |
| `:funktor:auth:jvmTest` | 27 | 326 |
| `:funktor:saas:jvmTest` | 7 | 58 |
| `:funktor:logging:jvmTest` | 2 | 14 |
| `:funktor:messaging:jvmTest` | 10 | 67 |
| `:funktor:core:jvmTest` | 9 | 775 (2 skipped) |
| `:funktor:rest:jvmTest` | 16 | 126 |
| `:funktor:all:jvmTest` (incl. MonkoTtlE2eSpec, ForeignIdLookupE2eSpec 121) | 32 | 422 |
| `:funktor-demo:server:test` | 9 | 57 |

Same run: JVM compile sweep, no `e:`; no KSP cache trouble. Docs site build: 119 pages, clean.

Suites on the merged tree after gate round 1 (counts from the test-results XML), all 0 failures, 0 errors:

| Module | Spec files | Tests |
|---|---|---|
| `:ultra:vault:jvmTest` | 26 | 333 |
| `:karango:core:test` | 150 | 1707 |
| `:monko:core:test` | 31 | 321 |
| `:funktor:cluster:jvmTest` | 11 | 165 |
| `:funktor:auth:jvmTest` | 27 | 326 |
| `:funktor:saas:jvmTest` | 7 | 58 |
| `:funktor:logging:jvmTest` | 2 | 14 |
| `:funktor:messaging:jvmTest` | 10 | 67 |
| `:funktor:core:jvmTest` | 9 | 775 (2 skipped) |
| `:funktor:rest:jvmTest` | 16 | 126 |
| `:funktor:all:jvmTest` | 31 | 408 |
| `:funktor-demo:server:test` | 9 | 57 |

Same run: JVM compile sweep, no `e:`; no KSP cache trouble. Docs site build: 119 pages, clean.

Suites on the merged tree (counts from the test-results XML), after round 2:

| Module | Spec files | Tests | Failures | Errors |
|---|---|---|---|---|
| `:ultra:vault:jvmTest` | 25 | 323 | 0 | 0 |
| `:karango:core:test` | 150 | 1707 | 0 | 0 |
| `:monko:core:test` | 31 | 321 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 11 | 165 | 0 | 0 |
| `:funktor:auth:jvmTest` | 27 | 324 | 0 | 0 |
| `:funktor:saas:jvmTest` | 7 | 58 | 0 | 0 |
| `:funktor:logging:jvmTest` | 2 | 14 | 0 | 0 |
| `:funktor:messaging:jvmTest` | 10 | 67 | 0 | 0 |
| `:funktor:core:jvmTest` | 9 | 775 (2 skipped) | 0 | 0 |
| `:funktor:rest:jvmTest` | 16 | 126 | 0 | 0 |
| `:funktor:all:jvmTest` | 31 | 394 | 0 | 0 |
| `:funktor-demo:server:test` | 9 | 57 | 0 | 0 |

Same run: JVM compile sweep (`compileKotlinJvm compileTestKotlinJvm compileKotlin compileTestKotlin --continue`), no
`e:`. No KSP cache trouble in karango.

Docs (page and mirror together): `vault/repository.astro` + `llms/vault.md` (the contract), `monko/entity-model.astro`
+ `llms/monko.md`, `karango/repositories.astro` + `llms/karango.md` (removes), `karango/advanced-queries.astro` +
`llms/karango.md` (DSL), `karango/aql-functions.astro` (table cell; it has no mirror). Site build: 119 pages, clean.

## Changelog text

```
- Breaking (vault, monko, karango), on BOTH backends: an id or key names a document of its own repository only.
  Lookups (findById, Karango findByIds) with an id of another collection ("other/key") find nothing, and removes
  (remove(idOrKey)) remove nothing (count 0); before, both backends stripped the prefix and used the key in their own
  collection. Writes (insert, insert(key, value), batchInsert, batchInsertPairs) given an id or key of another
  collection throw IllegalArgumentException. save and remove(entity) take a Stored whose _id is exactly
  "<repository name>/<_key>" and throw IllegalArgumentException for any other (another collection, halves that do not
  match, a bare _id). The Karango query builders DOCUMENT(repo, id),
  DOCUMENT(type, collection, ids) throw the same when the query is built; REMOVE(entity) IN, INSERT(entity) INTO and
  UPSERT_*(entity) INTO apply the Stored rule and also refuse a stored entity with an empty key or a slash in it.
  Karango remove(entity) of a stored entity with a slash in its key gives count 0. (ULTRA-00111)
- Breaking (vault, monko, karango): a document key never contains a slash. An id with more than one slash finds nothing
  on a lookup; writes and removes given one, or a key with a slash, throw IllegalArgumentException on both backends
  (Karango threw KarangoQueryException, Monko wrote the key). insert(key = "collection/") throws instead of generating a
  key. ensureKey throws for such an id; new helpers keyIn, keyInForRemove, requireKeyIn and requireValidIds. A Stored
  awoken from an _id with several slashes and no _key is null; Ref._key of such an id is "". (ULTRA-00111)
- Monko legacy data: documents written before keys were checked may have a slash in _id (detect with
  db.<coll>.find({_id: /\//})). They load through queries and can be saved and removed through the Stored the
  repository returned, but are not found by id: a Ref to one no longer resolves (resolve() throws VaultException),
  modifyById(stored._id) returns null and tryToLockReloadAndSave fails for it. A legacy document with _id "" can be
  removed but not saved. Re-keying them is advised. (ULTRA-00111)
- Breaking (funktor auth): the auth record stores' removeIfClaimedBy with an id of another collection removes nothing
  (it removed this collection's record of the same key), replaceIfClaimedBy of such an entity throws, and Monko's
  removeAllByOwner excepts nothing for such an exceptId, as Karango; Karango's removeAllByOwner accepts a bare key as
  exceptId, as Monko. (ULTRA-00111)
```

## Out of scope, follow-up proposed

- Pre-existing Monko issue (security review, gate round 2): `insert(key = <24 hex chars>)` stores a String `_id`, but
  `findById`, `save` and `remove(entity)` convert a 24-hex key to an ObjectId (`MonkoDriver.toBsonId`,
  `monko/core/src/main/kotlin/MonkoDriver.kt:85-87`, used at `:406` and `:440`): the lookup misses, and save upserts a
  second document. `funktor/cluster/src/jvmMain/kotlin/locks/monko/MonkoGlobalLocksRepo.kt:48` works around it. Not
  introduced here; filed as ULTRA-00376 at the maintainer's request.

## Review record, the LEDGER (strict gate)

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `monko/core/src/main/kotlin/MonkoRepository.kt` save / remove(entity) | Monko documents whose `_id` has a slash (written verbatim by the old `insert(key, value)`) load by query but can no longer be found by id, saved or removed; save / remove throw, a 500 | FIXED | Maintainer: "Consistent Stored accepted (Recommended)"; legacy test plus mutants N1 to N4 |
| 1 | MINOR (security 3) | save wrote `_key`, remove targeted `_id` | A Stored with mismatched halves addressed different documents in save and remove | FIXED | The Stored rule (`_id` exactly `"<repo>/<_key>"`), N3 |
| 1 | MINOR | `funktor/auth/src/jvmMain/kotlin/AuthUserAdapter.kt:79-81` | KDoc still describes the old Monko coercion | FIXED | KDoc rewritten |
| 1 | MINOR | `ultra/vault/src/jvmMain/kotlin/slumber/StoredAwaker.kt:37`, `domain.kt:279` | Client JSON `_id` with several slashes and no `_key` throws, a 500; `Ref._key` throws | FIXED | Awaker returns null; `Ref._key` is `""`; N5, N6 |
| 1 | MINOR | `ultra/vault/src/jvmMain/kotlin/repository_extensions.kt:44-47` | `batchInsertPairs` fallback `ensureKey` coerces | FIXED | Refuses any slash without a repository name; N9 |
| 1 | MINOR | `monko/core/src/main/kotlin/MonkoRepository.kt:258-260` | Monko positional `insert(key, value)` not exercised | FIXED | Positional cases per shape |
| 1 | MINOR | `removeAllByOwner(exceptId)` | Karango compares the full `_id`, Monko accepts a bare key | FIXED | Karango compares `_key` with `keyIn(name)`; N8b |
| 1 | MINOR | `insert(key = "things/")` | An id without a key gives an auto key | FIXED | `requireKeyIn` refuses it; N7 |
| 1 | MINOR | ULTRA-00112 note | Typed raw `DOCUMENT` forms unchecked | FIXED | Added to the red-team note |
| 1 | (completeness) | | Security round 1 reported 6 MINORs, implementation 6; they overlap and all are the rows above (legacy keys, halves, StoredAwaker / Ref, batchInsertPairs, Monko overload, removeAllByOwner, empty key, KDoc, red-team note) | n/a | Checked by the coordinator against both reports |
| 1 | CLEAN | | IllegalArgumentException; both checks on Karango save; `removeAllByOwner` foreign except; `findByIds` dropping refused ids | ACCEPTED | Judged sound by the reviewers |
| 2 | MINOR | `karango/core/src/main/kotlin/aql/insert.kt:45-50`, `aql/upsert.kt:49-53` | DSL `INTO` lacks the save rules (no slash, non-empty key) | FIXED | `requireArangoIds`; K1, K2 |
| 2 | MINOR | `karango/core/src/main/kotlin/aql/remove.kt:22-23` | DSL `REMOVE(entity)` uses the id rule, not the Stored rule | FIXED | Stored rule; empty key refused (a statement cannot leave its REMOVE out); K4 |
| 2 | MINOR | Karango `remove(entity)` | A consistent slash-key Stored throws instead of count 0 | FIXED | Count 0 ("already gone"); K3 |
| 2 | MINOR | `E2E-Crud-RemoveErrors-Spec.kt:160`, `karango.md:552-556`, `repositories.astro:115-121`, this ticket, `StoredAwaker.kt:17`, `MonkoRepository.kt:211` | Stale or unscoped texts, over-long lines | FIXED | Rewritten, round-1 bullets marked SUPERSEDED |
| 2 | MINOR | changelog, Monko docs | Legacy consequences unnamed (refs, `modifyById`, `tryToLockReloadAndSave`, `_id ""`) | FIXED | Changelog text and Monko entity-model page + mirror |
| 2 | MINOR (security) | ULTRA-00112 note | Legacy rows can also be removed through a forged matching Stored | FIXED | "update or remove" |
| 2 | MINOR (security) | merge with ULTRA-00371 | `beforeWrite` / `withTtlDate` must reach the split `replace` / `replaceExisting` | FIXED | Merge 81f943f9; MonkoTtlSpec legacy case; T1 |
| 2 | MINOR (security) | `MonkoDriver.kt:85-87`, `:406`, `:440` | Pre-existing: a 24-hex String key is converted to an ObjectId on lookup / save / remove | OUT OF SCOPE | Follow-up proposed (section above) |
| 2 | CLEAN | | Readings 1 to 3 (bare-id Stored refused; Monko slash key in place only, Karango refuses; empty key: remove count 0, save refused) | ACCEPTED | Gate round 2 |

## Proposed red-team note for ULTRA-00112

- Raw AQL (`AqlTypedQuery.of`, hand-written `Aql(repo) { }` blocks) and raw Mongo filters that take a caller-supplied
  id are outside every check here: probe each for an id of another collection.
- A bare key still resolves in whichever repository it is given to: the realm-from-URL / id-from-token shape is closed
  for prefixed ids only; `B2bMembersApi.b2bUserOf`'s round-trip guard closes the bare-key case there, and nothing else
  does by default.
- Refs resolve in the collection their own prefix names: a stored `Ref` whose id a caller controls can point anywhere.
- The typed raw `DOCUMENT` forms take a full id and check nothing: `DOCUMENT<T>(id)`, `DOCUMENT(cls, id)`,
  `DOCUMENT<T>(ids)` (`karango/core/src/main/kotlin/aql/functions_document.kt:16,22,39,45`); probe each next to raw AQL
  and raw Mongo filters.
- Legacy Monko documents with a slash in `_id` are writable through any `Stored` whose halves match: a caller that can
  hand the server a `Stored` (body param) can update or remove such a document if it knows its key.

## History

- 2026-10-21: numbered ULTRA-00111 (was `docs/tasks/future/20260725-monko-findbyid-collection-prefix.md`).
- 2026-11-30: decided by the maintainer (align Monko + strict keys).
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented (Monko and Karango aligned, strict keys); Karango found to coerce too. Review gate next.
- 2026-11-30: maintainer confirmed after the corrected premise: both backends, writes and DSL refuse a foreign prefix too. Merged master (wt/vault-small, ULTRA-00060); implemented; review gate next.
- 2026-11-30: gate round 1: MAJOR (legacy Monko slash keys) decided by the maintainer ("Consistent Stored accepted"); MAJOR and 7 MINORs fixed; round 2 next.
- 2026-11-30: gate round 2 CLEAN (0 CRITICAL, 0 MAJOR); readings accepted; final batch of MINORs fixed; merged master (ULTRA-00371); ledger written.
- 2026-11-30: merged into master (dbdd2dcb) after master was merged in and a full suite on the branch (20 439 tests,
  0 failures, 4 skipped). CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. The 24-hex String
  key issue is ULTRA-00376. DONE.
- 2026-11-30: DONE.
