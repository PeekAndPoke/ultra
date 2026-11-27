# ULTRA-00366: Vault: OnAfterDelete hooks fire only when something was deleted

> **Status (2026-11-27): DONE.** Gate PASS in round 1; merged into master (4288a7c8) with ULTRA-00367; full suite on the branch 20 012 tests, 0 failures.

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

## Implementation notes

- `monko/core/src/main/kotlin/MonkoRepository.kt:181-190`: `remove(entity)` deletes by `entity._key` and fires the
  after-delete hooks only when `result.count > 0` (`deleteOne(...).deletedCount`).
- `karango/core/src/main/kotlin/vault/EntityRepository.kt:301-312`: same guard on `remove(entity._id)`. Its count is
  the cursor count of `REMOVE ... IN repo RETURN OLD` (1 when deleted). `remove(idOrKey)` catches EVERY
  `KarangoQueryException` into `count = 0` (`EntityRepository.kt:334-342`), and `KarangoDriver.kt:142-151` wraps
  every `ArangoDBException` of a query into one, so not only a missing document (1202) but also a timeout, a
  permission error or a dropped connection after a committed delete reads as count 0 and now skips the hook.
  ULTRA-00367 narrows that catch (ULTRA-00140 C8, second half). Class KDoc (`:48-49`) now names the real hook types (the
  old `[Hooks.OnBeforeSaveHook]` etc. did not resolve) and says the after-delete hooks need a deletion.
- Both drivers still fire through the driver's `VaultHookScope`; nothing else changed.

### Every remove path and its hooks

| Path | Karango | Monko |
|---|---|---|
| `remove(entity)` (also through `Repository<T>`) | OnAfterDelete once, only if count > 0 | OnAfterDelete once, only if count > 0 |
| `remove(idOrKey)` | no hooks (`EntityRepository.kt:334`) | no hooks (`MonkoRepository.kt:177`) |
| `remove(entities: Iterable)` | no hooks (`EntityRepository.kt:317`, Karango only) | n/a |
| `removeAll()` | no hooks (`EntityRepository.kt:347`) | no hooks (`MonkoRepository.kt:227`) |
| `MonkoDriver.deleteOne / deleteMany / removeAll` | n/a | driver level, no hooks; no repository caller other than the above |
| `Repository.remove(entity)` interface default (`ultra/vault Repository.kt:324`) | overridden | overridden |

The interface default (used by repositories other than Karango and Monko) runs no hooks at all, unchanged.

## Test evidence

- Monko: `monko/core/src/test/kotlin/io/peekandpoke/monko/MonkoRepositoryRemoveHookSpec.kt` (ULTRA-00359 pins kept):
  new cases at `:89` (already gone, direct) and `:103` (already gone, through `Repository<T>`): remove once (count 1,
  hook 1), remove again (count 0, hook still 1); `:130` pins that `removeAll()` fires none.
- Karango: new `karango/core/src/test/kotlin/e2e/crud/E2E-Crud-RemoveHook-Spec.kt`, inline hook scope, two recording
  hooks: present entity fires once direct (`:31`) and through `Repository<T>` (`:43`); already gone fires none
  direct (`:55`) and through `Repository<T>` (`:68`); `remove(idOrKey)`, `remove(entities)` and `removeAll()` fire
  none (`:82`).
- Per-driver specs, not `MatrixTest2d`: the existing pins are per driver and the hook lives in each driver's
  repository.
- RED on unchanged production code: Monko 2 of 6 failed, "Collection should have size 1 but has size 2" (the second,
  0-count remove fired the hook); Karango 2 of 5 failed, "expected [1, 1] but was [2, 2]". In both, `second.count
  shouldBe 0` passed first, so the delete itself was right and only the hook was wrong.
- Mutants (each restored from a cp backup, checked with cmp):

| Mutant | Result |
|---|---|
| M1 Monko: condition dropped | RED, 2 failed (both already-gone cases) |
| M2 Monko: `count >= 0` | RED, 2 failed (both already-gone cases) |
| M3 Karango: condition dropped | RED, 2 failed (both already-gone cases) |
| M4 Karango: `count >= 0` | RED, 2 failed (both already-gone cases) |

- Suites green, counts from XML (`.build-claude/<module>/test-results/test`): `:monko:core:test` 291 tests, 0
  failures, 0 errors, 0 skipped (29 files); `:karango:core:test` 1670 tests, 0 failures, 0 errors, 0 skipped
  (146 files).
- Docs: vault (`vault/repository.astro`, `llms/vault.md`), karango (`karango/indexes-and-hooks.astro`,
  `llms/karango.md`) and monko (`monko/indexes-and-hooks.astro`, `monko/repositories.astro`, `llms/monko.md`) say
  the hooks fire only when something was deleted. `pnpm install --frozen-lockfile` and `pnpm astro build`: 118
  pages, no errors.

## Changelog text

Breaking (behaviour change, no compile signal):

- Karango and Monko: `remove(entity)` fires the `OnAfterDelete` hooks only when the delete removed something
  (`RemoveResult.count > 0`). Removing an entity that is already gone, for example the second of two concurrent
  deletes, returns count 0 and runs no hook. Before, the hooks ran on every call. Hooks that relied on running for
  a missing document must now check before deleting. (ULTRA-00366)

## Review round 1 (2026-11-26): CLEAN

0 CRITICAL, 0 MAJOR, two MINORs:

| # | Finding | Disposition |
|---|---|---|
| m1 | The implementation note said a missing document is caught into count 0; in fact every `KarangoQueryException` is (`KarangoDriver.kt:142-151` wraps every `ArangoDBException`) | Fixed: note corrected; the catch itself is narrowed in ULTRA-00367 |
| m2 | ULTRA-00140 C8 still listed the unconditional hooks as open | Fixed: C8 first half marked resolved by ULTRA-00366, second half taken by ULTRA-00367 |

## Acceptance

- [x] Tests on both backends, RED first; mutants RED; module suites green.
- [x] Docs page and mirror true; docs build green.
- [ ] Review gate passed; CHANGELOG written by the coordinator.

## History

- 2026-11-26: created.
- 2026-11-26: decided by the maintainer; built on `wt/delete-hooks`.
- 2026-11-26: implemented on both drivers, tests RED first, 4 mutants RED, suites and docs build green; review gate
  next.
- 2026-11-27: review round 1 CLEAN, two MINORs fixed (note on the Karango catch-all, ULTRA-00140 C8 pointer).
- 2026-11-27: merged into master (4288a7c8); CHANGELOG written. Docs changed in the same branch: no DOCS
  follow-up needed. DONE.
- 2026-11-27: DONE.
