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

- [ ] Each KDoc true against the code; docs pages and mirrors checked for the same statements.
- [ ] The RefCodec message has a test.

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-11-30: IN PROGRESS.
