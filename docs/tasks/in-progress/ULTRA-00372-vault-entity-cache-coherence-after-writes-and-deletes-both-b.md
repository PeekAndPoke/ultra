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

- [ ] `MatrixTest2d` e2e: resolve a Ref, save / delete / insert, resolve another Ref with the same id: the second
      sees the write, on both backends. RED first.
- [ ] Mutation-checked (persistence).

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-11-30: IN PROGRESS.
