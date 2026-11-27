# ULTRA-00367: Karango: remove(idOrKey) reports count 0 only for a missing document

> **Status (2026-11-27): IN PROGRESS.** 

**Security-critical:** no (persistence: mutation-checked per the testing rule)

## Why this exists

Found by the ULTRA-00366 review (2026-11-26); the unresolved half of ULTRA-00140 C8. Karango's
`EntityRepository.remove(idOrKey)` (`karango/core/src/main/kotlin/vault/EntityRepository.kt:334-342`) catches every
`KarangoQueryException` and reports `RemoveResult(count = 0)`. `KarangoDriver.kt:142-151` wraps every
`ArangoDBException` from a query, so this covers document not found (1202), but also permission errors, a killed or
timed-out query (1500), a missing collection (1203), cluster timeouts and connection failures. Example: Arango
commits the delete, the connection drops before the answer arrives; `remove(entity)` returns count 0 without an
exception, so since ULTRA-00366 the `OnAfterDelete` hook is skipped for a document that is gone, and the caller
thinks nothing happened. Monko throws in the same case.

## Decided (maintainer, 2026-11-26)

"Catch only not-found": count 0 only for 1202 (document not found) and 1200 (write-write conflict: a concurrent
delete won); every other error is rethrown, as on Monko. A contract change of `remove(idOrKey)` (and so of
`remove(entity)` and `remove(entities)` if they go through it): CHANGELOG under Breaking. Built on `wt/delete-hooks`
with ULTRA-00366, before the release.

## The work

- Tests first against Arango: a missing document gives count 0 and no exception; a concurrent delete (or a forced
  1200) gives count 0; another query error (e.g. a missing collection 1203, or an error injected through a test hook if
  a real one cannot be produced) throws; the hook rules of ULTRA-00366 still hold.
- Narrow the catch to `errorNum` 1202 and 1200 (read the cause chain the driver builds); rethrow the rest. Check
  every other place in karango that maps a query exception to a quiet result and list it in the ticket (fix only
  what the decision covers; report the rest).
- KDoc of `RemoveResult` (`ultra/vault/src/jvmMain/kotlin/results.kt:6-7`) and of the remove methods; docs pages and
  mirrors (vault, karango) where they describe what remove returns on errors.
- Mutants: the catch widened back, 1202 dropped, 1200 dropped.

## Acceptance

- [ ] Tests on Arango, RED first; mutants RED; karango and vault suites green.
- [ ] Docs true; docs build green.
- [ ] Review gate passed; CHANGELOG written by the coordinator; ULTRA-00140 C8 marked resolved.

## History

- 2026-11-27: created.
- 2026-11-26: decided by the maintainer; built on `wt/delete-hooks` with ULTRA-00366.
