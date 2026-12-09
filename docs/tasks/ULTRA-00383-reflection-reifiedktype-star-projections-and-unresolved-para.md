# ULTRA-00383: reflection: ReifiedKType star projections and unresolved parameters to the upper bound

> **Status (2026-12-09): IN REVIEW.** Implemented on `wt/slumber-fixes`; review gate pending.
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

- [x] Each item fixed or recorded as not done with a reason; a failing-then-green test per item (mutation-checked).
- [ ] Module suites green via `console/wt-gradle.sh` (done); review gate per ULTRA-00340 section 5 (pending).
- [x] CHANGELOG entry proposed for behaviour changes.

## Implementation notes

`ultra/reflection/src/main/kotlin/ReifiedKType.kt`, `reifyType`:

- A type parameter without a concrete argument (a star projection in the reified type, or index -1: a parameter of
  another class, e.g. of the enclosing class of an inner class) becomes its first upper bound, reified itself. The
  bound keeps its nullability (`T` gives `Any?`, `T : Number` gives `Number`, `T : Number?` gives `Number?`); a `T?`
  use site makes it nullable (`Number?`).
- A bound that names another parameter is reified against the type's arguments: `B : List<A>` in `X<String, *>`
  gives `List<String>`.
- A recursive bound is cut with a star projection: `T : Comparable<T>` gives `Comparable<*>` (the parameters whose
  bound is being reified travel as `visiting`; a second guard in `reifyBound` returns `Any?`).
- A star projection written in a property type (`List<*>`) is still passed through unchanged.
- KDoc: the class KDoc calls `ctorParams2Types`/`ctorFields2Types` lists, not maps; the `reifyType` KDoc states the
  bound rule (P7A-8).
- `ReifiedKTypeSpec`: `kotlin.reflect.KClass` imported instead of fully qualified (P7A-8).

Items:

| ID | Result |
|---|---|
| P7A-3 (b), P7C-8, P7B-6 | FIXED. `C3NumBox<*>` with a String (also nested in `C3NumStarHolder`) is refused with an `AwakerException` by the Number awaker; markers removed; a Number still awakes |
| P7A-3 (a), P7B-6 | ReifiedKType half FIXED: `C3Box<*>` reifies `v` to `Any?` (new unmarked assertion). The Slumber end-to-end assertion stays behind a marker, re-labelled `P1A-4`: `DataClassAwaker` reads `param.type.isMarkedNullable` (the declared `T`, non-null) instead of the reified type, which is batch F3 (slumber), out of this track. Experiment: with `DataClassAwaker` testing the reified type in both `when` blocks, all six C-3 markers (the five P1A-4/P2B-4/P7A-2 ones and the two `C3Box<*>` ones) turn RED "fixed"; restored and `cmp`-checked |
| P7A-8 (ReifiedKType part) | FIXED (KDoc, FQN) |

Behaviour change for other callers of `ReifiedKType`: an unresolved parameter was non-null `Any` and is now its
bound, usually `Any?`. Callers that walk reified types (`funktor/rest` `ReflectivePathFinder`, `ultra/codegen`
`TypeWalker`, `ultra/vault` `DatabaseGraphBuilder`, `funktor/core` broker) see the bound. `TypeWalker` hands its own
type parameters as arguments (`selfType`), so its substitution is unchanged.

## Test evidence

Suites via `console/wt-gradle.sh`, one after another, counts from the XML (2026-12-09), all green:

| Task | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `:ultra:reflection:test` | 62 (`ReifiedKTypeSpec` 21, 6 new) | 0 | 0 | 0 |
| `:ultra:slumber:jvmTest` | 3030 (`C3GenericNullabilitySpec` 8) | 0 | 0 | 0 |
| `:ultra:vault:jvmTest` | 398 | 0 | 0 | 0 |
| `:ultra:codegen:test` | 331 | 0 | 0 | 0 |
| `:karango:core:test` | 1714 | 0 | 0 | 0 |
| `:monko:core:test` | 440 | 0 | 0 | 0 |
| `:funktor:rest:jvmTest` | 134 | 0 | 0 | 0 |
| `:funktor:core:jvmTest` | 789 | 0 | 0 | 2 |

Mutants (`ReifiedKType.kt`, `cp` backup, mutate, run, restore, `cmp`; counts from XML):

| Mutant | Result |
|---|---|
| M1 an unresolved parameter becomes `Any` again (the old code) | RED: reflection 6 of 62 (the six new specs), slumber 2 of 3030 (C3 `C3Box<*>` reified-type assertion, C3 `C3NumBox<*>` refusal) |
| M2 the cycle cut in the argument mapping disabled | RED: reflection 1 of 62 (recursive bound: `Comparable<Any?>` instead of `Comparable<*>`, via the second guard; no stack overflow) |
| M3 the bound used unreified | RED: reflection 2 of 62 (recursive bound, bound naming another parameter) |

## Proposed CHANGELOG

- Fixes: `ReifiedKType` reifies a star-projected or unresolved type parameter to its upper bound (nullable when the
  bound is, or at a `T?` use site) instead of non-null `Any`. Slumber: `NumBox<*>` with a non-Number is refused with
  an `AwakerException` instead of a raw `IllegalArgumentException`. (`Box<*>` with a null needs P1A-4 as well.)
- Breaking (small): callers of `ReifiedKType` see `Any?` (or the bound) where they saw `Any` for an unresolved
  parameter. No stored or wire shape changes.

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P7A-3 b, P7C-8, P7A-8 part; P7A-3 a reflection half, the rest
  waits for P1A-4 in F3); 3 mutants RED; IN REVIEW.
