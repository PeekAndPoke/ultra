# ULTRA-00141: Karango: exclude soft-deleted rows from unique indexes

> **Status (2026-11-30): DONE.** Gate CLEAN in round 4 (rounds 1-3 not clean; maintainer decisions after round 2); merged into master (4c59c42c); full suite on the branch 20 248 tests, 0 failures.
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

## Decided (maintainer, 2026-11-29), after review gate round 2

Recorded verbatim (relayed by the coordinator; round 2 ended without a clean round, so the maintainer decided):

1. "Detect, don't rebuild (Recommended)": ensureIndexes() no longer drops and rebuilds an index whose options differ.
   It keeps the deployed index and logs a WARNING naming the index and the differing options (both drivers; also on
   the 1005 and TTL error-10 conflict paths, and on the success path where the server hands back an index of our name
   that differs). validateIndexes() reports every option difference (the stricter comparison stays). Rebuilding is
   explicit: recreateIndexes(), run by the operator. A definition whose FIELDS changed: say what happens now and keep
   the old behaviour for it only if the old code rebuilt it (it did: "Before, only a change of fields reached
   reCreate"); if keeping that rebuild needs the restore, keep the restore for that path only, else remove the drop /
   restore / retry machinery you added in 0f52b8e1 (restoredIdx, restoreError, retryable, notApplied, the post-create
   shape check) wherever it is no longer reached. Keep the concurrency fix (1212 / 27 on a drop counts as dropped)
   wherever a drop remains, including recreateIndexes. State in the ticket exactly which paths still drop. Docs
   (karango kontainer-integration + indexes-and-hooks, monko indexes-and-hooks, mirrors): ensure keeps a differing
   index and warns; validateIndexes shows it; recreateIndexes rebuilds (and what recreateIndexes does if the new
   definition is refused: say it plainly).
2. "Check caller in DB (Recommended)": in B2bMembersApi, add, changeRoles and remove load the CALLER's own membership
   inside the per-org lock (findByOrgAndUser(org, callerId), notDeleted); gone means 403 (the API's forbidden
   outcome), and the owner check (callerIsOwner and any other role check that today reads the token) uses the stored
   roles, not the token. The SelfAdd rule becomes unnecessary: remove it if the new check covers it (a removed caller
   is refused before anything else), keep its test as a regression test (removed owner adds itself: 403, row stays
   removed). New tests: a removed owner's stale token calls add for a SECOND account with roles {owner}: 403; a
   DEMOTED owner's stale token (owner in the token, member in the DB) tries to grant owner or change roles: refused
   as owner-only; a live owner still works. Correct the class KDoc (:44-49): on this API the stale window is closed
   for removed and demoted callers; other APIs that act on token roles stay as they are until ULTRA-00136.

3. (maintainer, 2026-11-30, "Check caller on list too (Recommended)"), relayed by the coordinator: B2bMembersApi
   `list` also loads the caller's stored membership (findByOrgAndUser, notDeleted; a read, no org lock needed); gone
   means 403 (CallerNotAllowed or the API's forbidden outcome). Test: a removed member's stale token gets 403 on
   list; a live member still lists. Mutant: list back to the token. This replaces item 13 of the batch: the class
   KDoc now says the stale window is closed on this API for reads and writes (other APIs that act on token roles stay
   as they are until ULTRA-00136).

The sections "Implementation", "Rollout check" and "Review gate round 1 fixes" below describe the state before
this decision where they say option changes are rebuilt; "Review gate round 2 fixes" is the current state.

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

### Review gate round 2 fixes (2026-11-29)

SUPERSEDED by "Review gate round 3 fixes" on: which paths drop (the TTL error-10 and success paths no longer reach
`reCreate`), retrying (a refused rebuild is final only for 1210 / 10, a failed restore IS retried), and logging
(codes only; a failed restore is an ERROR also when retried). The rest still holds.

Round 2: domain + security CLEAN (7 MINOR), implementation NOT clean (R2-I1: an option the server does not apply
made every later start drop and rebuild; R2-I2: the uniqueness test passed on `add()`'s own pre-check, so the unique
index was unpinned). Fixed per the decisions above.

**Decision 1, `KarangoIndexBuilder.kt`:**
- `create()` (`:178`): on a 1005 / TTL error-10 conflict, and on the success path when the server hands back an
  index with our name that differs, `keepOrReCreate()` (`:206`) decides: same FIELDS means `Kept` with
  `differences` (new property, `:79`, from `differencesTo()`, `:155`); `EntityRepository.kt:194` logs a non-empty
  list as a WARNING naming the index and the options, pointing to `validateIndexes()` / `recreateIndexes()`. Other
  fields means `reCreate()` (`:217`), as before 0f52b8e1.
- The type is part of the "options": an index of our name with the same fields and another type is kept and
  warned about. With other fields and a type that cannot be restored (not persistent / hash / skiplist / ttl) it is
  not dropped: an Error, logged as ERROR.
- Removed: `notApplied`, the post-create shape check, the `isNewlyCreated` branch. Kept, for the fields path only:
  the restore (`restore`, `:255`), `restoredIdx`, `restoreError`, `retryable` (a refused fields rebuild is not retried
  when the refusal is 1210 / 10, round 3). A failed restore leaves the collection with NEITHER index; it is logged as
  an ERROR and IS tried again (round 3).
- `validateIndexes()` keeps the strict comparison: a differing index is missing AND excess.

**Decision 1, `MonkoIndexBuilder.kt`:** `create()` (`:142`): same keys means `Kept` with `differences` (`:230`,
`differencesTo()`, `:108`), logged as a WARNING by `MonkoRepository.kt:67`; other keys (`:157`) means `reCreate()`
(`:175`). NOTE: before this track Monko DID rebuild a changed unique / sparse / partial filter automatically
(`differsFrom()`); per decision 1 (both drivers) it now keeps and warns. `restore()` (`:203`) is used on the keys path
only. A failed restore is logged as an ERROR, a refused rebuild with the old index back as a WARNING.

**Which paths still drop:**
1. Karango `reCreate()`: an index with the definition's name and OTHER FIELDS (from 1005, from TTL error 10, or
   from the success path). Restore on refusal. Under `withContext(NonCancellable)`; 1212 on the drop counts as dropped.
2. Monko `reCreate()`: an index with the definition's name and OTHER KEYS (from 85 / 86). Restore on refusal.
   Under `NonCancellable`; 27 on the drop counts as dropped. `create()` rethrows `CancellationException`.
3. `recreateIndexes()`, both drivers, run explicitly: drops every index (but `_id_` / primary), then ensures. No
   restore there: a definition the server refuses is MISSING afterwards, logged (Karango ERROR once final, a 1210
   refusal at once; Monko warning). Under `NonCancellable`; 1212 / 27 on a drop count as dropped.
4. `ensureIndexes()` drops nothing else.

**Decision 2, `B2bMembersApi.kt`:** `storedCallerRoles()` (`:158`) loads the caller's membership inside the per-org
lock (`findByOrgAndUser`, notDeleted) and returns its roles only when it is an owner or admin; add (`:91`),
changeRoles (`:109`) and remove (`:136`) return `CallerNotAllowed` (403 Forbidden, `:225`, "you are not an owner or
admin of this organisation") otherwise, and take `callerIsOwner` from the STORED roles. `SelfAdd` is removed (the
caller check refuses a removed caller first). Class KDoc `:45` corrected. Observable changes: a removed or demoted
caller with a stale token gets 403 where it used to succeed; an owner who removed itself and then calls again gets
403 (was 404 for its own target); a live member adding itself gets 409 again.

**R2-I2:** `OrgMembersStorageBaseSpec.kt:98` writes the second row with `members.save(New(...))`, past `add()`'s
check, and expects the backend's error; `:110` is the separate `AlreadyMemberException` case.

**Tests (round 2):**

| Test | Evidence |
|---|---|
| `E2E-IndexShape-Spec.kt:172` made unique: validate reports, ensure KEEPS (`Kept.differences`, same id), `recreateIndexes()` rebuilds | RED under mutant D1 (round-1 behaviour: rebuild) |
| `:205` sparse, deduplicate, TTL changes kept with their differences | RED under D1 |
| `:235` fields changed: rebuilt (new id) | green from the start (old behaviour); RED under F1 |
| `:268` fields rebuild refused (1210): old index back, not retryable, validate reports missing | RED under RS1 |
| `:296` restore fidelity: unique + sparse + storedValues persistent, TTL 3600 | asserts the restored shape |
| `:330` stale `IndexEntity` (1212) | RED under G1 |
| `MonkoIndexShapeSpec.kt:76`, `:103`, `:117`, `:130`, `:155`, `:180`: the same on MongoDB (restore fidelity: unique + sparse, unique + partial filter, TTL 3600) | RED under D2, F2, RS2, G2 |
| `OrgMembersStorageBaseSpec.kt:98` unique index pinned past `add()` | RED under U1 / U2 |
| `B2bMembersApiTest.kt:329` removed owner adds a SECOND account: 403; back as owner, the same token works | RED against 0f52b8e1 (200) |
| `B2bMembersApiTest.kt:381` demoted owner (token owner): as admin, granting owner is 403; as member, any change is 403 | RED against 0f52b8e1 |
| `B2bMembersApiTest.kt:297` removed owner adds itself: 403 (kept as regression) | green; now refused by the caller check |
| `B2bMembersApiTest.kt:473` updated: owner@ after removing itself gets 403; a removed target is still 404 for a live caller | |

The index-half tests were written after the code this round; their RED evidence is the round-1 behaviour put back
as a mutant (D1, D2, F1, F2). The B2b tests were run RED against the committed 0f52b8e1 API first.
`NonCancellable` and the `CancellationException` rethrow have no test.

Mutants, round 3 (each from a `cp` backup, `cmp` clean, all RED):

| Mutant | Result |
|---|---|
| U1 `unique(true)` removed (`KarangoOrgMembersRepo.kt:46`) | RED: Karango uniqueness test |
| U2 `uniqueIndex` made a `persistentIndex` (`MonkoOrgMembersRepo.kt:40`) | RED: Monko uniqueness test |
| D1 Karango rebuilds a differing index again (round-1 behaviour) | RED: 2 (made unique; other options) |
| D2 Monko rebuilds a differing index again | RED: 2 (made unique; TTL) |
| F1 Karango keeps an index whose fields changed | RED: 2 (fields rebuild; refused fields rebuild) |
| F2 Monko keeps an index whose keys changed | RED: 2 |
| RS1 / RS2 no restore after a refused rebuild | RED: the refused-rebuild test, each driver |
| G1 / G2 1212 / 27 on the drop not tolerated | RED: the stale-index test, each driver |
| C1 `storedCallerRoles` trusts the token (always owner) | RED: 7 `B2bMembersApiTest` cases, incl. the three stale-token cases |

Not killable any more: the round-2 R7 mutant (own-name guard on the success path) only changes the result type now,
as both outcomes keep the index; no test pins it.

### Review gate round 3 fixes (2026-11-30), current state

Round 3: one MAJOR in both charters, an integration one: master had ULTRA-00300 (index logs print codes only), and
this branch's `describe()` printed the server text, also of a NEW site (a refused restore quotes the duplicate).

- **Merge:** `master` merged (`1e9e212a`, conflicts in the two repositories resolved to master's code-only lines),
  then this batch on top. Every catch checked: index management still gets raw driver exceptions on both drivers
  (`ArangoDBException`, `MongoException` / `MongoCommandException`); nothing here catches `KarangoQueryException`.
- **Codes only:** Karango `Error.describe()` (`KarangoIndexBuilder.kt:118`): `ErrNum` / `ResponseCode` of the error
  and of `restoreError`, or the builder's own `reason` (new property, our text, e.g. the not-restorable guard).
  Monko `describe()` (`MonkoIndexBuilder.kt:270`): class simple name and code, for both. The "put back / putting it
  back FAILED" suffix stays. `recreateIndexes` delete logs as on master.
- **1 Retry:** `EntityRepository.ensureIndexes()` (`:179`) re-runs only definitions whose result was a retryable Error.
- **2 retryable:** false only for a refusal by the data or the definition (1210, 10; `refusals`, `:39`), on the plain
  create path too; a transient failure and a FAILED restore stay retryable. A failed restore is logged as an ERROR
  also when it will be retried (`EntityRepository.kt:223`).
- **3 Success path:** an index of our name that differs is always `Kept` with differences.
- **4 TTL error 10:** an explicitly named TTL with other fields is `Kept` with the differences (a warning), never
  dropped (`:207`: only 1005 with other fields reaches `reCreate`). The non-restorable guard stays (not dropped).
- **5 Monko:** `recreateIndexes()` (`MonkoRepository.kt:129`) logs a non-27 drop error and goes on, `ensureIndexes()`
  in `finally`. `reCreate` (`MonkoIndexBuilder.kt:183`) reads the index again right before the drop and drops only
  if its key names are still the stale ones; else it is kept.
- **6 WARNING pinned** on both drivers (capturing log).
- **9 Probe, ArangoDB 3.12.6:** unique + `estimates(false)` is reported with `estimates = true` (also with sparse);
  unique + `cacheEnabled(true)` is honoured; non-unique `estimates(false)` is honoured. So `estimates` is not compared
  for a unique definition (`:354`), with a test.
- **10 Monko keys:** names, order AND direction / kind are compared (`keysOf`, `:138`); another direction is
  reported and kept, only other names rebuild.
- **11** `validateIndexes()` names the differing options of a same-name MISSING / EXCESS pair (`EntityRepository.kt:156`).
- **12 Texts:** `Database.kt` `ensureIndexes` KDoc, `VaultIndexesEnsureCommand`, `VaultRepositoriesEnsureCommand`,
  `docs-site/.../vault/repository.astro` (no llms mirror holds that snippet), both spec headers, the
  `MonkoRepository` Error arm, ULTRA-00142's Spec line; docs: a refused fields rebuild is tried at every start (old
  index briefly missing each time), a failed restore leaves neither index, "check the data for duplicates first;
  validateIndexes() afterwards shows what is missing", `recreateIndexes` drops every index (the smaller tool: drop
  the one index by hand, `ensureIndexes()` creates it), TTL and non-restorable types are kept.
- **13, replaced by decision 3:** `list` loads the caller's stored membership too (any role; a read, no lock) and
  answers 403 when it is gone; the class KDoc says the stale window is closed on this API for reads and writes.
- **15** constants instead of 1212 / 27; stray blank lines removed. Also removed on purpose: master's
  `getArangoCollection().indexes.await()` before a retry in `EntityRepository.ensureIndexes()`, a reload whose
  result nobody used.

**Which paths still drop (current):**
1. Karango `reCreate()` (`KarangoIndexBuilder.kt:239`): only from a 1005 name clash whose index has OTHER FIELDS
   (`:215`), and only for a type that can be put back (persistent / hash / skiplist / ttl); else nothing is dropped.
   Restore on refusal. A refusal (1210 / 10) with the old index back is final; a transient failure, or a restore
   that failed too (neither index, an ERROR), is tried again in the same start. `NonCancellable`; 1212 on the drop
   counts as dropped.
2. Monko `reCreate()` (`MonkoIndexBuilder.kt:183`): only for an index of our name with other key NAMES. It reads
   the index again, keeps it if another instance already rebuilt it, else drops by the STALE KEY PATTERN (`:196`,
   new `MonkoDriver.dropIndex(collection, keys)`), so the server drops only an index that still has those keys; 27
   counts as dropped. Restore on refusal. `NonCancellable`.
3. `recreateIndexes()`, both drivers (`EntityRepository.kt:251`, `MonkoRepository.kt:129`), run explicitly: drops
   every index but primary / `_id_`, then ensures. No restore there: a definition the server refuses is missing
   afterwards (Karango: an ERROR once it is final; Monko: a warning). `NonCancellable`; 1212 / 27 count as dropped.
4. Nothing else drops: option, type or key-direction changes, a TTL with other fields, and an index the server hands
   back on the success path are all kept, with a warning.

New tests (this round): refused fields rebuild with a per-run secret as duplicate value and `_key` (`describe()` and
every log line free of it, tried once, ERROR, `E2E-IndexShape-Spec.kt:340`); a restore that fails too (duplicates
written between the drop and the restore, `:377`: ERROR, neither index, no secret); non-restorable geo index not
dropped (`:404`); restore fidelity with deduplicate(false) / estimates(false) / cacheEnabled(true) (`:421`); TTL
error 10 kept (`:275`); unique + estimates(false) not reported (`:291`); `foo` case is `Ensured` (`:322`); WARNING
and the validate MISSING detail pinned (`:201`). Monko: refused keys rebuild with a secret (`MonkoIndexShapeSpec.kt:165`),
failed restore (`:196`), stale listing (`:230`), key direction (`:251`), WARNING pinned (`:102`). B2b: removed owner
cannot remove, demoted owner (admin) cannot remove an owner or grant OWNER on add (`B2bMembersApiTest.kt:381`);
decision 3: a removed member's stale token gets 403 on `list`, back as a member it lists (`B2bMembersApiTest.kt:113`,
RED against the code before: 200).
ULTRA-00300's B4 (`E2E-Crud-ErrorMessages-Spec`) and A6 (`MonkoDriverErrorMessagesSpec`) run green on the merged tree.

Written after the code again (the merge forced the order); RED evidence is the mutants below.

Mutants, round 4 (each from a `cp` backup, `cmp` clean; karango KSP test output cleaned before each run), all RED:

| Mutant | RED |
|---|---|
| S1 Karango `describe()` adds the server message | refused-rebuild and failed-restore tests (secret in log / describe), and ULTRA-00300's B4 |
| S2 Karango adds the restore error's message | failed-restore test |
| S3 / S4 the same on Monko | Monko refused-rebuild and failed-restore tests, and ULTRA-00300's A6 (S3) |
| RT1 a refused fields rebuild stays retryable | "tried once" (no "Will retry", one 1210 line) |
| W1 / W2 the kept-index WARNING removed | the WARNING pins, each driver |
| E1 estimates compared for unique again | unique + estimates(false) test |
| T1 error 10 with other fields rebuilds | TTL explicit-name test |
| G1 not-restorable guard removed | geo index test |
| R7 success-path own-name guard removed | `foo` case (`Ensured`) |
| K1 Monko key direction ignored | key direction test |
| RR2 Monko re-read before the drop ignored | stale-listing test (the first variant, RR, did not compile and was replaced) |
| CA / CC / CR add / change roles / remove back to token roles | the stale-token cases of each route (CA 5, CC 3, CR 5 failures) |
| LIST `list` trusts the token | the list stale-token test (the other failures are its cascade: single@ stays removed) |

### Review gate round 4 (2026-11-30)

Round 4 CLEAN on both charters. Last batch:
- master merged again (`330dd9d6`, ULTRA-00060; no conflicts).
- n-1: Monko drops the stale index by its key pattern (see the drop paths above); the 27 branch is pinned
  deterministically by `MonkoIndexShapeSpec` "a re-create whose old index is already gone" (the drop by the stale
  pattern answers 27). Mutant Q3 (27 not tolerated): RED.
- n-2 / N1: `E2E-IndexShape-Spec.kt:424`, two definitions in one start: `a` (restore fails, retryable) logs
  "... putting the old index back FAILED ... (will retry)" then one final 1210 line; `b` (refused, old index back,
  final) logs exactly one 1210 line. Mutants Q1 (`retry = false`) and Q2 (re-run all definitions while any retries):
  both RED.
- n-3: the poll loops in the failed-restore tests run under `withTimeout(10.seconds)`.
- N2: Monko's failed-restore ERROR arm (`MonkoRepository.kt:82-83`) is NOT reached through `ensureIndexes()` by a
  test: Monko's `reCreate` has no wait between the drop and the create, so writing duplicates between the refused
  create and the restore is a race, not a deterministic test. The arm's input is pinned by the direct `reCreate`
  test (`restoreError` set, `describe()` codes only).
- 6: a TTL whose field (and so its default name) changed gets error 10 with no index of our name: a final Error
  with the builder's `reason` "another TTL index exists; ArangoDB allows one per collection"
  (`KarangoIndexBuilder.kt:209`, test `E2E-IndexShape-Spec.kt:293`; mutant Q4 without the reason: RED).
- 7: the stray blank line in `B2bMembersApi.kt` removed.

### Suite counts

Round-4 batch, on the tree merged with master again: `:ultra:vault:jvmTest` 306 (master's ULTRA-00060 added tests),
`:karango:core:test` 1707, `:monko:core:test` 321, `:funktor:saas:jvmTest` 58,
`:funktor-demo:server:test` 57, `:funktor:all:jvmTest` 295; 0 failures, 0 errors (XML). No docs changed in this batch.

Final run on the merged tree after the round-3 fixes, counted from `.build-claude/<module>/test-results` XML (0
failures, 0 errors everywhere): `:ultra:vault:jvmTest` 287, `:karango:core:test` 1705 (`E2E-IndexShape-Spec` 21,
`E2E-Crud-ErrorMessages-Spec` 5 incl. B4), `:monko:core:test` 321 (`MonkoIndexShapeSpec` 10,
`MonkoDriverErrorMessagesSpec` 11 incl. A6), `:funktor:saas:jvmTest` 58, `:funktor-demo:server:test` 57,
`:funktor:cluster:jvmTest` 162, `:funktor:auth:jvmTest` 322, `:funktor:logging:jvmTest` 14,
`:funktor:messaging:jvmTest` 67, `:funktor:all:jvmTest` 295 (incl. `DriverErrorsLeakE2eSpec`). Docs site builds
(119 pages). KSP trap: karango `kspCaches/test` + `generated/ksp/test` cleaned before every karango run, with
`--no-build-cache`.

### Changelog text

```
### Fixes
- karango: `validateIndexes()` compares an index by its full shape (type, fields, unique, sparse, deduplicate,
  estimates, cacheEnabled, storedValues, TTL expireAfter), not by name and fields only; a changed definition was
  reported healthy. An option a definition leaves unset counts as the ArangoDB default; estimates is not compared
  for a unique index, which ArangoDB keeps estimated. Its log names the differing options. (ULTRA-00141)
- karango: a fields rebuild the server refuses (a unique index over duplicate values, say) puts the old index back
  and logs an error instead of leaving the collection without it; a refusal is not retried within the same start;
  an index already dropped by another instance no longer fails the rebuild or `recreateIndexes()`. Logs carry
  codes only. (ULTRA-00141)

### Changed
- karango: `ensureIndexes()` keeps an index whose type or options differ from its definition and logs a warning
  naming them (it used to keep it silently); `validateIndexes()` reports it, `recreateIndexes()` rebuilds it. An
  index whose fields changed is still dropped and re-created. Compared with master: a TTL index of our name with
  other fields is kept with a warning (was an error at every start), and an index of our name with other fields
  whose type cannot be put back (geo, inverted, ...) is no longer dropped (it was). (ULTRA-00141)
- karango: `ensureIndexes()` retries only the definitions that failed for a retryable reason. (ULTRA-00141)
- funktor-demo: `B2bMembersApi` decides list, add, change roles and remove on the caller's STORED membership: a
  removed or demoted caller with a still-valid token gets 403 Forbidden where it used to succeed (list: a removed
  member can no longer read the members' names and emails until its token expires). (ULTRA-00141)

### Breaking changes
- funktor/saas, behaviour change (no compile signal): `OrgMembersStorage.add()` reactivates a removed
  (soft-deleted) membership: the retained row, same `_id`, comes back live with the given roles and branchIds, and
  the record of the removal is overwritten. It used to fail on the unique (org, userId) index. Adding a member that
  is already live throws `OrgMembersStorage.AlreadyMemberException` instead of the backend's unique-index error;
  under concurrent adds of the same pair the backend's unique error (or Arango 1200, write-write conflict) can still
  come. (ULTRA-00141, ULTRA-00142)
- karango: `KarangoIndexBuilder.EnsureResult.Kept` has `differences`, `EnsureResult.Error` has `restoredIdx`,
  `restoreError`, `retryable` and `reason`, which changes their `copy` / `componentN`. (ULTRA-00141)
```

## History

- 2026-10-21: numbered ULTRA-00141 (was `docs/tasks/20260729-karango-softdelete-unique-indexes.md`).
- 2026-11-29: approach decided by the maintainer (add() reactivates); built on `wt/vault-small`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: implemented with ULTRA-00142 on `wt/vault-small`: add() reactivates, full-shape index comparison, mutation-checked. Review gate next.
- 2026-11-29: review gate round 1 fixes (M-1 restore, M-2 self-add, MINORs); add() under Breaking.
- 2026-11-29: maintainer decisions after round 2 (detect, do not rebuild; check the caller in the DB); implemented.
- 2026-11-30: review gate round 3 fixes (master merged, codes-only describe, retry, TTL, probe, docs).
- 2026-11-30: review gate round 4 CLEAN; last batch (master merged again, Monko drop by key pattern, retry test, TTL reason).
- 2026-11-30: merged into master (4c59c42c) with ULTRA-00141/00142/00173 after a full suite on the branch
  (20 248 tests, 0 failures, 4 skipped). CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. DONE.
- 2026-11-30: DONE.
