# ULTRA-00142: Monko: exclude soft-deleted rows from unique indexes

> **Status (2026-11-30): DONE.** Gate CLEAN in round 4 (rounds 1-3 not clean; maintainer decisions after round 2); merged into master (4c59c42c); full suite on the branch 20 248 tests, 0 failures.
>
> **Part of:** ULTRA-00254 (Persistence epic)

**Plan:** follow-up from ULTRA-00140 (vault scan findings) → S2
**Security-critical:** no

## Problem

A soft-deleted row still occupies its unique index, so uniqueness checks treat tombstones as live.

`MonkoOrgMembersRepo.kt:40-43` declares `uniqueIndex { org; userId }` with no partial filter.
`OrgMembersStorage.remove(m)` only sets `softDelete`, so the document stays in the collection and
keeps its index entry. Re-adding a previously-removed member therefore fails with a raw
`MongoWriteException` (E11000) out of `repo.insert` — a 500 — rather than the domain outcome the rest
of the surface returns.

`OrgMembersStorageBaseSpec.kt:127` currently *pins* the broken behaviour (`shouldThrowAny { members.add(...) }`
after a remove), so that expectation has to be inverted as part of this task.

`B2bMembersApi` avoids the trap only by routing every add through `findByOrgAndUserIncludingDeleted`
(`B2bMembersApi.kt:186`). `add()` is public API — a second caller (operator surface, fixtures, an
invite job) that skips that dance breaks.

## The builder already supports this — this task is about USING it

**No `MonkoIndexBuilder` change is needed.** `UniqueIndexBuilder.partial(filter)` already exists
(`monko/core/src/main/kotlin/MonkoIndexBuilder.kt:205-215`) and `buildOptions()` already applies it as
`partialFilterExpression` (`:218-221`). Nothing in the repo uses it yet — grep for `partialFilter`
returns only the builder itself.

Ensure/validate already handle it too: `differsFrom()` compares `partialFilterExpression`
(`MonkoIndexBuilder.kt:105-107`), so a definition change is detected and the index is dropped and
re-created.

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

Recorded verbatim in ULTRA-00141 ("Decided (maintainer, 2026-11-29), after review gate round 2"). Decision 1
("Detect, don't rebuild") applies to Monko as well: "ensureIndexes() no longer drops and rebuilds an index whose
options differ. It keeps the deployed index and logs a WARNING naming the index and the differing options (both
drivers ...). validateIndexes() reports every option difference (the stricter comparison stays). Rebuilding is
explicit: recreateIndexes(), run by the operator."

The sections "Implementation" and "Review gate round 1 fixes" below describe the state before this decision where
they say a changed index is rebuilt; ULTRA-00141 "Review gate round 2 fixes" is the current state for both drivers,
including which paths still drop.

## Spec

Ticked against the decision above; items it dropped are struck, not done.

- [ ] ~~`MonkoOrgMembersRepo` unique index gains a partial filter~~ (dropped: `add()` reactivates)
- [ ] ~~Decide and document the filter shape~~ (dropped with it)
- [x] Invert `OrgMembersStorageBaseSpec.kt:127`: re-adding a soft-deleted member SUCCEEDS
- [x] Audit every other `uniqueIndex { }`: `Organisation` is not `SoftDeletable`; `OrgMember` is the only
      `SoftDeletable` entity with a unique index.
- [x] A changed definition on an existing database: `validateIndexes()` reports it; `ensureIndexes()` re-creates it
      only when its key NAMES changed, otherwise keeps it with a warning (maintainer decision 1); `recreateIndexes()`
      rebuilds it (`MonkoIndexShapeSpec`)

## Careful with

**MongoDB will not build a partial unique index if existing data violates it.** A database that
already holds a live row plus a soft-deleted duplicate will fail index creation, and
`MonkoRepository.ensureIndexes()` only logs a warning (`MonkoRepository.kt:70-72`) — so the index
silently ends up missing rather than the deploy failing. Decide whether that needs a migration step
or a louder failure.

## Test evidence

- [ ] Unit: builder emits the expected `partialFilterExpression`
- [ ] End-to-end against a real MongoDB: add → remove → re-add the same member succeeds, and adding a
      duplicate of a LIVE member still fails
- [ ] Mutation-check: drop the partial filter → the re-add test must fail
- [ ] `./gradlew :monko:core:test :funktor:saas:jvmTest :funktor-demo:server:test`

## Implementation (2026-11-29, `wt/vault-small`)

The `add()` reactivation, the B2bMembersApi simplification, the race analysis and the saas tests are shared with
ULTRA-00141 and recorded there ("Implementation"). This ticket holds the Monko index half.

### `MonkoIndexBuilder` (`monko/core/src/main/kotlin/MonkoIndexBuilder.kt`)

- `matches()` (`:96`) compared the NAME only, so `validateIndexes()` reported an index healthy whatever its shape.
  It now also requires `!differsFrom()`, the comparison `ensureIndexes()` already used.
- `differsFrom()` (`:106`) did not compare the TTL: a changed `expireAfter` got error 85 (IndexOptionsConflict),
  was judged equal, and was Kept. It now compares `expireAfterSeconds` (`:116`), as a `Number`, since the server may
  store an int or a long (`:119`). An absent `unique` / `sparse` stays `false`: MongoDB 8.2 stores no `false` flag (observed).
- Found on the way, confirmed by an experiment (M9 below): the codec registry `differsFrom` used
  (`DocumentCodecProvider` only) cannot encode a partial filter holding a String, so for any index with a partial
  filter (`MonkoBackgroundJobsQueueRepo`'s `unique-dedupeKey`) a name conflict threw
  `CodecConfigurationException` out of the catch block of `create()`, i.e. out of `ensureIndexes()`. It now uses
  `MongoClientSettings.getDefaultCodecRegistry()` (`:42`).

### Rollout check: would an existing database rebuild anything on upgrade? No.

- Unchanged definitions never reach `differsFrom()` in `ensureIndexes()`: MongoDB accepts an identical spec without
  error. The only new rebuild trigger there is a changed TTL; every TTL declared is `expireAfter(0)` and every TTL
  index found on the local server (read-only, all databases, 50 TTL indexes) has `expireAfterSeconds: 0`.
- `validateIndexes()` gets stricter. All 322 indexes on the local server have one of the shapes `{key, name}`,
  `{.., unique: true}`, `{.., expireAfterSeconds: 0}`, `{.., unique: true, partialFilterExpression}`, which match the
  declarations. A temporary `funktor/cluster` probe (funktor cluster on Monko: 8 repositories, 9 indexes including
  the partial-filter one) ran ensure twice and `validateIndexes()`: `$indexStats` `since` unchanged (no rebuild), no
  missing, no excess. (Probe not committed.)

### Test evidence

- `monko/core/src/test/kotlin/io/peekandpoke/monko/MonkoIndexBuilderSpec.kt` "matches": 6 new cases (unique either
  way, sparse with an absent flag, partial filter, TTL as int and long, keys).
- `monko/core/src/test/kotlin/io/peekandpoke/monko/MonkoIndexShapeSpec.kt` (new, real MongoDB): a definition made
  unique and one with another TTL are reported by `validateIndexes()` and `ReCreated` on a pre-existing collection;
  every shape in use (persistent, compound, unique, unique + sparse, unique + partial filter, TTL) is kept
  (`Ensured` twice, healthy, no excess).

RED before the fix: 8 failures (6 unit `expected false but was true`; e2e: the changed index listed as healthy,
the TTL change not listed as missing).

Mutants (each restored from a `cp` backup, `cmp` clean):

| Mutant | Result |
|---|---|
| M4 `matches()` back to name only | RED: 8 (6 unit, both rebuild e2e) |
| M5 TTL comparison removed from `differsFrom()` | RED: 2 (TTL unit, TTL e2e) |
| M6 absent unique / sparse no longer `false` | RED: 7, incl. "unchanged definitions ... are kept" |
| M9 old registry (`DocumentCodecProvider` only) | RED: 2, `CodecConfigurationException` (partial-filter unit, kept e2e) |

### Review gate round 1 fixes (2026-11-29)

Recorded in full in ULTRA-00141 ("Review gate round 1 fixes"); the Monko parts:

- **M-1:** `reCreate` (`MonkoIndexBuilder.kt:159`, extracted from `create()`) drops the old index; when MongoDB
  refuses the new one (E11000 over duplicates), it puts the old one back from its own spec, verbatim but `v` / `ns`
  (`createIndexes` command, `:177`), and returns `EnsureResult.Error` with `restoredIndex` or `restoreError`;
  `describe()` (`:232`) names both, `MonkoRepository.ensureIndexes()` logs it. After a successful create the index is
  read back; a shape that still differs is an Error.
- **Concurrent starts:** a drop that finds the index gone (27 IndexNotFound, `:45`) counts as dropped; another drop
  error is an Error. The work in `create()`'s catch block has its own try (`:146`), so nothing there is thrown.
- **m-5 (docs):** a renamed index on the same key pattern is refused by MongoDB (IndexOptionsConflict), it does not
  "leave the old one"; use `recreateIndexes()`. Plus the refused-rebuild sentence.
- Tests: `MonkoIndexShapeSpec.kt:111` (refused rebuild: Error with `restoredIndex`, old index still there after
  `ensureIndexes()`, validate reports the new one missing; RED before: `restoredIndex` null) and `:139` (re-create
  with a stale spec, index already dropped: ReCreated; RED before: `MongoCommandException 27` thrown).
- Mutants: see ULTRA-00141.

### Review gate round 2 fixes (2026-11-29)

- `MonkoIndexBuilder.create()` (`:142`): same keys means `Kept` with `differences` (`:230`), a WARNING in
  `MonkoRepository.kt:67`; other keys (`:157`) means `reCreate()` (`:175`, restore on refusal, `restore()` `:203`).
  Behaviour change against the code before this track: a changed unique / sparse / partial filter used to be rebuilt
  automatically; now it is kept with a warning, and `recreateIndexes()` rebuilds it.
- `recreateIndexes()` (`MonkoRepository.kt:127`): under `NonCancellable`, 27 on a drop counts as dropped; a
  definition MongoDB refuses is then missing (warning logged, nothing put back).
- Tests and mutants: see ULTRA-00141 ("Review gate round 2 fixes").

### Review gate round 3 fixes (2026-11-30)

Recorded in ULTRA-00141 ("Review gate round 3 fixes"); the Monko parts: `describe()` prints class and code only
(`MonkoIndexBuilder.kt:270`, ULTRA-00300), a failed restore logged as an ERROR (`MonkoRepository.kt:79`);
`recreateIndexes()` (`MonkoRepository.kt:129`) logs a non-27 drop error and goes on, `ensureIndexes()` in `finally`;
`reCreate` (`:183`) reads the index again right before the drop; keys are compared with their direction / kind
(`keysOf`, `:138`): another direction is reported and kept, only other key names rebuild.

Suite counts: see ULTRA-00141 "Suite counts".

### Changelog text

```
### Fixes
- monko: `validateIndexes()` compares an index by name AND shape (keys, unique, sparse, partial filter, TTL); it
  compared the name only, so a changed index was reported healthy. (ULTRA-00142)
- monko: `ensureIndexes()` no longer throws `CodecConfigurationException` when an index with a partial filter
  clashes by name with an existing one. (ULTRA-00142)
- monko: a keys rebuild MongoDB refuses (a unique index over duplicate values, say) puts the old index back instead
  of leaving the collection without it; an index already dropped by another instance no longer fails the rebuild,
  and `recreateIndexes()` logs a failed drop and goes on. Logs carry the class and code only. (ULTRA-00142)

### Breaking changes
- monko, behaviour change (no compile signal): `ensureIndexes()` keeps an index whose unique, sparse, partial filter,
  TTL or key direction differ from its definition and logs a warning naming them; a tightened unique, sparse or
  partial filter is no longer applied at start (it used to be dropped and rebuilt). `validateIndexes()` reports it,
  `recreateIndexes()` rebuilds it. Only other key NAMES are still rebuilt by `ensureIndexes()`. (ULTRA-00142)
- monko: `MonkoIndexBuilder.EnsureResult.Kept` has `differences`, `EnsureResult.Error` has `restoredIndex` and
  `restoreError`, which changes their `copy` / `componentN`. (ULTRA-00142)
```

The `OrgMembersStorage.add()` entry is in ULTRA-00141 (one entry for both).

## History

- 2026-10-21: numbered ULTRA-00142 (was `docs/tasks/20260729-monko-softdelete-unique-indexes.md`).
- 2026-11-29: approach decided by the maintainer (add() reactivates); built on `wt/vault-small`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: implemented with ULTRA-00141 on `wt/vault-small`: Monko matches() compares the shape, TTL compared, codec registry fixed; mutation-checked. Review gate next.
- 2026-11-29: review gate round 1 fixes (M-1 restore, IndexNotFound, catch-block try, docs m-5).
- 2026-11-29: maintainer decision 1 after round 2 (detect, do not rebuild) implemented for Monko.
- 2026-11-30: review gate round 3 fixes for Monko (codes-only describe, re-read before drop, key direction, recreate).
- 2026-11-30: review gate round 4 CLEAN; Monko reCreate drops the stale index by its key pattern (27 pinned), see ULTRA-00141.
- 2026-11-30: merged into master (4c59c42c) with ULTRA-00141/00142/00173 after a full suite on the branch
  (20 248 tests, 0 failures, 4 skipped). CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. DONE.
- 2026-11-30: DONE.
