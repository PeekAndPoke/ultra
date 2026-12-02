# ULTRA-00374: Vault KDoc corrections from the ULTRA-00140 re-verification

> **Status (2026-12-02): DONE.** Gate CLEAN in round 2 (round 1: 1 MAJOR, fixed); merged into master (78b6bc9a); full suite on the branch 20 454 tests, 0 failures.
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

From the ULTRA-00140 re-verification against master d76f8dd0 (2026-11-30, read-only reviewer, spot-checked by the coordinator). KDoc that is factually wrong or missing; plus one decided message improvement.

## The work

- `ultra/vault/src/jvmMain/kotlin/slumber/StoredSlumberer.kt:15-16`: says a fresh `Ref.eager` caches nothing until
  the first resolve; wrong since ULTRA-00140 A1.
- `slumber/RefCodec.kt:17-21`: says a null propagates silently and the enclosing class awakes to null; wrong since Q6
  (Ref is wrapped, a non-null Ref raises an AwakerException with the path).
- `Cursor.kt:71`: "The time the query took" while `NullQueryProfiler` makes it 0.0 (say so; ULTRA-00375 fills Monko's).
- `domain.kt:217-218` (Ref): equality "based on `_id` only" but an empty `_id` is equal only to itself.
- `VaultHookScope` interface: one sentence on ordering (hooks of one operation are ordered; deferred hooks of different
  operations are not, C6) and one on capture (a deferred hook captures the repository, its driver, codec and entity
  cache of the finished request, and records into that request's profiler, C7).
- `RefCodec` (decided): a malformed ref id fails at resolve time with a clear message (which part is wrong, no value
  from the id beyond what the decided id rules allow), instead of "No repository with name".

## Acceptance

- [x] Each KDoc true against the code; docs pages and mirrors checked for the same statements.
- [x] The RefCodec message has a test.

## Implementation notes

Each item re-read against master 963c0ec4 (after ULTRA-00111, 00060, 00103) before editing; all five were still false
or missing.

- `ultra/vault/src/jvmMain/kotlin/slumber/StoredSlumberer.kt:14-16`: a `Ref.eager` holds its value from the start
  (pre-seeded since ULTRA-00140 A1); only an unresolved lazy `Ref` throws.
- `ultra/vault/src/jvmMain/kotlin/slumber/RefCodec.kt:17-19`: the null is wrapped for a non-nullable `Ref`
  (`VaultSlumberModule.kt:40`, Q6) and becomes an `AwakerException` naming the path; a nullable `Ref?` awakes to null.
  `:21-24` lists the resolve-time failures.
- `ultra/vault/src/jvmMain/kotlin/Cursor.kt:71-76`: `timeMs` comes from the query profiler and is 0.0 unless
  `VaultConfig.profile` is on; Monko's cursor (`MonkoDriver.kt:602`, no `_timeMs`) and the in-memory cursors always
  report 0.0 today. ULTRA-00375 changes Monko; the KDoc then needs its Monko sentence updated.
- `ultra/vault/src/jvmMain/kotlin/domain.kt:217-218`: an empty `_id` equals only itself (`domain.kt:290-291`).
- `ultra/vault/src/jvmMain/kotlin/VaultHookScope.kt:40-44`: ordering (one `runHook` per entity per write, its hooks in
  a `forEach`; Karango's `batchInsert` fires one per entity, `EntityRepository.kt:570`) and capture (C7).
- RefCodec message (decided): checks at resolve time, inside the lazy resolver, before the entity cache, in this order:
  `RefCodec.kt:49` no collection prefix (no slash, or an empty prefix): "A ref id has no collection prefix"; `:53`
  unknown collection: "A ref id names the collection '<coll>', which has no repository"; `:57-58` empty key: "A ref id of
  the collection '<coll>' has an empty key". The key never appears. The repository check runs before the empty-key
  check, so the empty-key message only ever names a registered collection. No lookup runs for a malformed id.
  `Database.kt:159-166` gains `internal getRepositoryOrNull(name)`; `getRepository(name)` uses it, behaviour and
  message unchanged. No public API change.
- Round 1 fixes (gate round 1: 1 MAJOR, 4 MINOR):
  - MAJOR: an id with a slash in its key (`things/secret/token`, `things//`) passed the three checks and ended as
    "Referenced entity not found: <id>", quoting the key. Fourth check `RefCodec.kt:61-64`, after the empty key:
    "A ref id of the collection '<coll>' has a slash in its key". ULTRA-00111 made such ids malformed, so this stays
    inside the decided item. A Ref to a legacy Monko slash-key document was "not found" before and is refused now;
    ULTRA-00111 already had findById return null for it. KDoc `RefCodec.kt:21-27` now says exactly what each message
    names, in check order.
  - Kept, decided: the not-found message for a WELL-FORMED id without a document still quotes the whole id
    ("Referenced entity not found: <id>"), the leftover ULTRA-00300 recorded. The KDoc states it.
    **Decided (maintainer, 2026-12-02), gate round 2 MINOR 1: "Keep both (Recommended)":** the not-found message keeps
    quoting a well-formed id and the unknown-collection message keeps quoting the prefix, as ULTRA-00300 accepted.
  - m3: `domain.kt:259-266` `Ref.valueInternal` checks `_cached` itself, not its value, so `Ref.eager(null, ...)` of a
    nullable T holds its null (it threw "not yet resolved"), and so does a lazy Ref resolved to a null value. This makes
    the `StoredSlumberer.kt:14-16` and `Ref.eager` (`domain.kt:241`) KDoc true. `Ref._key` KDoc (`domain.kt:281-284`)
    now says a RefCodec ref refuses a several-slash id.
  - Docs: the storable page and the mirror list the slash in the key among the resolve errors.
- Docs: `storable.astro:156-162` and mirror `vault.md:127-133` (resolve errors; Ref equality, the mirror had no
  equality line and now matches the page); `repository.astro:159-161` and mirror `vault.md:257-259` (deferred hook
  ordering). The Cursor page and mirror (`timeMs`) were already true. Capture (C7) stays in KDoc only.

## Test evidence

- RED first: three new cases in `ultra/vault/src/jvmTest/kotlin/slumber/RefCodecSpec.kt:110-144`, run against the
  unchanged code: RefCodecSpec 14 tests, 3 failures, for the right reasons: "expected A ref id has no collection
  prefix but was No repository with name 'abc123' was found"; "expected A ref id names the collection 'nowhere', ...
  but was No repository with name 'nowhere' was found"; empty key: "Expected exception VaultException but no
  exception was thrown" (the test repository answered the lookup).
- Mutants (cp backup, restored, `cmp` identical, one at a time): M1 prefix check off: 1 failure (prefix case); M2
  `getRepositoryOrNull` back to `getRepository`: 1 failure (unknown collection); M3 empty-key check off: 1 failure
  (empty key). All killed.
- Round 1, RED first on the round-0 code: `RefCodecSpec` 17 tests, 2 failures (the slash-in-key test and the
  cache test's `test_things/a/b` case: "Expected exception VaultException but no exception was thrown", the test
  repository answered the lookup); `StorableSpec` 53 tests, 2 failures ("Ref(c/1) not yet resolved" for the eager and
  the resolved-lazy null). New tests: `RefCodecSpec.kt:145-185` (slash in key, two shapes, key absent from the
  message; `nowhere/` reports the repository first; malformed ids refused with a pre-seeded entity cache),
  `StorableSpec.kt:161-180`.
- Round 1 mutants (cp backup, restored, `cmp` identical, one at a time): N1 slash check off: RefCodecSpec 2 failures;
  N2 all checks moved into the cache provider: 1 failure (cache test); N3 empty-key check before the repository check:
  1 failure (`nowhere/`); N4 `valueInternal` back to `_cached?.valueInternal ?: throw`: StorableSpec 2 failures. All
  killed.
- e2e (m4): `funktor/all/src/jvmTest/kotlin/ForeignIdLookupE2eSpec.kt:442-466`, matrixTest2d over KARANGO/MONKO x
  `FidRefId` (`things/`, `things/<k>/x` with k stored, `things//`): awakes a `FidRefHolder` document, asserts the exact
  message and that the key is absent. The databases were down at first (2026-12-02); the maintainer started them.
  RED against the round-0 `RefCodec.kt` (content of d2fc4caa written over it, cp backup, restored, `cmp` identical):
  `ForeignIdLookupE2eSpec` 127 tests, 4 failures, the SEVERAL_SLASHES and DOUBLE_SLASH cases on both backends:
  "expected A ref id of the collection 'foreign_ids_ka_things' has a slash in its key but was Referenced entity not
  found: foreign_ids_ka_things/k-...", i.e. the key quoted. EMPTY_KEY passed there, as round 0 already checked it.
  Green after: 127 tests, 0 failures; the six new cases are in the XML.
- Counts from the test-results XML:
  - `:ultra:vault:jvmTest` (round 1, after the mutants were restored): 27 files, 355 tests, 0 failures, 0 errors,
    0 skipped. Round 0: 349.
  - Round 1 compile of `:funktor:all:compileTestKotlinJvm`, `:karango:core:compileTestKotlin`,
    `:monko:core:compileTestKotlin`: no `e:`.
  - Round 1 `:funktor:all:jvmTest`: 35 files, 431 tests, 0 failures, 0 errors, 0 skipped.
  - Round 1 `:karango:core:test`: 150 files, 1707 tests, 0 failures, 0 errors, 0 skipped (no KSP cache trouble).
  - Round 1 `:monko:core:test`: 32 files, 332 tests, 0 failures, 0 errors, 0 skipped.
  - Round 0 `:karango:core:test`: 150 files, 1707 tests, 0 failures, 0 errors, 0 skipped (no KSP cache trouble; no karango
    file touched).
  - Round 0 `:monko:core:test`: 32 files, 332 tests, 0 failures, 0 errors, 0 skipped.
- Docs site: `pnpm install --frozen-lockfile`, `pnpm astro build --outDir ../.build-claude/docs-site-dist`: 119 pages,
  clean, in both rounds; the new sentences are in the built page and the built mirror.

### Changelog text

```
Changed
- Vault: resolving a Ref whose id is malformed now fails with a VaultException that says which part is wrong: "A ref
  id has no collection prefix", "A ref id names the collection '<name>', which has no repository", "A ref id of the
  collection '<name>' has an empty key" or "A ref id of the collection '<name>' has a slash in its key". Before, a
  missing prefix or an unknown collection gave "No repository with name ...", and an empty key or a key with a slash
  was looked up and reported as "Referenced entity not found: <id>", quoting the key. These messages never contain the
  key; a well-formed id without a document still gives "Referenced entity not found: <id>" (ULTRA-00374).

Fixed
- Vault: Ref.eager(null, ...) of a nullable type, and a lazy Ref resolved to a null value, now hold that null; asStored
  and asRef threw "Ref(...) not yet resolved" (ULTRA-00374).

Docs
- Vault: KDoc corrected for StoredSlumberer (a Ref.eager holds its value from the start), RefCodec (a null for a
  non-nullable Ref is an AwakerException with the path), Cursor.timeMs (0.0 unless profiling is on; always 0.0 with
  Monko), Ref equality (an empty _id equals only itself) and VaultHookScope (ordering of deferred hooks, and what a
  deferred hook captures). Docs pages and LLM mirror: Ref resolve errors, Ref equality, deferred hook ordering.
```

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented on wt/vault-kdoc: five KDoc items, the RefCodec message (RED first, 3 mutants killed),
  docs page and mirror; vault, karango and monko suites green. Status stays IN PROGRESS for the review gate.
- 2026-12-02: gate round 1 fixes: slash-in-key check (MAJOR), cache-placement and order tests, Ref.eager(null) fix,
  MatrixTest2d e2e for malformed ref ids (compiles; not run, databases down). 4 mutants killed. Status stays IN
  PROGRESS for round 2.
- 2026-12-02: databases up; e2e RED against the round-0 RefCodec (4 failures), then `:funktor:all:jvmTest`,
  `:karango:core:test`, `:monko:core:test` green. Status stays IN PROGRESS for round 2.
- 2026-12-02: gate round 2 CLEAN. MINOR 1 decided by the maintainer ("Keep both (Recommended)"), recorded above; e2e
  key assertion limited to SEVERAL_SLASHES; stale line references updated; master merged. Status stays IN PROGRESS
  until the coordinator merges.
- 2026-12-02: merged into master (78b6bc9a) after a full suite on the branch (20 454 tests, 0 failures, 4 skipped);
  CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. The unbounded miss cache found by round 2 is
  ULTRA-00377. DONE.
- 2026-12-02: DONE.
