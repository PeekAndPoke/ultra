# ULTRA-00383: reflection: ReifiedKType star projections and unresolved parameters to the upper bound

> **Status (2026-12-08): DESIGNED.** 
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

`ReifiedKType.reifyType` maps a star projection or an unresolved type parameter to non-null `Any` instead of the parameter's upper bound (nullable when the bound is). Confirmed in ULTRA-00340 run D1 (P7A-3 a/b, P7B-6, P7C-8): `Box<*>` rejects null, `NumBox<*>` with a String throws a raw `IllegalArgumentException`.

## Decide before implementing

Decided by the maintainer in ULTRA-00340 "Step E decisions" (numbers below). Needed before Slumber batch F3.

## The work

- Star projection and index -1: substitute `classifier.upperBounds.first()`, nullable when the bound is nullable or the use site is `T?`.
- Fix the KDoc of `ctorParams2Types`/`ctorFields2Types` (lists, not maps) and the fully qualified `KClass` in `ReifiedKTypeSpec` (P7A-8).
- Remove the `knownDefect` markers for P7A-3 a/b in `ultra/slumber/src/jvmTest/kotlin/adjudication/C3GenericNullabilitySpec.kt` once green.

## Acceptance

- [ ] Each item fixed or recorded as not done with a reason; a failing-then-green test per item (mutation-checked).
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5.
- [ ] CHANGELOG entry proposed for behaviour changes.

## History

- 2026-12-08: created.
