# ULTRA-00141: Karango: exclude soft-deleted rows from unique indexes

> **Status (2026-11-29): IN PROGRESS.** Built on `wt/vault-small`; review gate next.
>
> **Part of:** ULTRA-00254 (Persistence epic)

**Plan:** follow-up from ULTRA-00140 (vault scan findings) → S2
**Security-critical:** no

Sibling task: ULTRA-00142 (monko softdelete unique indexes). **This one is the harder
of the two** — Monko's builder already supports partial filters; Karango's does not, and the index
analyzer cannot currently see the difference.

## Problem

A soft-deleted row still occupies its unique index, so uniqueness checks treat tombstones as live.

`KarangoOrgMembersRepo.kt:41-48` declares `persistentIndex { org; userId; unique(true) }`.
`OrgMembersStorage.remove(m)` only sets `softDelete`, so the document stays and keeps its index entry.
Re-adding a previously-removed member fails with a raw Arango 1210 out of `repo.insert` rather than a
domain outcome. `OrgMembersStorageBaseSpec.kt:127` pins the broken behaviour for both backends.

## Why this is not the same fix as Monko

**ArangoDB has no partial-index feature equivalent to MongoDB's `partialFilterExpression`.** It has
*sparse* indexes, which skip documents where the indexed attribute is missing or null — that is the
only lever.

**Determine this first, before designing anything.** Check the ArangoDB version actually in use and
its current index documentation rather than trusting the paragraph above — if a newer server does
support a filtered/conditional index, this whole task collapses to the Monko shape.

If sparse is the only lever, the pattern is a **discriminator field that is null exactly when the row
is soft-deleted**, with a sparse unique index over it:

- entity carries e.g. `uniqueOrgUser: String?` = `"$org/$userId"` while live, `null` once deleted
- unique + sparse index on that single field
- the write path must keep the field in sync with `softDelete` — ideally in one place, not per repo

Options to weigh: a computed property maintained by an `OnBeforeSave` hook; ArangoDB server-side
`computedValues` on the collection (check availability for the version in use); or accepting the
limitation and enforcing uniqueness in application code under the existing per-org lock.

## Two code areas to change

### 1. `KarangoIndexBuilder` — no way to declare sparse today

`PersistentIndexBuilder` (`karango/core/src/main/kotlin/vault/KarangoIndexBuilder.kt:212-244`) exposes
only `options(block: PersistentIndexOptions.() -> Unit)`, passing the driver's option object straight
through. Whether `sparse` is reachable that way needs checking; either way there is no first-class
`sparse()` on the builder as there is on Monko's `UniqueIndexBuilder`.

Compare `MonkoIndexBuilder.UniqueIndexBuilder` (`monko/core/src/main/kotlin/MonkoIndexBuilder.kt:182-222`)
for the shape to aim at — and note its KDoc already warns that MongoDB's `sparse` only excludes
*missing* fields, not null ones. Arango's sparse excludes both missing and null. Do not assume the two
behave identically.

### 2. The index analyzer is blind to this — fix it in the same pass

`KarangoIndexBuilder.matches()` (`:39-42`) compares **name and field paths only**:

```kotlin
this.getEffectiveName() == index.name && this.getFieldPaths() == index.fields.toList()
```

It ignores `unique`, `sparse`, TTL `expireAfter` — everything else. Consequences that make this task
unsafe without fixing it:

- `validateIndexes()` reports an index as **healthy** when the deployed one is non-sparse and the
  definition says sparse. So the very change this task makes would be invisible to validation.
- `ensureIndexes()` decides "keep vs re-create" through `createHelper` (`:150-162`), which compares
  **fields only**. A name-matching index whose sparse/unique flags differ is KEPT, so an existing
  deployment would never actually get the new index.

That second point means the fix does not roll out to existing databases at all until `matches()` and
`createHelper` compare the full index shape.

Monko's analyzer has a milder version of the same defect and is tracked separately in the scan
findings (`MonkoIndexBuilder.matches()` compares the name only, while `differsFrom()` compares the
real shape).

## Decided (maintainer, 2026-11-29)

Since this ticket was written, `OrgMembersStorage.add()` is documented as throwing on a soft-deleted pair, and
`B2bMembersApi` reactivates the retained row (`findByOrgAndUserIncludingDeleted` plus `save`). The maintainer chose
**"add() reactivates (Recommended)"** over the partial / sparse unique index:

- `OrgMembersStorage.add()` reactivates a soft-deleted row for the pair itself: `softDelete` cleared, `roles` and
  `branchIds` as given (as `B2bMembersApi` does). One row per pair, the unique indexes stay as they are, alike on both
  backends, no migration. A duplicate of a LIVE member still fails.
- `OrgMembersStorageBaseSpec.kt:127` is inverted on both backends: add, remove, re-add succeeds and returns the same row.
- No partial index (Monko), no sparse discriminator (Karango).
- The real defect found by ULTRA-00141 is fixed in the same track: Karango's `KarangoIndexBuilder.matches()` and
  `createHelper` compare name and fields only, so a changed `unique` / `sparse` / TTL passes validation and is never
  rebuilt. Monko's `matches()` (name only, while `differsFrom()` compares the shape) is checked for the same.
- ULTRA-00141 and ULTRA-00142 close together with this; built on `wt/vault-small` with ULTRA-00173.

## Spec

Ticked against the decision above; items it dropped are struck, not done.

- [x] ~~Confirm what ArangoDB supports for conditional/partial indexes~~ (moot: no partial index). Server in use: 3.12.6.
- [x] `matches()` and `createHelper` compare the full index shape, not just name + fields
- [x] `validateIndexes()` reports a sparse/unique mismatch as unhealthy
- [ ] ~~`KarangoIndexBuilder` can declare a sparse unique index first-class~~ (dropped; `options { sparse(true) }` works)
- [ ] ~~`KarangoOrgMembersRepo` excludes soft-deleted rows from its unique index~~ (dropped: `add()` reactivates)
- [x] Invert `OrgMembersStorageBaseSpec.kt:127`: re-adding a soft-deleted member SUCCEEDS
- [x] Audit other `unique(true)`: `Organisation` is not `SoftDeletable`, so `KarangoOrgsRepo`'s unique slug has no
      tombstone exposure; no other unique index sits on a `SoftDeletable` entity.

## Careful with

- **Existing deployments.** Once `matches()` gets stricter, previously "healthy" indexes start
  reporting as missing/excess and `ensureIndexes()` will drop and rebuild them. On a large collection
  that is a real outage window. Decide whether this needs a staged rollout.
- **Karango's ensure is already silent about failure** — it logs `[ERROR]` and returns normally after
  three attempts (`EntityRepository.kt:193-207`), so a failed rebuild does not fail a deploy.
- Arango refuses to build a unique index that existing data violates; a database holding a live row
  plus a soft-deleted duplicate needs a migration path.

## Test evidence

- [ ] Unit: `matches()` distinguishes sparse from non-sparse, and unique from non-unique
- [ ] End-to-end against a real ArangoDB: add → remove → re-add succeeds; duplicate of a LIVE row
      still fails
- [ ] End-to-end: changing an index definition's sparse flag causes `ensureIndexes()` to actually
      rebuild it on a pre-existing collection — this is the regression that proves point 2
- [ ] Mutation-check both the analyzer change and the index change
- [ ] `./gradlew :karango:core:test :funktor:saas:jvmTest :funktor-demo:server:test`

## Implementation (2026-11-29, `wt/vault-small`)

Shared with ULTRA-00142 (the `add()` half is one change for both backends).

### `add()` reactivates

- `funktor/saas/src/jvmMain/kotlin/storage/OrgMembersStorage.kt:68` (`Vault.add`): a LIVE member (`findByOrgAndUser`,
  `:75`) throws `OrgMembersStorage.AlreadyMemberException` (`:22`, an `IllegalStateException`); then
  `findByOrgAndUserIncludingDeleted`: no row inserts, a soft-deleted row is saved back with `softDelete = null` and
  the given roles and branchIds (same `_id`, `createdAt` kept by the Timestamped hook), a row that turned live in
  between throws `AlreadyMemberException` too. KDoc at `:121`. `Null.add` (`:33`) still fails loudly.
- `funktor-demo/server/src/main/kotlin/b2b/B2bMembersApi.kt:194`: `addMember` refuses a self-add (gate M-2, below),
  then calls `add()` and maps `AlreadyMemberException` to `AlreadyMember` (409 as before, `:201`). The reactivated
  row gets the requested roles and empty branchIds (add's default), as the removed branch did.
- Race (two `add()` for a removed pair at once): both may read the tombstone and save the same `_id` (last write
  wins on roles, one row), or the second sees the first one's live row and its `insert` fails on the unique index.
  No second row is possible: an `insert` is the only way to create one, and the unique index guards it. Pinned by
  `OrgMembersStorageBaseSpec` "two concurrent add() of a removed pair leave ONE live row" (both backends; asserts
  at least one success, every success has the tombstone's `_id`, exactly one row).

### Index shape comparison (`karango/core/src/main/kotlin/vault/KarangoIndexBuilder.kt`)

- `matches()` (`:53`): name plus `hasShapeOf()` (`:155`, `differencesTo()` empty): fields plus
  `optionDifferencesTo()`, per builder:
  - persistent (`:338`): type persistent (or the legacy `hash` / `skiplist`), `unique`, `sparse`, `deduplicate`,
    `estimates`, `cacheEnabled`, `storedValues`.
  - TTL (`:385`): type ttl and `expireAfter`.
  - An option unset on EITHER side is compared as the server default (unique, sparse, cacheEnabled false;
    deduplicate, estimates true; storedValues empty; expireAfter 0).
- `create()` (`:173`, was `createHelper`): an existing index WITH THE DEFINITION'S NAME is kept when its shape matches
  and dropped and re-created when not (`reCreate`, `:212`). Three server answers lead there,
  all observed on 3.12.6 with a probe:
  - 1005 (duplicate name): fields, unique or sparse differ. Before, only fields were compared, so it was Kept.
  - 10 (bad parameter, "there can only be one ttl index per collection"): a changed TTL. Before this was an Error
    on every boot (retried 3 times, logged). Only the TTL builder treats 10 as a conflict.
  - success with an EXISTING index: the server deems the definition equal and does not compare deduplicate,
    estimates, cacheEnabled, storedValues; it hands back the old index unchanged. Checked after the call (`:200`).
    An index returned under ANOTHER name (same definition, other name) is left alone, as before.

### Rollout check: would an existing database rebuild anything on upgrade? No.

- Declared indexes (main source sets): only `unique`, `sparse` (one, `KarangoBackgroundJobsQueueRepo` dedupeKey)
  and TTL `expireAfter` are ever set. Git history: each option was added in the same commit as its index, never
  changed under the same name.
- What ArangoDB 3.12.6 reports for an index created without options: `unique=false sparse=false deduplicate=true
  estimates=true cacheEnabled=false storedValues=null`; a TTL index: `sparse=true unique=false estimates=false
  expireAfter=n`. Read (read-only) from every database on the local server, including `aktor-dev` and `ctb-dev`
  written by older versions: all persistent and TTL indexes report exactly these defaults.
- Real declarations: a temporary `funktor-demo` probe booted the demo app (20 repositories, 27 indexes, every shape
  in the repo: plain, compound, nested, `[*]`, unique, unique + sparse, TTL 0, TTL 2592000), ran `ensureIndexes()`
  again and compared index ids: all unchanged, `validateIndexes()` no missing, no excess. The same probe goes RED
  under the M3 mutant, so it can see a rebuild. (Probe not committed.)
- A definition setting an option the server does not apply is reported once (Error, not retried) instead of being
  rebuilt on every start (gate m-1, below).

### Test evidence

New and changed tests:

- `karango/core/src/test/kotlin/e2e/E2E-IndexShape-Spec.kt` (new, 14 cases): unit cases for `matches()` on
  `IndexEntity`s as the server reports them (unique, sparse, deduplicate / estimates / cacheEnabled / storedValues,
  type, TTL, legacy type names, unreported options), and e2e on a real Arango: a definition made unique, made
  sparse, with another TTL, with another deduplicate flag is reported by `validateIndexes()` and REBUILT by
  `ensureIndexes()` on a pre-existing collection (new index id); every shape in use is KEPT (same ids) and healthy.
- `funktor/saas/src/jvmTest/kotlin/OrgMembersStorageBaseSpec.kt:115` (the old `:127` expectation, inverted),
  `:133` reactivation (same `_id`, live, new roles and branchIds, `createdAt` kept), `:157` a live duplicate still
  throws, `:171` the race. Both backends via the Karango and Monko subclasses.

RED before the fix (unchanged main code): `E2E-IndexShape-Spec` 9 failures (`expected false but was true` for the
shape cases; `validateIndexes` reported the changed index healthy; sparse `expected true but was false`; TTL
`expected 3600 but was 0`; dedup `expected false but was true`). Saas: 6 failures (3 per backend), Arango
`1210 unique constraint violated - in index persistent-org-userId` and `List should not be empty` for the race.

Mutants (each restored from a `cp` backup, `cmp` clean):

| Mutant | Result |
|---|---|
| M1 `add()` reactivation block removed | RED: saas 6 (3 per backend), `B2bMembersApiTest` reactivation case |
| M2 `hasShapeOf` back to fields only (name + fields) | RED: 9 (5 unit, all 4 rebuild e2e) |
| M3 default handling removed (`options.x == index.x`) | RED: 5, incl. "unchanged definitions ... are kept"; and the demo rollout probe |
| M7 TTL builder does not treat error 10 as a conflict | RED: "a definition with another TTL is rebuilt" |
| M8 no check of an index the server hands back | RED: "a definition with another deduplicate flag is rebuilt" |

### Review gate round 1 fixes (2026-11-29)

Round 1: implementation CLEAN (4 MINOR), domain + security NOT CLEAN (2 MAJOR, 6 MINOR). Fixed in one batch.

- **M-1, a refused rebuild left no index.** `reCreate` (`KarangoIndexBuilder.kt:212`) dropped the old index; when the
  server then refused the new one (1210 unique over duplicates, a sparse change over several nulls, an invalid TTL)
  the collection had neither, and the retries were plain creates. Now the dropped index is put back from its
  reported shape (`restore`, `:256`: name, fields, unique, sparse, deduplicate, estimates, cacheEnabled,
  storedValues; TTL: expireAfter) and `EnsureResult.Error` carries `restoredIdx` or `restoreError` and
  `retryable = false`; `describe()` (`:103`) names both, `EntityRepository.kt:206` logs it and does not retry it.
  An index of another type than persistent / TTL with our name is NOT dropped (it could not be put back): Error.
  Monko: the same in `MonkoIndexBuilder.kt:159`, restoring the old spec verbatim (`createIndexes`, `:177`), see
  ULTRA-00142.
- **M-2, a removed owner could re-add itself** with its stale token (owner role still in the JWT), undoing the
  removal for good, because `add()` reactivates. `addMember` refuses a self-add (`B2bMembersApi.kt:194`): new
  `Outcome.SelfAdd`, 403 Forbidden like the owner-only refusals (`:219`, "you cannot add yourself to the
  organisation"). Class KDoc (`:44`) corrected: within the stale window a removed owner can still act on OTHER
  accounts (only session revocation, ULTRA-00136, closes that), but cannot re-add itself. A live member adding itself
  now gets 403 instead of 409.
- **m (concurrent starts):** a drop that finds the index gone (Arango 1212) counts as dropped; any other drop error
  is returned as Error, not thrown. Monko: 27 IndexNotFound alike, and the work in its catch block has its own try.
- **m-1 (non-converging):** after a re-create, and on the success path when the server reports the index as newly
  created, a shape that still differs is an Error naming the options (`notApplied`, `:272`), not a rebuild loop.
- **m-3, m-6:** `add()` KDoc: not atomic (serialize per org, else the last reactivation wins), and reactivation
  overwrites the removal record. `remove()` KDoc (`OrgMembersStorage.kt:139`) says so too.
- **m-4:** `add()` checks for a live row first and throws `AlreadyMemberException` instead of the backend's
  1210 / E11000.
- **m-5 (docs), the false TTL builder KDoc ("Builder for persistent indexes", `:365`)**: fixed.
- Docs: Karango `kontainer-integration.astro` and `llms/karango.md`, Monko `indexes-and-hooks.astro` and
  `llms/monko.md`: a refused rebuild puts the old index back; run `validateIndexes()` before an upgrade that tightens
  an index; Monko: a renamed index on the same key pattern is refused (IndexOptionsConflict), use
  `recreateIndexes()`.

New tests (RED first where behaviour changed):

| Test | RED before the fix |
|---|---|
| `E2E-IndexShape-Spec.kt:269` refused rebuild (duplicates, made unique): Error 1210 with `restoredIdx`; after `ensureIndexes()` the old index exists, validate reports the new one missing | `restoredIdx` null (old index gone) |
| `E2E-IndexShape-Spec.kt:297` re-create with a stale `IndexEntity` (index already dropped) | `ArangoDBException 1212 - index not found` thrown |
| `MonkoIndexShapeSpec.kt:111` / `:139`, the same two on MongoDB | `restoredIndex` null; `MongoCommandException 27 IndexNotFound` thrown |
| `OrgMembersStorageBaseSpec.kt` live duplicate throws `AlreadyMemberException` (both backends) | `KarangoQueryException` (1210) instead |
| `B2bMembersApiTest.kt:297` removed owner, own token, add itself as owner: 403, row stays removed | 200, owner reactivated |
| `E2E-IndexShape-Spec.kt:253` index `foo` (same field, deduplicate false) survives the definition; dedup test ensures again, id unchanged (`:246`); kept test with deduplicate(false), estimates(false), cacheEnabled(true), storedValues | green from the start (pins); the server applies all four options |
| race test: stored roles are those of a successful call | green; a loser may fail with `AlreadyMemberException` or, on Arango, a 1200 write-write conflict on the same row (observed), so the loser's type is not pinned |

Mutants (`cp` backup, `cmp` clean), with M1, M2, M3, M8 re-run on the restructured code:

| Mutant (round 2) | Result |
|---|---|
| R1 Karango: no restore after a refused re-create | RED: "a rebuild the server refuses puts the old index back" |
| R2 Karango: 1212 on the drop not tolerated | RED: "a re-create whose old index is already gone ... goes on" |
| R3 Monko: no restore | RED: the Monko refused-rebuild test |
| R4 Monko: 27 on the drop not tolerated | RED: the Monko gone-index test |
| R5 `B2bMembersApi`: self-add check removed | RED: "a removed owner cannot re-add itself ..." |
| R6 `add()`: live checks removed (a live row inserts) | RED: live duplicate test, both backends (raw unique-index error) |
| R7 Karango: the own-name guard on the success path removed | RED: "an index under another name ... is left alone" |
| M1b (M1 again, on the new code) reactivation replaced by insert | RED: saas 6 (3 per backend) |
| M2b (M2 again) option comparison removed | RED: 10 |
| M3b (M3 again) defaults removed for unique, deduplicate, expireAfter | RED: 7, incl. the kept test |
| M8b (M8 again) success-path check removed | RED: the deduplicate rebuild test |

The non-converging Error (`notApplied`) has no test: ArangoDB 3.12.6 applies every option the builder can set
(the kept test shows it), so no server at hand produces the case.

### Suite counts

Final run after the round-1 gate fixes, counted from `.build-claude/<module>/test-results` XML (0 failures, 0 errors
everywhere): `:ultra:vault:jvmTest` 287, `:karango:core:test` 1696 (`E2E-IndexShape-Spec` 17),
`:monko:core:test` 305 (`MonkoIndexShapeSpec` 5), `:funktor:saas:jvmTest` 56, `:funktor-demo:server:test` 53,
`:funktor:cluster:jvmTest` 162, `:funktor:auth:jvmTest` 322, `:funktor:logging:jvmTest` 14,
`:funktor:messaging:jvmTest` 67. `:funktor:all:compileTestKotlinJvm` compiles. Docs site builds (119 pages).

### Changelog text

```
### Fixes
- karango: `validateIndexes()` and `ensureIndexes()` compare an index by its full shape (type, fields, unique,
  sparse, deduplicate, estimates, cacheEnabled, storedValues, TTL expireAfter), not by name and fields only. A
  changed unique, sparse or TTL definition was reported healthy and never rebuilt; it is now reported as missing
  and dropped and re-created on the next start. An option a definition leaves unset counts as the ArangoDB
  default, so indexes that already match are kept. (ULTRA-00141)

- karango: a rebuild the server refuses (a unique index over duplicate values, say) puts the old index back and logs
  an error instead of leaving the collection without it. Run `validateIndexes()` before an upgrade that tightens an
  index. (ULTRA-00141)

### Breaking changes
- funktor/saas, behaviour change (no compile signal): `OrgMembersStorage.add()` reactivates a removed
  (soft-deleted) membership: the retained row, same `_id`, comes back live with the given roles and branchIds, and
  the record of the removal is overwritten. It used to fail on the unique (org, userId) index. Adding a member that
  is already live throws `OrgMembersStorage.AlreadyMemberException` instead of the backend's unique-index error.
  (ULTRA-00141, ULTRA-00142)
- karango: `KarangoIndexBuilder.EnsureResult.Error` has three more properties (`restoredIdx`, `restoreError`,
  `retryable`), which changes its `copy` / `componentN`. (ULTRA-00141)
```

## History

- 2026-10-21: numbered ULTRA-00141 (was `docs/tasks/20260729-karango-softdelete-unique-indexes.md`).
- 2026-11-29: approach decided by the maintainer (add() reactivates); built on `wt/vault-small`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: implemented with ULTRA-00142 on `wt/vault-small`: add() reactivates, full-shape index comparison, mutation-checked. Review gate next.
- 2026-11-29: review gate round 1 fixes (M-1 restore, M-2 self-add, MINORs); add() under Breaking.
