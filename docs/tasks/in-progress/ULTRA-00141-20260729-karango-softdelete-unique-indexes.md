# ULTRA-00141: Karango: exclude soft-deleted rows from unique indexes

> **Status (2026-11-29): IN PROGRESS.**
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

- [ ] Confirm what ArangoDB (version in use) actually supports for conditional/partial indexes
- [ ] `matches()` and `createHelper` compare the full index shape, not just name + fields
- [ ] `validateIndexes()` reports a sparse/unique mismatch as unhealthy
- [ ] `KarangoIndexBuilder` can declare a sparse unique index first-class
- [ ] `KarangoOrgMembersRepo` excludes soft-deleted rows from its unique index
- [ ] Invert `OrgMembersStorageBaseSpec.kt:127` — re-adding a soft-deleted member must SUCCEED
- [ ] Audit `KarangoOrgsRepo.kt:37` and any other `unique(true)` for the same exposure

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

## History

- 2026-10-21: numbered ULTRA-00141 (was `docs/tasks/20260729-karango-softdelete-unique-indexes.md`).
- 2026-11-29: approach decided by the maintainer (add() reactivates); built on `wt/vault-small`.
- 2026-11-29: IN PROGRESS.
