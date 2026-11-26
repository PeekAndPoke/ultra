# ULTRA-00366: Vault: OnAfterDelete hooks fire only when something was deleted

> **Status (2026-11-26): IN PROGRESS.** 

**Security-critical:** no (persistence: mutation-checked per the testing rule)

## Why this exists

`remove(entity)` fires the `OnAfterDelete` hooks whether or not anything was deleted
(`monko/core/src/main/kotlin/MonkoRepository.kt:182-186`, `karango/core/src/main/kotlin/vault/EntityRepository.kt:303-307`).
Example: two requests delete the same order at once; the second removes 0 documents but still fires the hooks, so an
"order cancelled" mail or an audit entry goes out twice. Noted during the ULTRA-00359 review (2026-11-25). Nothing in
this repo registers an `OnAfterDelete` hook; apps do.

## Decided (maintainer, 2026-11-26)

"Only when deleted, new ticket": hooks fire only when the delete removed something (`RemoveResult.count > 0`), on
both drivers, built before the release. CHANGELOG under Breaking (behaviour change, no compile signal).

## The work

- Tests first, on both backends (`MatrixTest2d` or the existing per-driver specs): removing an entity that is already
  gone fires no hook; removing a present one fires exactly once (keep ULTRA-00359's once-per-call pins); a remove
  through the `Repository<T>` interface behaves the same.
- Karango `EntityRepository.remove(entity)` and Monko `MonkoRepository.remove(entity)`: fire only when
  `result.count > 0`. Check every other remove path (by id/key, removeAll, bulk) for hooks and say in the ticket what
  each does.
- Mutants: the condition dropped, `>= 0`, on each driver.
- Docs: where the vault / karango / monko pages describe the hooks, say they fire only when something was deleted.

## Acceptance

- [ ] Tests on both backends, RED first; mutants RED; module suites green.
- [ ] Docs page and mirror true; docs build green.
- [ ] Review gate passed; CHANGELOG written by the coordinator.

## History

- 2026-11-26: created.
- 2026-11-26: decided by the maintainer; built on `wt/delete-hooks`.
