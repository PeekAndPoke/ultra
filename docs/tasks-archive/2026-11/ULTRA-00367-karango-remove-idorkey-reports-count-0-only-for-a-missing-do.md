# ULTRA-00367: Karango: remove(idOrKey) reports count 0 only for a missing document

> **Status (2026-11-27): DONE.** Gate PASS in round 1; merged into master (4288a7c8) with ULTRA-00366; full suite on the branch 20 012 tests, 0 failures.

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

### Revised (maintainer, 2026-11-27)

"Throw on 1200". Only 1202 (document not found) gives count 0; 1200 throws, so the caller sees that the delete did
not happen and can retry, as on Monko. Reason (from the first build): the 1200 Arango actually reports here is
"timeout waiting to lock key", meaning another transaction holds the document; that holder may be an update, or may
abort, so the document can still be there after a quiet count 0. This revision supersedes "and 1200" above.

### Revised (maintainer, 2026-11-27): empty key

"Count 0, like Monko". An EMPTY key (after `ensureKey`, e.g. `""` or `"collection/"`) gives count 0 on Karango, as
on Monko: it can never match a document. Built narrowly: checked before the query; 1205 is NOT added to the quiet
set, since 1205 can mean other illegal identifiers. `remove(entity)` follows (no hook, count 0).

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

## Implementation notes

- `karango/core/src/main/kotlin/vault/EntityRepository.kt:351-368`: `remove(idOrKey)` computes `ensureKey` once;
  an empty key returns `RemoveResult(count = 0, query = null)` before any query (`:354-356`, empty-key decision).
  Otherwise it still catches
  `KarangoQueryException`, but returns count 0 only when the Arango `errorNum` is 1202 (`nothingRemovedErrorNums`,
  `:43`); anything else, 1200 included, is rethrown unchanged (revised decision).
- `EntityRepository.kt:46-48`: `arangoErrorNum()` walks the cause chain and takes the first `ArangoDBException` that
  carries an `errorNum`. The chain is nested: the driver's wrapper at `KarangoDriver.kt:142-151` holds an
  `ArangoDBException` (`ArangoDBException.of`) whose own cause is the `ArangoDBException` from `ResponseUtils` (seen in
  the M7 stack trace), so reading only `e.cause` is not guaranteed to hit the one with the number.
- `remove(entity)` goes through `remove(idOrKey)`, so it gets the same contract, and the ULTRA-00366 rule (hooks only
  when count > 0) holds: a thrown error fires no hook.
- KDoc: `remove(idOrKey)` (`:343-348`, names 1200 as thrown and retryable), `remove(entity)` (`:309-314`),
  `remove(entities)` (`:324-328`), `RemoveResult` (`ultra/vault/src/jvmMain/kotlin/results.kt:6-7`: count 0 means
  no document matched).
- Docs: `vault/repository.astro` and `llms/vault.md` (what a remove returns, count 0 meaning, errors thrown);
  `karango/repositories.astro` and `llms/karango.md` (1202 gives count 0, the rest is thrown as
  `KarangoQueryException`, 1200 included and retryable, `remove(entities)` skips). Neither page described remove errors before.
- Callers: no test in karango, vault or the full suite relied on the silent 0, with 1200 quiet or thrown (see
  counts). funktor's own
  `KarangoQueryException` handlers (`KarangoAuthRecordsRepo.kt:242` 1200 retry, `KarangoGlobalLocksRepo.kt:113` 1200,
  `KarangoBackgroundJobsQueueRepo.kt:143` 1210) already read the `errorNum` and are unaffected.

### Other quiet catches in karango (reported, not changed)

| Where | What it does | Note |
|---|---|---|
| `EntityRepository.kt:329-339` `remove(entities)` | AQL `REMOVE ... OPTIONS { ignoreErrors: true }`: a document that cannot be removed is skipped and not counted | Not through `remove(idOrKey)`; any per-document error (not only 1200/1202) is silent. Query-level errors (e.g. 1203) still throw. Now documented. |
| `EntityRepository.kt:249` `recreateIndexes()` | logs a failed `deleteIndex` and continues | admin path, logged |
| `KarangoIndexBuilder.kt:132`, `:163` | an index error becomes `EnsureResult.Error` (1005 name clash recovers) | an explicit result, not a silent one |
| `utils/ArangoDbRequestUtils.kt:40` explain | returns `"ERROR: <stack trace>"` as the explain text | debug output only |
| `aql/printer.kt:36` `render` | degrades a bind value to raw JSON or `toString()` | debug printer, by design |
| `ultra/vault Repository.kt:266` `tryInsert` (applies to Karango) | swallows every `Throwable`, returns null | documented in its KDoc; vault, not karango |

### Observation for the maintainer (raised in the first build, now decided)

The forced 1200 in the test is Arango's "timeout waiting to lock key": another transaction held the document. Under
the first decision that was count 0, although the holder need not be a delete (an update, or an abort, leaves the
document in place). The maintainer revised the decision on 2026-11-27: 1200 throws (see Decided).

## Test evidence

- New `karango/core/src/test/kotlin/e2e/crud/E2E-Crud-RemoveErrors-Spec.kt`, against the worktree's Arango, no test
  hook needed; every error is a real Arango error:
  - `:80` missing document (1202): `remove(idOrKey)` and `remove(entity)` give count 0, no exception, no hook.
  - `:91` empty key: `remove("")`, `remove("test-persons/")` and `remove(Stored(..., _id = "test-persons/"))` give
    count 0, no exception, no hook; the real document stays. RED before the check: 1 failed, thrown
    `KarangoQueryException` "Error: 1205 - AQL: illegal document identifier".
  - `:103` lock conflict (1200): a stream transaction deletes the document and stays open; `remove(idOrKey)` and
    `remove(entity)` from outside both THROW `KarangoQueryException` with `errorNum` 1200, no hook runs, and the
    document is still there outside the transaction; after the commit it is gone and a remove gives count 0 (1202).
  - `:131` connection failure (review M2): a `KarangoDriver` on 127.0.0.1:1 (nothing listens; fails in about 20 ms
    with "Cannot contact any host!", an `ArangoDBException` without `errorNum` over `ArangoDBMultipleException`):
    `remove(idOrKey)` and `remove(entity)` throw `KarangoQueryException`, `arangoErrorNum()` is null, no hook, the real
    document is untouched.
  - `:144`, `:155` other error (1203, a repository whose collection was never created): `remove(idOrKey)` and
    `remove(entity)` throw `KarangoQueryException` with `errorNum` 1203; no hook; the real document is untouched.
- ULTRA-00366 hook pins (`E2E-Crud-RemoveHook-Spec`) still green.
- RED on unchanged production code: 2 of 4 failed, both 1203 cases, "Expected exception
  io.peekandpoke.karango.KarangoQueryException but no exception was thrown". The 1202 and 1200 cases passed (the old
  catch-all already gave 0); the mutants below prove they guard the narrowed set.
- RED for the revision, on branch code 0f37bfc5 (1200 still quiet): 1 of 4 failed, the 1200 case, "Expected
  exception io.peekandpoke.karango.KarangoQueryException but no exception was thrown".
- Mutants of the first build (set {1200, 1202}; cp backup, cmp after restore):

| Mutant | Result |
|---|---|
| M5 catch widened back (always count 0) | RED, 2 failed (both 1203 cases) |
| M6 1202 dropped | RED, 4 failed (missing-document case, `E2E-Crud-Remove-Spec` "Trying to delete a non-existing", both ULTRA-00366 already-gone cases) |
| M7 1200 dropped | RED, 1 failed (concurrent-delete case; thrown: "Response: 409, Error: 1200 - AQL: timeout waiting to lock key", which also proves the test produces a real 1200) |

- Mutants of the revision (set {1202}; cp backup, cmp after restore):

| Mutant | Result |
|---|---|
| M8 1200 added back to the quiet set | RED, 1 failed (the 1200 case) |
| M9 catch widened back (always count 0) | RED, 3 failed (the 1200 case, both 1203 cases) |
| M10 1202 dropped (empty set) | RED, 5 failed (1202 case, 1200 case at its post-commit count 0, `E2E-Crud-Remove-Spec` "Trying to delete a non-existing", both ULTRA-00366 already-gone cases) |

- Mutant of the empty-key decision: M12 check removed: RED, 1 failed (the empty-key case); restored, cmp clean.
- After the empty-key decision: `:karango:core:test` 1676 tests, 0 failures, 0 errors, 0 skipped (147 files);
  `:ultra:vault:jvmTest` 287 tests, 0 failures, 0 errors, 0 skipped (25 files). Full suite (`--full-suite`, BUILD SUCCESSFUL): 75 test tasks, 20012
  tests, 0 failures, 0 errors, 4 skipped (pre-existing).
  Docs build 118 pages, no errors.
- After review round 1: `:karango:core:test` 1675 tests, 0 failures, 0 errors, 0 skipped (147 files);
  `:ultra:vault:jvmTest` 287 tests, 0 failures, 0 errors, 0 skipped (25 files). No full suite: production changed only
  in KDoc. Docs build 118 pages, no errors.
- Counts from XML, revision: `:karango:core:test` 1674 tests, 0 failures, 0 errors, 0 skipped (147 files);
  `:ultra:vault:jvmTest` 287 tests, 0 failures, 0 errors, 0 skipped (25 files). Full suite (`console/wt-gradle.sh --full-suite`, BUILD SUCCESSFUL): 75 test tasks, 20010
  tests, 0 failures, 0 errors, 4 skipped (pre-existing: funktor/core 2, kraft/addons/threejs 1, ultra/common js 1).
- First build: the full suite on 0f37bfc5 was green, 75 test tasks, 20010 tests, 0 failures, 0 errors, 4 skipped.
- Docs: `pnpm install --frozen-lockfile` and `pnpm astro build`: 118 pages, no errors.

## Changelog text

Breaking (behaviour change, no compile signal):

- Karango: `remove(idOrKey)`, and so `remove(entity)`, return count 0 only when the document is already gone (Arango
  error 1202). Every other Arango error is now thrown as `KarangoQueryException`: a lock conflict with another
  transaction (1200), a timeout, a permission error or a connection failure, as Monko does; also a missing collection
  (1203), where Monko reports 0. An empty key (e.g. `"collection/"`) gives count 0 without a query, as on Monko.
  Before, every query error was reported as count 0. Callers that relied on a quiet 0 must catch the exception; a
  1200 means the delete did not happen and may be retried. (ULTRA-00367)

## Review round 1 (2026-11-27): CLEAN

0 CRITICAL, 0 MAJOR, four MINORs:

| # | Finding | Disposition and evidence |
|---|---|---|
| M1 | Changelog text listed "a missing collection" under "as Monko does"; Monko's `deleteOne` on a missing collection returns 0 (`MonkoDriver.kt:410-418`) | Fixed: Changelog text separates it, says Monko reports 0 there |
| M2 | No test for the branch without an `errorNum`; `(e.arangoErrorNum() ?: 1202)` would make a lost connection quiet again and survive | Fixed: test `:116` with an unreachable driver. Mutant M11 `?: 1202`: RED, 1 failed (that test); restored, cmp clean |
| M3 | Run the experiment on invalid keys | Done against this worktree's Arango (`REMOVE @k IN test-persons RETURN OLD`, raw and through `repo.remove`). Codes below. Behaviour unchanged; one line added to the `remove(idOrKey)` KDoc and to `karango/repositories.astro` and `llms/karango.md` |
| M4 | `RemoveResult` KDoc: "count 0 = no document matched" contradicted `empty` being the stand-in of repositories without removal | Fixed: the class KDoc says count 0 means no document matched on Karango and Monko, and that a repository without removal returns `empty`; the `empty` KDoc is one line |

M3 codes (`ensureKey` is `substringAfter('/')`, vault `helpers.kt:12`):

| Input | `ensureKey` | Arango | `remove(idOrKey)` |
|---|---|---|---|
| `"collection/"` | `""` | 1205 illegal document identifier (400) | throws `KarangoQueryException` |
| `""` | `""` | 1205 | throws |
| `"a b"` | `"a b"` | 1202 document not found (404) | count 0 |
| `"a#b"` | `"a#b"` | 1202 | count 0 |
| `"a?b"` | `"a?b"` | 1202 | count 0 |
| `"x/y/z"` | `"y/z"` | 1202 | count 0 |

So an empty key threw 1205; keys with illegal characters (space, `#`, `?`, a second slash) are reported by Arango as
not found and give count 0. Decided by the maintainer on 2026-11-27: an empty key gives count 0 (see Decided). The
illegal-character keys are unchanged; they already give count 0 through 1202.

Build note: every edit of a karango test file needed `:karango:core:kspTestKotlin --rerun` before the test compile
(otherwise "Unresolved reference 'from'" in `E2E-OpenRangeQuery-Spec`), which is ULTRA-00368.

## Acceptance

- [x] Tests on Arango, RED first; mutants RED; karango and vault suites green.
- [x] Docs true; docs build green.
- [ ] Review gate passed; CHANGELOG written by the coordinator; ULTRA-00140 C8 marked resolved.

## History

- 2026-11-27: created.
- 2026-11-26: decided by the maintainer; built on `wt/delete-hooks` with ULTRA-00366.
- 2026-11-27: implemented on `wt/delete-hooks`: catch narrowed to 1200 and 1202, tests RED first, 3 mutants RED,
  karango, vault and full suite green, docs build green; review gate next.
- 2026-11-27: maintainer revised the decision: "Throw on 1200". Set narrowed to 1202; 1200 test now expects a
  throw (RED first), 3 mutants RED, karango, vault and full suite green, docs build green.
- 2026-11-27: review round 1 CLEAN, four MINORs fixed (Changelog text, connection-failure test with mutant M11,
  invalid-key codes 1205 and 1202 recorded and documented, `RemoveResult` KDoc).
- 2026-11-27: maintainer decided an empty key gives count 0, like Monko. Checked before the query; test RED first,
  mutant M12 RED, karango, vault and full suite green, docs build green.
- 2026-11-27: merged into master (4288a7c8); CHANGELOG written. Docs changed in the same branch: no DOCS
  follow-up needed. DONE.
- 2026-11-27: DONE.
