# ULTRA-00383: reflection: ReifiedKType star projections and unresolved parameters to the upper bound

> **Status (2026-12-11): DONE.** Implemented on `wt/slumber-fixes`; gate rounds 1 and 2 not clean (1 MAJOR each), fixed; round 3 not clean, fixed; round 4 CLEAN, final MINOR batch applied. Must not reach master before P1A-4 (ULTRA-00340 F3) and decision 1 (strict mode).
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
- [ ] Module suites green via `console/wt-gradle.sh` (done, monko included in round 3); review gate per ULTRA-00340 section 5
  (pending).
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
- Slumber (round 1 R1-1, ULTRA-00340 decision 49, narrowed in round 2): when no module has an awaker for an
  interface or abstract class that a raw scalar class implements (`Comparable`, `CharSequence`, `Constable`,
  `ConstantDesc`), `SlumberConfig.getAwaker` uses `InstanceOfAwaker`: the raw value is accepted only when it is an
  instance, otherwise a non-recoverable `AwakerException`. Closes C6 "declared CharSequence" and C2 B7. `ConstantDesc`
  is sealed: the polymorphic branch takes it, so it never reaches the fallback.
- Slumber (round 3 R3-1, decision 49 second amendment, "Null reads, present loud"): any other type without a codec gets
  `NoCodecAwaker`, cached like any awaker: a null reads as null (a non-null slot keeps the NonNull error), a present
  value throws `IllegalStateException` "There is no known way to awake the type". The error type stays the
  `IllegalStateException` resolution threw before: it keeps the message callers and pins know, and neither the default
  of an optional parameter nor `Codec`'s second pass catches it, so a present value is never swallowed. (A
  non-recoverable `AwakerException` would be as loud, but changing the error type belongs to decision 42.)
  `getAwaker` therefore no longer throws; the C7 A6 pin is updated (decision 49).
- **Must not reach master before P1A-4 (F3) and decision 1 (strict mode)** (R1-5, R3-3): until then `Doc(val box: C3Box<*>?)` with a stored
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
| 1 | MINOR | `ultra/slumber/.../DataClassAwaker.kt`, `ValueClassAwaker.kt:53` | R1-5: until P1A-4 (F3), `Doc(val box: C3Box<*>?)` with `{box: {v: null}}` reads as `Doc(null)` silently (it threw before); same for a value class `W<*>?`. Pin both under markers for F3; the branch must not reach master before P1A-4 | PINNED for F3 | Verified: both pins hold today (`C3NullableStarHolder(null)` and `C3WStarHolder(C3W(null))`), under markers `P1A-4` and `D2`. **This branch must not reach master before P1A-4 (F3) and decision 1 (strict mode)**: until then a nullable holder of a star-projected box with a stored inner null reads as null silently (it threw before) |
| 1 | MINOR | `ultra/reflection/.../ReifiedKType.kt:155-156` | R1-6: the conjunct `resolveArgument(argClassifier) == null` is always true there; remove it, keep the second guard | FIXED | Confirmed by reading (a parameter in `visiting` is one whose bound is being reified, so it was unresolved). Gone with the R1-3 restructure; the `param in visiting` guard in `reifyBound` is now the one cycle cut |
| 2 | MAJOR | `ultra/slumber/.../SlumberConfig.kt` `getAwaker`, `builtin/objects/any.kt` | R2-1: the fallback applies to every interface or abstract class, so `val main: Shape.Polygon? = null` (abstract middle class of a sealed hierarchy) or `val theme: Theme?` now reads a stored map as null silently, and the next save erases the data (before: a loud `IllegalStateException`). Round 1's entry was also wrong: `Enum<*>` and user-interface bounds did not read before either (`callBy` threw) | FIXED (maintainer: "Narrow it, round 3") | Verified first: `C3MidHolder(main: C5Tree.Mid?)` and `C3ThemeHolder(theme: C3Theme?)` with a stored map read silently (no exception). `InstanceOfAwaker.forType` now applies only to an interface or abstract class that one of String, Boolean, Integer, Long, Double, Float, Short, Byte, BigInteger, BigDecimal is assignable to; everything else keeps the `IllegalStateException`. The Iterable/Map exclusion is gone (no container is a supertype of a scalar). New C3 spec: both holders fail loudly. Corrected in round 3 (R3-1): "keeps the `IllegalStateException`" held for a present value only; for a null the regression R3-1 names was still open |
| 2 | MINOR | `builtin/objects/any.kt` | R2-2: a present non-instance value must be an `AwakerException` in every slot (nullable, optional), never a silent null or default | FIXED | Verified first: `CharSequence?` and `CharSequence = "default"` fields with a stored `1` read as null and the default. `InstanceOfAwaker` now throws a non-recoverable `AwakerException` for a present non-instance (like the redaction placeholder), so no nullable slot or default swallows it; null and absent still give null or the default |
| 2 | MINOR | `builtin/objects/any.kt` | R2-3: the instance check ignores type arguments: `C2Bounded<String>` with `"v" to 1` returns `Ok(1)`. Rename the closed C2 test to B7 only; pin under `knownDefect("P1A-3")` expecting `AwakerException` (F4 owns it); CHANGELOG says type arguments are not checked | PINNED for F4 | Verified: `C2Bounded<String>` with `"v" to 1` returns `Ok(1)` (the pin holds). The closed C2 test renamed to "B7: ..."; new pin `knownDefect("P1A-3")` expecting `AwakerException`; F4 owns P1A-3. CHANGELOG says type arguments are not checked |
| 2 | MINOR | `any.kt:27`, `SlumberConfig.kt:81`, `SlumberConfig.kt:94` | R2-4: `InstanceOfAwaker` internal; KDoc true for the narrowed rule; use `SlumberModule.wrapIfNonNull` instead of repeating it | FIXED | `InstanceOfAwaker` is `internal`; its KDoc and the `getAwaker` KDoc state the narrowed rule; `getAwaker` wraps through `BuiltInModule`'s `wrapIfNonNull` |
| 2 | MINOR | C3/C6 specs | R2-5: tests for the top-level refusal (`CharSequence` with `1`) and for the NonNull wrap | FIXED | New C3 spec: `CharSequence` with `1` and with `null` are refused, `CharSequence?` with null gives null, `"a"` reads. Passed before the round 2 fix too (the refusal came from the NonNull wrap), now also through the throw |
| 2 | MINOR | this ticket, Proposed CHANGELOG | R2-6: "refused with `AwakerException`" and "no stored shape changes" are wrong: star-projected values not of the bound now fail to load | FIXED | CHANGELOG rewritten below: a star-projected value that is not of the bound now fails to load (it read raw as `Any` before), and type arguments are not checked |
| 2 | MINOR | `ReifiedKType.kt` | MINOR-3: `T & Any` use sites reify nullable | DEFERRED to F3 | Recorded, no code in this ticket (coordinator) |
| 2 | MINOR | `ReifiedKType.kt` | MINOR-4: `in` projections reify to the projected type instead of the bound (pre-existing) | DEFERRED to F3 | Recorded, no code in this ticket (coordinator) |
| 3 | MAJOR | `SlumberConfig.kt` `getAwaker`, `DataClassAwaker.kt` | R3-1: round 2's correction was wrong. On master an unresolved parameter reified to `Any`/`Any?`, so `Env<T : Payload>(val p: T?)` as `Env<*>` with `{p: null}` loaded (AnyAwaker), and `Page<*>` with `items: List<T>` loaded raw maps (unsound). Now both throw `IllegalStateException`, even for the null (the awaker is resolved for null too; the optional catch only takes `AwakerException`) | FIXED (maintainer: "Null reads, present loud") | Verified first: `C3Env<*>` with `{p: null}` threw `IllegalStateException` "no known way to awake the type 'C3Payload?'", and `C3Page<*>` with `[null]` threw it too instead of the NonNull error. Fix: `NoCodecAwaker` (see Implementation notes; error type `IllegalStateException`, reason there). C3 specs: `Env<*>` with null reads, with a map fails loudly; `Page<*>` with one item fails loudly, with an empty list reads, with `[null]` fails with the NonNull `AwakerException`. Round 2's R2-1 reason and correction text corrected |
| 3 | MINOR | Proposed CHANGELOG | R3-2: replace the `NumBox<*>` example (it threw on master too) by the nested case; "instead of reading it raw"; a stored scalar comes back as is (an enum, Char or value class in a `Comparable`/`CharSequence` field comes back as its String/number); add the R3-1 Breaking line | FIXED | CHANGELOG rewritten; the nested `C3NumList<*>` (`List<T : Number>`) with `["x"]` is a new C3 spec (refused with `AwakerException`) |
| 3 | MINOR | Proposed CHANGELOG, status | R3-3: until strict mode a polluted optional field with a concrete-codec bound silently takes its default; say so; the merge gate names decision 1 (strict mode) next to P1A-4 | FIXED | CHANGELOG says so; the status line and R1-5 name decision 1 (strict mode) next to P1A-4 |
| 3 | MINOR | `any.kt` KDoc, CHANGELOG | R3-4: is `ConstantDesc` sealed? If so it never reaches the fallback; drop or qualify it; a `Constable` spec if reached | FIXED | Run: `ConstantDesc::class.isSealed` is true and `awake(typeOf<ConstantDesc>(), "x")` fails with the NonNull `AwakerException` (the polymorphic branch claims it). Dropped from KDoc and CHANGELOG; C3 spec pins it; a `Constable` spec reads `"x"` and refuses a list |
| 3 | MINOR | `any.kt` `forType` | R3-5: test the `abstract` half (`BigDecimal` stays an `IllegalStateException`), mutant `abstract && ofScalar` to `ofScalar`; list-element and map-value specs | FIXED | C3 specs: `BigDecimal` with `BigDecimal.ONE` is an `IllegalStateException`; `List<CharSequence>` with `[1]` and `Map<String, CharSequence>` with `{a: 1}` are refused, strings read. Mutant `abstract && ofScalar` to `ofScalar` RED |
| 3 | MINOR | `C6DispatchSpec.kt:97`, Acceptance | R3-6: the C6 comment states the narrowed rule; Acceptance notes monko pending a rerun | FIXED | C6 comment and Acceptance line updated |
| 4 | MINOR | `Codec.kt:81` | M1: KDoc "Throws if no awaker is found" is wrong; a type no module handles gets a fallback that reads only a null. DOCS follow-up: `docs-site/src/data/llms/slumber.md:857`, `docs-site/src/pages/ultra/slumber/error-handling.astro:84` | FIXED | `Codec.getAwaker` KDoc rewritten. Docs (not edited here, for the DOCS follow-up): `docs-site/src/data/llms/slumber.md:857` and `docs-site/src/pages/ultra/slumber/error-handling.astro:84` say "A type no module handles throws IllegalStateException instead"; that now holds only for a present value |
| 4 | MINOR | Proposed CHANGELOG | M2: the Breaking (stored data) line: inside a List, Map or nested generic it loaded raw as `Any`; in a field typed `T` the constructor threw `IllegalArgumentException`; both now throw `IllegalStateException` | FIXED | CHANGELOG Breaking (stored data) line rewritten |
| 4 | MINOR | Proposed CHANGELOG | M3: "Changed:" is a Breaking line (decision 43); add that `getAwaker` no longer throws, and a stored null in a non-null field of such a type is the recoverable NonNull `AwakerException` (REST 400 instead of 500), so an optional field or ancestor takes its default or null until strict mode | FIXED | "Changed:" relabelled "Breaking:" with the `getAwaker` and recoverable NonNull points |
| 4 | MINOR | Proposed CHANGELOG | M4: the known gap also covers nullable fields and elements (`N<T : Number>(val v: T?)` as `N<*>` with `{v: "x"}` reads `N(null)`; master threw `IllegalArgumentException`); reason: the optional or nullable path reads the bound's awaker unwrapped, which returns null for a value it cannot read | FIXED | Known-gap line names nullable fields and elements, with the reason |
| 4 | MINOR | C3 spec | M5: pin both loud-to-silent cases under `knownDefect("decision 1")`: `X(val t: C3Theme = ...)` with `{t: null}` (and an optional ancestor), and the optional/nullable `T : Number` cases with `{v: "x"}` | PINNED for decision 1 | Four pins in C3 under `knownDefect("decision 1")`, all hold today: `C3ThemeDefault` with `{t: null}` takes the default, `C3ThemeOuter` with `{x: {t: null}}` takes the ancestor's null, `C3NullableNum<*>` and `C3OptionalNum<*>` with `{v: "x"}` read without an error |
| 4 | MINOR | `SlumberConfig.kt:91`, `:102` | M6: run the two cache mutants (cache-hit arm removed; store removed); expected RED via C7 A6 | RUN | Both RED, 6 of 3046 each: C7 A6 and five caching specs (`CodecHelpersSpec`, `CodecSpec` x2, `SlumberConfigSpec`, C5 P3C-3 pin) |

Round 4 (2026-12-09): CLEAN (0 CRITICAL, 0 MAJOR from all three charters). The final MINOR batch M1 to M6 is
checked by the coordinator on the diff, no further round. After it: reflection 66 and slumber 3046 green (XML).

Round 3 (2026-12-09): NOT clean, 1 MAJOR (R3-1, domain), the third unclean round. The maintainer decided
(2026-12-09): "Null reads, present loud": a stored null under a declared type without a codec reads as null in a
nullable slot (a non-null slot keeps the NonNull error); a present value under a codec-less interface or abstract
bound stays a loud error. Recorded as a second amendment to ULTRA-00340 decision 49.

Round 3 fix mutants (`cp` backup, mutate, run, restore, `cmp`; counts from XML), all RED:

| Mutant | Result |
|---|---|
| R3-1 a null is loud again (`NoCodecAwaker` throws for null) | slumber 3 of 3044 (both R3-1 specs, C7 A6 pin) |
| R3-1b a present value reads null (`NoCodecAwaker` returns null) | slumber 18 of 3044 (R2-1, R3-1, R3-5 specs, C2, C5, C6 container and IntRange pins) |
| R3-5 the `abstract` half dropped | slumber 1 of 3044 (R3-5 `BigDecimal`) |

Suites after the round 3 fixes, counts from the XML, all green: reflection 66, slumber 3044, vault 398, codegen 331,
karango core 1714, monko core 440 (MongoDB up again; this also closes the round 2 monko gap), funktor rest 134,
funktor core 789 (2 skipped).

Round 2 (2026-12-09): NOT clean, 1 MAJOR (R2-1, domain). The maintainer decided (2026-12-09): "Narrow it, round 3";
recorded as an amendment to ULTRA-00340 decision 49. Round 2 also wrote a "correction" to round 1's R1-1 entry,
saying `Enum<*>` and user-interface bounds did not read before this ticket either. Round 3 (R3-1) showed that to be
factually wrong: on master an unresolved parameter reified to `Any`/`Any?`, so `Env<T : Payload>(val p: T?)` as
`Env<*>` read `{p: null}` (and a present value raw, unsoundly, as in `Page<*>` with raw maps for `List<T>`). Only the
`callBy` of a present value of the wrong class threw. Both shapes regressed to `IllegalStateException` with this ticket
until round 3.

Round 2 fix mutants (`cp` backup, mutate, run, restore, `cmp`; counts from XML), all RED:

| Mutant | Result |
|---|---|
| R2-1 widened back (every interface or abstract class) | slumber 5 of 3038 (R2-1 loud failure, C6 `Collection<Int>`, `MutableCollection<Int>`, `SortedMap`, matrix `Collection<Int>`) |
| R2-2a the refusal recoverable | slumber 1 of 3038 (R2-2, the optional slot took its default) |
| R2-2b a non-instance gives null | slumber 1 of 3038 (R2-2) |

Suites after the round 2 fixes, counts from the XML: reflection 66, slumber 3038, vault 398, codegen 331, karango
core 1714, funktor rest 134, funktor core 789 (2 skipped), all green. `:monko:core:test` NOT VERIFIED: 46 of 440
failed with `MongoTimeoutException` / `MongoSocketReadException` (no assertion failure); MongoDB then refused
connections on 27017 and a rerun hung; the agent cannot start docker. Rerun once MongoDB is up (round 1: 440 green).

## Proposed CHANGELOG

- Fixes: `ReifiedKType` reifies a star-projected or unresolved type parameter to its upper bound (nullable when the
  bound is, or at a `T?` use site) instead of non-null `Any`; a parameter of an enclosing class (inner classes) to the
  outer type's argument; with several bounds it takes the class bound.
- Fixes: Slumber checks a value under a star-projected type parameter against its bound instead of reading it raw:
  `data class NL<T : Number>(val v: List<T>)` read as `NL<*>` with `["x"]` now fails with an `AwakerException`.
  (`Box<*>` with a null inside needs P1A-4 as well.)
- Fixes: Slumber reads a declared `Comparable`, `CharSequence` or `Constable` (also as the bound of a star projection,
  e.g. `T : Comparable<T>`) with an instance check instead of throwing `IllegalStateException` "no known way to
  awake". A present value that is not an instance fails with a non-recoverable `AwakerException`, also in a nullable
  or optional field. Type arguments are not checked (`Comparable<String>` accepts an Int). A stored scalar is returned
  as is, so an enum, Char or value class written into a `Comparable`/`CharSequence` field comes back as its String or
  number.
- Breaking (decision 43): a type no module handles no longer fails at resolution; `SlumberConfig.getAwaker` and
  `Codec.getAwaker` return a fallback. A stored null in a nullable field of such a type reads as null; a present value
  still throws `IllegalStateException`. A stored null in a non-null field of such a type is now the recoverable NonNull
  `AwakerException` (REST 400 instead of 500), so an optional field or an optional ancestor takes its default or null
  until strict mode (before: `IllegalStateException`).
- Breaking (stored data): a value under a star-projected parameter whose bound is an interface or abstract class
  without a codec used to load raw as `Any` inside a List, Map or nested generic, and threw `IllegalArgumentException`
  from the constructor in a field typed `T`; both now throw `IllegalStateException`. A value not of a scalar bound now
  fails with an `AwakerException`. Written shapes do not change.
- Breaking: callers of `ReifiedKType` see `Any?` (or the bound) where they saw `Any` for an unresolved parameter.
- Known gap until strict mode (ULTRA-00340 decision 1): a polluted optional field, nullable field or nullable element
  whose bound has a concrete codec silently takes its default or null: `data class N<T : Number>(val v: T?)` read as
  `N<*>` with `{v: "x"}` gives `N(null)` (master threw `IllegalArgumentException`). The optional or nullable path reads
  the bound's awaker unwrapped, which returns null for a value it cannot read. Pinned in C3 under "decision 1".

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P7A-3 b, P7C-8, P7A-8 part; P7A-3 a reflection half, the rest
  waits for P1A-4 in F3); 3 mutants RED; IN REVIEW.
- 2026-12-09: gate round 1 NOT clean (R1-1 MAJOR, R1-2 to R1-6 MINOR); all fixed or pinned, ledger in "Review
  record", 6 mutants RED; round 2 pending.
- 2026-12-09: gate round 2 NOT clean (R2-1 MAJOR); the maintainer: "Narrow it, round 3" (decision 49 amended).
  R2-1, R2-2, R2-4 to R2-6 fixed, R2-3 pinned for F4, two MINORs deferred to F3; 3 mutants RED; round 3 pending.
- 2026-12-09: gate round 3 NOT clean (R3-1 MAJOR); the maintainer: "Null reads, present loud" (decision 49
  second amendment). R3-1 to R3-6 fixed; round 2's correction text corrected; mutants RED; round 4 pending.
- 2026-12-09: gate round 4 CLEAN; final MINOR batch M1 to M6 (KDoc, CHANGELOG, four decision-1 pins, cache
  mutants RED); DOCS follow-up needed for the two error-handling statements (Review record, M1).
- 2026-12-11: DONE.
- 2026-12-11: merged into master (923aaed24 with ULTRA-00340); master suite green after the fix forward (0ce76aa70): 41 modules, 18,476 tests, 0 failures. CHANGELOG written. DOCS follow-up ULTRA-00397.
