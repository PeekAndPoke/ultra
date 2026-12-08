# ULTRA-00382: vault: Slumber follow-ups (Stored nullability, Ref type check, Storable)

> **Status (2026-12-08): DESIGNED.** 
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

The Slumber deep review (ULTRA-00340) found defects in ultra/vault's Slumber module, and decision 11 moves non-null enforcement into the engine. Evidence: ULTRA-00340 "Step D ledger", runs D1 and D5.

## Decide before implementing

Decided by the maintainer in ULTRA-00340 "Step E decisions" (numbers below). Depends on the Slumber batch that implements decision 11 (engine non-null).

## The work

- Decision 11: the engine refuses null for every non-null declared type; vault reads a possibly missing row as `Stored<T>?` (drivers, repositories, `StoredAwaker` stops relying on an unwrapped null). Karango and Monko callers adjust. (P7B-9, P7C-6)
- `RefCodec` checks the declared `T` of `Ref<T>` against the repository's stored type (P7B-5, P7C-5).
- A field declared `Storable<T>` either round-trips or is refused at resolution (P7B-7, P3C-1 reach).
- Decision 24: KDoc of `StoredSlumberer` says `_rev` is not written.
- `KarangoCodec`/`MonkoCodec` duplication (SURPLUS, optional).

## Acceptance

- [ ] Each item fixed or recorded as not done with a reason; a failing-then-green test per item (mutation-checked).
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5.
- [ ] CHANGELOG entry proposed for behaviour changes.

## History

- 2026-12-08: created.
