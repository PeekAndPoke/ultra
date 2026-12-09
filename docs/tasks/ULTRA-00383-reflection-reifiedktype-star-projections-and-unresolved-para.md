# ULTRA-00383: reflection: ReifiedKType star projections and unresolved parameters to the upper bound

> **Status (2026-12-09): IN REVIEW.** Implemented on `wt/slumber-fixes`; gate round 1 not clean (1 MAJOR), fixed; round 2
> pending. Must not reach master before P1A-4 (ULTRA-00340 F3).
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

- A type parameter without a concrete argument (a star projection in the reified type) becomes its upper bound,
  reified itself. A parameter of an enclosing class (inner classes) is resolved from the outer arguments, which the
  type lists after its own (round 1, R1-4). With several bounds the class bound is taken, else the first (R1-2). The
  bound keeps its nullability (`T` gives `Any?`, `T : Number` gives `Number`, `T : Number?` gives `Number?`); a `T?`
  use site makes it nullable (`Number?`).
- A bound that names another parameter is reified against the type's arguments: `B : List<A>` in `X<String, *>`
  gives `List<String>`.
- A recursive bound is cut with a star projection: `T : Comparable<T>` gives `Comparable<*>`, also when the cycle
  closes through another parameter's bound (R1-3); at the top level a cycle gives `Any?`.
- Slumber (round 1, R1-1, coordinator decision to be confirmed by the maintainer): when no module has an awaker for
  an interface or abstract non-sealed class (not a collection or map), `SlumberConfig.getAwaker` uses
  `InstanceOfAwaker`: the raw value is accepted only when it is an instance of the class. This keeps star-projected
  types with such bounds (`Comparable<*>`, `CharSequence`) readable, and closes C6 "declared CharSequence" and C2 B7.
- **Must not reach master before P1A-4 (F3)** (R1-5): until then `Doc(val box: C3Box<*>?)` with a stored
  `{box: {v: null}}` reads as `Doc(null)` silently; pinned under a P1A-4 marker in C3.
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
bound, usually `Any?` (an enclosing-class parameter now its outer argument). Callers that walk reified types (`funktor/rest` `ReflectivePathFinder`, `ultra/codegen`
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

## Review record: the LEDGER

Round 1 (2026-12-09, with decisions 38/39): NOT clean, 1 MAJOR. Each claim verified with a test before the fix.

Round 1 fix mutants (`cp` backup, mutate, run, restore, `cmp`; counts from XML), all RED:

| Mutant | Result |
|---|---|
| R1-1 no fallback (`forType` returns null) | slumber 5 of 3034 (both R1-1 specs, C6 CharSequence, both C2 B7 specs) |
| R1-1b no instance check (raw pass-through) | slumber 1 of 3034 (R1-1 refusal) |
| R1-1c collections and maps included | slumber 10 of 3034 (C6 and matrix container pins) |
| R1-2 the first bound again | reflection 1 of 66 (two bounds) |
| R1-3 a cycle gives `Any?` again | reflection 2 of 66 (recursive bound, mutual cycle) |
| R1-4 no walk through the enclosing classes | reflection 2 of 66 (both inner-class specs) |

Suites after the round 1 fixes, counts from the XML, all green: reflection 66, slumber 3034, vault 398, codegen
331, karango core 1714, monko core 440, funktor rest 134, funktor core 789 (2 skipped).

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `ultra/slumber/.../SlumberConfig.kt` `getAwaker` (via `ReifiedKType.kt:180`) | R1-1: a star-projected type whose bound has no awaker (`Comparable<*>`, `CharSequence`, `Enum<*>`, a non-sealed interface or abstract class) now writes but no longer reads: `IllegalStateException` "no known way to awake" instead of the raw pass-through it got as `Any` | FIXED (coordinator decision, to be confirmed by the maintainer) | Verified first: the new C3 round-trip spec threw `IllegalStateException` "no known way to awake the type 'kotlin.Comparable<*>'". Fix in `SlumberConfig.getAwaker`: when no module answers, an interface or abstract non-sealed class, collections and maps excluded, gets `InstanceOfAwaker` (raw value accepted only if an instance, else null, so `AwakerException` under non-null). Collections and maps are excluded because a raw pass-through would return unconverted elements (with them included, 10 C6/matrix pins changed, among them `Collection<Int>`). Side effect: three known-defect markers closed (C6 "declared CharSequence", C2 B7 "KClass overload of C2Comparable", C2 P1A-3/B7 "C2Bounded<String>") |
| 1 | MINOR | `ultra/reflection/.../ReifiedKType.kt:183` | R1-2: multiple bounds: `first()` is not the bound Kotlin erases to; take the first non-interface class bound, else the first; KDoc says further bounds are not enforced | FIXED | Verified first: `StarTwoBounds<*>` (`T : StarMarker, T : StarBaseCls`) reified to `StarMarker`. Now the class bound, else the first; KDoc of `reifyBound` says the other bounds are not enforced |
| 1 | MINOR | `ultra/reflection/.../ReifiedKType.kt:180` | R1-3: a cycle closing through another parameter's bound gives `Any?` in argument position (`X<A : Comparable<B>, B : A>`, `X<*, *>`: `a` is `Comparable<Any?>`, unsound); return null on a cycle, STAR in argument position, `Any?` at top level | FIXED | Verified first: `StarMutual<*, *>` gave `[Comparable<Any?>, Comparable<*>]`. `reifyBound` returns null on a cycle; null becomes a star in argument position and `Any?` at the top level; this also removes the R1-6 conjunct |
| 1 | MINOR | `ultra/reflection/.../ReifiedKType.kt:174` | R1-4: an inner class's type carries the outer arguments after its own (`Outer<A, B>.Inner<C, D>` is `[C, D, A, B]`); resolve them through the `isInner` chain instead of the bound; fix the spec pinning `Any?` and the ticket wording | FIXED | Verified first: `StarOuter<String>.Inner` reified `outer` to `Any?`. `resolveArgument` walks the `isInner` chain with offsets; specs for one and two levels (a star in the outer type still takes its bound); the pinning spec and the implementation notes corrected |
| 1 | MINOR | `ultra/slumber/.../DataClassAwaker.kt`, `ValueClassAwaker.kt:53` | R1-5: until P1A-4 (F3), `Doc(val box: C3Box<*>?)` with `{box: {v: null}}` reads as `Doc(null)` silently (it threw before); same for a value class `W<*>?`. Pin both under markers for F3; the branch must not reach master before P1A-4 | PINNED for F3 | Verified: both pins hold today (`C3NullableStarHolder(null)` and `C3WStarHolder(C3W(null))`), under markers `P1A-4` and `D2`. **This branch must not reach master before P1A-4 (F3)**: until then a nullable holder of a star-projected box with a stored inner null reads as null silently (it threw before) |
| 1 | MINOR | `ultra/reflection/.../ReifiedKType.kt:155-156` | R1-6: the conjunct `resolveArgument(argClassifier) == null` is always true there; remove it, keep the second guard | FIXED | Confirmed by reading (a parameter in `visiting` is one whose bound is being reified, so it was unresolved). Gone with the R1-3 restructure; the `param in visiting` guard in `reifyBound` is now the one cycle cut |

## Proposed CHANGELOG

- Fixes: `ReifiedKType` reifies a star-projected or unresolved type parameter to its upper bound (nullable when the
  bound is, or at a `T?` use site) instead of non-null `Any`. Slumber: `NumBox<*>` with a non-Number is refused with
  an `AwakerException` instead of a raw `IllegalArgumentException`. (`Box<*>` with a null needs P1A-4 as well.)
- Fixes: `ReifiedKType` resolves a type parameter of an enclosing class (inner classes) from the outer type's
  arguments; with several bounds it takes the class bound.
- Fixes: Slumber reads a declared interface or abstract non-sealed class without a codec of its own (`CharSequence`,
  `Comparable<*>`, a bound of a star projection) by an instance check instead of throwing `IllegalStateException`
  "no known way to awake"; a value that is not an instance is refused with an `AwakerException`. Collections and maps
  are not covered.
- Breaking (small): callers of `ReifiedKType` see `Any?` (or the bound) where they saw `Any` for an unresolved
  parameter. No stored or wire shape changes.

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P7A-3 b, P7C-8, P7A-8 part; P7A-3 a reflection half, the rest
  waits for P1A-4 in F3); 3 mutants RED; IN REVIEW.
- 2026-12-09: gate round 1 NOT clean (R1-1 MAJOR, R1-2 to R1-6 MINOR); all fixed or pinned, ledger in "Review
  record", 6 mutants RED; round 2 pending.
