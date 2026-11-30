# ULTRA-00374: Vault KDoc corrections from the ULTRA-00140 re-verification

> **Status (2026-11-30): IN PROGRESS.**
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
- `ultra/vault/src/jvmMain/kotlin/domain.kt:217-218`: an empty `_id` equals only itself (`domain.kt:286-287`).
- `ultra/vault/src/jvmMain/kotlin/VaultHookScope.kt:40-44`: ordering (one `runHook` per entity per write, its hooks in
  a `forEach`; Karango's `batchInsert` fires one per entity, `EntityRepository.kt:570`) and capture (C7).
- RefCodec message (decided): checks at resolve time, inside the lazy resolver, before the entity cache, in this order:
  `RefCodec.kt:49` no collection prefix (no slash, or an empty prefix): "A ref id has no collection prefix"; `:53`
  unknown collection: "A ref id names the collection '<coll>', which has no repository"; `:56` empty key: "A ref id of
  the collection '<coll>' has an empty key". The key never appears. The repository check runs before the empty-key
  check, so the empty-key message only ever names a registered collection. No lookup runs for a malformed id.
  `Database.kt:159-166` gains `internal getRepositoryOrNull(name)`; `getRepository(name)` uses it, behaviour and
  message unchanged. No public API change.
- Not changed, noted: an id with more than one slash (`things/a/b`) still ends as "Referenced entity not found:
  <id>" (ULTRA-00111: such an id finds nothing), and that not-found message still quotes the whole id, the residual
  ULTRA-00300 recorded. Changing it is outside this ticket.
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
- Counts from the test-results XML:
  - `:ultra:vault:jvmTest`: 27 files, 349 tests, 0 failures, 0 errors, 0 skipped.
  - `:karango:core:test`: 150 files, 1707 tests, 0 failures, 0 errors, 0 skipped (no KSP cache trouble; no karango
    file touched).
  - `:monko:core:test`: 32 files, 332 tests, 0 failures, 0 errors, 0 skipped.
  - The vault count is from a rerun after the mutants were restored.
- Docs site: `pnpm install --frozen-lockfile`, `pnpm astro build --outDir ../.build-claude/docs-site-dist`: 119 pages,
  clean; the new sentences are in the built page and the built mirror.

### Changelog text

```
Changed
- Vault: resolving a Ref whose id is malformed now fails with a VaultException that says which part is wrong: "A ref
  id has no collection prefix", "A ref id names the collection '<name>', which has no repository", or "A ref id of
  the collection '<name>' has an empty key". Before, a missing prefix or an unknown collection gave "No repository
  with name ..." and an empty key was looked up and reported as "Referenced entity not found". The messages never
  contain the key (ULTRA-00374).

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
