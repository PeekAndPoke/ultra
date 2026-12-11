# ULTRA-00340: Plan: Slumber deep review (correctness, performance, bugfixes, missing features)

> **Status (2026-12-08): IN PROGRESS.**
>
> **Part of:** ULTRA-00255 (Epic: Ultra libraries (module scans and defects))

**Plan:** part of ULTRA-00316 (close the open epics), wave 2, track A. Tickets it takes in: ULTRA-00163 (module scan,
74 open rows), ULTRA-00147 (arrays), ULTRA-00154 (intermediate sealed class), ULTRA-00180 (`@Slumber.As` residue).

## Why this exists

The maintainer (2026-11-14): "my idea is to harden everything we have here, starting from the foundational libs";
"slumber would be next in my opinion"; reviews "ideally always with the sharpest models we have available". For
Slumber he named "correctness, performance, bugfixes, missing features" (ULTRA-00316). Slumber reads request bodies
and every stored document; it had a scan in July (ULTRA-00163, never adjudicated to the end) and no whole-module
review under the three charters (`docs/module-reviews.md`).

**This plan is NOT confirmed.** Nothing starts before the maintainer has answered the decisions in section 6 below
and agreed to the steps (CLAUDE.md: re-confirm the plan before implementing).

## The plan in one table

| Step | What | Changes production code? |
|---|---|---|
| A | Characterization: a round-trip matrix of every builtin type, today's behaviour pinned, defects included and marked | no |
| B | Baseline benchmark, as a tagged spec | no |
| C | Deep review, blind, seven parts x three charters at the top reviewer level | no |
| D | Adjudication: C's findings merged with the 74 open rows of ULTRA-00163, each confirmed by a failing test, refuted, or put to the maintainer | no (failing specs only) |
| E | The maintainer's decisions | no |
| F | Fix batches by risk, F1 to F8, each through the review gate | yes |
| G | The open feature tickets, inside F4 and F5 | yes |
| H | A red-team ticket of attack scenarios | no |
| I | Docs | no |

Rules added by the coordinator from today's incident (`docs/tasks/_incidents.md`, 2026-11-14): a small batch that
touches production code gets a delta review before the merge, and a suite with threads is run under load before it
counts as green.

## Briefing (read-only groundwork, 2026-11-14)

Collected by a planning agent by reading; nothing was run, so nothing below is probed. Every "open" state comes from
reading the source and the tickets on that day. Section numbers are the agent's.

### 1. Module map

**Targets.** `ultra/slumber/build.gradle.kts` declares Kotlin multiplatform with `js` (browser) and `jvm`. In practice the engine is JVM only:

- `commonMain` holds 5 files (312 lines): `Polymorphic.kt`, `AdditionalSerialName.kt`, `JsonUtil.kt`, `slumber_helpers.kt` (kotlinx-serialization helpers) and an index file.
- `jsMain` is empty.
- All codecs live in `jvmMain`, which depends on `kotlin-reflect`, `classindex` (via kapt), `ultra:cache`, `ultra:datetime` and `ultra:reflection`.
- The `@Slumber.Field` and `@Slumber.As` annotations live in `ultra/common/src/commonMain/kotlin/slumber/Slumber.kt` since 4902d6bf.
- `ultra/slumber-test-classes` is a JVM module with one fixture (`DataClassWithPrivateCtor.kt`, 12 lines).

**Size.** 67 main files with 4,049 lines; 71 test files with 7,128 lines.

| Package (main) | Files | Lines | Contents |
|---|---|---|---|
| `commonMain` | 5 | 312 | `Polymorphic.Parent/Child`, `AdditionalSerialName`, `JsonUtil`, kotlinx helpers |
| `jvmMain` root | 10 | 709 | `Codec`, `SlumberConfig` (+ `Lookup`), `SlumberModule`, `Awaker`, `Slumberer`, `NonNullAwaker/Slumberer`, `exceptions`, `codec_helpers`, `polymorphic.kt` |
| `builtin` | 1 | 268 | `BuiltInModule` (the dispatch) |
| `builtin/primitive` | 10 | 339 | Boolean, Byte, Char, Double, Float, Int, Long, Number, Short, String |
| `builtin/collections` | 4 | 270 | `CollectionAwaker` (List, Set, arrays), `CollectionSlumberer`, `MapAwaker`, `MapSlumberer` |
| `builtin/objects` | 8 | 581 | `DataClassAwaker/Slumberer` (+ `SlumberCache`, `Cached`), `ValueClassAwaker/Slumberer`, `EnumCodec`, `ObjectInstanceCodec`, `NullCodec`, `any.kt` |
| `builtin/polymorphism` | 4 | 388 | `PolymorphicParentUtil`, `PolymorphicChildUtil`, `PolymorphicAwaker`, parent and child slumberers |
| `builtin/model` | 1 | 72 | `RedactedCodec` |
| `builtin/kotlinx` | 5 | 157 | `JsonElement/Object/Array/Primitive/Null` codecs |
| `builtin/datetime` | 19 | 953 | `common.kt`; `javatime` (8 files: Date, Instant, LocalDate, LocalDateTime, LocalTime, ZonedDateTime, ZoneId); `mp` (7 files: MpInstant, MpLocalDate, MpLocalDateTime, MpLocalTime, MpZonedDateTime, MpTimezone); `kotlinx` (3 files: LocalDate, LocalDateTime) |

**Flow of a value.**

- **Resolution.** `Codec.awake(type, data)` calls `SlumberConfig.getAwaker(type)`. That asks the modules in order (MpDateTime, KotlinxTime, JavaTime, BuiltIn); the first non-null wins and is memoized per `KType` in `SlumberConfig.Lookup` (`SlumberConfig.kt:82-99`).
- **Awake dispatches on the declared type.** `BuiltInModule.getAwaker` (`BuiltInModule.kt:86-166`) wraps every awaker for a non-nullable type in `NonNullAwaker`.
- **Awaker contract.** An awaker returns null for input it cannot read; `NonNullAwaker` turns that into an `AwakerException`.
- **Two passes.** Pass one uses the shared `Context.Fast` with no path. On `AwakerException` the whole graph is awoken again with `Context.Tracking` (path and logs) (`Codec.kt:117-127`).
- **Slumber dispatches on the runtime class.** `Codec.slumber(data, context)` takes `data::class`, builds a type via `createType()` and looks it up (`Codec.kt:149-157`, `:43-47`). The declared field type is not consulted (`DataClassSlumberer.kt:192-208`).
- **Output.** Maps, lists and scalars; data classes become `MutableMap<String, Any?>`.

**Extension points.**

- `SlumberModule` with `prependModules` / `appendModules`.
- `TypedAttributes` on the config, reachable from the contexts. Vault passes `Database` and `EntityCache` this way.
- `withSlumberCache` (a `FastCache` for data-class slumbering).
- `Polymorphic.Parent` / `Polymorphic.Child` companions, `@SerialName`, `@AdditionalSerialName`, `indexedSubClasses()` (ClassIndex).
- `@Slumber.Field`, and `@Slumber.As` (descriptive only).
- Subclassing `Codec`: `KarangoCodec`, `MonkoCodec`, `SlumberRestCodec`, `InsightsCodec`.

**Consumers (main files that import Slumber).**

| Module | Files | Use |
|---|---|---|
| `ultra/vault` | 6 | `VaultSlumberModule`, `StoredAwaker/Slumberer`, `RefCodec`, `Repository` |
| `ultra/datetime` | 6 | `@Slumber.As` on the Mp types |
| `ultra/codegen` | 3 | `TypeWalker` mirrors the dispatch and polymorphism rules |
| `ultra/security` | 2 | annotations |
| `karango/core`, `karango/ksp` | 3 + 1 | `KarangoCodec`, printer, KSP |
| `monko/core`, `monko/ksp` | 4 + 1 | `MonkoCodec`, driver, printer, KSP |
| `funktor/rest` | 2 | `SlumberRestCodec` for request bodies and responses; wiring in `index_jvm.kt:50-87` |
| `funktor/core` | 2 | `AppConfig`, `JsonPrinter` |
| `funktor/cluster` | 4 | background jobs, random data storage, locks |
| `funktor/insights` | 3 | `InsightsCodec` |
| `funktor/auth` | 2 | auth records |
| `funktor/inspect`, `funktor/codegen` | 1 each | |
| `kraft`, `funktor-demo`, `mutator` | 0 | no direct import |

**What Slumber uses from below.**

- `ultra/reflection` (6 files, 583 lines): `ReifiedKType` (ctor params and fields with reified types), `TypeRef`, `kType`, and two annotation helpers.
- `ultra/common`: `TypedAttributes`, `TypedKey`, `Redacted`, the `Slumber` annotations.
- `ultra/cache`: `FastCache`, `Cache`.

### 2. Test map

66 spec files. The last recorded run is 1,254 tests with 0 failures (slumber jvmTest, 2026-11-14, recorded in ULTRA-00211). Specs are Kotest `StringSpec`; the primitive specs are table-driven.

| Area | Spec files | Coverage |
|---|---|---|
| Core (`Codec`, `SlumberConfig`, helpers, NonNull, `@Slumber.As` round trip) | 7 | API surface, module order, attributes |
| Error reporting | 2 + helpers | Path and logs on the awake side |
| Primitives | 10 | Coercion tables per type; NaN and MAX_VALUE appear but the known holes are not pinned |
| Collections | 6 | List, Set, Map, arrays (16 array tests, mutation-checked in ULTRA-00147) |
| Objects | 12 | Data classes (511 lines awake), enums, objects, no-arg ctor, value classes (199 lines), annotated fields |
| Polymorphism | 4 + domain | Awake, slumber, identifiers, round trip (1,008 lines) |
| kotlinx JSON | 4 | Element, object, array, primitive |
| Redacted | 1 | 7 tests |
| Datetime | 19 | Per codec; `DateAwakersMalformedInputSpec` (ULTRA-00294) is the only hostile-input spec |
| commonTest | 1 | `JsonUtilSpec` (8 tests); the only spec that also runs on JS |

**No test today (by reading):**

- Concurrency of `Lookup` and `class2typeCache`.
- `SlumberCache` semantics: the key, the shared live map, attribute loss.
- Star-projected collections.
- Value class implementing a sealed interface.
- Enum constant with a body.
- Nullable parameter with a default.
- Custom discriminator on a root with an intermediate sealed class.
- Duplicate identifiers.
- Instantiable polymorphic parent.
- Map key collisions.
- One-shot iterables.
- Declared `Collection<T>` / `ArrayList<T>`.
- `polymorphic()` and `addChildren()` in `slumber_helpers.kt` (marked `// TODO: Test me`).
- Depth and size limits (there are none).
- Cyclic object graphs on slumber.
- Slumber-side error paths through data classes.

**Round trips.** There is no single matrix. Round trips are spread over five `*RoundTripSpec` files plus per-codec specs. I did not verify that every builtin type has a slumber-then-awake equality test; the matrix in step A closes that.

**Hostile input.** Only dates are tested. Nothing covers depth, size, type confusion across all types, or discriminator abuse.

### 3. State of the known findings

**ULTRA-00163 has 77 table rows; five rows bundle several claims, giving 98 individual claims.**

- 38 rows are recorded as defects, 1 as security (E13), 2 as security-adjacent (E12, F8); the rest are design or smell.
- 32 rows are coordinator-verified (all of A and C, 9 of B, 9 of D).
- 45 rows are agent-reported only (all of E, F, G, H, I, plus B9, B10, D2, D7, D12, D13, D14, D15).
- 3 rows are fixed since: H1 and H3 (ULTRA-00294), H5 (the slumberer now writes the literal "UTC").
- 74 rows are open. 87 `// TODO(scan)` markers are still in the source.
- No design decision listed under the ticket's "Next steps" has been taken.

Severity is as recorded. In the State column, "open (verified)" means verified by the scan coordinator and the `TODO(scan)` marker is still in today's source; "open (agent only)" means reported by a scan agent, never re-verified.

| ID | Severity | State | What it is |
|---|---|---|---|
| A1 | defect | open (verified) | `Lookup` is plain mutable maps, shared by every config made through `copy` / `plusAttributes`, written from request threads (`SlumberConfig.kt:40-43`) |
| A2 | defect | open (verified) | `appendModules` / `prependModules` drop `attributes`, and with them the slumber cache (`SlumberConfig.kt:54,63`) |
| A3 | defect | open (verified) | `plusAttributes` keeps the same `Lookup` although attributes feed resolution; the first resolver decides Cached or Default for all sharers (`:73`). funktor patches around it (`funktor/rest/src/jvmMain/kotlin/index_jvm.kt:62`) |
| A4 | defect | open (verified) | `Codec.class2typeCache` is process-wide, unsynchronized, unbounded (`Codec.kt:30`) |
| A5, A6 | smell, design | open (verified) | `lookup` in data-class equality; stored null re-resolved every call; `error()` raises `IllegalStateException`, not a Slumber exception |
| B1 | defect | open (verified) | `SlumberException : Throwable`, so `catch (e: Exception)` misses it (`exceptions.kt:14`) |
| B2 | defect | open (verified) | `(data != null) implies returnsNotNull()` contracts are unsound (`Codec.kt:94,139`) |
| B3 | defect | open (verified) | `slumber(KClass<T>): T?` types raw data as the source type (`codec_helpers.kt:70`) |
| B4, B5 | design | open (verified) | Slumber side retries on the base exception; a failing first pass re-runs the whole graph and a succeeding second pass hides the first failure |
| B6-B11 | smell, design | open (B9, B10 agent only) | Erased `as? T?`, self-referential bounds, no `cause`, dead parameter, thin slumber context, two cast behaviours |
| C1 | defect | open (verified) | Value class implementing a sealed interface slumbers as a bare scalar with no discriminator (`BuiltInModule.kt:209`); regression of 5d59d61c |
| C2 | defect | open (verified, probe pending) | Enum constant with a body has no slumberer (`BuiltInModule.kt:244`) |
| C7 | defect | open (verified) | `codec.slumber(Any())` recurses to `StackOverflowError` (`any.kt:16`) |
| C3, C5 | design | open (verified) | Awaker matches collections by exact class, slumberer by assignability; a data class that is an `Iterable` slumbers as a bare list |
| C4, C6, C8 | smell | open (verified) | Eager `primaryConstructor`; `Unit` awakes to null; dead `MutableX` operands |
| D1 | defect | open (verified) | Nullable parameter with a default awakes to null, never the default (`DataClassAwaker.kt:100-125`) |
| D2 | defect | open (agent only) | `val x: N?` over a value class with nullable inner awakes null to `N(null)` (`ValueClassAwaker.kt:53`) |
| D3 | defect | open (verified) | `Cached` keyed on `data` equality: context ignored, equal instances with differing `@Slumber.Field` values collide, deep hash per call (`DataClassSlumberer.kt:147`) |
| D4 | defect | open (verified) | Returns a live `MutableMap`; with the cache the same instance is handed out repeatedly (`:194`) |
| D5 | defect | open (verified) | No `stepInto` on slumber: every nested slumber error reports path 'root' (`:192`) |
| D6-D14 | smell, design | open (D7, D12-D14 agent only) | `remove` guard, object singleton accepts any input, key mismatch, wrong diagnosis, per-call `withNullability`, dead `nullables`, dispatch divergence |
| D15 | docs | unverified | KDoc claims `init { require }` runs when a value class is awoken; load-bearing security advice, 2-line probe never run |
| E1 | defect | open (agent only; reproduced in ULTRA-00154) | Awaker reads the discriminator from `cls`, slumberers hop to the parent (`polymorphism/Polymorphic.kt:139` vs `:172-174`) |
| E2 | defect | open (agent only) | Instantiable parent not in the child map recurses to `StackOverflowError` (`PolymorphicParentSlumberer.kt:33`) |
| E3 | defect | open (agent only) | Unregistered child: parent overwrites the correct discriminator with null |
| E4 | defect | open (agent only) | Duplicate identifiers: last wins silently (`Polymorphic.kt:157`) |
| E5 | defect | open (agent only) | `getChildren` returns duplicates (`:245-250`) |
| E6 | defect | open (agent only) | Generic child awoken through the KClass overload loses its type arguments (`PolymorphicAwaker.kt:41`) |
| E7 | defect | open (agent only) | Discriminator overwrites a real property of the same name |
| E10 | defect | open (agent only) | `indexedSubClasses()` swallows every `Throwable` into an empty set (`polymorphic.kt:16-21`) |
| E8, E9, E11, E12 | design | open (agent only) | Bare `@SerialName` makes a child; no diagnostics on any polymorphic failure; seven minor items; the FQCN as identifier discloses layout and breaks on rename |
| E13 | security | collected | ClassIndex-fed `childTypes` widens the awakable set to every indexed subclass on the classpath |
| F1 | defect | open (probed 2026-07-29) | `List<*>`, `Set<*>`, `Array<*>` awake with a `NullPointerException` (`CollectionAwaker.kt:40,46,79`) |
| F2 | defect | open (agent only) | Null-value relaxation for `Map<K, *>` is dead code (`MapAwaker.kt:29-39`) |
| F3 | defect | open (agent only) | Map key collisions collapse silently |
| F4 | defect | open (agent only) | One-shot iterable plus the retry yields an empty collection instead of an error |
| F5-F7, F9 | design, smell | open (agent only) | Convention-only null safety of primitive arrays, arg-less arrays, `Map<*, V>` key fallback is String, five minor items |
| F8 | security-adjacent | open (agent only) | Raw map key goes into the path unbounded and unescaped (`MapAwaker.kt:61`) |
| G1 | defect | open (agent only) | Boolean: `toInt()` truncation, string rules differ from number rules (`boolean.kt:25,28`) |
| G2 | defect | open (agent only) | NaN awakes as 0 for Byte, Short, Int |
| G3 | defect | open (agent only) | Long: 2^63 passes the range check; strings parse via Double, so longs above 2^53 collapse (`long.kt:32,41`) |
| G4 | defect | open (agent only) | Double to Float without range check gives Infinity |
| G5 | smell, design | open (agent only) | Three minor items |
| H1 | defect | fixed (ULTRA-00294) | Unsafe timezone cast in the Mp awakers |
| H2 | defect | open (agent only) | `MpLocalTime` writes millis of day, `java.time.LocalTime` seconds of day; no range validation on the Mp side |
| H3 | defect | fixed (ULTRA-00294) | Unknown zone threw in `ZonedDateTimeCodec` |
| H4 | defect | open (agent only) | `ZoneOffset` field slumbers but cannot awake (`JavaTimeModule.kt:42`) |
| H5 | defect | fixed | kotlinx `LocalDateTime` wrote "Z" |
| H6, H7 | smell, design | open (agent only) | `Date` human field in the JVM zone; family drift; `MpTimezone` accepts any string (left out of ULTRA-00294 on purpose) |
| I1 | defect | open (agent only) | JSON integers beyond Long become a lossy Double (`JsonUtil.kt:34`) |
| I2 | defect | open (agent only) | Unchecked `Map<String, Any?>` cast gives a raw `ClassCastException` (`JsonUtil.kt:62`) |
| I3 | smell, design | open (agent only) | Seven minor items, among them the misleading multiplatform surface |

**Other tickets.**

| Ticket | State | What is left |
|---|---|---|
| ULTRA-00147 arrays | PAUSED; code landed 305d7c45 | The review gate was never run (review record empty). Follow-ups: star projection (= F1) and the dead `MutableX` branches (= C8) |
| ULTRA-00154 intermediate sealed | NOT STARTED | Same defect as E1; reproduced 2026-07-30; fix direction written, not decided |
| ULTRA-00180 `@Slumber.As` residue | NOT STARTED | Five work items and one decision (section 3: a public round-trip check). Sections 1, 2 and 4 are mostly `karango/ksp`, `monko/ksp`, `monko/core`, outside a slumber track |
| ULTRA-00179 docs `@Slumber.As` | NOT STARTED | Waits on the maintainer's look and on ULTRA-00180 section 3 |
| ULTRA-00294 date awakers | DONE 2026-11-06 | Gate passed in one round at `reviewer-high` |
| ULTRA-00159 "Deferred to the slumber pass" | open | `Cached` ignores the context (= D3), `SlumberCache.remove` guard (= D6) |
| ULTRA-00211 ledger row | confirmed, no ticket | Any Number is a `ts`: NaN decodes to 1970, Infinity clamps. Same `is Number -> ts.toLong()` in `MpZonedDateTimeCodec.kt:25`, `MpInstantCodec.kt:20` and kotlinx `LocalDateTimeCodec.kt:36` |
| ULTRA-00151 rest codec config | NOT STARTED | Apps cannot register a `SlumberModule` in funktor-rest (wave 3; depends on A2 and A3) |
| ULTRA-00175 red team Redacted | collected | Includes the `BuiltInModule` branch order |
| ULTRA-00058 red team error disclosure | collected | Has the awaker failure scenario |

**Reflection and common, as far as Slumber's correctness goes.**

- ULTRA-00148 fixed the star projection, nullable `T?`, and the caches.
- ULTRA-00148 left open, as far as I read: #9 (`ctorFields2Types` uses `first`, so a non-property ctor parameter throws `NoSuchElementException`), the inner-class part of #10, #12 (raw `ClassCastException` for a type-parameter classifier), #13 (duplicate meta-annotations, harmless today), #8 (no eviction), #16.
- ULTRA-00143 has nothing open that touches Slumber (`MutableTypedAttributes` reads are fixed).

### 4. Risk areas, ranked

1. **Shared mutable caches under concurrency (A1, A3, A4, D3, D4).**
   - Every request thread writes the same `LinkedHashMap`s.
   - funktor-rest shares one `SlumberCache` sized at 10 % of heap across per-request configs that carry different `Database` and `EntityCache` attributes (`index_jvm.kt:64-87`).
   - If any slumberer's output depends on the context, one request can be served another's shape. I did not check whether Vault's slumberers do.
   - This is the highest risk because it is live in every production server and has no test.
2. **Untrusted input through `SlumberRestCodec`.**
   - No depth or size limit exists anywhere. `JsonUtil.unwrap` and `toJsonElement` recurse (`JsonUtil.kt:26,57`), and every awaker recurses. A `StackOverflowError` is an `Error` and passes every catch. Hypothesis, not probed.
   - A rejected body is awoken twice (`Codec.kt:122-126`).
   - `AwakerException` keeps the whole input and puts up to 8,192 characters of it in the message (`Awaker.kt:61-71`). The REST codec cleans the message but keeps the cause.
   - Coercion is lenient: any non-numeric string awakes to `false` for a Boolean (`boolean.kt:28-33`); any non-null input yields an object singleton (D7).
   - Map keys go into paths raw (F8).
   - The polymorphic allow-list is closed but wider than the declaration (E13).
3. **Silent data loss on stored data.**
   - An optional field that fails to awake silently takes its default (`DataClassAwaker.kt:93-97`); written back, the stored value is gone.
   - Also D1, D2, F3, G2-G4, I1, C1, E1, E3, E4.
   - These affect karango and monko documents, so every fix needs a rule about stored shapes.
4. **Polymorphism (E1-E13).** Round-trip asymmetries and two stack overflows; the whole cluster was never coordinator-verified. `ultra/codegen` mirrors these rules (`TypeWalker`), so a change here changes generated TypeScript.
5. **Dispatch order in `BuiltInModule` (C1-C5).** Load-bearing branch order; awake and slumber dispatch on different things (declared type against runtime class).
6. **Datetime drift (H2, H4, H6, H7, the `ts` Number hole).** Three families read the same wire shape three ways.
7. **Performance.**
   - Every nested value resolves its codec by hashing a `KType` (`SlumberConfig.kt:83,94`).
   - `withNullability(true)` allocates per optional field per call (D10).
   - `Cached` hashes whole object graphs per call (D3).
   - `primaryConstructor` is computed eagerly (C4).
   - The claim "fast pass, no overhead" in the docs has no number behind it. No benchmark exists in the module; only a playground at `src/jvmMain/kotlin/slumber_test.kt`.
8. **API and contracts (B1-B3, B11).** `SlumberException : Throwable` is the costliest to change, as it is a public break.
9. **Platform.** The JS target carries almost nothing; the docs say "runs on the JVM". Low risk, but the build claims more than exists (I3/DS2).
10. **Docs.** `ultra/slumber/README.MD:22-25` shows `Slumber.awake(user)` and `Slumber.unawake(...)`, an API that does not exist.

### 5. Proposed plan

Track ownership per ULTRA-00316: the Slumber track owns `ultra/slumber` and `ultra/slumber-test-classes` only. Consumers are read, never edited; findings there become tickets for their owners.

| Step | Goal | Reads / produces | Checked by | Size |
|---|---|---|---|---|
| **A. Characterization** | Pin today's behaviour before any change | A round-trip matrix spec: every builtin type × (non-null, nullable, default, in List, in Map value, as Map key, in data class, under a sealed parent); expected value is today's output, defects included and marked with their finding ID. A second table: awake of wrong-typed input per type | Mutation checks on the matrix (one mutant per codec family, about 20, as for Kontainer); full slumber jvmTest green | 1 implementer, 2-3 new spec files, no main change; 1 delta review |
| **B. Baseline benchmark** | Numbers before any change | A benchmark spec in `jvmTest`, excluded from the normal run by a tag (no new module, so no `settings.gradle` change). Shapes: flat data class (10 scalars); nested (3 levels, 50-element list); sealed hierarchy list; map-heavy; datetime-heavy; cold resolution (fresh `Lookup`); a rejected input (two-pass cost); with and without `SlumberCache`; 8 threads on one codec. Measures ns/op and allocated bytes/op after warm-up | Run three times; spread under 10 % or the shape is reworked; numbers go into the ticket | 1 implementer, 1 file |
| **C. Deep review, round 1, blind** | The whole module under three charters at the top level | Seven parts, below. Reviewers get no ULTRA-00163 text | Every finding verified by a failing test or a probe before it enters the ledger | 7 parts × 3 charters = 21 reviewer runs |
| **D. Adjudication** | One ledger | Merge C's findings with the 74 open rows of ULTRA-00163; probe the 45 agent-only rows and D15, C2, C4, B7; each row ends as confirmed (with a failing spec), refuted, or decision needed | A failing spec per confirmed defect, committed as pending or expected-failure | 1-2 runs per cluster (9 clusters) |
| **E. Decisions** | The maintainer settles the design questions | A decision list (section 6 and what D adds) | Maintainer's word in the ticket | none |
| **F. Fix batches by risk** | Close the defects | F1 concurrency and caching (A1-A6, D3, D4, D6; files: `SlumberConfig.kt`, `Codec.kt`, `DataClassSlumberer.kt`). F2 hostile input (depth guard, error content, F8, coercion as decided, the `ts` hole). F3 data-class and value-class integrity (D1, D2, D5, D8-D11). F4 polymorphism (E1 with ULTRA-00154, E2-E10, C1). F5 collections (F1-F4 with the follow-ups of ULTRA-00147, C3, C5). F6 primitives (G1-G4). F7 datetime (H2, H4, H6, H7). F8 API (B1-B3, B11) | Each batch through the review gate. Strict tier for F1, F2, F4; standard for the rest. Mutation checks on every new test. Step A's matrix updated where a pinned defect is fixed. Compile sweep and the suites of vault, karango, monko, funktor-rest. Benchmark re-run after F1 and F3 | 8 batches, 2-4 rounds each |
| **G. Features** | The open feature tickets | ULTRA-00147: run its missing gate as part of C part 4, close with F5. ULTRA-00154: inside F4. ULTRA-00180: section 3 is a decision, then a small Slumber change; sections 1, 2, 4 go to the persistence track | The gate of the batch they ride in | inside F4, F5 |
| **H. Red-team ticket** | Collected attack scenarios, not run in this track | One ticket: depth and width bombs, two-pass amplification, cache poisoning and cross-request shapes, discriminator abuse (E13, defaults, aliases), numeric edges, singleton and Boolean confusion, key-into-path forging, input echo in exceptions and logs, placeholder read-back, value-class invariants (D15) | Run per ULTRA-00316 when the area closes | 1 run to write |
| **I. Docs** | Docs match settled code | README fix; error-handling and coercion pages; ULTRA-00179; a page on thread safety and caches. In `docs-site`, by the docs track | Docs review | after F |

**The seven parts of step C** (each small enough to read completely):

| Part | Scope | Files | Lines |
|---|---|---|---|
| 1 | Engine: jvmMain root without `polymorphic.kt`, plus `BuiltInModule` | 10 | ~950 |
| 2 | Objects and Redacted: `builtin/objects`, `builtin/model` | 9 | 653 |
| 3 | Polymorphism: `builtin/polymorphism`, root `polymorphic.kt`, common `Polymorphic.kt`, `AdditionalSerialName.kt` | 7 | ~570 |
| 4 | Collections and primitives | 14 | 609 |
| 5 | Datetime | 19 | 953 |
| 6 | kotlinx interop: `builtin/kotlinx`, `JsonUtil.kt`, `slumber_helpers.kt` | 7 | ~320 |
| 7 | The seam, read-only: `SlumberRestCodec`, `funktor/rest/.../index_jvm.kt`, `KarangoCodec`, `MonkoCodec`, the four files in `ultra/vault/.../slumber/`, `ReifiedKType.kt`. Question: does each caller use Slumber within its contract? | ~10 | |

**Sequence and parallelism.**

- A and B touch only new test files and can run in parallel with each other. C is read-only, but the review-loop rule forbids edits or mutation checks in a tree while a round reads it, so C reads a snapshot (a commit) or starts after A and B are merged.
- The seven parts of C run in parallel.
- D follows C. E follows D.
- Fix batches F1, F3, F4 and F5 all touch `BuiltInModule.kt` or `DataClassSlumberer.kt`, so they are sequential in one track: F1, F2, F3, F4, F5.
- F6 (`builtin/primitive`) and F7 (`builtin/datetime`) share no files with the others and could be a second worktree. That stays within the three-track limit only if another track is idle.
- F8 goes last and alone (public break).
- Wave 2 track B (vault, karango, monko) depends on Slumber's public behaviour. By the plan's rule, Slumber batches that change behaviour merge first and track B rebases.
- H can be written any time after D.

### 6. Decisions for the maintainer

1. **Scope: the whole module or JVM first?** Recommendation: the whole module in one pass. It is 67 files and the common part is 5.
2. **Reflection first or alongside?** Recommendation: alongside. `ReifiedKType.kt` (155 lines) goes into part 7; its open findings #9, #10, #12 are fixed by the track that owns reflection (wave 1 track B) before F3 starts.
3. **May stored shapes change?** Recommendation: no written shape changes without a migration note. Reads may become stricter only where today's result is already wrong (NaN to 0, 2^63). Anything that would make existing documents unreadable (for example validating `MpTimezone`) needs your yes per case. H2 (`MpLocalTime` millis against `LocalTime` seconds) stays as is and gets documented.
4. **May public API break?** Candidates: `SlumberException` to `Exception` (B1), the `slumber(KClass<T>): T?` return type (B3), the contracts (B2), `Lookup` out of the data class (A5). Recommendation: yes, in one batch (F8) with one changelog entry, since 0.x releases already carry breaks.
5. **Coercion strictness for request bodies.** Should "abc" stay `false` for a Boolean, a fractional string truncate to an Int, any input yield an object singleton? Recommendation: keep lenient coercion where it is lossless ("42" to 42); refuse where it invents a value. Decide once, as a table, in step E.
6. **Optional fields that fail to awake take their default silently.** Keep (documented as graceful degradation), or fail? Recommendation: keep for now, add a diagnostic log, and put a strict mode on the feature list. This is the single largest silent-data-loss path.
7. **Nullable parameter with a default and an absent key (D1): null or the default?** Recommendation: the default, as kotlinx.serialization does; an explicit null stays null.
8. **Limits for untrusted input.** A maximum depth in the codec (configurable, default around 200 or 500)? Recommendation: yes for depth. Size belongs to the HTTP layer.
9. **The cache strategy (A1-A4, D3, D4).** Recommendation: concurrent maps with a sentinel for "no codec"; a fresh `Lookup` whenever attributes change; the slumber cache returns immutable or copied maps. Whether the cache key stays equality-based waits for the benchmark numbers.
10. **Which "missing features" do you have in mind?** Candidates I found:
    - star projections;
    - declared `Collection<T>` and concrete collection types;
    - enum constants with bodies;
    - `ByteArray` as base64 (F9/C14);
    - `Duration` and unsigned types (refused today, `BuiltInModule.kt:55-67`);
    - a strict mode;
    - app-registered modules in funktor-rest (ULTRA-00151);
    - a public round-trip check for `@Slumber.As` (ULTRA-00180 section 3).
    
    Recommendation: decide after step D; features come after the fixes.
11. **Gate strictness.** Recommendation: strict for F1, F2 and F4 (shared state, untrusted input, deserialization surface); standard for the rest; step C at the top reviewer level throughout, per your word.
12. **Blind round or guided by ULTRA-00163?** Recommendation: blind, then merged. Overlap between the two is a free measure of what each missed.
13. **Benchmark home.** A tagged spec inside `ultra/slumber` (my recommendation; no build change), or a JMH module (better numbers, but a coordinator change to `settings.gradle`)?
14. **JS target.** Keep the near-empty JS target, or say plainly that Slumber is JVM with a small common part? Recommendation: keep the build, fix the wording.

### 7. What I could not determine by reading

- Whether any of the 74 open rows still reproduce. Nothing was run. The `TODO(scan)` markers are still present, which is the only evidence.
- Whether deep nesting overflows the stack, and at what depth, in `JsonUtil.unwrap`, in kotlinx's parser, or in the awakers.
- Whether any Vault slumberer's output depends on the context, which decides whether D3 is a cross-request leak or only a correctness smell.
- Whether `init { require }` runs when a value class is awoken (D15).
- Whether the recorded 75 specs (July) and my count of 66 spec files differ only by counting method. Today's test count was not re-run.
- The actual performance profile. The hot spots in section 4 are from reading, not from a profiler.
- Whether production projects outside this repo use `Polymorphic.Parent` companions, custom modules or `withSlumberCache`. Inside the repo there are no production `Polymorphic.Parent` companions (ULTRA-00154), and only funktor-rest installs a slumber cache.
- The model and effort of the ULTRA-00163 scan; the ticket does not record them, and its verbatim agent reports were in a session scratchpad that is not committed.
- The remaining "Open" list of ULTRA-00148 in full; I read the findings tables and the done table, not every later section.

## Step A (characterization matrix, 2026-12-08)

Branch `wt/slumber-matrix`. Tests only, no production change. Every expectation is what master 3f65d071 does today,
defects included; a pinned defect is not the wanted behaviour, and its cell changes when step F fixes it.

**Files** (`ultra/slumber/src/jvmTest/kotlin/matrix/`):

| File | What |
|---|---|
| `MatrixFixtures.kt` | Fixture types (one sealed child per row, `MxBox`, `MxDefault`, `MxNullDefault`), the row model (`Res`, `Cell`, `Dim`, `Pin`, `MatrixRow`), `normalize`, `shouldEqualStrictly` |
| `RoundTripMatrixSpec.kt` | 56 rows x 11 columns = 616 cells, plus 7 pins beyond the matrix: 623 tests |
| `WrongTypeAwakeSpec.kt` | 56 rows x 15 probes = 840 cells (each checks non-null, nullable and optional field), a coverage test, 11 pins for types outside the set: 852 tests |

**Columns** of the round-trip matrix: non-null, nullable, null as nullable, null as non-null, default, nullable default,
in List, in Map value, as Map key, in data class, under a sealed parent. Each cell slumbers the input and compares;
then awakes the EXPECTED slumbered value and compares, so the two sides are checked independently.

**Probes** of the wrong-type table: `"abc"`, `"42"`, `""`, `42`, `4.2`, `NaN`, `true`, `["abc"]`, `{x: "abc"}`,
`{1: "abc"}`, `Double.MAX_VALUE`, `2^63` as Double, `2^32` as Long, `"9007199254740993"`, `{ts: NaN, timezone: "UTC"}`.
The optional-field check pins risk 3 of section 4 in every cell: an unreadable value silently becomes the default.

**Types covered (56 rows):** Boolean, Byte, Short, Int, Long, Float, Double, Char, String, Number; Any, Serializable,
Unit; JsonElement, JsonObject, JsonArray, JsonPrimitive, JsonNull; List, Iterable, Set, Map, `Array<T>` and the eight
primitive arrays; enum, enum constant with a body, object, data class, no-arg class, sealed parent, user value class,
`Redacted<T>`; `java.util.Date`, java.time LocalDate, LocalDateTime, LocalTime, Instant, ZonedDateTime, ZoneId,
ZoneOffset; kotlinx LocalDate, LocalDateTime; MpInstant, MpLocalDate, MpLocalDateTime, MpLocalTime, MpLocalTimeSlot,
MpZonedDateTime, MpTimezone.

**Left out, and why:** `Nothing` (no values; it is the stand-in class of null, covered by the two null columns);
`MutableList`/`MutableSet`/`MutableMap` (the same KClass as List/Set/Map on the JVM, C8); declared `Collection<T>` and
star projections (no awaker: pinned once as C3 and F1, not as rows); stdlib value classes `Duration`, `UInt` (refused
both ways by design, pinned once); `BigDecimal`/`BigInteger` (no codec of their own: pinned once each as A-6, not as
rows); a
`Polymorphic.Parent` companion parent as a row (the sealed parent is the row; the companion parent is pinned for E3);
`@Slumber.Field` and `@Slumber.As` (annotations, not types; covered by existing specs).

**Defects pinned** (ID, one-line reproduction against `Codec.default`, severity guess):

| ID | Reproduction | Severity |
|---|---|---|
| C1 | `slumber(typeOf<MxVcParent>(), MxVcLeaf("leaf"))` is `"leaf"` (no discriminator); awaking `"leaf"` as the parent throws `AwakerException` | major |
| C2 | `slumber(typeOf<List<MxBodyEnum>>(), listOf(MxBodyEnum.WithBody))` throws `IllegalStateException` "no known way to slumber"; fine only as a declared root | major |
| C3 | `Collection<Int>` slumbers to `[1]`; `awake(typeOf<Collection<Int>>(), listOf(1))` throws `IllegalStateException` | minor |
| C6, B2 | `awake(typeOf<Unit>(), "abc")` and `slumber(typeOf<Unit>(), null)` give null for a non-null type; `awake(typeOf<MxBox<Unit>>(), mapOf("v" to null))` throws `AwakerException` | minor |
| C7 | `codec.slumber(Any())` throws `StackOverflowError` | minor |
| D1 | `awake(typeOf<MxNullDefault<Int>>(), mapOf("key" to "Int"))` gives `v = null`, not the default; holds for all 56 rows | major |
| D2 | `awake(typeOf<MxVcNullableHolder>(), mapOf("x" to null))` gives `MxVcNullableHolder(MxVcNullable(null))`, not `x = null` | major |
| D7 | `awake(typeOf<MxObject>(), "abc")` (any of the 15 probes) gives `MxObject` | minor |
| E3 | `slumber(typeOf<MxOpenParent>(), MxUnregisteredChild(2))` gives `{n: 2, _type: null}` | major |
| E6 | `awake(typeOf<MxParent>(), {v: {x: 1, y: 2}, _type: "Generic"})` gives `MxGenericChild(v = {x: 1, y: 2})`, a raw map | major |
| F1 | `awake(typeOf<List<*>>(), listOf(1))`, `Set<*>` and `Array<*>` throw a raw `NullPointerException` | minor |
| F2 | `awake(typeOf<Map<String, *>>(), mapOf("a" to null))` throws `AwakerException` | minor |
| F3 | `awake(typeOf<Map<Int, String>>(), linkedMapOf("1" to "first", 1 to "second"))` gives `{1: "second"}`; slumbering keys `listOf(1)` and `setOf(1)` keeps one entry | minor |
| F9 (C11, C14) | every non-scalar key (dates, data classes, objects, lists, arrays, JSON) slumbers to a Map or List used as a key, fine in memory, no JSON object key; a ByteArray is a List of Bytes | design |
| G1 | Boolean from `"abc"`, `""`, `"9007199254740993"`, `4294967296L` is `false`; BooleanArray from `["abc"]` is `[false]` | major |
| G2 | Byte, Short, Int from `NaN` are `0` | major |
| G3 | Long from `9.223372036854775807E18` is `Long.MAX_VALUE`; from `"9007199254740993"` is `9007199254740992` | major |
| G4 | Float from `Double.MAX_VALUE` is `Infinity` | minor |
| G5 | Byte/Short/Int/Long and LocalTime/MpLocalTime from `4.2` truncate; Number from `"42"` is `42.0` | design |
| H2 | java.time LocalTime writes seconds (`37230`), MpLocalTime millis (`37230123L`); MpLocalTime from `Double.MAX_VALUE` or `2^63` is 07:12:55.807, from `2^32` is 17:02:47.296 | major |
| H4 | ZoneOffset slumbers to `"+02:00"`; every awake (non-null, nullable, optional field) throws `IllegalStateException`, which escapes the optional-field fallback | major |
| H6 | `j.u.Date` writes `human = Date.toString()` (JVM zone) next to `timezone: "UTC"` | smell |
| H7 | MpTimezone from `"abc"`, `""`, `"42"` awakes | minor |
| I2 | JsonElement or JsonObject from `{1: "abc"}` throws a raw `ClassCastException`, also as nullable and as an optional field | minor |
| ts-NaN (ULTRA-00211) | `{ts: NaN, timezone: "UTC"}` awakes to 1970-01-01 for Date, java.time LocalDate/LocalDateTime/Instant/ZonedDateTime, kotlinx LocalDate/LocalDateTime, MpInstant/MpLocalDate/MpLocalDateTime/MpZonedDateTime | major |
| A-1 (new) | `awake(typeOf<JsonElement?>(), null)` and `JsonNull?` give `JsonNull`, so a null field comes back as JsonNull | smell |
| A-2 (new) | below a millisecond is dropped silently for java.time LocalDateTime, Instant, ZonedDateTime and kotlinx LocalDateTime; java.time LocalTime drops below a second (`10:20:30.123456789` comes back `10:20:30`) | design |
| A-3 (new) | `awake(typeOf<JsonNull>(), "abc")` (any probe) gives JsonNull | minor |
| A-4 (new) | `awake(typeOf<MxVc?>(), listOf("abc"))` and `Redacted<String>?` throw `AwakerException` instead of null (the inner awaker is non-null) | minor |
| A-5 (new) | NaN read as 0 outside G2: Boolean `false`, java.time LocalTime 00:00, MpLocalTime 00:00 | major |
| A-6 (new) | `awake(typeOf<MxBox<Number>>(), mapOf("v" to BigDecimal.ONE))` passes it through, but `slumber(typeOf<MxBox<Number>>(), MxBox(BigDecimal.ONE))` and `slumber(typeOf<Any>(), BigDecimal.ONE)` throw `IllegalStateException` "no known way to slumber" (runtime-class dispatch, no codec); only a declared `Number` root slumbers it. Same for BigInteger | major |
| risk 3 | `awake(typeOf<MxDefault<Int>>(), mapOf("key" to "Int", "v" to "abc"))` gives the default `42`, silently; pinned in all 840 cells | design (decision 6) |

Pinned as by design, not defects: a null non-null value class slumbers to null (BuiltInModule comment); JsonNull is
never NonNull-wrapped when slumbering, and its awaker never returns null; reading `Redacted.PLACEHOLDER` throws; a Char takes the first character of a string;
`Duration` and `UInt` are refused.

**Datetime-dependent rows.** None of the 1,475 tests uses `MpLocalTime.jvm` or `asDateRange`, so the datetime track
changes neither. The Mp rows do depend on ultra/datetime: the `human` strings of MpInstant, MpLocalDate,
MpLocalDateTime and MpZonedDateTime come from its ISO formatting, and the MpLocalTime cells from
`MpLocalTime.of`/`ofMilliSeconds`. If the merge changes those, these rows change with it.

**Mutation checks** (38 mutants, one or more per codec family; `cp` backup, mutate, full `:ultra:slumber:jvmTest`,
restore, `cmp` identical every time; failures counted from the test XML; M20 and M26 first failed to compile and were
rewritten):

| Mutant | File | Change | Result |
|---|---|---|---|
| M01 | `primitive/boolean.kt` | `toInt() != 0` to `== 0` | killed (6) |
| M02 | `primitive/byte.kt` | String branch returns null | killed (1) |
| M03 | `primitive/int.kt` | G2 fix (NaN rejected) | killed (1) |
| M04 | `primitive/long.kt` | G3 fix (`< 2^63`) | killed (1) |
| M05 | `primitive/float.kt` | G4 fix (Infinity rejected) | killed (1) |
| M06 | `primitive/char.kt` | only one-character strings | killed (4) |
| M07 | `primitive/string.kt` | Boolean branch removed | killed (3) |
| M08 | `primitive/number.kt` | `"42"` read as Long first | survived, then killed (2) after the fix below |
| M09 | `collections/CollectionAwaker.kt` | Set built as List | killed (8) |
| M10 | `collections/CollectionSlumberer.kt` | arrays slumber to null | killed (81) |
| M11 | `collections/MapAwaker.kt` | F2 fix (`TypeRef.AnyNull`) | killed (1) |
| M12 | `collections/MapSlumberer.kt` | keys not slumbered | killed (42) |
| M13 | `objects/EnumCodec.kt` | name lower-cased | killed (11) |
| M14 | `objects/ObjectInstanceCodec.kt` | D7 fix (Map only) | killed (12) |
| M15 | `objects/DataClassAwaker.kt` | D1 fix, absent-key order only | survived: equivalent, see below |
| M15b | `objects/DataClassAwaker.kt` | D1 fix, order plus no `nullables` pre-map | killed (56) |
| M15c | `objects/DataClassAwaker.kt` | no `nullables` pre-map only | survived: equivalent, see below |
| M16 | `objects/DataClassSlumberer.kt` | keys upper-cased | killed (232) |
| M17 | `objects/ValueClassAwaker.kt` | inner String upper-cased | killed (10) |
| M18 | `polymorphism/PolymorphicChildSlumberer.kt` | no discriminator | killed (7) |
| M19 | `polymorphism/PolymorphicParentSlumberer.kt` | no discriminator | survived, then killed (1) by the E3 pin added for it |
| M20 | `polymorphism/PolymorphicAwaker.kt` | identifier lower-cased | killed (55) |
| M21 | `model/RedactedCodec.kt` | placeholder check off | killed (7) |
| M22 | `kotlinx/KotlinXJsonObjectCodec.kt` | Map branch returns null | killed (10) |
| M23 | `kotlinx/KotlinXJsonNullCodec.kt` | A-3 fix (null only) | killed (15) |
| M24 | `commonMain/JsonUtil.kt` | integers unwrapped as Double | killed (9) |
| M25 | `datetime/javatime/LocalTimeCodec.kt` | seconds + 1 | killed (9) |
| M26 | `datetime/javatime/ZonedDateTimeCodec.kt` | zone written as UTC | killed (9) |
| M27 | `datetime/javatime/JavaTimeModule.kt` | H4 fix (ZoneOffset awaker) | killed (24) |
| M28 | `datetime/kotlinx/LocalDateTimeCodec.kt` | ts + 1 | killed (9) |
| M29 | `datetime/mp/MpInstantCodec.kt` | `ts` must be a Long | killed (1) |
| M30 | `datetime/mp/MpLocalTimeCodec.kt` | H2 range check | killed (4) |
| M31 | `datetime/mp/MpTimezoneCodec.kt` | H7 fix (validated zone) | killed (4) |
| M32 | `SlumberConfig.kt` | unresolvable type throws IllegalArgumentException | killed (27) |
| M33 | `SlumberModule.kt` | nullable awakers NonNull-wrapped too | killed (633) |
| M34 | `kotlinx/KotlinXJsonObjectCodec.kt` | awakes a plain Map instead of a JsonObject | killed (9); 1 before the fix below |
| M35 | `kotlinx/KotlinXJsonElementCodec.kt` | awakes a JSON object as a plain Map | killed (2); survived before the fix below |
| M36 | `kotlinx/KotlinXJsonArrayCodec.kt` | awakes a plain List instead of a JsonArray | killed (8); 1 before the fix below |

What the survivors meant:

- **M08: the comparison was too weak.** kotest 6.2.6 `shouldBe` treats numbers of different types as equal. One-command
  experiment: `42L shouldBe 42.0`, `7.toByte() shouldBe 7`, `Res.Is(42L) shouldBe Res.Is(42.0)`, `listOf(42L) shouldBe
  listOf(42.0)` and the same in a Map all pass (5 of 5). The matrix now compares with plain Kotlin equality
  (`shouldEqualStrictly`). M01 to M07 ran before that change and were killed already; a stricter comparison only
  adds failures. M08 and every later mutant ran under it. The existing primitive specs compare with
  `shouldBe`, so they do not check the number type of a result; that is a trap for `.claude/skills/testing/`.
- **M15 and M15c: D11 is half true.** The `nullables` pre-map is redundant in today's code (M15c is equivalent), but it
  also forces null for an absent nullable parameter on its own, so reordering the `when` (M15) does not fix D1. A D1
  fix has to change both (M15b). Input for step D.
- **M19:** the parent slumberer writes the discriminator a second time (E11, P15), which matters only for an
  unregistered child. No row had one; the E3 pin was added and kills it.
- **M34 to M36 (review round 1, MINOR):** a JsonObject equals a plain Map and a JsonArray a plain List of the same
  content, so the strict comparison did not see the container type. `normalize` now tags every JSON element with its
  class. Under the old `normalize` M35 survived and M34, M36 died in one cell each (the sealed child cast).

**Test counts** (XML, `:ultra:slumber:jvmTest`, final run): 86 spec files, 2,756 tests, 0 failures, 0 errors, 0
skipped. The two matrix specs: 623 + 852 = 1,475; the rest of the module 1,281.

A fixture trap met on the way: a row whose sample comes from a Java factory (`LocalDate.of`) infers `T` as a platform
type, and `typeOf<T?>()` of it is not nullable. Those rows name their type explicitly.

## Step B: baseline

Benchmark spec: `ultra/slumber/src/jvmTest/kotlin/benchmark/SlumberBenchmarkSpec.kt` (2026-12-08, branch
`wt/slumber-bench`). No production or build change.

**How to run** (from the worktree or checkout root):

```
KOTEST_TAGS=SlumberBenchmark console/wt-gradle.sh :ultra:slumber:jvmTest
```

The table goes to stdout, which lands in the `system-out` of
`.build-claude/ultra/slumber/test-results/jvmTest/TEST-io.peekandpoke.ultra.slumber.benchmark.SlumberBenchmarkSpec.xml`
(lines prefixed `SLUMBER-BENCH`). One run takes about 2 minutes.

**Exclusion.** The spec carries `@Tags("SlumberBenchmark")` and `@RequiresTag("SlumberBenchmark")` (kotest 6.2.6). With
no tag expression the spec is skipped; `KOTEST_TAGS` (read by kotest's `SystemPropertyOrEnvTagExtension`) reaches the
test JVM through the Gradle daemon environment, as the `ULTRA_TEST_*` variables of `wt-gradle.sh` already do. With the
tag set, every untagged spec is skipped and only the benchmark runs. Proof, 2026-12-08: a plain
`console/wt-gradle.sh :ultra:slumber:jvmTest` wrote 85 XML files, none for the benchmark, 1282 tests, 0 failures,
0 errors, 0 skipped; with the tag: 1 test run, 1269 skipped.

**Method.** One JVM per run (Java 17.0.17, 16 CPUs, 512 MB heap, the Gradle test defaults). Per row: `System.gc()`,
3 s warm-up, then 30 batches sized to about 100 ms each from the warm-up rate. ns/op is the median batch (wall clock).
cpu ns/op is `getCurrentThreadCpuTime` and bytes/op is `getCurrentThreadAllocatedBytes` (`com.sun.management.ThreadMXBean`),
both over all measured batches divided by their ops. Results go to a volatile sink. Before measuring, the spec checks
each shape round-trips equal, that the cache returns the same instance, and that both rejected inputs throw.

Shapes: flat (data class, 10 scalars); nested (3 levels, a 50-element list of leaves); a 50-element `List` of a sealed
class with 3 children; map-heavy (`Map<String, Int>` 50, `Map<String, Flat>` 20, `Map<String, List<String>>` 10);
datetime-heavy (one each of `MpInstant`, `MpZonedDateTime`, `MpLocalDate`, `MpLocalDateTime`, `MpLocalTime`,
`MpTimezone`, plus 20 `MpZonedDateTime`); cold (a fresh `SlumberConfig` and so a fresh `Lookup` per op, flat shape);
rejected (nested; awake: the LAST leaf's `value` is `"not-a-number"`; slumber: a test-only module's slumberer rejects a
field that comes after the whole nested graph, because the built-in slumberers dispatch on the runtime class and have
no deep rejection of their own); flat and nested with a `SlumberCache` (`maxEntries(10_000)`, the same instance every
op, so every slumber is a hit); nested on 8 threads sharing one warmed codec (ns/op = wall time over all threads' ops;
cpu ns/op = per op per thread). Every codec is built from its own `SlumberConfig(modules = default.modules)`, because
copies of `SlumberConfig.default` share its `Lookup` (A3).

**Rework.** Round 1 (2 s warm-up, 10 batches of 200 ms, no load gate): spreads up to 65 % at load 5 to 8 (another
track's build). Round 2: 3 s warm-up, 30 batches of 100 ms, each run started at 1-minute load < 3: 14 of 20 rows under
10 %, bytes/op exact. Round 3: added cpu ns/op, start gate load < 2: 6 of 20 rows under 10 %. The load gate holds only
at the start; each run lifts the load to 5 or 6 (8 benchmark threads plus the other track).

**Spread is NOT under 10 % for most rows.** cpu ns/op moves with wall ns/op, so threads waiting for a CPU do not
explain it. The variation is between JVMs, not within one: a slow run is slow on most rows, and awake bytes/op
switches between two values from one JVM to the next (flat 888 or 944, nested 25,968 or 28,936), which points to
different JIT compilation per fork, on a machine shared with other builds. A longer run inside one JVM cannot remove
that. Only the rejected rows and cold awake are under 10 % in all six runs of rounds 2 and 3.

**Decided (maintainer, 2026-12-08): "Compare back to back, 5 JVMs".** The tagged spec stays (no build change). Today's
numbers below stand as a rough baseline with their spread recorded. Every later comparison runs the old and the new
code alternately (old, new, old, new, ...), 5 JVMs each, while no other track builds, and compares the medians per
shape.

**Comparison procedure** (helper: `ultra/slumber/src/jvmTest/kotlin/benchmark/slumber_bench.py`, Python 3, standard
library only; it sits next to the spec and is not compiled or packaged, so no build change):

1. Two checkouts side by side. NEW is the track's worktree with the change, committed. OLD is a second worktree of
   the code before the change: `console/worktree-new.sh <track>-base` (from master, so it is the old code as long as
   the change is not merged; for another base commit, create the worktree from that commit instead). Both need the
   same `SlumberBenchmarkSpec.kt`: if the change touched the spec, copy the new spec into OLD (uncommitted).
2. Make sure no other track builds (ask the coordinator), and that neither checkout has a Gradle run going.
3. Compile both once, so the first measured run does not also compile:
   `console/wt-gradle.sh :ultra:slumber:compileTestKotlinJvm` in each.
4. From either checkout's root, run the alternating series (about 2.5 minutes per JVM, so 25 minutes for 5 + 5):

   ```
   python3 ultra/slumber/src/jvmTest/kotlin/benchmark/slumber_bench.py run \
     --old ../ultra-worktrees/<track>-base --new ../ultra-worktrees/<track> --out <dir> --jvms 5
   ```

   Each run is `KOTEST_TAGS=SlumberBenchmark console/wt-gradle.sh :ultra:slumber:jvmTest` inside that checkout. After
   each run the script copies the `SLUMBER-BENCH` lines from the spec's XML
   (`.build-claude/ultra/slumber/test-results/jvmTest/TEST-io.peekandpoke.ultra.slumber.benchmark.SlumberBenchmarkSpec.xml`)
   into `<dir>/old-<n>.table` or `<dir>/new-<n>.table`, and appends `uptime` before and after to `<dir>/loads.txt`.
   It deletes the XML before each run, so a failed run cannot leave a stale table. `slumber_bench.py collect <xml>
   <table>` does the extraction alone, for a run started by hand.
5. `python3 ultra/slumber/src/jvmTest/kotlin/benchmark/slumber_bench.py compare --out <dir>` prints a Markdown table:
   per row the median over the JVMs of each side for ns/op, cpu ns/op and bytes/op, the change of the median ns/op in
   %, and each side's spread ((max - min) / min of ns/op).
6. Read it: a change smaller than the larger of the two spreads is noise. bytes/op is the steadier signal (exact
   for slumber; for awake it can take one of two values per JVM, see above). Put the table and `loads.txt` into the
   ticket of the change.

**Round 3, the final code** (spread = (max - min) / min):

| Run | Load before (1, 5, 15 min) | Load after |
|---|---|---|
| 1 | 1.87, 3.84, 3.91 | 5.60, 4.33, 4.07 |
| 2 | 1.89, 3.50, 3.99 | 4.89, 3.80, 4.02 |
| 3 | 1.87, 3.31, 3.81 | 5.63, 3.78, 3.89 |

| Shape | Dir | ns/op r1 | ns/op r2 | ns/op r3 | ns spread | cpu r1 | cpu r2 | cpu r3 | cpu spread | B/op r1 | B/op r2 | B/op r3 | B spread |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| flat | slumber | 548 | 520 | 548 | 5.5 % | 556 | 519 | 546 | 7.3 % | 1,000 | 1,000 | 1,000 | 0.0 % |
| flat | awake | 588 | 548 | 526 | 11.8 % | 597 | 554 | 522 | 14.4 % | 888 | 944 | 888 | 6.3 % |
| nested | slumber | 9,902 | 8,949 | 9,068 | 10.7 % | 9,820 | 8,992 | 8,988 | 9.3 % | 23,072 | 23,072 | 23,072 | 0.0 % |
| nested | awake | 13,809 | 12,308 | 11,764 | 17.4 % | 13,870 | 12,496 | 11,614 | 19.4 % | 25,968 | 28,936 | 25,968 | 11.4 % |
| sealed list (50) | slumber | 8,917 | 8,120 | 8,792 | 9.8 % | 8,893 | 8,205 | 8,708 | 8.4 % | 29,192 | 29,192 | 29,192 | 0.0 % |
| sealed list (50) | awake | 10,533 | 9,415 | 9,196 | 14.5 % | 10,550 | 9,681 | 9,147 | 15.3 % | 19,800 | 22,600 | 19,800 | 14.1 % |
| map-heavy | slumber | 20,944 | 17,813 | 19,412 | 17.6 % | 22,321 | 18,016 | 19,099 | 23.9 % | 33,472 | 33,472 | 33,472 | 0.0 % |
| map-heavy | awake | 22,861 | 18,468 | 17,570 | 30.1 % | 23,252 | 18,527 | 17,543 | 32.5 % | 36,440 | 37,616 | 36,440 | 3.2 % |
| datetime-heavy | slumber | 7,034 | 6,350 | 6,154 | 14.3 % | 6,907 | 6,288 | 6,103 | 13.2 % | 33,936 | 34,272 | 33,888 | 1.1 % |
| datetime-heavy | awake | 4,360 | 3,824 | 3,652 | 19.4 % | 4,336 | 3,780 | 3,631 | 19.4 % | 7,680 | 7,736 | 7,680 | 0.7 % |
| flat, cold (fresh Lookup) | slumber | 11,514 | 11,342 | 11,228 | 2.5 % | 11,487 | 11,797 | 10,891 | 8.3 % | 20,304 | 20,304 | 20,304 | 0.0 % |
| flat, cold (fresh Lookup) | awake | 3,507 | 3,370 | 3,306 | 6.1 % | 3,451 | 3,380 | 3,308 | 4.3 % | 5,792 | 5,848 | 5,792 | 1.0 % |
| nested, rejected (2 passes) | slumber | 31,842 | 32,007 | 31,730 | 0.9 % | 31,622 | 33,572 | 31,021 | 8.2 % | 58,720 | 58,720 | 58,720 | 0.0 % |
| nested, rejected (2 passes) | awake | 43,331 | 42,623 | 41,988 | 3.2 % | 42,882 | 42,286 | 41,883 | 2.4 % | 92,024 | 89,576 | 86,088 | 6.9 % |
| flat, SlumberCache | slumber | 57.3 | 50.6 | 50.8 | 13.2 % | 49.9 | 41.3 | 43.8 | 20.8 % | 67 | 68 | 52 | 30.8 % |
| flat, SlumberCache | awake | 610 | 576 | 545 | 11.8 % | 625 | 564 | 532 | 17.5 % | 944 | 944 | 888 | 6.3 % |
| nested, SlumberCache | slumber | 271 | 272 | 310 | 14.1 % | 263 | 263 | 314 | 19.7 % | 68 | 67 | 52 | 30.8 % |
| nested, SlumberCache | awake | 13,676 | 12,570 | 12,686 | 8.8 % | 13,749 | 12,576 | 13,209 | 9.3 % | 30,112 | 28,912 | 27,144 | 10.9 % |
| nested, 8 threads, one codec | slumber | 2,347 | 2,086 | 2,052 | 14.4 % | 14,825 | 13,443 | 11,958 | 24.0 % | 23,104 | 23,104 | 23,104 | 0.0 % |
| nested, 8 threads, one codec | awake | 2,865 | 2,653 | 3,212 | 21.1 % | 17,572 | 16,461 | 21,277 | 29.3 % | 30,112 | 28,912 | 27,144 | 10.9 % |

**Rounds 2 and 3 together**, six JVMs, the same warm-up and batches (round 2 loads before: 2.97, 2.87, 2.98; after:
4.07, 6.18, 3.47):

| Shape | Dir | ns/op, median of 6 | min to max | spread | bytes/op, min to max |
|---|---|---:|---:|---:|---:|
| flat | slumber | 540 | 493 to 548 | 11 % | 1,000 to 1,000 |
| flat | awake | 538 | 520 to 588 | 13 % | 888 to 944 |
| nested | slumber | 9,220 | 8,949 to 9,902 | 11 % | 23,072 to 23,072 |
| nested | awake | 11,812 | 11,441 to 13,809 | 21 % | 25,968 to 28,936 |
| sealed list (50) | slumber | 8,274 | 7,968 to 8,917 | 12 % | 29,192 to 29,192 |
| sealed list (50) | awake | 9,352 | 9,046 to 10,533 | 16 % | 19,800 to 22,600 |
| map-heavy | slumber | 19,699 | 17,813 to 20,944 | 18 % | 33,472 to 33,472 |
| map-heavy | awake | 18,416 | 17,570 to 22,861 | 30 % | 36,440 to 37,616 |
| datetime-heavy | slumber | 6,442 | 6,154 to 7,034 | 14 % | 33,888 to 34,272 |
| datetime-heavy | awake | 3,846 | 3,538 to 4,360 | 23 % | 7,680 to 7,736 |
| flat, cold (fresh Lookup) | slumber | 11,285 | 10,764 to 11,962 | 11 % | 20,304 to 20,352 |
| flat, cold (fresh Lookup) | awake | 3,429 | 3,306 to 3,734 | 13 % | 5,792 to 5,848 |
| nested, rejected (2 passes) | slumber | 31,832 | 31,127 to 32,224 | 4 % | 58,720 to 58,720 |
| nested, rejected (2 passes) | awake | 42,911 | 41,898 to 45,918 | 10 % | 86,088 to 92,024 |
| flat, SlumberCache | slumber | 53.7 | 50.6 to 60.7 | 20 % | 51 to 68 |
| flat, SlumberCache | awake | 550 | 537 to 610 | 14 % | 888 to 944 |
| nested, SlumberCache | slumber | 278 | 271 to 310 | 14 % | 51 to 68 |
| nested, SlumberCache | awake | 12,354 | 11,621 to 13,676 | 18 % | 27,144 to 30,112 |
| nested, 8 threads, one codec | slumber | 2,069 | 1,657 to 2,347 | 42 % | 23,104 to 23,104 |
| nested, 8 threads, one codec | awake | 2,732 | 2,069 to 3,212 | 55 % | 27,144 to 30,112 |

**What stands out**

- **A rejected input costs about 3.5 times an accepted one**, not 2: awake 42.9 us and 86 to 92 KB against 11.8 us and
  26 KB; slumber 31.8 us and 58.7 KB against 9.2 us and 23 KB. The tracking pass and the exception cost more than the
  first pass. Input for step H (two-pass amplification).
- **Cold slumber resolution is expensive**: 11.3 us and 20 KB for a flat class against 0.54 us warm (21 times); cold
  awake is 3.4 us (6 times). It is paid on every `Lookup` reset (`appendModules`, `prependModules`, a fresh config).
- **SlumberCache hits**: 54 ns against 540 ns (flat), 278 ns against 9.2 us (nested); 51 to 68 bytes/op. The hit
  still deep-hashes the key (D3), about 280 ns for the nested graph. Awake is unaffected, as expected. The setup check
  confirms the cache hands out the SAME map instance (D4).
- **Datetime slumber is the heaviest per value**: 6.4 us and 34 KB against awake's 3.8 us and 7.7 KB (4.4 times the
  allocation).
- **8 threads on one codec**: about 4.5 times the single-thread throughput for nested (2.1 us against 9.2 us
  slumber, 2.7 us against 11.8 us awake), but 1.3 to 1.8 times the CPU per op. Noisiest row by far. The warmed
  `Lookup` is only read here, so this says nothing about the A1/A4 races on first resolution.

## Step C: blind deep review (2026-12-08)

21 reviewer runs (7 parts x 3 charters), blind (no ULTRA-00163, no matrix, no sections 3, 4, A, B), read-only, on
master `76bb0d42`. 17 ran on `reviewer-fable-high`. The Fable limit stopped four (P1C, P2C, P7A, P7B); the maintainer
chose "Finish C on Opus high", so those four ran on `reviewer-opus-high` with the same brief. P2C reports that one
repo-wide grep printed a few one-line hits from this ticket; it says it did not use them. The 21 reports and the brief
are kept outside the repo in `../ultra-worktrees/_slumber-step-c-reports/` (P1A.md to P7C.md); finding IDs are
`P<part><charter>-<k>`. Every finding is from reading only, so every one goes to step D unverified.

No part is clean: each of the 21 reports has at least one MAJOR. The clusters below are the coordinator's grouping
for step D; "reviewers" counts the independent reports that name the defect.

| # | Cluster | Reviewers | Example IDs |
|---|---|---|---|
| C-1 | `Redacted` placeholder rejection swallowed by the optional-parameter fallback (a dumped config boots with the default secret, e.g. CSRF `CHANGE_ME`, Arango password `""`) | 4 | P1A-5, P2A-3, P2B-1, P2C-1 |
| C-2 | Generic sealed hierarchies awake children with erased type arguments (`T` fields hold raw maps) | 6 | P1A-3, P1B-2, P3A, P3B-1, P3C-1 |
| C-3 | Generic data class: nullability read from the declared `T`, so `Box<String?>(null)` cannot be read back; `ReifiedKType` maps a star projection to non-null `Any` | 7 | P1A-4, P2A-1, P2B-4, P7A-2, P7A-3, P7B-6, P7C-8 |
| C-4 | A nullable parameter with a non-null default awakes to null when the key is absent (kotlinx clients omit defaults) | 3 | P2A-2, P2B-3, P7B-4 |
| C-5 | Polymorphism: scalar children (enum, value class) lose the discriminator; discriminator name differs between write and read; `_type: null` overwrite; open parent stack overflow; duplicate identifiers last-wins; discriminator overwrites a property; non-data child writable but not readable | 3 to 6 each | P3A, P3B-2 to P3B-9, P3C-4/5, P1B-4/5, P2B-5/12 |
| C-6 | Dispatch: a data class that is `Iterable`/`Map`, and ranges, written as a bare list; enum constant with a body not slumberable; `Unit` awakes to null; declared `Collection`/`ArrayList`/`HashMap` have no awaker | 2 to 4 each | P1A-2, P1B-3, P4A-11, P2A-6, P2B-6, P1A-13 |
| C-7 | Concurrency: `Lookup` and `class2typeCache` are plain maps written by every request thread | 4 | P1A-1, P1C-7, P7A-1, P7B note |
| C-8 | Slumber cache: keyed by `equals` though output differs (`HttpStatusCode`, on by default in funktor-rest); shared `Lookup` across configs decides caching; one lock and deep hashing per node | 5 | P2A-4, P2A-5, P7B-2, P7A-6, P2C-6 |
| C-9 | Hostile input: quadratic tracking pass (shared log joined per caught exception); path copied per step with raw map keys; no depth limit (stack overflow, 500); no body size limit; map key with a newline defeats the REST message filter | 3 to 6 each | P1C-1/2/3/5, P2C-2, P3C-2, P3C-X1, P4C-1/3/4, P7C-2/3 |
| C-10 | Numbers: NaN/Infinity accepted from bodies then `render` fails on every later response; `Long` from a String through `Double` (loss above 2^53); Int NaN to 0; 2^63 saturation; Boolean garbage to false | 3 to 5 each | P4A-1/3/4/5/13, P4B, P4C-2/5/6, P7C-1, P6 |
| C-11 | Map keys: non-String scalar keys written as numbers, `ClassCastException` in the REST writer (500) | 4 | P4A-2, P4B, P6, P7B-3 |
| C-12 | Datetime: offset `ZoneId` written but unreadable; `ts` unbounded (JS clients throw on decode); `MpTimezone` accepts any string; `ts` coerced by bare `toLong()` in 13 places | 2 to 3 each | P5A-1/4/6, P5B, P5C-1/2/4 |
| C-13 | kotlinx interop (part 6): non-String map keys, non-finite numbers, unbounded recursion, integers beyond `Long` to `Double`, `JsonPrimitive`/`JsonNull` round trips | 3 | P6A, P6B, P6C |
| C-14 | Callers (part 7, consumer-owned): `String` body not JSON-decoded; `Ref<T>` ignores `T`; nested `Stored<T>` awakes to null; `Storable<T>` field never round-trips | 2 each | P7A-5, P7B-1/5/7/9, P7C-5/6 |
| C-15 | Decision, not defect: a malformed value under a nullable or optional type becomes null or the default silently (data loss on resave); asked for as a strict mode by 6 reports | 6 | P1B-1, P2B-2, P3B-8, P3C-6, P5C-6, P1C-F1 |

Recurring SURPLUS: dead code in `DataClassSlumberer` (`primaryCtor`, accessibility `init`), `DataClassAwaker.nullables`,
`index_common.kt`, the two `contract {}` blocks, `KarangoCodec`/`MonkoCodec` duplicated, `human` written but never read,
the slumber second pass. Recurring missing features: strict mode, input limits (depth, size, length), structured
`AwakerException` path, codecs for `Duration`/`UUID`/`BigDecimal`, property-level `@SerialName`/`@Transient`.

## C-1 fast fix (2026-12-08)

The maintainer chose "C-1 first, fast fix" ahead of the rest of step D. Confirmed: four of five new cases in
`RedactedCodecSpec` failed on master (optional, optional nullable, required under an optional ancestor, list with a
default); a probe against the real `FunktorConfig` printed `csrfSecret=CHANGE_ME csrfTtlMillis=0` before the fix and
threw after it. Fix: `AwakerException.recoverable` (default `true`); `RedactedAwaker` throws with `false`; the
optional-parameter catch in `DataClassAwaker` rethrows it. Four mutants killed (rethrow removed, flag true at the
throw, placeholder check dropped, rethrow everything). `:ultra:slumber:jvmTest` 2,763 green; `:funktor:core` and
`:karango:core` green.

Gate: strict, but Fable was out until Dec 11, so by the maintainer's decision ("Opus high now, Fable later") round 1
ran three `reviewer-opus-high` charters: all clean (0 CRITICAL, 0 MAJOR). MINORs applied in `efbac9df` (KDoc for
nullable optionals, test KDoc, guard note); `@JvmOverloads` not added (no binary-compatibility policy, lockstep
versions), the binary break is in the CHANGELOG. Merged as `552130fc`.

Owed and open:
- One `reviewer-fable-high` review of the merged C-1 change after Dec 11, 12:00 Berlin, as a second opinion.
- Regression test through the real `AppConfig.of` in funktor/core (consumer-owned; for the funktor track).
- `RandomDataStorage.load` (funktor/cluster) turns any `AwakerException`, the placeholder included, into null.
- The Codec second pass returns success for a one-shot `Iterable` input after a failed first pass (existing TODO);
  the only remaining way to absorb the placeholder. Not reachable from HOCON, JSON or the drivers.
- ~~kotlinx `RedactedSerializer` (ultra/common) compares the decoded value, Slumber the raw node~~: FIXED in
  ULTRA-00384 (raw token on JSON, a guarding decoder on other formats; on `wt/slumber-fixes`, in review).
- ULTRA-00175: this answers its "refuse to boot?" scenario for the optional-default case.

## Step D ledger

Verdicts per finding. CONFIRMED means a committed spec in `ultra/slumber/src/jvmTest/kotlin/adjudication/` states
the correct behaviour behind `knownDefect(...)` (`KnownDefect.kt`): it passes while the defect is there and fails with
"known defect X is fixed: remove the marker" once it is gone. A matrix cell is cited where step A pins it already.
Probes outside `ultra/slumber` were run once and deleted.

### Summary (closed with run D5, 2026-12-08)

**Counts**, per ledger row (a row with two verdicts counts by its first; IDs per row vary): CONFIRMED 141, CONFIRMED
and FIXED 1 (C-1: P1A-5, P2A-3, P2B-1, P2C-1), DUPLICATE 40, DECISION 27, REFUTED 10, FEATURE 14 (4 rows in D3 and
D4, 10 groups in D5). Fixed before step D: H1, H3, H5. Every one of the 312 step C IDs and all 77 ULTRA-00163 rows has
a verdict. Specs: 14 cluster spec files in `adjudication/`, plus `KnownDefect.kt` and the tagged `AdjudicationProbeSpec`; 15
mutation samples, each turned its spec RED, every mutated file restored identical.

**Decision questions, runs D1 to D5, de-duplicated** (source: run and question number, then the finding IDs):

*Input strictness and coercion*
1. Strict mode (D1-1, D1-2, D1-3; section 6 decision 6): should a present but unreadable value under a nullable or
   optional type throw instead of becoming null or the default (P1B-1, P2B-2, P5C-6)? Opt-in for which callers (REST
   bodies, Karango/Monko reads, `AppConfig.of`); if lenient stays, log each substitution? Sub-cases: (a) a present but
   unknown polymorphic identifier under a nullable or optional target (P3B-8, P3C-6); (b) a nullable data-class field
   absorbs a wrong shape but reports a bad nested value: absorb both or report both (P2B-7)?
2. Coercion table (section 6 decision 5; D2-3, D4-2, D4-3): (a) integers read with the Java floating-point grammar
   and truncated, or exact integers only (P4A-3, P4B-10, G5); (b) a Boolean from a String that is neither boolean nor
   integer: `false` or refused (P4A-5, P4B-4, P4B-11, P4C-6, G1); (c) the discriminator only as a String (P3B-13);
   (d) an object singleton from any input (D7, P2A-14, P2B-13).
3. Non-finite numbers (D4-1): refuse a NaN or Infinity that arrives as a Double everywhere, or only in request bodies
   (stored NaN, matrix "Double/Float/Number <- NaN"; P4C-2 storage leg)?
4. Input budgets (D3-4; section 6 decision 8): defaults for depth, elements, key length, and where (`SlumberConfig`,
   the REST seam, both)? (P1C-F1, P4C-F1, P7C-F1; the depth overflows P1C-3, P3C-2, P4C-3, P7C-2 wait on it)
5. Integers beyond `Long` in a body (D4-13): refuse (400) or carry exactly as a BigInteger? (I1, P6B-5, P6C-5)
6. Non-public primary constructors (D3-2): refuse unless the class opts in, or keep calling them and document that
   factory validation is skipped? (P2C-5; `DataClassWithPrivateCtor` pinned)
7. An explicit null for `JsonElement?` (D4-14): `JsonNull` (pinned) or Kotlin `null`, as kotlinx? (P6A-7, P6B-6, A-1)
8. `toJsonElement` on an unknown type (D4-15): throw instead of writing `toString()`? (P6C-6)

*Defaults, generics, nullability*
9. Nullable parameter with a default (D1-4; section 6 decision 7): absent key and unreadable value give the default,
   an explicit null stays null, as the C4 spec encodes. Confirm? (P2A-2, P2B-3, P7B-4, D1)
10. Generic sealed child (D1-5): a type parameter that cannot be bound from the parent's arguments: fail at resolution
    or keep the upper-bound approximation? (P1A-3 family)
11. Engine and non-null (D5-1): refuse a null for a non-null declared type whatever a module returns, or leave
    wrapping to modules (vault then wraps `Stored` in nested positions)? (P7B-9, P7C-6)

*Polymorphism*
12. Scalar child of a sealed parent (D2-1): an envelope `{_type, value}` (new stored shape, a read path for today's
    bare scalars) or refuse at slumber? (P1B-4, P1A-2b, P2B-5, P3A-5, P3B-2a/b, C1; P3A-F4, P3B-F1)
13. Two `Polymorphic.Parent` ancestors with different discriminators (D2-2): fail at resolution, or one pair per
    discriminator? (P3B-3 b, c)
14. A bare `@SerialName` outside any hierarchy (D2-4): stop writing `_type` (a written-shape change mirrored by
    codegen)? (P3B-10, E8)
15. The qualified class name as default identifier (D2-5): keep, or require an explicit identifier for persisted
    hierarchies? (E12)
16. ClassIndex-fed `childTypes` (D2-6): keep the open allow-list, or only sealed and explicit lists? (E13, P3C-F3)

*Caches and API*
17. The funktor response cache (D3-1): keep on by default, opt-in per type, a TTL, or drop? It retains every response
    object (P7C-7), and the shape of the fix for equal-but-differently-slumbered values follows from it (P2A-4,
    P7B-2, P2B-14, D3).
18. `SlumberException` as a `RuntimeException` with a `cause` (D3-3): code that catches `Exception` then catches
    Slumber errors (`BackgroundJobQueued.calcHash`). Confirm? (B1, P1A-8; section 6 decision 4)

*Stored and wire shapes*
19. `ByteArray` (D4-4): a List of numbers (kotlinx's default), or an opt-in base64 form? (F9 C14, P4A-F2, P4B-F4)
20. A map key that slumbers to a Map or List (D4-5): refuse at slumber, or a string form per key type? (P4B-2, F9
    C11, P5B-F3, P4B-F7)
21. `human` on every date (D4-10): keep, optional for the DB codecs, or drop?
22. Time precision (D4-11): java.time `LocalTime` in whole seconds, every `ts` in millis, seconds against millis for
    `MpLocalTime`: keep and document, or store finer? (P5B-2, P5B-3, A-2, H2)
23. The `timezone` of a `{ts, timezone}` document read as a local type (D4-12): one rule for java, kotlinx and Mp?
    (P5B-7, H7)
24. `_rev` (D5-2): should `StoredSlumberer` write it, or is dropping it deliberate (pinned by `StoredSlumbererSpec`)?
    (P7B-8)

*Datetime ranges and zones*
25. The `ts` range every awaker accepts (D4-6; JS `Date` is ±8.64e15 ms), and stored documents beyond it? (P5C-1)
26. A fractional `ts` (D4-7): truncate or refuse? (P5A-4, P5C-4)
27. `MpTimezone` (D4-8): validate on awake (an unknown stored zone makes its document unreadable) or accept any
    string (parked in ULTRA-00294)? (P5A-6, P5C-2, H7)
28. The zone "SYSTEM" in input (D4-9): refuse instead of resolving to the server's zone? (P5C-5a)

**Confirmed defects that need no decision**, by fix batch of section 5 (one ID per ledger row; the row lists its
duplicates):

| Batch | Confirmed rows |
|---|---|
| F1 concurrency and caching | P1A-1 (A1), A4, A3 (P2A-5), A2 (P1A-7), D4, D3 (context, latent), P7A-6 (quadratic hashing), A5, A6, D6; ultra/cache: the FastCache mutable-key sub-claim of P2A-4 |
| F2 hostile input and JsonUtil | P1C-1, P1C-2, P1C-5 (P7A-4, P7C-3), P2C-4, P1C-6 (B5), P1A-10a, B4, P2A-7, P1A-12, P1C-4, P1A-F1 (cycle), P6A-2, P6A-3 (P7C-4), P6A-4, P6A-5, P6A-6, P6A-8, P6B-8, P6A-10, I3 S2/S4; F6 round 3 R3-4 (`JsonUtil.unwrap`: a decimal literal whose Double is 0 but whose mantissa has a non-zero digit, e.g. `1e-400`, is refused as decision 33 says; optionally pass decimal literals to a Float as text); the overflow rows P1C-3, P3C-2, P4C-3, P7C-2 once question 4 sets the depth |
| F3 data-class and value-class integrity | P1A-4 (C-3), P7A-3 a/b (`ReifiedKType`, the reflection track), P2A-11 (D5, B10), D2, D9, D10, D11, D13, D14, P3B-16, C4 (smell), P2A-12/P1A-11, P2A-13, P2A-15 |
| F4 polymorphism | P1A-3, P3C-1, B7 and the bounded parameter, E1 (P3A-4), E3 (P3A-3), P3A-3 open intermediate, E2, P3C-5, P3A-8a, P3B-14, E4, E7, P3B-5, P3A-9b, P3B-11, P3B-15, E9, E10, P3A-10b/c, E5, E11, P3A-13, P3B-18 |
| F5 collections and dispatch | P1A-2a and P3B-2c, P1B-3 (ranges, `Path`), P1A-14 (C2), P1A-13 (C6), P1A-2c (C3), C8, F1, F2, P4A-7 (`Map<*, V>`), P2A-8 (C7), P5A-5, P4C-7 (F3), P4C-8, P4A-8, P4A-9/P4A-10, P4A-14, F5, F6, F9 C13, P4A-2 (C-11 scalar keys), P6A-1 (null key), I2; decision 40 (a): `Map<Double, *>` / `Map<Float, *>` keys read `"NaN"`, `"Infinity"`, `"-Infinity"`; D7 / P2B-13 (an object singleton reads only a map, decision 2 (d); in no row before, added 2026-12-10) |
| F6 primitives | P4A-3/G2 (NaN to 0, BigInteger and BigDecimal wrap), P4A-1 (Long through Double), P4A-4 (2^63), G4, G1 (2^32) |
| F7 datetime | P5A-1, H4, P5A-4 (outside the Long range), P5A-2, P5C-3, P5A-3, P5A-7 (H6), P5A-8, P5A-9 |
| F8 API | P1A-9 (B2), P1A-15 (B3), B8, B6, B9, B11, P6A-9, I3 DS2, P1A-16 |
| Consumer-owned (tickets for their tracks) | funktor/rest: P7A-5, P7A-7, P7A-8 (`index_jvm.kt` comment); vault: P7B-5 (P7C-5), P7B-7, P7B-9 and P7C-6 (vault side), P3C-1 `Storable` reach; ultra/common: P2B-15; ultra/reflection: P7A-8 (KDoc, spec FQN) |

### Run D1: C-2, C-3, C-4, C-15 and ULTRA-00163 section D (2026-12-08)

Specs: `C2GenericPolymorphismSpec` (9 tests), `C3GenericNullabilitySpec` (8), `C4NullableDefaultSpec` (2),
`C15LenientAwakeSpec` (7). `:ultra:slumber:jvmTest` (XML): 91 files, 2,789 tests, 0 failures, 0 errors.

**C-2: generic sealed hierarchies awake children with erased type arguments.** 4 confirmed, 4 duplicate, 1 refuted.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1A-3 | CONFIRMED | C2 "P1A-3 P3A-1: ... at the root keeps its type argument", "C2Res<Long> holding an Int ..." | `Ok(value = {amount=1})` typed `C2Res<C2Money>`; an Int typed Long; no exception |
| P3A-1, P1B-2, P3B-1, E6 | DUPLICATE of P1A-3 | C2 "P1B-2 P3B-1: ... round-trips"; matrix pin "A generic sealed child ... [E6]" | same defect, reached through a field |
| P3C-1 | CONFIRMED | C2 "P3C-1: hostile input ...", "P3C-1: a value-class T keeps its init invariant ..." | `{"$ne": null}` lands in a field typed Int; `C2Positive(0)` is never constructed, the Int passes |
| P3C-1 (`Storable<T>` reach) | CONFIRMED by probe (vault, deleted) | `awake(Storable<AwakerUser>, {_type: "stored", ...})` | `Stored._value` is the whole raw input map, `_type` included; `New._value` a raw map. Consumer-owned (vault track, with C-14) |
| P1A-3 related (bounded parameter), B7 | CONFIRMED | C2 "bounded type parameter (T : Comparable<T>)", "(B : A)", "B7: the KClass overload ..." | raw `IllegalStateException` "no known way to awake 'kotlin.Comparable<T>'" / "'A'", not an `AwakerException`; B7 also on the non-polymorphic KClass overload |
| D15 | REFUTED | C2 "D15 refuted: awaking a value class runs its init block" | the KDoc holds: `init { require }` runs. Side note: its failure escapes as a raw `InvocationTargetException` |

**C-3: generic data class nullability and `ReifiedKType` star projections.** 2 confirmed, 5 duplicate, 1 refuted.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1A-4 | CONFIRMED | C3 "C3Box<String?> awakes an explicit null", "the KClass overload (C3Box<Any?>) ..." | `AwakerException` "must not be null" |
| P2A-1, P2B-4, P7A-2 | DUPLICATE of P1A-4 | C3 "Pair<String, Int?> ... round-trips", "under an optional field ...", "a stored null in a T field with a default ..." | worse than the single claim: under an optional field or with a default, the null silently becomes the default |
| P7A-3 (a, b) | CONFIRMED | C3 "C3Box<*> awakes an explicit null", "C3NumBox<*> refuses a non-Number ..." | (b) was PLAUSIBLE: confirmed, `callBy` throws a raw `IllegalArgumentException` "argument type mismatch"; the KClass overload refuses cleanly |
| P7B-6, P7C-8 | DUPLICATE of P7A-3 | same tests | |
| P7A-3 (c) | REFUTED | C3 "P7A-3c refuted: an inherited property ..." | Kotlin reflection already substitutes inherited members: `C3Sub.u` reifies to `String?`. Enclosing-class parameters: inner classes have no codec at all |

**C-4: nullable parameter with a non-null default.** 2 confirmed, 3 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P2A-2 | CONFIRMED | absent key: matrix column "nullable default [D1]" (56 cells); unreadable value: C4 "P2A-2: an unreadable value falls back to the default ..." | contradicts slumber.md:188 and "Default parameter fallback"; an explicit null stays null (pinned in C4) |
| P2B-3, P7B-4, D1 | DUPLICATE of P2A-2 | as above | |
| D11 | CONFIRMED (smell) | step A M15/M15c; the C-4 mutation below | `nullables` is redundant today, and a D1 fix must drop it (reordering alone leaves D1) |

**C-15 (decision): a malformed value under a nullable or optional type becomes null or the default.** 5 decision, 1 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1B-1 | DECISION | C15 "malformed scalar ...", "unknown enum constant ..."; matrix `WrongTypeAwakeSpec` nullable and optional columns | recorded: slumber.md "Nullable vs non-nullable errors"; DataClassAwakerSpec "nullable field and wrong data sent" |
| P2B-2 | DECISION | C15 "missing required key drops the whole optional section", "one unreadable element drops the whole optional list" | recorded: slumber.md "Default parameter fallback"; DataClassAwakerSpec "optional field and wrong data sent". Section 6 decision 6 |
| P2B-7 | DECISION | C15 "P2B-7: a nullable data-class field absorbs a wrong shape but reports a bad nested value" | `{}` and `"x"` give null, `{zip: null}` throws: contradicts slumber.md:792 either way. Related: matrix A-4 |
| P3B-8 | DECISION | C15 "P3B-8 P3C-6: an unknown or missing identifier ..." | recorded: KDoc of `PolymorphicParentUtil.getDefaultType`; `List<C15Shape?>` gets null elements |
| P3C-6 | DUPLICATE of P3B-8 | same test | |
| P5C-6 | DECISION | C15 "P5C-6: a zone unknown to this JVM ..." | recorded: `DateAwakersMalformedInputSpec` ("in a nullable box: null") |
| P1C-F1 | not this cluster | | input budgets: goes with C-9 |

**ULTRA-00163 section D, the other open rows.** D3, D4, D6 (the slumber cache) are left to C-8.

| ID | Verdict | Evidence | Note |
|---|---|---|---|
| D2 | CONFIRMED | matrix pin "A null value class over a nullable inner comes back as N(null) [D2]" | |
| D5 | CONFIRMED | probe: slumber a data class holding a data class holding a `Thread` | the nested failure is a raw `IllegalStateException` naming only `java.lang.Thread`, no path |
| D7 | CONFIRMED (design) | matrix D7 cells (15 probes) | |
| D8 | REFUTED | probe: an inner class has no codec ("no known way to awake"); `DataClassAwaker(type)` built directly returns null | only an inner class ctor has a nameless parameter, so no input reaches the key mismatch |
| D9 | CONFIRMED (smell, public factory only) | probe: `DataClassAwaker(typeOf<Interface>())` returns null with the "misses parameters" log; the codec raises "no known way to awake" | dispatch never builds it without a ctor |
| D10 | CONFIRMED (allocation); growth REFUTED | probe: `Lookup.awakers` 4 entries before and after 1,000 awakes | `withNullability` gives equal KTypes, which hit the same Lookup entry |
| D12 | DUPLICATE of C2 (ULTRA-00163) and A-6 | probe: a value class over a sealed interface round-trips | the divergence shows only where the runtime class has no slumberer (enum with a body, BigDecimal under Number) |
| D13 | CONFIRMED (smell) | probe: `EnumCodec(typeOf<String>())` throws `NullPointerException` "getEnumConstants(...) must not be null" | dispatch guards it |
| D14 | CONFIRMED (smell) by reading | `NonNullAwaker.kt:12`, `NonNullSlumberer.kt:9`; workaround in `codegen/.../TsModelValidator.kt:270` | |

**Mutation samples** (the marker must turn RED with "fixed"; `cp` backup, mutate, run, restore, `cmp` identical every time):

| Cluster | Stand-in fix | Result |
|---|---|---|
| C-2 | `PolymorphicAwaker` awakes the child with the parent's type arguments when the counts match (`BuiltInModule` passes the declared type) | all 7 polymorphic markers RED "fixed"; the non-polymorphic B7 marker stays green, as it should |
| C-3 | `DataClassAwaker` tests the reified type's nullability in both `when` blocks | 5 markers RED "fixed" (P1A-4 x2, P2B-4 x2, P7A-2); the star-projection markers stay (they need `ReifiedKType`) |
| C-4 | D1 fix: absent key and optional leaves the parameter out, explicit null on nullable stays null, `nullables` dropped | P2A-2 marker RED "fixed"; 56 matrix "nullable default [D1]" cells RED; the explicit-null pin stays green |
| C-15 | an unknown polymorphic identifier throws `AwakerException` | the P3B-8 pin RED |

**Decision questions (run D1):**

1. C-15: Should a present but unreadable value under a nullable or optional type throw (a strict mode), instead of becoming null or the default? If strict is opt-in, for which callers (REST bodies, Karango/Monko reads, `AppConfig.of`)? If lenient stays the default, should each substitution at least be logged in the tracking context?
2. C-15 (P3B-8): Should a present but unknown polymorphic identifier throw even for a nullable or optional target, with an absent discriminator keeping today's behaviour?
3. C-15 (P2B-7): A nullable data-class field absorbs a wrong shape but reports a bad nested value. Which side wins: absorb both (as slumber.md:792 says) or report both?
4. C-4 (decision 7): An absent key and an unreadable value on a nullable parameter with a default give the default, an explicit null stays null. Confirm (the C4 spec encodes this)?
5. C-2: When a child's type parameter cannot be bound from the parent's type arguments, fail at resolution or keep the upper-bound approximation?

### Run D2: C-5, C-6 and ULTRA-00163 sections C and E (2026-12-08)

Specs: `C5PolymorphismSpec` (29 tests), `C6DispatchSpec` (17). `:ultra:slumber:jvmTest` (XML): 93 files, 2,835 tests,
0 failures, 0 errors. Where a test pins today's wrong output it does so AFTER the marker (`// Today:`), so a fix trips
the marker first. Verdicts are counted per row.

**C-5: polymorphism.** 25 confirmed, 2 refuted, 4 decision, 2 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1B-4 | CONFIRMED | C5 "P1B-4 P1A-2b ... an enum child ...", "... under a nullable field ...", "P1B-4 C1 P2B-5: a value-class child ..."; matrix pin [C1] | written as a bare scalar; non-null field: `AwakerException`, nullable field: silently null |
| P1A-2(b), P2B-5, P3A-5, P3B-2(a, b), C1 | DUPLICATE of P1B-4 | same tests | |
| P3B-2(c) | CONFIRMED | C5 "P3B-2c: a sealed child that is also an Iterable ..." | bare list, `total` and the discriminator gone; same root as C-6 P1A-2 (one mutant fixed both) |
| E1, P3A-4, P3B-3(a) | CONFIRMED | C5 "E1 P3A-4 P3B-3a: ... companion-less intermediate ..." | writes `kind`, the `Middle` awaker reads `_type`; through the root it works. The KDoc "a child always writes the field its parent reads" is wrong |
| P3B-3(b, c) | CONFIRMED | C5 "P3B-3b ...", "P3B-3c ..." | (b) two parents, one discriminator written; (c) a field writes `{sub}`, a root-declared slumber `{sub, kind}`: two stored shapes for one value |
| E3, P3A-3, P3B-4(a) | CONFIRMED | matrix pin [E3] (unregistered child); C5 "E3 P3A-3 P3B-4a: ... keeps its identifier ..." | no misconfiguration needed: a leaf under an abstract open intermediate of a sealed root gets `_type: null` |
| P3A-3 (open intermediate) | CONFIRMED | C5 "P3A-3 P3B-4a: ... round-trips through the sealed root" | worse than claimed: `getChildren` never descends into a non-sealed abstract class, so the leaf is unreadable through the root at all |
| E2, P3A-2, P3B-9(a) | CONFIRMED | C5 "E2 P3A-2 P3B-9a ..." | `StackOverflowError` |
| P3C-5, P3A-7(a), P3B-9(b) | CONFIRMED | C5 "P3A-7a P3B-9b P3C-5 ..." | `defaultType` = the parent: any unknown identifier (request input) overflows the stack |
| P3A-8(a), P3B-9(c), E11 (P12) | CONFIRMED | C5 "P3A-8a P3B-9c E11 ..." | `childTypes` listing the parent: overflow at resolution |
| P3B-14, P3A-7(b), E11 (P16) | CONFIRMED | C5 "P3A-7b P3B-14: ...", evidence test | `awake(C5ForeignDefault)` returns a `C5Stranger`. Abstract default and non-inherited default (the E1 shape) not tested separately |
| E4, P3A-6, P3B-6 | CONFIRMED | C5 "E4 P3A-6 P3B-6a ...", "E4 P3B-6b ..." | the A document awakes as B; an alias captures its sibling |
| E7, P3A-11, P3B-7 | CONFIRMED | C5 "E7 P3A-11 P3B-7 ..." | `Custom(type = "<fqcn>", sides = 6)` |
| P3B-5 | CONFIRMED | C5 "P1B-5 P2B-12 P3A-9a P3B-5 P3C-4 ..." | raw `IllegalStateException` "no known way to awake" (a 500 in funktor-rest) for an identifier on the allow-list |
| P1B-5, P2B-12, P3A-9(a), P3C-4 | DUPLICATE of P3B-5 | same test | |
| P3A-9(b) | CONFIRMED | C5 "P3A-9b ..." | a child with only a secondary constructor slumbers to `{_type}` alone |
| P3B-11 | CONFIRMED | C5 "P3B-11 ..." | `slumber(typeOf<Mid>(), Leaf(2))` writes Mid's fields and identifier |
| P3B-15 | CONFIRMED (performance, minor) | C5 "P3B-15 ..."; kotlinx 1.11.0 bytecode: `StreamingJsonDecoder.decodeSerializableValue` calls `peekLeadingMatchingValue`, else `decodeJsonElement` and `readPolymorphicJson` | the slow path is a tree decode; correctness unaffected; magnitude not measured |
| E9, P3A-12 | CONFIRMED | C5 "E9 P3A-12 ..." | the message is "Value at path 'root' must not be null" with no discriminator or known identifiers |
| P3B-16, P2A-14 (first half) | CONFIRMED | C5 "P3B-16 P2A-14 P2B-10 ..." | a plain `object` drops its `@Slumber.Field`; the docs (data-classes.astro:78) say it is written; a sealed `object` writes it |
| P2B-10 | REFUTED | docs-site data-classes.astro:78 and :102 | write-only `@Slumber.Field` and dropped body state are documented ("only constructor parameters", "only serialization is affected") |
| E10, P3A-10(a), P3B-12, P3C-3 | CONFIRMED | C5 "E10 P3A-10a P3B-12 P3C-3 ...", "P3C-3 pin ..." | a non-companion Parent gets an empty set and a stderr trace; an empty set seen at first resolution stays for the Lookup's life (`childTypes` read once). "Processor not run" not tested (same exit) |
| P3A-10(b) | CONFIRMED by reading | classindex 3.13 bytecode: `getSubclasses(Class)` uses the thread context class loader | effect under a foreign loader not probed |
| P3A-10(c) | CONFIRMED by reading (smell) | `domain.kt` getter pattern; `getChildren` reads `childTypes` per call | |
| E5, P3A-8(b) | CONFIRMED | C5 "E5 P3A-8b ..." | `getChildren(ParentWithKlassIndex)` has duplicates; the codegen effect (duplicate union variants) not probed |
| E11 (P10, P17, P18), P3A-14 | CONFIRMED by reading (smell) | `AdditionalSerialName.kt:14` PROPERTY target never read; self-import `Polymorphic.kt:7`; `getChildren` drops non-subclasses silently | P11 is P3B-3(b), P15 is E3 |
| P3A-13 | CONFIRMED by reading (performance) | three lookups per awake, map copies per slumber | magnitude: step B row "sealed hierarchy list" |
| P3B-18 | CONFIRMED (test defect) | C5 "P3B-18 pin ..." | "A" is not an identifier of `BaseWithDefaultType`; that spec passes through `defaultType` |
| P3B-17 | REFUTED | karango `aql/base_slumber.kt`, monko `lang/base_slumber.kt` | their KDoc says "the default polymorphic type discriminator"; a discriminator-aware helper is a missing feature |
| P3B-13 | DECISION | C5 "P3B-13 pin (decision) ..." | `{_type: 1}` selects `@SerialName("1")`, `true` selects "true"; follows decision 5 (coercion) |
| P3B-10, E8 | DECISION | C5 "P3B-10 E8 pin (decision) ..." | documented rule 3, mirrored by codegen; removing it changes written shapes |
| E12 | DECISION | reading `Polymorphic.kt:101` | |
| E13 (P3C-F3) | DECISION (security, collected) | reading | for the step H red-team ticket either way |

Elsewhere: P3A-1, P3B-1, P3C-1 and P3B-8, P3C-6 in run D1; P3C-2 and P3C-X1 go to C-9.

**C-6: dispatch.** 10 confirmed, 1 refuted, 0 decision, 5 duplicate; P1A-15's signature half is B3 (section B).

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1A-2(a), C5 | CONFIRMED | C6 "P1A-2 P1B-3 P4A-11 C5: a data class that is an Iterable ...", "P1A-2 C5: ... a Map ..." | bare list or map, the other fields gone; awake throws `AwakerException` |
| P1B-3, P4A-11 (data class) | DUPLICATE of P1A-2 | same tests | |
| P1B-3, P4A-11 (ranges) | CONFIRMED | C6 "P1B-3 P4A-11: an IntRange field ..." | `{r=[1,2,3]}`, awake: `IllegalStateException`. The OOM for `0..Int.MAX_VALUE` by reading, not run |
| P1B-3, P4A-11 (`Path`) | CONFIRMED (was PLAUSIBLE) | C6 "... a java.nio.file.Path field ..." | `StackOverflowError` for `Path.of("a")` |
| P1A-14, P2A-6, P2B-6, C2 | CONFIRMED | matrix `bodyEnumPins` [C2], every nested column | PLAUSIBLE outcome settled: the clean `IllegalStateException` "no known way to slumber", not `{}` |
| P1A-13, P1B-7, P2A-9, P2B-9, C6 | CONFIRMED | matrix row "Unit" [C6, B2] | |
| P1A-2(c), P1B-6, P4A-F1, C3 | CONFIRMED | C6 "P1A-2c P1B-6 P4A-F1 C3: a declared X round-trips" (9 types); matrix [C3] | `ArrayList`, `Collection`, `MutableCollection`, `HashSet`, `LinkedHashSet`, `HashMap`, `LinkedHashMap`, `SortedMap`, `CharSequence`. Also seen: a declared `CharSequence` ROOT cannot even slumber |
| C8 | CONFIRMED (cosmetic) | C6 "C8 pin ..." | |
| P4A-6 | DUPLICATE of F1 | matrix [F1] (`List<*>`, `Set<*>`, `Array<*>`) | |
| P4A-7 (`Map<String, *>`) | DUPLICATE of F2 | matrix [F2] | the dead guard by reading |
| P4A-7 (`Map<*, V>`) | CONFIRMED | C6 "P4A-7: Map<*, Int> keeps an Int key an Int" | the key comes back `"2"` |
| P2A-8, P1A-15 (`Any()`), C7 | CONFIRMED | matrix [C7] | |
| P2A-10, P2B-8 | DUPLICATE of D2 | run D1 | |
| P2B-13, P2A-14 (second half) | DUPLICATE of D7 | run D1 | |
| P5A-5 | CONFIRMED (was PLAUSIBLE) | C6 "P5A-5 ..." | `IllegalStateException` "no known way to slumber the type 'java.sql.Timestamp'" |
| C4 | REFUTED (the Error); eager computation CONFIRMED by reading (smell) | C6 "C4 refuted ..." | an invokedynamic lambda, a SAM lambda and an anonymous object all give the clean "no known way" error |

**Mutation samples** (`cp` backup, mutate, full `:ultra:slumber:jvmTest`, restore, `cmp` identical both times):

| Cluster | Stand-in fix | Result |
|---|---|---|
| C-5 | `PolymorphicParentSlumberer` keeps the child's result when the runtime class is not in its map | C5 "E3 P3A-3 P3B-4a" RED "known defect E3/P3B-4 is fixed"; the matrix [E3] pin RED; nothing else |
| C-6 (and C-5) | `BuiltInModule.getSlumberer`: the `Iterable` and `Map` branches skip data classes | C6 Iterable and Map markers RED "known defect P1A-2 is fixed", C5 "P3B-2c" RED "known defect P3B-2 is fixed"; 3 of 2,834 failed, the matrix untouched |

The first try of the C-6 mutant failed on the `// Today:` pin placed before the marker; the pins were moved after the
markers in every test, then the mutant gave the result above.

**Decision questions (run D2):**

1. C-5 (P1B-4 and family): A scalar-shaped child of a sealed parent (enum, value class): write an envelope `{_type, value}` (the kotlinx shape, a new stored shape that needs a read path for today's bare scalars), or refuse at slumber?
2. C-5 (P3B-3 b, c): Two `Polymorphic.Parent` ancestors with different discriminators: fail at resolution, or write one pair per distinct discriminator?
3. C-5 (P3B-13): Match the discriminator value only as a String (`{_type: 1}` refused), or keep coercion through `StringAwaker` (decision 5)?
4. C-5 (P3B-10, E8): Should a bare `@SerialName` on a class outside any hierarchy stop writing `_type` (a written-shape change; codegen mirrors the rule)?
5. C-5 (E12): Keep the qualified class name as the default identifier (renames break stored data, the layout is on the wire), or require an explicit identifier for persisted hierarchies?
6. C-5 (E13): Keep ClassIndex-fed `childTypes` (an open allow-list), or restrict to sealed and explicit lists?

### Run D3: C-7, C-8, C-9 and ULTRA-00163 sections A and B (2026-12-08)

Specs: `C7ConcurrencySpec` (4 tests), `C8SlumberCacheSpec` (9), `C9HostileInputSpec` (20). The timing, concurrency
and stack-depth experiments are in `AdjudicationProbeSpec`, tagged and out of the normal run
(`KOTEST_TAGS=SlumberAdjudicationProbe console/wt-gradle.sh :ultra:slumber:jvmTest`; numbers in its XML
`system-out`). `:ultra:slumber:jvmTest` (XML): 96 files, 2,869 tests, 0 failures, 0 errors. A temporary probe in
`funktor/rest` (`SlumberRestCodec.deserialize`) was run once and deleted.

**C-7: concurrency of the resolution caches.** 4 confirmed, 0 refuted, 0 decision, 1 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1A-1, A1, P7A-1 | CONFIRMED (worse than claimed) | C7 "P1A-1 P1C-7 P7A-1 A1 ..." (structural marker); probe "C-7 P1A-1": 8 threads resolve 1,600 fresh `Pair<A, B>` types on one fresh config, about 15 runs of 5 rounds, 15 to 60 ms each | in 2 runs a resolving thread got `ClassCastException: LinkedHashMap$Entry cannot be cast to HashMap$TreeNode` from `HashMap.treeifyBin` (once 10 calls in one round); in every round measured for it the `LinkedHashMap` order list was corrupt (iteration yields 2 to 1,596 distinct keys, `keys.toList()` threw `ArrayIndexOutOfBoundsException` in 4 rounds), `size` wrong (1,578 to 3,089); a type resolved up to 5 times (18 to 1,520 of 1,600). Lookups by key still found every key |
| P1C-7, P7B note | DUPLICATE of P1A-1 | | |
| A4 | CONFIRMED BY READING | C7 "A4 ..." (structural marker); probe "C-7 A4": 1,370 JDK classes, 8 threads | the race showed nothing in seconds (1 ms, no error, no key lost). ClassLoader pinning by reading |
| A5 | CONFIRMED (smell) | C7 "A5 pin ..." | two configs from the same modules are never equal; `Lookup` maps are public and mutable |
| A6 | CONFIRMED (smell) | C7 "A6 pin ..." | an unresolvable type is resolved again per call; the `IllegalStateException` half is P1A-8 |

**C-8: the slumber cache and the config derivations that feed it.** 8 confirmed, 0 refuted, 1 decision, 4 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P2A-4 | CONFIRMED | C8 "P2A-4 P7B-2 P2B-14 D3: two equal instances ..." | `C8Status` has the equality of the in-repo `HttpStatusCode` (`ultra/remote/.../HttpStatusCode.kt:163-171`, `value` only, read); funktor excludes only `ApiResponse` and `Insights`. The second instance gets the first one's `description` |
| P7B-2, P2B-14, D3 (equality) | DUPLICATE of P2A-4 | same test | |
| D3 (context) | CONFIRMED (latent) | C8 "D3: one cache shared by two configs ..." | config with an Int-as-String module and a plain config sharing one cache: the plain one gets `{v: "1"}`. No in-repo caller shares a cache across module sets |
| A3, P2A-5 | CONFIRMED | C8 two tests "A3 P1A-6 P2A-5 ..." | both directions: a cached config resolved after its base never caches the type; the base fills a cache it was not given |
| P1A-6 | DUPLICATE of A3 | | also: `SlumberModule` KDoc "ONCE per KType per config" is per `Lookup` |
| A2, P1A-7 | CONFIRMED (latent) | C8 "A2 P1A-7 P1B-9 ..." | both reset the attributes to `TypedAttributes.empty`, the cache and any `DatabaseKey` gone |
| P1B-9 | DUPLICATE of A2 | | |
| D4 | CONFIRMED | C8 "D4 P2A-4 ..." | mutating a cached result changes every later result (`{v: 99}`) |
| P7A-6 | CONFIRMED (performance) | C8 "P7A-6 P2C-6 D3 ..." | hashCode calls for one cached slumber of a chain: 135,650 at depth 200, 541,300 at depth 400 (quadratic). The single lock by reading (`FastCache` `sync`) |
| P2C-6 | DUPLICATE of P7A-6 (hashing) and P7C-7 (retention) | | |
| P7C-7 | DECISION | C8 "P7C-7 pin (decision) ..." | `cache.keys` holds `C8Login("S3CR3T")` after the slumber |
| D6 | CONFIRMED (smell, no consequence) | C8 "D6 pin ..." | `remove` reaches the wrapped cache for an excluded class |
| P2A-4 (FastCache sub-claim) | CONFIRMED BY READING | `FastCache.kt:1366-1371`, `:507` | a key mutated after insertion: `containsKey` misses, eviction reports `ABSENT`, the behaviour drops it, the entry stays. ultra/cache, mutable keys only |

**C-9: hostile input and the error machinery.** 23 confirmed, 1 refuted, 1 decision, 9 duplicate; input budgets are a
feature (no spec).

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1C-1 | CONFIRMED (measured) | C9 "P1C-1 P2C-2 P3C-X1 P1A-10e ..." (message size marker); probe "C-9 P1C-1 P2C-2" | rejected body of 1,000 / 2,000 / 4,000 / 8,000 pairs (P2C-2 shape): 53 / 124 / 370 / 1,344 ms median (x2.3, x3.0, x3.6 per doubling); the same body accepted: 8 / 14 / 26 / 52 ms. Message 100,679 to 810,679 chars. 8,000 pairs is about 200 KB of JSON |
| P2C-2, P3C-X1, P1A-10(e) | DUPLICATE of P1C-1 | | |
| P1C-2 | CONFIRMED (measured) | C9 "P1C-2 P4C-1 P4C-4 ..."; probe "C-9 P1C-2 P4C-1" | 10,000 elements under one key, tracking pass allocation: key 1 char 2 MB, 1,000 chars 12 MB, 10,000 chars 102 MB (8 ms); linear in key x elements. The 1 MB x 1M case not run |
| P4C-1 | DUPLICATE of P1C-2 | | |
| P1C-3 | CONFIRMED | C9 "P1C-3 P2C-3 P4C-3: a deep body on a recursive data class ..."; probe | `StackOverflowError` from depth 2,047 on the kotest thread |
| P2C-3 | DUPLICATE of P1C-3 | | |
| P1C-3, P3C-2, P7C-2 (escalation: a class left unusable) | REFUTED (not reproduced) | probe "C-9 P1C-3 escalation" | 38 attempts in single-level steps across the overflow boundary, the first meeting of a class with a static initializer at the bottom: 37 overflows, then success; the class and a fresh config awake it fine afterwards |
| P3C-2 | CONFIRMED | C9 "P3C-2: a deep body on a recursive sealed type ..." | |
| P4C-3 | CONFIRMED | C9 "P4C-3: slumbering a deep Map<String, Any?> value ..."; probe | awake of `Map<String, Any?>` never overflows (`AnyAwaker`, tried to 1,000,000), slumber overflows from 897 nested lists: about 2 KB of body, accepted, then a 500 on the way out |
| P1A-F1, P2A-F3 (cycle) | CONFIRMED | C9 "P1A-F1 P2A-F3: slumbering a cyclic graph ..." | |
| P7C-2 | CONFIRMED (probe) | funktor/rest probe; C9 "P7C-2: JsonUtil.unwrap ..." | `deserialize` at depth 1,000 fine; at 3,000 (arrays, objects, a recursive data class) `StackOverflowError` leaves `deserialize`. kotlinx `parseToJsonElement` itself overflows on nested arrays from 2,128 (C-13), not on objects (1,000,000); `unwrap` from 7,853 |
| P1C-5 | CONFIRMED | C9 "P1C-5 P4C-4 P7A-4 P7C-3 ..."; funktor/rest probe | message line 2 is `Root Type: forged[VAL]' must not be null`; REST: `{"attrs":{"Secret-Marker-4711\nRoot Type: forged":null}}` answers `... Value at path 'root.attrs.Secret-Marker-4711`, the map guard bypassed |
| P4C-4, P7A-4, P7C-3 | DUPLICATE of P1C-5 | | |
| P2C-4 | CONFIRMED | C9 "P2C-4 ..." | `.input` is `{region=eu, key=S3CR3T}` |
| P2C-5 | DECISION | C9 "P2C-5 pin (decision) ..." | `C9Email(v=no-at-sign)` built past its factory; `DataClassAwakerSpec` pins awaking through a private ctor (`DataClassWithPrivateCtor`) |
| B1, P1A-8 (Throwable) | CONFIRMED | C9 "B1 P1A-8 P1C-4 ..." | live: `BackgroundJobQueued.kt:36` `catch (_: Exception)` |
| B8, P1A-8 (no cause) | CONFIRMED | C9 "B8 P1A-8 ..." | |
| P1C-4 (stack trace for control flow) | CONFIRMED BY READING (performance) | inside the P1C-1 numbers | every swallowed optional fallback fills a stack trace, both passes |
| P2A-7 | CONFIRMED | C9 "P2A-7 P2B-11 ..." | raw `InvocationTargetException`, no path |
| P2B-11 | DUPLICATE of P2A-7 | | |
| P1A-12 | CONFIRMED | C9 "P1A-12 P1B-10 ..." | `AwakerErrorReportingSpec` "Wrong parameters ..." pins today's wording and changes with the fix |
| P1B-10 | DUPLICATE of P1A-12 | | the structured path is a feature |
| P1A-9, B2 | CONFIRMED | C9 "P1A-9 P1B-8 B2 pin ..." | the PLAUSIBLE half settled: `val v: Any = codec.awake(typeOf<Int?>(), "abc")` compiles and holds null. Removing the contract breaks the compile of this pin, which is the signal |
| P1A-15, B3 | CONFIRMED | C9 "B3 P1A-15 P1B-8 pin ..." | `ClassCastException`; the `Any()` half is matrix [C7] |
| P1B-8 | DUPLICATE of P1A-9 and B3 | | |
| B11 | CONFIRMED (smell, documented) | `codec_helpers.kt` KDoc of the reified `awake` | |
| P1C-6 | CONFIRMED (was PLAUSIBLE) | C9 "P1C-6 P4A-12 P1A-10c B5 ..." | `C9W(items = [])` returned for `["x"]` |
| P4A-12, P1A-10(c), B5 | DUPLICATE of P1C-6 | | B5's re-run: next row |
| P1A-10(a) | CONFIRMED (design) | C9 "P1A-10a B5 pin ..." | a rejected list of 3 constructs its 2 good objects twice |
| B4, P1A-10(d) | CONFIRMED (smell) | C9 "B4 P1A-10d pin ..." | an `AwakerException` thrown by a slumberer runs it twice |
| P2A-11 | CONFIRMED | C9 "P2A-11 D5 B10 ..." | `root.mid.bad` reported as `root` |
| D5, B10 | DUPLICATE of P2A-11 | | B10's missing logs and root type by reading |
| B6 | CONFIRMED BY READING (smell) | `Codec.kt` `as? T?` in both `*Internal` | |
| B9 | CONFIRMED BY READING (smell) | `Awaker.kt` `reportNullError(input, context)` | `context` never read |
| P1C-F1, P4C-F1, P7C-F1 | feature | | depth, size, element and key-length budgets; no spec |

Elsewhere: B7 in run D1 (C-2). P1A-11 (per-value resolution cost) is not in this run's list.

**Mutation samples** (`cp` backup, mutate, full `:ultra:slumber:jvmTest`, restore, `cmp` identical every time):

| Cluster | Stand-in fix | Result |
|---|---|---|
| C-7 | `Lookup` maps and `class2typeCache` as `ConcurrentHashMap` | both C7 markers RED "fixed"; 55 other failures are the stand-in's NPE on the null entries of unresolvable types (the A6 pin among them), as expected of a stand-in |
| C-8 | `appendModules`/`prependModules` pass `attributes` | C8 "A2 ..." RED "known defect A2/P1A-7 is fixed"; nothing else |
| C-9 | `awakeInternal` rethrows the first-pass exception after the second pass; `SlumberException : Exception` | C9 "P1C-6 ..." and "B1 ..." RED "fixed"; nothing else |
| C-9 | `RedactedAwaker` rethrows an inner `AwakerException` with `input = null` | C9 "P2C-4" RED "fixed"; nothing else |

**Decision questions (run D3):**

1. C-8 (P7C-7): The funktor response cache keeps every slumbered response object (secrets and request-scoped `Ref`
   closures included) until memory pressure. Keep it on by default, make it opt-in per type, add a TTL, or drop it?
2. C-9 (P2C-5): Should `DataClassAwaker` refuse a non-public primary constructor unless the class opts in (breaks
   `DataClassWithPrivateCtor`, pinned in `DataClassAwakerSpec`), or keep calling it and document that factory
   validation is skipped?
3. C-9 (B1, P1A-8): `SlumberException` becomes a `RuntimeException` with a `cause`: code that catches `Exception`
   then catches Slumber errors (e.g. `BackgroundJobQueued.calcHash` falls back to `Hash(data)`). Confirm?
4. C-9 (P1C-F1): Input budgets: which defaults (depth, elements, key length), and where (`SlumberConfig`, the REST
   seam, or both)?

### Run D4: C-10, C-11, C-12, C-13 and ULTRA-00163 sections F, G, H and I (2026-12-08)

Specs: `C10NumbersSpec` (11 tests), `C11MapKeysSpec` (3), `C12DatetimeSpec` (12), `C13KotlinxInteropSpec` (8). Two
measurements added to the tagged `AdjudicationProbeSpec` ("C-10 P4C-8", "C-13 P6A-2 P6C-3"). `:ultra:slumber:jvmTest`
(XML): 100 files, 2,903 tests, 0 failures, 0 errors. Two probes outside the module were run once and deleted: in
`funktor/rest` (`SlumberRestCodec.deserialize` then `serialize`) and in `monko/core` (`Document(slumbered)` encoded with
`MongoClientSettings.getDefaultCodecRegistry()`, the registry the driver writes with; no server round trip). Verdicts
are counted per row.

**C-10: numbers.** 16 confirmed, 0 refuted, 4 decision, 7 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P4A-13, P4B-3, P4C-2, P7C-1 | CONFIRMED | C10 "P4A-13 P4B-3 P4C-2 P7C-1 G4: ...", "P4B-3 P4C-2 P7C-1: a value awoken from a body can be written back as JSON"; funktor/rest probe | `"NaN"`, `"Infinity"`, `"1e999"` into Double, `1e39` and `"1e39"` into Float, `"NaN"` into Number all awake. REST: `{"price":"NaN"}`, `"Infinity"`, `1e999`, unquoted `NaN` and Float `{"w":1e39}` deserialize; `serialize` of the result throws "Response contains non-finite number(s)" (a 500). The `SlumberRestCodec` KDoc "a NaN reaching a response is a division by zero upstream" is wrong |
| P4C-2, P7C-1 (storage leg) | CONFIRMED by probe (Monko) | monko/core probe | a NaN field encodes as `{"$numberDouble": "NaN"}`, so it is stored and served again. Arango not probed |
| non-finite Number input (stored) | DECISION | matrix "Double <- NaN", "Float <- NaN", "Number <- NaN" | a NaN that is already a Double passes through; refusing it makes such stored documents unreadable |
| G4 | CONFIRMED | matrix "Float <- Double.MAX_VALUE [G4]" | |
| P4A-1, P4B-1 | CONFIRMED | C10 "P4A-1 P4B-1 P4C-5 G3: Long map keys above 2^53 stay distinct", "P4A-1 P4B-1 G3: Long from a String is exact ..."; matrix "Long <- "9007199254740993" [G3]" | two snowflake-size keys give `{1234567890123456768=b}`; `"9223372036854775806"` and `"9223372036854775808"` give `Long.MAX_VALUE` |
| P4A-3, P4B-9 (NaN), G2 | CONFIRMED | matrix "Int/Short/Byte <- NaN [G2]"; C10 "P4A-3 P4B-9 P4C-5 G2: Int and Short refuse the string NaN" | the body route: the string `"NaN"` gives 0; Long refuses it |
| P4A-3, P4B-9 (BigInteger, BigDecimal) | CONFIRMED | C10 "P4A-3 P4A-4 P4B-9 P4C-5: Int and Long refuse a BigInteger or BigDecimal beyond their range" | 2^64+1 awakes as Int 1 (both types); 2^63+1 as Long -9223372036854775807 |
| P4A-4 | CONFIRMED | matrix "Long <- 2^63 as Double [G3]" | |
| P4C-5 | DUPLICATE of P4A-1, P4A-3, P4A-4 | same tests | |
| P4A-3 (grammar), P4B-10, G5 | DECISION | C10 "P4A-3 P4B-10 P4C-5 G5 pin (decision): ..."; matrix G5 cells | `" 7 "`, `"+5"`, `"1e3"`, `"12f"`, `"0x1p4"` read as integers, `".9"` and `1.9` truncate, a String from `1e21` is `"1.0E21"`. The KDocs say best-effort and truncated |
| P4A-5, P4B-4, P4B-11, P4C-6, G1 (strings, fractions) | DECISION | C10 "P4A-5 P4B-4 P4B-11 P4C-6 G1 pin (decision): ..."; matrix G1 cells | pinned by `BooleanCodecSpec` (`"stuff"`, `0.9999` give false). `Boolean?` from `"yes"` is false, never null; `"1.0"` is false, `1.0` true |
| G1 (2^32) | CONFIRMED | matrix "Boolean <- 4294967296 [G1]" | not pinned anywhere as intended: a plain defect |
| P4C-7, P4B-8, F3 | CONFIRMED | C10 "P4C-7 P4B-8 P4A-F5 F3: distinct raw keys that awake to one key are refused"; matrix two [F3] pins | four aliases of 1 give `{1=d}`, the input order picks the winner. Also seen: with a nullable key type every unreadable key collapses onto `null` |
| P4C-8 | CONFIRMED (measured) | probe "C-10 P4C-8" | `Set` of a value class over String, all hash codes equal: 4,096 / 8,192 / 16,384 elements take 83 / 397 / 1,973 ms (x4.8, x5.0 per doubling: quadratic); random strings 0 to 2 ms; a `Set<String>` of the same strings 1 to 4 ms. 16,384 such elements are about 520 KB of JSON |
| P4A-8, P1A-11 (c) | CONFIRMED | C10 "P4A-8 P1A-11c: the fast pass does not render map keys as text" | 100 data-class keys: 200 `toString()` calls, all thrown away |
| P4A-9, P4A-10, P1A-11 (a, b, d, e), F9 (C15) | CONFIRMED BY READING (performance) | `CollectionAwaker.kt:41,47,114,126`, `MapAwaker.kt:42`, `Codec.kt:149-157` | three lists per List, two maps per Map, one resolution per element. Magnitude: step B rows |
| P4A-14 | CONFIRMED (test defect) by reading | `CollectionAwakerSpec.kt:249-263` builds `forList`; `:69-113` repeat the List tests; the Set tests use `TypeRef.Int.list` | |
| P4A-12, F4 | DUPLICATE of P1C-6 | run D3 | |
| P4A-6, P4B-6 (List, Set, Array), F1 | DUPLICATE of F1 | run D2, matrix [F1] | |
| P4A-7, P4B-6 (Map), F2, F7 | DUPLICATE of P4A-7 and F2 | run D2 | |
| P4A-11, P4B-7, P4A-F1 | DUPLICATE of P1B-3 and P1A-2(c) | run D2 | |
| P4B-5, F9 (C12) | DUPLICATE of P1B-1 | run D1 (C-15) | |
| F6 | CONFIRMED | C10 "F6 (ULTRA-00163) P4A cross-part note: ..." | `awake(Array<String>::class, listOf("a"))` throws a raw `ClassCastException` (`Object[]` to `String[]`) at the call site. The argument-less array KType half by reading |
| F5 | CONFIRMED BY READING (design) | `CollectionAwaker.kt:67-99` | null safety of primitive-array elements rests on each module's `wrapIfNonNull` |
| F8 | DUPLICATE of P1C-2 and P1C-5 | run D3 | |
| F9 (C13) | CONFIRMED BY READING (smell) | `CollectionAwaker.kt:133-137`, `CollectionSlumberer.kt:32-36` | `readArrayElements` twice |
| F9 (C14), P4A-F2, P4B-F4 | DECISION | matrix row "ByteArray" | a List of numbers, also kotlinx's default |
| P4A-F3 to F5, P4B-F1 to F3, F5 to F7, P4C-F1 to F4 | feature | | no spec |

**C-11: map keys.** 3 confirmed, 0 refuted, 1 decision, 1 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P4A-2, P4B-2, P6A-1, P6B-1, P7B-3 | CONFIRMED | C11 "P4A-2 P4B-2 P6A-1 P6B-1 P7B-3: ..."; funktor/rest probe; monko/core probe | Int, Long, Boolean and Char keys stay typed and `toJsonElement` throws `ClassCastException`. REST: `serialize(mapOf(1 to "a"))` and a DTO with `Map<Int, Int>` throw it (a 500), while `{"perYear":{"2026":1}}` deserializes. Monko: the encode throws the same `ClassCastException`, so the insert fails (PLAUSIBLE settled). Karango (Jackson) not probed |
| P6A-1 (null key) | CONFIRMED | C11 "P6A-1 pin: ..." | a raw `NullPointerException` from `JsonObjectBuilder.put` |
| P4B-2 (structured keys), F9 (C11), P5B-F3 | DECISION | matrix [F9] cells of the "as Map key" column | a date or data-class key slumbers to a Map used as a key |
| I2 | CONFIRMED | matrix "JsonElement <- {1: "abc"} [I2]", "JsonObject <- {1: "abc"} [I2]" | the awake side: a raw `ClassCastException` |
| P4C-4, F8 (raw key echoed) | DUPLICATE of P1C-5 and P1C-2 | run D3 | |

**C-12: datetime.** 10 confirmed, 1 refuted, 7 decision, 4 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P5A-1, P5B-1 | CONFIRMED | C12 "P5A-1 P5B-1: a ZoneId holding an offset zone round-trips" | `Z`, `+02:00`, `UTC+02:00`, `UT` are written and refused; under `ZoneId?` silently null |
| H4, P5A-1 (ZoneOffset), P5B-8 (a) | CONFIRMED | matrix row "j.t.ZoneOffset" [H4] | |
| P5B-6 | DUPLICATE of P5A-1 and P5A-6 | | |
| P5C-1 | CONFIRMED | C12 "P5C-1: an MpZonedDateTime outside the range of JS dates is refused"; the JS side by reading: `TimezoneEngineJs.kt:83`, and ultra/datetime `MpLocalTimeSlotOnDateSpec.kt:209` pins the JS `IllegalArgumentException` | the JVM awakes `ts` 9e15 in Berlin as the year 287168. No jsTest probe: browser-only target |
| P5A-4, P5B-5, P5C-4 (wrap, saturation, NaN) | CONFIRMED | C12 "P5A-4 P5B-5 P5C-4: a ts outside the Long range is refused ..."; matrix [ts-NaN] cells (11 types) | BigInteger 2^64+5 gives 5 ms, BigDecimal 1e100 gives 0, `1e300` and Infinity give `Long.MAX_VALUE`; MpLocalTime from Infinity is 07:12:55.807 |
| P5A-4, P5C-4 (fractions) | DECISION | C12 "P5A-4 P5C-4 pin (decision): a fractional ts is truncated" | |
| P5A-2, P5B-4 | CONFIRMED | C12 "P5A-2 P5B-4: slumbering a java.time value ...", "P5A-2 P5B-4: an Mp or kotlinx date ..." | `Instant.MAX`, `LocalDate.MAX`: a raw `ArithmeticException` "long overflow", nested too. `MpLocalDate.of(999999999, 12, 31)` writes `ts` `Long.MAX_VALUE`; kotlinx `LocalDate(300000000, 1, 1)` reads back as +292278994-08-17 (kotlinx half was PLAUSIBLE) |
| P5C-3 | CONFIRMED | C12 "P5C-3: ..." | `ts` `Long.MIN_VALUE` awakes as -292275055-05-16; slumbering it throws `ArithmeticException` |
| P5A-3 | CONFIRMED | C12 "P5A-3: ..."; matrix "j.t.LocalTime <- NaN [A-5]" | `-0.9` gives 00:00 against the KDoc; `86399.9` to 23:59:59 is the G5 truncation |
| P5A-6, P5C-2, H7 (MpTimezone) | DECISION | C12 "P5A-6 P5C-2 H7 pin (decision): ..."; matrix [H7] | parked in ULTRA-00294 (validating makes stored records unreadable); `.kotlinx` then throws `IllegalTimeZoneException` |
| P5A-7, P5B-9, P5C-5 (b), H6 | CONFIRMED (smell) | C12 "P5A-7 P5B-9 P5C-5b H6: ..."; matrix row "j.u.Date" [H6] | Berlin JVM `Tue Apr 05 02:00:00 CEST 2022`, UTC JVM `Tue Apr 05 00:00:00 UTC 2022`, both beside `timezone: "UTC"` |
| P5C-5 (a) | DECISION | C12 "P5C-5a pin (decision): ..."; `DateAwakersMalformedInputSpec` ("SYSTEM" reads) | |
| P5A-5, P5B-8 (b) | DUPLICATE of P5A-5 | run D2 | |
| P5A-8 | CONFIRMED BY READING (performance) | `MpLocalDateCodec.kt:44-48`, `common.kt:43-45` | |
| P5A-9 | CONFIRMED BY READING (style, dead code) | `common.kt:13` referenced nowhere; `JavaTimeModule.kt:23,59` fully qualified `java.util.Date`; `LocalTimeCodecSpec` "Slumbering a ZoneId must work" slumbers a LocalTime | |
| H7 (dead `format`) | DUPLICATE of P5A-9 | | |
| `human` unread (P5A, P5B, P5C SURPLUS) | DECISION | reading: no awaker reads it; it is on the wire contract (`MpDateTimeRawData`, zod) | |
| P5B-2, P5B-3, A-2 | DECISION | matrix rows "j.t.LocalTime" [H2,A-2] and the A-2 rows | the KDocs say seconds and millis |
| H2 (units) | DECISION | matrix rows "j.t.LocalTime", "MpLocalTime" [H2] | seconds as Int against millis as Long |
| H2 (no range validation on MpLocalTime) | REFUTED | ultra/datetime `MpLocalTimeSerializerSpec` "De-Serialize wraps values outside the day" | wrapping is the type's documented normalisation, the same in its kotlinx serializer; the non-finite inputs are P5C-4 |
| P5B-7, H7 (family drift) | DECISION | C12 "P5B-7 H7 pin (decision): ..." | one document: java 2023-12-31, kotlinx and Mp 2024-01-01; zone `42`: kotlinx UTC, Mp refuses |
| P5B-10, P5C-6 | DUPLICATE of P5C-6 | run D1 (C-15) | |
| H7 (kotlinx covers 2 of 5), P5A-F1 to F5, P5B-F1 to F4, P5C-F1 to F4 | feature | | no spec |

**C-13: kotlinx interop.** 14 confirmed, 2 refuted, 2 decision, 1 duplicate.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P6A-4, P6B-4, P6C-1 | CONFIRMED | C13 "P6A-4 P6B-4 P6C-1: unwrap refuses a number that is not finite"; funktor/rest probe (C-10) | `[1e999]` gives Infinity, the entry of the C-10 poison pill |
| P6A-3, P6B-3, P6C-4, P7C-4, I3 (S1) | CONFIRMED (was PLAUSIBLE) | C13 "P6A-3 P6B-3 P6C-4 P7C-4 I3 (S1): ..."; funktor/rest probe | `abc` gives null, `TRUE` true, `NaN` NaN, `1d` 1.0, `0x1p3` 8.0, `007` 7. REST: `{"note": foo, "limit": bar}` gives `note = null, limit = 10` (the default) instead of "not valid JSON". The comment at `JsonUtil.kt:37` is wrong |
| P6B-5, P6C-5, P6A-F2, I1 | CONFIRMED | C13 "P6B-5 P6C-5 P6A-F2 I1: ..." | `12345678901234567890` becomes `1.2345678901234567E19`, also through a `JsonElement` field; a String field gets `"1.2345678901234567E19"` (C10 decision pin) |
| P6A-2, P6C-3 | CONFIRMED (measured, worse than estimated) | probe "C-13 P6A-2 P6C-3" | 300,000 numbers: parse 12 ms; `unwrap` of `1.5` 1,672 ms median, of `5` 14 ms (x120); 1,566 MB allocated against 135 MB. About 5.6 µs and 5 KB per fractional number: a 1.2 MB body costs 1.7 s of one core. The exception path inside kotlinx by measurement only (no bytecode tool here) |
| P6A-5, P6B-2 | CONFIRMED | C13 "P6A-5 P6B-2: ..." | written as null, refused on read |
| P6A-6, P6B-6 (typed root) | CONFIRMED | C13 "P6A-6 P6B-6: ..." | |
| P6A-7, P6B-6 (`JsonElement?` null), A-1 | DECISION | matrix pin [A-1]; `KotlinxJsonCodecSpec.kt:255-273` | |
| P6A-8, P6B-7 | CONFIRMED | C13 "P6A-8 P6B-7: ..." | `setOf(1, 2)` gives the string `"[1, 2]"`, an IntArray `"[I@..."` |
| P6C-6 | DECISION | C13 "P6C-6 pin (decision): ..." | documented in the KDoc; no built-in slumberer reaches it |
| P6A-9 | CONFIRMED | C13 "P6A-9: ..." | `plain == c2s` true, `c2s == plain` false |
| P6B-8 | CONFIRMED BY READING (latent) | `Polymorphic.kt:91-104` against kotlinx's `serialName` | no caller of the bridge in the repo |
| P6A-10, P6C-F2 | CONFIRMED BY READING (design, performance) | `SlumberRestCodec.kt:61,162` | two trees per body and per response |
| P6C-2, P6A-F1 | DUPLICATE of P7C-2 | run D3 | kotlinx parse overflows on nested arrays from 2,128, `unwrap` from 7,853 |
| I3 (S2 dead casts) | CONFIRMED BY READING (smell) | `KotlinXJsonArrayCodec.kt:32`, `KotlinXJsonPrimitiveCodec.kt:33` | |
| I3 (S3 untested helpers) | CONFIRMED BY READING | `slumber_helpers.kt:13,23` "TODO: Test me"; no caller in the repo | |
| I3 (S4 shadowed type parameter) | CONFIRMED BY READING (smell) | `slumber_helpers.kt`: `Builder<T>.with` declares its own `<T : Any>` | |
| I3 (S5 wildcard import in Slumber.kt) | REFUTED | `ultra/common/.../slumber/Slumber.kt` imports explicitly | fixed since July |
| I3 (DS1 empty `@Target`) | REFUTED | `Slumber.kt` KDoc: "`@Target()` is empty, so [Slumber] itself cannot be applied" | a deliberate namespace |
| I3 (DS2 multiplatform surface) | CONFIRMED BY READING (smell) | `commonMain` holds `JsonUtil`, `Polymorphic`, `slumber_helpers`; the engine is `jvmMain` | |
| P6B-F1 to F4, P6C-F1, P6C-F3 | feature | | no spec |

Fixed before this run, not re-adjudicated: H1, H3 (ULTRA-00294), H5.

**Mutation samples** (`cp` backup, mutate, full `:ultra:slumber:jvmTest`, restore, `cmp` identical both times; C-10 with
C-12, then C-11 with C-13, 5 of 2,903 failed in each run):

| Cluster | Stand-in fix | Result |
|---|---|---|
| C-10 | `DoubleAwaker`, `NumberAwaker` drop a non-finite result from a String; `FloatAwaker` from a String or a Number | both C10 P4C-2 markers RED "known defect P4C-2 is fixed"; matrix "Float <- NaN" and "Float <- Double.MAX_VALUE [G4]" RED (the stand-in also drops a Double NaN) |
| C-12 | `ZoneIdAwaker` returns `javaZoneOrNull(data)` | C12 "P5A-1 P5B-1" RED "known defect P5A-1 is fixed"; nothing else |
| C-11 | `JsonUtil.toJsonElement` writes every map key as `toString()` | C11 "P4A-2 ..." RED "known defect P4A-2 is fixed"; the null-key pin RED; matrix "JsonElement <- {1: "abc"} [I2]" RED (the element codec goes through `toJsonElement`; the JsonObject codec keeps its own cast) |
| C-13 | `unwrap` requires a finite double | C13 "P6A-4 ..." RED "known defect P6C-1 is fixed"; the unquoted-token marker holds (its block meets `abc` first), its `NaN` pin RED |

**Decision questions (run D4):**

1. C-10: A NaN or Infinity that arrives as a Double (stored in Mongo, or from `unwrap`): refuse it everywhere, or only in request bodies (strict REST, tolerant DB codecs)?
2. C-10 (P4A-3, P4B-10, G5): Keep reading integers with the Java floating-point grammar and truncating (`" 7 "`, `"1e3"`, `"0x1p4"`, `1.9` to 1), or accept only exact integers?
3. C-10 (P4B-4, P4C-6, G1): A Boolean from a String that is neither a boolean nor an integer: keep `false` (pinned by `BooleanCodecSpec`), or null, so the field is refused?
4. C-10 (F9 C14): Keep a ByteArray as a List of numbers (kotlinx's default), or add an opt-in base64 form?
5. C-11 (P4B-2, F9): A map key that slumbers to a Map or List (dates, data classes): refuse at slumber, or define a string form per key type?
6. C-12 (P5C-1): Which `ts` range does every awaker accept (the JS `Date` range is ±8.64e15 ms), and what happens to stored documents beyond it?
7. C-12 (P5A-4, P5C-4): Keep truncating a fractional `ts`, or refuse it?
8. C-12 (P5A-6, P5C-2, H7): Validate `MpTimezone` on awake (an unknown stored zone makes its document unreadable), or keep accepting any string (parked in ULTRA-00294)?
9. C-12 (P5C-5a): Refuse the zone "SYSTEM" in input instead of resolving it to the server's zone?
10. C-12 (`human`): Keep writing `human` on every date (read by nobody, part of `MpDateTimeRawData`), make it optional for the DB codecs, or drop it?
11. C-12 (P5B-2, P5B-3, A-2, H2): Keep java.time `LocalTime` in whole seconds and every `ts` in millis (and document the loss), or store finer precision? Keep seconds for `LocalTime` against millis for `MpLocalTime`?
12. C-12 (P5B-7): One rule for the `timezone` of a `{ts, timezone}` document read as a local type (java ignores it, kotlinx treats it as optional, Mp requires it): which?
13. C-13 (I1, fix shape): An integer beyond `Long` in a body: refuse it (400), or carry it exactly as a BigInteger?
14. C-13 (P6A-7, A-1): An explicit null for `JsonElement?`: `JsonNull` (pinned by `KotlinxJsonCodecSpec`) or Kotlin `null`, as kotlinx decodes it?
15. C-13 (P6C-6): Should `toJsonElement` throw on an unknown type instead of writing its `toString()`?

### Run D5: C-14, the leftovers and the closing sweep (2026-12-08)

Spec: `C14CallersSpec` (2 tests). `:ultra:slumber:jvmTest` (XML): 101 files, 2,905 tests, 0 failures, 0 errors. Two
probes outside the module were run once and deleted: `ultra/vault` (a `Codec` with `VaultSlumberModule`, a `Database`
holding one fake `api_tokens` repository) and `funktor/rest` (`SlumberRestCodec` built as `index_jvm.kt` builds it,
with no `Database`). Verdicts are counted per row.

**C-14: the callers (part 7).** 8 confirmed, 0 refuted, 2 decision, 0 duplicate. Consumer-owned except the engine half
of P7B-9 and P7C-6.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P7A-5, P7B-1, P7C SURPLUS 3 | CONFIRMED by probe (funktor/rest) | `deserialize(String, serialize("abc"))` | gives `"abc"` with its quotes (5 chars); a `String?` body `null` gives the 4-char string `null`; `"a\nb"` arrives undecoded; `abc`, which is not JSON, is accepted as is. No route in the repo has a String body (only `TypedApiEndpointSpec` fixtures) |
| P7B-5, P7C-5 (`Ref<T>`) | CONFIRMED by probe (vault) | `awake(Ref<D5User>, "api_tokens/abc")`, then `resolve()` | resolves to the token String; typed use: `ClassCastException`; the same through a `Ref<D5User>` field. No route has a Ref body |
| P7C-5 (`Stored` body) | CONFIRMED by probe (funktor/rest) | `Stored<Foo>` body `{"name":"a","_id":"other/1","_key":"1","_rev":"r"}` | the client's ids and revision are kept; writes check `_id == "$collection/$_key"` (P7C CLEAN list) |
| P7B-9 | CONFIRMED by probe (vault, funktor/rest) | root `Stored<X>` from `{name}`, `"x"` or `{}` | `null`, no exception; REST hands the null to the handler as `BODY`. With an `_id` and a bad value it throws. Karango `cursor.kt:62-71` emits the null into `Flow<Stored<X>>` (by reading). Engine half: B2 (P1A-9 pin) and the row below |
| P7C-6 | CONFIRMED by probe (vault, funktor/rest) | `List<Stored<Foo>>` from `[1, "x", {}]` | `[null, null, null]` typed non-null. Fixable in vault alone (wrap in nested positions) |
| P7B-9, P7C-6 (engine half) | DECISION | C14 "P7B-9 P7C-6 pin (decision) ..." | an unwrapped module awaker's null passes a non-null root and a non-null List element; a data-class parameter refuses it. Wrapping is opt-in by the `SlumberModule` contract (`wrapIfNonNull`) |
| P7B-7 | CONFIRMED by probe (vault) | `D5Holder(s: Storable<User>)` slumbered then awoken | written as a flat map (a Ref as its id); awake: `AwakerException` "Value at path 'root.s' must not be null", for a Stored and for a Ref. D1 showed the `_type` path (P3C-1, `Storable` reach) |
| P7B-8 | DECISION | probe: round trip of `Stored(_rev = "r1")` gives `_rev = ""` | `StoredSlumbererSpec:34` pins the written map without `_rev` |
| P7A-7 | CONFIRMED by probe (funktor/rest) | no `Database` bound, body `{"owner":"users/1"}` | `CouldNotConvertException` "Value at path 'root.owner' must not be null": a 400 blaming the client for a server setup |
| P7A-8 | CONFIRMED BY READING (comments, style) | `index_jvm.kt:68` `// 128 MB` on `maxMemory() / 10`; `ReifiedKType.kt:20-21` "a map of" on two `List<Pair>`; `ReifiedKTypeSpec.kt:169,175` fully qualified `kotlin.reflect.KClass` | |

Elsewhere: P7A-1 (C-7), P7A-2, P7A-3, P7B-6, P7C-8 (C-3), P7B-4 (C-4), P7A-4, P7C-3 (C-9), P7A-6, P7B-2, P7C-7 (C-8),
P7B-3 (C-11), P7C-1 (C-10), P7C-2 (C-9), P7C-4 (C-13, D4), P7C-F1 (C-9).

**Leftovers and the IDs the sweep found without a row.** 6 confirmed (one of them fixed in C-1), 0 refuted, 0 decision.

| IDs | Verdict | Evidence | Note |
|---|---|---|---|
| P1A-5, P2A-3, P2B-1, P2C-1 | CONFIRMED, FIXED | section "C-1 fast fix", `RedactedCodecSpec`; merged `552130fc` | the Fable second opinion is still owed |
| P2B-15 | FIXED (ULTRA-00384) | C14 "P2B-15: the kotlinx RedactedSerializer rejects the placeholder ..." (marker removed) | was: kotlinx read `Redacted(C14Email("***redacted***"))`, Slumber threw. Now both refuse the raw placeholder: kotlinx on JSON by the raw token, on other formats through a guarding decoder (decisions D1 and D3 of ULTRA-00384); a String field inside a structured `T` is not covered by the kotlinx side |
| P1A-11 (a to e), P2A-12 | CONFIRMED BY READING (performance) | `Codec.kt:149-157` (null via `Nothing::class`), `DataClassAwaker.kt:73` (`nullables.toMutableMap()` per object), `:98` (`withNullability` per optional field), `ValueClassAwaker.kt:71` (`callBy(mapOf)`), `DataClassSlumberer.kt:203-205` (reified types unread, `KProperty1.get` per field) | magnitude: step B, a flat 10-scalar class 540 ns and 1,000 B per slumber (median); D10 (no Lookup growth); P7A-6 (cache hashing quadratic, measured). (c) is P4A-8 (C-10) |
| P2A-13 | CONFIRMED BY READING (dead code, wrong KDoc; 11 items) | `DataClassSlumberer.kt:162-190` (`primaryCtor`, accessibility `init`), `javaMethod` on a ctor (both classes), `DataClassAwaker.kt:41-44` (`nullables`, = D11), `:79` (`"n/a"`, = D8), `:136-141` (= D9), `ValueClassAwaker.kt:46`, `EnumCodec.kt:23` (= D13), `SlumberCache.remove` (= D6), "Raw cls of the rootType" on a `ReifiedKType` (both classes), `ValueClassSlumberer.kt:8-9` "INNER type's codec" (it dispatches on the runtime class, its own TODO says so) | |
| P1A-16 | CONFIRMED BY READING (style) | `SlumberConfigSpec.kt:30-72` fully qualified `kotlin.reflect.KType` (8 times); `Codec.kt:43` companion `KClass<*>.createType()` shadows the imported `kotlin.reflect.full.createType` (`:10`) | |
| P2A-15 | CONFIRMED BY READING (test defects) | `DataClassAwakerSpec.kt:145-147` asserts nothing; `:179`, `:201` `shouldThrow<Throwable>` | the "no test for" half is covered by step A and the D specs |

**Missing features.** Every remaining `-F` ID, verdict FEATURE (no spec). Grouped; one reason per group.

| IDs | Reason |
|---|---|
| P1A-F6, P1B-F1, P2A-F2, P2B-F1, P3C-F2, P6A-F3, P7C-F2 | strict mode: the lenient default is the recorded design (summary question 1); strictness is new configuration |
| P1C-F2, P1C-F3, P2C-F2, P3C-F1 | input budgets and bounded diagnostics: no limit exists today; defaults are summary question 4 |
| P1A-F3, P1B-F2, P1C-F4, P2A-F1, P7A-F1, P7C-F4 | structured errors (path segments, failure kind, `cause`): new API surface |
| P1A-F2, P1A-F5, P1B-F3, P1B-F4 | typed nested slumber, unwrapping `NonNullAwaker`, a symmetry check: new API |
| P1A-F4, P1B-F5, P2B-F5, P2B-F6, P2B-F7, P4B-F6, P7B-F2 | codecs that do not exist (`UUID`, `BigDecimal`, `Duration`, unsigned, `Unit`, regular classes): refused by design today (`BuiltInModule.kt:55-67`); P1A-F4's declared collection types are C3 (run D2) |
| P1B-F6, P1B-F7, P2B-F2, P2B-F3, P2B-F4, P2C-F1, P3A-F5, P3B-F6, P3B-F7, P7B-F1 | property-level `@SerialName`, `@Transient`, aliases, enum entry names: only the class-level `@SerialName` is read today |
| P1B-F8, P3A-F1, P3A-F2, P3A-F3, P3A-F4, P3B-F1 to F5, P3B-F8, P3C-F4, P3C-F5 | polymorphism: open polymorphism, a parent as its own variant, fail-fast validation, type-argument binding (the fix of P1A-3), a scalar-child shape (summary question 12), an unknown-identifier contract, registration without classindex, discriminator check on a concrete type |
| P2C-F3 | a validated-construction hook (goes with summary question 6, P2C-5) |
| P4B-F5, P4B-F7 | Long as String on output; a stated map-key contract (summary question 20) |
| P7A-F2, P7B-F3, P7C-F3 | the vault and funktor seam: one `VaultCodec`, a cache setting in `FunktorRestBuilder`, a slumber-only Vault module for untrusted input |

**Surplus, verified** (no rows; checked true by reading or grep):
- `commonMain/kotlin/index_common.kt` holds only its package line (P1A, P1B, P1C).
- `open` on `NonNullAwaker`, `NonNullSlumberer`, `firstPassSlumbererContext`, `secondPassSlumbererContext`: no subclass or override in the repo (P1A, P1B, P1C).
- `MutableList::class`, `MutableSet::class`, `MutableMap::class` operands in `BuiltInModule` (P1A, P1B, P4A; also C8 pin).
- `Serializable::class` in both `Any` branches (`BuiltInModule.kt:113,213`) is present; whether anything needs it is not checked (P1B).
- The unread `context` of `reportNullError` (B9), the two `contract {}` blocks (B2), the erased `as? T?` (B6).
- `DataClassSlumberer` `primaryCtor` and accessibility `init`; `DataClassAwaker` `nullables`, `javaMethod`, `"n/a"` (P2A, P2B, P2C).
- `EnumCodec.kt:23` inert `@Suppress` (P2B).
- The builder overloads of `withSlumberCache` are called only by `src/jvmMain/kotlin/slumber_test.kt` and the benchmark (P2B).
- `KarangoCodec` and `MonkoCodec` differ in the package line and one trailing comma (P7A, P7B, P7C).
- `ReifiedKType.declaredPropertiesToTypes` has no main-code caller (P7A, P7B, P7C); `DataClassSlumberer` drops every reified type (P7A, P7B).
- `SlumberRestCodec.serializePretty` has no caller in main sources (P7C).
- `MapAwaker`'s `creator` has one value; `readArrayElements` is duplicated verbatim (P4A, P4B, P4C).
- `builtin/datetime/common.kt:13` `format` is referenced nowhere (P5A, P5B, P5C).
- `slumber_helpers.kt` and `PolymorphicChildrenToSerializers` have no caller outside their specs (P3A, P3B, P3C, P6A, P6B, P6C).
- `AdditionalSerialName`'s PROPERTY target is never read: only `cls.annotations` (`Polymorphic.kt:113`) (P3A, P3B, P3C).
- No caller passes a null literal to `getDiscriminator`, `getDefaultType`, `getChildren` (P3A, P3B, P3C).
- Not checked: `ValueClassAwaker`'s backstop, the twenty primitive objects, `CharSlumberer`, the `[KEY]` step cost, the datetime `ts` copies (counted in C-12), the kotlinx codec merge, `VaultCollector.toJson`.

**Completeness check.** A script over the 21 reports listed 312 own IDs (`P<n><X>-<k>`, `-F<k>`, `-X<k>`); after this
run each appears in the ledger. All 77 rows of ULTRA-00163 appear (H1, H3, H5 as fixed); none of them is in part 7's
area, so C-14 adds no ULTRA-00163 verdict.

**Mutation sample** (`cp` backup, mutate, full `:ultra:slumber:jvmTest -x generateDocs`, restore, `cmp` identical):

| Cluster | Stand-in fix | Result |
|---|---|---|
| C-14 (P2B-15) | `RedactedSerializer.deserialize` (ultra/common) also refuses a value whose `toString()` contains the placeholder | C14 "P2B-15" RED "known defect P2B-15 is fixed: remove the marker"; nothing else |

**Decision questions (run D5):**

1. C-14 (P7B-9, P7C-6, engine half): Should the engine refuse a null for a non-null declared type whatever the module returns (closing these for every module), or does wrapping stay the module's job, with vault wrapping `Stored` in nested positions and keeping the root null for a missing row?
2. C-14 (P7B-8): Should `StoredSlumberer` write `_rev` (a REST client could echo it; Karango checks no revisions today), or is dropping it deliberate (pinned by `StoredSlumbererSpec`)?

## Step E decisions (maintainer, 2026-12-08)

Numbered as in "Step D ledger", Summary. Each answer is the maintainer's word in this session.

1. Strict mode: **"Strict everywhere"**. Strict becomes the default for all codecs, DB reads included: a present but
   unreadable value under a nullable or optional type raises `AwakerException`; only a real null or an absent key
   gives null or the default. Documents with unreadable fields fail to load. Sub-cases follow: (a) a present but
   unknown polymorphic identifier throws even for a nullable or optional target; (b) a nullable data-class field
   reports both a wrong shape and a bad nested value. Breaking; CHANGELOG and docs (`slumber.md` "graceful
   degradation") change with it.

2. Coercion table: **"Lossless only"**. Exact conversions pass ("42" to 42, 2.0 to 2, an exact integer string to
   `Long` without going through `Double`); truncation, rounding, wrap-around, NaN to 0 and invented values are
   refused. Boolean: `true`/`false` and the strings "true"/"false" only. The discriminator must be a String. An
   `object` singleton needs a map. Covers P4A-3, P4A-5, P4B-4, P4B-10, P4C-5, P4C-6, P3B-13, G1, G5, D7, P2B-13.

3. NaN and Infinity: **"Never create, REST refuses"**. No codec produces a non-finite value by conversion (the
   strings "NaN"/"Infinity", overflow such as 1e999, Float narrowing are refused everywhere); `SlumberRestCodec`
   refuses any non-finite number in a request body (400); a genuine non-finite double already stored still reads.
   Covers P4A-13, P4C-2, P7C-1, P6 non-finite rows.

4. Input limits: **"Depth 256 + 10 MB body"**. A maximum nesting depth on `SlumberConfig`, default 256, enforced
   on awake and slumber for every codec (`AwakerException` / `SlumbererException`, a 400 on REST); funktor-rest gets a
   request body size limit, default 10 MB, configurable per app, plus the same depth check before parsing. No default
   limits on element count or key length. Covers P1C-F1, P4C-F1, P7C-F1 and the overflow rows P1C-3, P3C-2, P4C-3,
   P7C-2. The funktor-rest half is consumer-owned: a ticket for that track.

5. Integers beyond `Long`: **"Keep exact, refuse lossy"**. The JSON reader keeps an integer outside the `Long`
   range exact (`BigInteger`); every target that cannot hold it exactly refuses it (`AwakerException`, a 400 on REST);
   an `Any`/`Number` field receives the exact value. Ordinary decimal literals still parse to `Double` as today.
   Covers I1, P6B-5, P6C-5, P4A-4.

6. Private primary constructors: **"Keep, document init {}"**. They stay usable; KDoc (`DataClassAwaker`) and docs
   state that a factory is bypassed and invariants belong in `init {}`. P2C-5.

7. Explicit null for `JsonElement?`: **"Kotlin null, as kotlinx"**. A nullable `JsonElement?` gets `null`; a
   non-null `JsonElement` gets `JsonNull`. The pin in `KotlinxJsonCodecSpec` changes. P6A-7, P6B-6, A-1.

8. Unknown types in `toJsonElement`: **"Throw, name the type"** instead of writing `toString()`. P6C-6.

9. Nullable parameter with a default: **"Absent=default, null=null"**. An absent key gives the default, an explicit
   null gives null, a present but unreadable value is an `AwakerException` (decision 1). As kotlinx. P2A-2, P2B-3,
   P7B-4, D1, D11; section 6 decision 7.

10. Generic sealed children: **"Fail at resolution"**. A child type parameter that cannot be bound from the
    parent's type arguments is an error when the parent's awaker is built, naming the child and the parameter.
    Bindable ones get the real type (C-2 fix). P1A-3 family.

11. Non-null enforcement: **"Engine enforces"**. The engine refuses a null for every non-null declared type,
    whatever a module returns; vault reads a possibly missing row as `Stored<T>?` (a vault change, persistence track).
    P7B-9, P7C-6, the D5 engine finding.

12. Scalar child of a sealed parent (enum, value class): **"Refuse with clear error"** at the first write, naming
    the class. An envelope `{_type, value}` may come later as a feature. Open check for the fixer: whether kotlinx JSON
    refuses such children by default (the coordinator's belief, unverified). P1B-4, P1A-2b, P2B-5, P3A-5, P3B-2, C1.

13. Two polymorphic ancestors with different discriminator names: **"Error at resolution"**, naming both parents
    and both field names. P3B-3 b, c.

14. A bare `@SerialName` outside a hierarchy: **"Keep writing, document"**. No stored-shape change; KDoc and docs
    say it adds `_type`. P3B-10, E8.

15. Default type identifier: **"Keep default, document"**. The qualified class name stays (as kotlinx); docs
    recommend explicit `@SerialName` for stored hierarchies and show `@AdditionalSerialName` as the rename path. E12.

16. `indexedSubClasses()`: **"Deprecate, fix the swallow"**. Kept working with a deprecation warning pointing to
    sealed or explicit `childTypes`; failures surface instead of an empty cached list; removal in a later release.
    E13, P3B-12, P3C-3, P3C-F3.

17. funktor-rest's response cache: **"Drop it"**. Remove the response cache from funktor-rest and `SlumberCache`
    (with `withSlumberCache`, `DataClassSlumberer.Cached`) from Slumber. Breaking. This settles P2A-4, P2A-5, P7B-2,
    P2B-14, P7A-6, P7C-7, P2C-6, D3, D4 by removal; the funktor-rest half is consumer-owned (ticket for that track).

18. Exception type: **"RuntimeException + cause"**. `SlumberException` extends `RuntimeException` with an optional
    `cause`; constructor and reflection failures are wrapped in `AwakerException` with the path and the cause.
    Breaking (catch behaviour). B1, P1A-8, P1C-4, P2A-7, P2B-11; section 6 decision 4.

19. `ByteArray`: **"Keep list, base64 later"**. No stored-shape change; an opt-in base64 form goes on the feature
    list. F9 C14, P4A-F2, P4B-F4.

20. Map keys that slumber to a map or list: **"Refuse with clear error"**, a `SlumbererException` at write time
    naming the key type; string forms per type may come later as a feature. Scalar keys are written as strings (no
    decision needed). P4B-2, F9 C11, P5B-F3, P4B-F7.

21. The `human` field on dates: **"Keep, fix Date to UTC"**. No shape change; `java.util.Date`'s `human` is rendered
    in UTC (ISO) like the other types; each date's value is computed once per write. P5A-7, P5C-5b, H6, P5A-8.

22. Time precision: **"Keep units, document"**. `ts` in epoch millis, java.time `LocalTime` in whole seconds,
    `MpLocalTime` in millis; the loss per type is documented in docs and KDoc. P5B-2, P5B-3, A-2, H2; section 6
    decision 3.

23. The `timezone` field of a stored LOCAL type (`MpLocalDate`, `MpLocalDateTime`, kotlinx and java.time
    `LocalDate`/`LocalDateTime`): **"Local: ignore the field"**. All local families compute in UTC whatever the field
    says (absent included). Zoned types (`MpZonedDateTime`, `ZonedDateTime`) keep their real zone, unchanged; the
    maintainer noted the field is meant for `MpZonedDateTime`. P5B-7, H7.

24. `_rev` on `Stored`: **"Keep dropping, document"**. `StoredSlumberer` keeps writing only `_id` and `_key`; the
    KDoc says so; optimistic locking is left to the persistence track. P7B-8.

25. The `ts` range: **"JS range both ways"**. Every datetime codec reads and writes only `ts` within
    +/-8.64e15 ms (the JS Date range); outside is an `AwakerException` on read and a `SlumbererException` on write
    (no saturation, no raw `ArithmeticException`). P5C-1, P5C-3, P5A-2.

26. A fractional `ts`: follows from decision 2 ("Lossless only"), not asked separately: a whole double is accepted,
    a fractional, NaN or out-of-range number is refused. One shared, checked `ts` reader for all awakers. P5A-4,
    P5C-4, P5A-3 (`LocalTime` by the same rule).

27. `MpTimezone` validation: **"Validate on read"**. Only zones the platform knows (and offsets), like
    `MpZonedDateTime`, with a length cap. A stored unknown zone makes its document fail to load. P5A-6, P5C-2, H7;
    the item parked in ULTRA-00294.

28. The zone "SYSTEM": **"Refuse on read"**. "SYSTEM" in input is refused like an unknown zone; the pin in
    `DateAwakersMalformedInputSpec` changes. P5C-5a.

29. Follow-ups outside `ultra/slumber`: **"Tickets + implement"**: ULTRA-00381 (funktor-rest), ULTRA-00382 (vault),
    ULTRA-00383 (reflection), ULTRA-00384 (common), each run as its own track after the Slumber batch it depends on.
30. Features after the fix batches: **value codecs** (UUID, BigDecimal/BigInteger, Duration, unsigned, kotlin.time
    Instant, kotlinx LocalTime/TimeZone, java OffsetDateTime/Duration/Period), **kotlinx annotations** (property-level
    `@SerialName` with aliases, `@Transient`), **registered modules** (ULTRA-00151, ULTRA-00180 section 3). Not
    chosen: `ByteArray` base64.
31. Gate timing (the maintainer, "go ahead with the impl now"): standard batches F6, F7, F3, F5, F8 are gated on Opus
    high now and merged when clean, in that order; strict batches F1, F2, F4 are implemented now on the same branch
    and get their strict Fable gate on Dec 11; master gets them only after that gate is clean.
32. JS target (section 6 decision 14): **"Keep build, fix wording"**: README and docs say JVM with a small common
    part.

Decisions 33 to 36 (F6 gate, 2026-12-09) are recorded in section "Fix batch F6".

37. `MpLocalTime` out of the day (F7 QUESTION 1): **"Keep wrapping"**. Whole numbers outside the day wrap, as the type
    itself does; fractions, NaN and numbers beyond the Long range stay refused (decision 26).
38. `MpLocalTimeSlot.duration` (F7 QUESTION 3): **lossless only** (decision 2). A fractional, NaN, Infinity or
    out-of-Long-range duration is refused: no truncation, no saturation. Through `ExactNumbers.toLong`.
39. `MpTimezone` on write (F7 QUESTION 4): **validated on write too**. `MpTimezoneSlumberer` (and the zone written by
    `MpZonedDateTime`'s slumberer, if it can hold an id the reader refuses) throws a `SlumbererException` for an id the
    reader would refuse, by the same check.
40. (a) `Map<Double, *>` / `Map<Float, *>` keys may read `"NaN"`, `"Infinity"`, `"-Infinity"` (Slumber's own key
    form); values still refuse that text. MapAwaker territory: batch F5 (the F6 round-3 open question). (b) A
    datetime-track ticket aligns ultra/datetime's kotlinx serializers with decisions 23, 27 and 28 (F7 QUESTION 2);
    the coordinator creates it, ticket to follow.

## Fix batch F6 (2026-12-08)

Primitives (`builtin/primitive`), gate standard, on `wt/slumber-fixes`. Commit `214ba54e`. Not yet through the
review gate.

**Fixed** (known-defect markers removed in `C10NumbersSpec`, assertions kept as regression tests): P4A-3/G2 (NaN to
0, BigInteger and BigDecimal wrap; with P4B-9), P4A-1 (Long through Double; with P4B-1, G3), P4A-4 (2^63; with G3),
G4 (Float overflow), G1 (2^32), P4C-5 (duplicate), and the codec part of P4C-2/P4A-13/P4B-3 (no non-finite value
from finite input). The decision rows P4A-3 grammar, P4B-10, G5, P4A-5, P4B-4, P4B-11, P4C-6 are applied as decided.

**Decisions applied:** 2 (lossless only; for floating-point targets replaced by 33), 3 (codec part: never create a
non-finite value), 5 (awaker part: refuse an integer outside the target's range, `Number` keeps the exact value), and
after gate round 2: 33 (floating-point targets take the nearest value), 34, 35, 36.

**What the code does now** (as of the decision 33 rework; the Double and Float bullets below that are struck by
decision 33 are kept as history). One shared helper, `ExactNumbers.kt`, for Byte/Short/Int/Long/Float/Double/Number:

- Integers: from a Number only when it holds an integer within the range (`2.0` gives 2; `1.9`, NaN, 2^63 as a
  Double, a BigInteger or BigDecimal beyond the range are refused); from a String only digits with an optional sign,
  parsed directly (never through Double).
- (Decision 33, current) Double and Float: a value of the type passes as itself, a stored NaN or Infinity included
  (a non-finite Double gives the same Float); any other number or plain decimal text gives the nearest value, by
  `Double.parseDouble`/`Float.parseFloat` of the decimal text (correctly rounded). Refused: `"NaN"`, `"Infinity"`,
  overflow (`"1e999"`, `1e39` into Float), a non-zero value that would become 0 (`"1e-400"`, `1e-50` into Float),
  lenient text, numeric text over 2,000 characters, a BigInteger over 1,024 bits, a BigDecimal over 6,640 unscaled
  bits. The sign of zero is kept.
- (Before decision 33) Double: a Double or Float passes as itself, a stored NaN or Infinity included; any other
  input only when finite and held exactly (as binary value or as the Double's shortest decimal text). Text must be a
  plain decimal (`"NaN"`, `"Infinity"`, `"1e999"`, `"0x1p4"`, `"1.5d"`, `" 1.5"` refused).
- (Before decision 33) Float: as Double; a finite Double must become a finite Float that holds it (binary or shortest
  decimal text, so the Double `4.2` read from JSON gives `4.2f`); `1e39`, `1e-50`, `0.123456789`, `16777217` are
  refused. A non-finite Double gives the same non-finite Float (stored data).
- Number: a Number as itself; digit text as a Long, or a BigInteger beyond the Long range; decimal text as the
  nearest Double (decision 33).
- Text for Double, Float and Number longer than 2,000 characters is refused before any parse; BigDecimal and
  BigInteger parsing is quadratic (measured: 1,000,000 digits take about 11 s on JDK 11). Integer text for
  Byte/Short/Int/Long is parsed in linear time and needs no cap. A BigDecimal of more than about 2,000 digits
  (6,640 unscaled bits) is refused for every numeric target (R3-1).
- Boolean: `true`, `false`, `"true"`, `"false"` only. Char: a Char or a one-character String. String: a String; a
  Number, Char or Boolean as `toString()` (kept, lossless).
- Every primitive slumberer is identity-or-null: it no longer coerces (an Int slumberer given a Long refuses it).

**QUESTION** (all answered by the maintainer on 2026-12-09: 1 and 2 by decision 34, 3 and 8 by decision 33, 4 to 7
by decisions 35 and 36; kept as asked):

1. The final text grammar (gate round 1, R1-10). Integer targets (Byte, Short, Int, Long) and digit text for Number:
   `[+-]?[0-9]+`, ASCII digits only, so `"+5"`, `"-0"` and leading zeros (`"007"`) pass. Double, Float and decimal
   text for Number: `[+-]?([0-9]+(\.[0-9]*)?|\.[0-9]+)([eE][+-]?[0-9]+)?`, so `"+1.5"`, `"01.5"`, `"1."`, `".5"`,
   `"1e3"` pass; whitespace, hex, type suffixes, `NaN`, `Infinity` and non-ASCII digits are refused. Refuse the leading
   `+`, leading zeros, `"1."` and `".5"` as lenient grammar?
2. `"0.0"` and `"2.0"` as text are refused for integer targets (only digit text), while the number `2.0` is accepted.
3. Float from a Double accepts the Float whose shortest decimal text reads back as that Double (`4.2` gives `4.2f`),
   and refuses other rounding (`0.123456789`). Without this every Float field read from JSON would break. Decimal
   text to Double: the shortest-decimal reading likewise (`"0.1"` passes, `"0.10000000000000000001"` is refused).
4. Boolean strings are case-sensitive (`"TRUE"` refused). `BooleanCodecSpec` expected 1/0, `"1"`/`"0"` and
   `"stuff"` to read; the decision's words win, the spec now refuses them.
5. Char: a String longer than one character is refused (dropping the rest is lossy); `CharCodecSpec` pinned the first
   character.
6. Number from digit text now gives a Long (was Double): `"42"` is `42L`, not `42.0`.
7. Numeric text over 2,000 characters is refused even when exact (a cap of my choosing, against the quadratic parse).
8. (Gate round 1, R1-3; the coordinator's reading of decision 2.) Into Double and Float one rule holds for every
   source type (Long, BigInteger, BigDecimal, String, other Numbers): accept when the input equals the target value
   exactly OR equals the target's shortest decimal representation; refuse otherwise. A Double input counts as its
   exact value and its shortest decimal. Examples, computed: the Long `1152921504606847000` (2^60 as JavaScript prints
   it) gives 2^60; `10^23` gives `1.0E23`; `"1234567890123456800"` is ACCEPTED (the shortest form of the nearest Double
   is `1.2345678901234568E18`, exactly that number), `"1234567890123456790"` is refused; Long `16777217` into Float is
   refused. Added by me: the target's own `toString()` is also accepted, because before JDK 19 it is not shortest
   (JDK 17 prints 2^60 as `1.15292150460684698E18` and `Double.MIN_VALUE` as `4.9E-324`) and Slumber's text forms
   (e.g. `Map<Double, *>` keys rendered as text) must read back. Confirm the rule?

**BLOCKED:** none. The REST half of decision 3 (`SlumberRestCodec` refusing a non-finite number in a body) and
`JsonUtil.unwrap` keeping big integers (F2) are not in this batch.

**Changed pins:** `WrongTypeAwakeSpec` primitive rows (Boolean, Byte, Short, Int, Long, Float, Double, Char, Number,
BooleanArray, CharArray), with the decision numbers in comments; the primitive codec specs split into awake and
slumber samples; `C10NumbersSpec` G5 and G1 pins rewritten as decision 2 tests. The F5 marker P4C-7 in
`C10NumbersSpec` stays a known defect, but its aliases changed from `"1.0"`, `" 1"`, `"1e0"` (now refused) to
`"+1"`, `"01"`, `"001"`, which still collapse onto 1.

**Mutants** (each backed up with `cp`, restored and `cmp`-verified; counts from the XML, 3,010 tests each run):

| Mutant | Result |
|---|---|
| M1 NaN passes the integer check | RED (21) |
| M2 fractions truncate | RED (21) |
| M3 BigInteger 2^63 accepted (wraps) | RED (3) |
| M4 BigDecimal `toLong()` (wraps) | RED (9) |
| M5 Long text through Double | RED (48) |
| M6 2^63 as Double accepted | RED (4) |
| M7 drop the `!f.isFinite()` guard in `floatOf` | survived: equivalent (both exactness checks already fail for Infinity) |
| M7b Double narrowed to Float unchecked | RED (11) |
| M8 Boolean from numbers | RED (23) |
| M9 Double from any `toDoubleOrNull` text | RED (31) |
| M10 Int slumberer coerces | RED (6) |
| M11 no length cap | RED (1) |
| M12 stored NaN refused | RED (2) |
| M13 Char takes the first character | RED (10) |

**Tests** (from the XML): `:ultra:slumber:jvmTest` 3,010, 0 failures (was 2,903 before the batch). Consumers, after
the change: `:ultra:vault:jvmTest` 398/0, `:karango:core:test` 1,714/0, `:monko:core:test` 440/0,
`:funktor:rest:jvmTest` 134/0, `:funktor:core:jvmTest` 789/0 (2 skipped).

**Docs** (for the docs track; nothing there is false yet, but it is incomplete): `slumber/getting-started.astro` and
`data/llms/slumber.md` "Type coercion" ("Works for all numeric types") and `slumber/collections.astro` /
`slumber.md` ("a `List<Int>` will coerce string values") should say: integers, Boolean and Char lossless only;
Double and Float take the nearest value; NaN/Infinity text, overflow, underflow to 0 and lenient text are refused;
Boolean only from true/false (decisions 2, 33, 35).

**Gate round 1 ledger** (three Opus high reviewers, no shell; every claim verified by a test before acting):

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `ExactNumbers.kt:40` | R1-1: `toLongOrNull` accepts any Unicode decimal digit ("٤٢", "４２") for Byte/Short/Int/Long; Number and Double refuse them; KDoc :14 wrong | FIX | ASCII guard, KDoc corrected, refused rows for Int/Long and a `Map<Long, *>` key |
| 1 | MAJOR | `ExactNumbers.kt:116/:127` | R1-2: the shortest-decimal check uses `Double.toString`/`Float.toString`, shortest only from JDK 19 (JDK-4511638); the toolchain is 17 | FIX | a JDK-independent shortest computation; tests with literal JS-style strings |
| 1 | MAJOR | `ExactNumbers.kt:59` vs `:60-64` | R1-3: Long into Double is binary-exact while String/BigInteger/BigDecimal use the shortest-decimal reading; a JS client sending 2^60 as `1152921504606847000` gets a 400 | FIX | one rule for every source into Double and Float: exact value or the target's shortest decimal; QUESTION 8 |
| 1 | MINOR | `ExactNumbers.kt:41/:66` | R1-4: unknown Number subclasses refused even when exact; `double.kt:8` KDoc false | FIX | generic `is Number` branch through the capped decimal text of `toString()` (Decimal128 only if bson is already a dependency) |
| 1 | MINOR | `int.kt:13` | R1-5: Int input re-boxed through Long | FIX | fast paths return the input as-is |
| 1 | MINOR | `ExactNumbers.kt:64` | R1-6: `"-0.0"` text reads as +0.0 | FIX | keep the sign |
| 1 | MINOR | `ExactNumbers.kt:60` | R1-7: BigInteger into Double has no size guard | FIX | `bitLength() > 1024` gives null before BigDecimal |
| 1 | MINOR | 6 primitive specs | R1-8: blank line in the import block | FIX | removed |
| 1 | MINOR | CHANGELOG draft | R1-9: says `AwakerException` for non-null types; until strict mode (decision 1, F3) a defaulted parameter silently takes its default | FIX | wording; F6 must not be released without F3 |
| 1 | MINOR | QUESTION 1 | R1-10: framed on incomplete facts | FIX | reworded with the final grammar |

**Gate round 1 fixes (2026-12-08).** Each claim was first checked by a probe spec on the toolchain JDK
(`java.version=17.0.17`); all ten survived. Probe output before the fix: `Math.pow(2.0, 60.0).toString()` =
`1.15292150460684698E18`; DoubleAwaker on `"1152921504606847000"`, on the Long `1152921504606847000`, on `"5e-324"` and
on `"1e23"`: refused; on the Long `1152921504606846976`: 2^60; Int from Arabic-Indic `42`: 42; Long from fullwidth
`42`: 42; Number from Arabic-Indic `42`: refused; Double from `"-0.0"`: `0.0`; Long from `AtomicLong(5)`: refused.
`"1e23"` was refused for a second reason: `BigDecimal.doubleValue` is not correctly rounded on JDK 17, so the
conversion now goes through `Double.parseDouble` of the decimal text.

- R1-1: integer text must be ASCII digits (a loop, no regex); KDoc says ASCII.
- R1-2: `shortestOf` computes the shortest decimal by rounding the exact value to 1..17 digits (1..9 for Float) and
  taking the first that parses back; no use of `Double.toString` for it. Tests use literal strings.
- R1-3: one rule for every source into Double and Float (QUESTION 8), plus the target's own `toString()`: without
  that, JDK 17's text forms (`"4.9E-324"`, `"1.15292150460684698E18"`) no longer read back, which turned two existing
  `DoubleAwakerSpec`/`FloatAwakerSpec` samples RED. Computed, not assumed: `"1234567890123456800"` is accepted.
- R1-4: slumber does not depend on bson, so no Decimal128 branch; unknown Number types go through the capped decimal
  text of `toString()` (AtomicLong, AtomicInteger, a custom Number tested).
- R1-5: Byte/Short/Int/Long/Double/Float awakers return an input of their type as the same instance (return type
  `Any?`).
- R1-6: the text keeps the sign of zero (`1.0 / awake("-0.0")` is `-Infinity` for Double, Float and Number).
- R1-7: a BigInteger wider than 1,024 bits is refused before any decimal conversion (test with a 3 s timeout on
  2^20,000,000).
- R1-8: blank import lines removed. R1-9, R1-10: CHANGELOG wording, release constraint, QUESTION 1 reworded.

Round-1 mutants (same protocol; an unmutated baseline run first, green): drop the ASCII guard RED (1); shortest from
JDK `Double.toString` RED (1); Float shortest from `Float.toString` RED (1); Long into Double binary only RED (1); no
shortest check for decimal into Double RED (1); no generic Number branch RED (1); Int fast path removed RED (1); zero
sign lost RED (1); no BigInteger size guard RED (1, the timeout); JVM `toString` not accepted RED (3).

Counts after round 1 (XML): `:ultra:slumber:jvmTest` 3,017/0; `:ultra:vault:jvmTest` 398/0; `:karango:core:test`
1,714/0; `:monko:core:test` 440/0; `:funktor:rest:jvmTest` 134/0; `:funktor:core:jvmTest` 789/0 (2 skipped).

**Gate round 2 ledger** (not clean; two unclean rounds, so the maintainer decided, see decisions 33 to 36):

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 2 | MAJOR | `ExactNumbers.kt` `shortestOf` | P1 (security): the exact-or-shortest check is costly on some inputs | CONFIRMED by probe, REPLACED by decision 33 | 400,000 x `"2.2250738585072014E-308"` into `List<Double>`: 22.653 us per element (about 9 s), against 0.175 us for `"1.5"` and 0.686 us for `"0.1"`; 100,000 into `List<Float?>`: 0.314 us |
| 2 | MAJOR | `ExactNumbers.kt` `shortestOf` | P2 (implementation): HALF_EVEN per length is not always the shortest | CONFIRMED by probe, REPLACED by decision 33 | JDK 17 prints 2^-44 as `5.6843418860808015E-14`; `"5.684341886080802E-14"` (the JS form) was refused; over all powers of two `shortestOf` was longer than the true shortest for 46 of 2,098 Doubles (17 against 16 digits) and 3 of 277 Floats (9 against 8) |
| 2 | MAJOR | the exact-or-shortest rule | M-1 (domain): accepting the JVM's own `toString()` makes acceptance depend on the runtime JDK; text stored on JDK 17 (`"1.15292150460684698E18"`) is refused on JDK 21; QUESTION 8 misstated JDK 19+ (`4.9E-324` there too) | CONFIRMED (coordinator), REPLACED by decision 33 | the rule is gone |
| 2 | MINOR | `int.kt:12` | "a Int input" | FIX | "an Int input" |
| 2 | MINOR | `ExactNumbers.kt`, `C10NumbersSpec` | 2^63 written as `9.223372036854775807E18` | FIX | `9.223372036854775808E18` (same Double, honest digits) |
| 2 | MINOR | CHANGELOG draft, KDoc | not true for the new rule | FIX | rewritten for decision 33 |

**Decisions after round 2 (maintainer, 2026-12-09):**

33. Floating-point targets read the nearest value: **"Nearest value"**. Double and Float (and Number from decimal text)
    take the nearest value of any input number or plain decimal text, as kotlinx does. Refused only: NaN or Infinity
    made from finite input (including `"NaN"`/`"Infinity"` text), overflow, a non-zero value that would become 0
    (underflow), lenient grammar (the decimal regex, the 2,000-character cap and the BigInteger guard above 1,024 bits
    stay). Kept: a stored non-finite Double or Float reads as itself, the sign of zero, the fast paths, the generic
    Number branch. Removed: `shortestOf`, the exact-or-shortest test and the `toString()` acceptance. QUESTIONs 3 and 8
    answered. Long into Double, `16777217` into Float, `"0.30000000000000004"` into Float, 10^23 into Double: all
    accepted (nearest). Integer, Boolean and Char targets stay strictly lossless.
34. Integer text: **keep as built**. QUESTIONs 1 and 2 answered.
35. Booleans: **strict, case-sensitive**. The CHANGELOG says that a funktor config Boolean set through an environment
    variable as `"TRUE"`, `"True"` or `"1"` fails at startup once strict mode lands (before that it silently takes the
    default); the same for numeric environment values with whitespace.
36. Char of one character, Number `"42"` to `42L` / `BigInteger`, the 2,000-character cap: **keep**. QUESTIONs 4 to 7
    answered.

**Decision 33 rework (2026-12-09).** `shortestOf`, the exact-or-shortest test and the `toString()` acceptance are
removed. Double and Float read the nearest value through `Double.parseDouble`/`Float.parseFloat` of plain decimal
text (BigDecimal input through its text, guarded at 6,640 unscaled bits); overflow, underflow of a non-zero value to
0 (a mantissa digit 1-9 decides "non-zero", so `"0e-400"` is a plain zero) and non-finite text are refused. Round-2
MINORs fixed: "an Int input"; 2^63 written `9.223372036854775808E18` in the code and the specs; KDoc of
`ExactNumbers`, `double.kt`, `float.kt`, `number.kt`; CHANGELOG draft. Tests replaced by decision 33 tests with literal
strings (`"5.684341886080802E-14"`, `"2.2250738585072014E-308"`, `0.30000000000000004` into Float, `"1e-50"` into
Float and `"1e-400"` into Double refused, -0.0 kept) and a timing guard: 400,000 x `"2.2250738585072014E-308"` into
`List<Double>` under 4 s (0.514 s measured for warm-up and run together). Pins changed: `WrongTypeAwakeSpec` Float and
Double from `"9007199254740993"` now give the nearest value; the Double and Float codec specs move the nearest-value
samples from refused to accepted.

Decision 33 mutants (baseline run green first): Double allows underflow to 0 RED (3); Double allows overflow to
Infinity RED (9); grammar check dropped RED (13); Float from Double allows underflow RED (4); Float from Double allows
overflow RED (6); Float text allows underflow RED (1); zero text treated as underflow RED (1); BigDecimal guard dropped
RED (1, the timeout).

Counts after the rework (XML): `:ultra:slumber:jvmTest` 3,024/0; `:ultra:vault:jvmTest` 398/0; `:karango:core:test`
1,714/0; `:monko:core:test` 440/0; `:funktor:rest:jvmTest` 134/0; `:funktor:core:jvmTest` 789/0 (2 skipped).

**Gate round 3 ledger** (CLEAN: 0 CRITICAL, 0 MAJOR from all three charters; MINORs fixed as one batch, checked by the
coordinator from the diff, no new round):

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 3 | MINOR | `ExactNumbers.kt:45` | R3-1 (security): BigDecimal into Long/Int/Short/Byte has no size guard; `longValueExact` on millions of digits is slow (not a regression) | FIX | the `unscaledValue().bitLength() > MAX_UNSCALED_BITS` guard in `toLong`; claim measured: `longValueExact` on a 6,000,000-digit BigDecimal takes 1 to 2 s on JDK 17. Long and Int rows in the 3 s R1-7 test let the mutant survive (2.6 s), so a separate test with a 1 s timeout and three rows (Long, Int, Short); mutant "guard dropped" RED (1). `:ultra:slumber:jvmTest` 3,025/0 |
| 3 | MINOR | `ExactNumbers.kt:21-25`, ticket | R3-2: the 2,000-character cap is described as for "numeric text" generally; it applies to Double, Float and Number only (integer text is linear, uncapped) | FIX | KDoc and ticket wording; CHANGELOG line added |
| 3 | MINOR | ticket, F6 "Docs" | R3-3: still says no rounding | FIX | reworded for decision 33 |
| 3 | MINOR | `JsonUtil.unwrap` (F2) | R3-4: a JSON literal `1e-400` becomes 0.0 before any awaker, so decision 33's underflow refusal does not reach JSON literals | FIX (ticket) | not F6 code: a row in the F2 batch list |
| 3 | NIT | `C10NumbersSpec`, `DoubleCodecSpec.kt:19`, `FloatCodecSpec.kt:17` | test name; KDoc lines over 120 characters | FIX | renamed, rewrapped |

**Open question for the maintainer (round 3, no code):** a `Map<Double, *>` or `Map<Float, *>` with a NaN or Infinity
key is stored as `"NaN"` / `"Infinity"` text where keys are strings. Decision 3 refuses that text, so such a map no
longer reads back, while decision 3 also says stored non-finite values still read. Accept non-finite text for map
keys only, or refuse such keys at write time?

**Release constraint (R1-9):** F6 must not be released without decision 1 (strict mode, batch F3) in the same
release. Alone, F6 turns a refused value under a defaulted parameter into a silent default (a stored `1` in
`locked: Boolean = false` reads `false` instead of `true`).

**Proposed CHANGELOG entries** (rewritten after decision 33):

- Breaking: Slumber integer, Boolean and Char awakers convert losslessly only. Refused: fractions into integers
  (`1.9`), out-of-range values (2^63, big BigInteger/BigDecimal), NaN into integers, lenient or non-ASCII text into
  integers (`" 7 "`, `"1e3"`, `"0x1p4"`, `"12d"`). Boolean reads only `true`/`false` and the exact strings
  `"true"`/`"false"` (no numbers, case-sensitive). Char reads only a one-character String. `Number` from digit text is
  a `Long` (or `BigInteger`), no longer a `Double`.
- Breaking: Double and Float awakers take the nearest value of any number or plain decimal text, as kotlinx does, and
  refuse `"NaN"`/`"Infinity"` text, overflow (`"1e999"`, `1e39` into Float), a non-zero value that would become 0
  (`"1e-400"`, `1e-50` into Float) and lenient text (`" 1.5"`, `"0x1p4"`, `"1.5d"`). A stored NaN or Infinity still
  reads.
- Breaking: a refused value is an `AwakerException` for a non-null type without a default and null for a nullable
  one. Until strict mode (decision 1, batch F3) a parameter with a default silently takes its default: a stored `1` in
  `locked: Boolean = false` now reads `false`. Once strict mode lands, a funktor config Boolean set through an
  environment variable as `"TRUE"`, `"True"` or `"1"` fails at startup (before that it silently takes the default);
  the same for numeric environment values with whitespace (`" 8080"`).
- Breaking: text over 2,000 characters for a Double, Float or Number, and a BigDecimal of more than about 2,000 digits
  for any numeric target, are refused.
- Breaking: primitive slumberers no longer coerce; a value of another type is refused.
- Fixes: `Long` from text is exact above 2^53 (snowflake IDs and `Map<Long, *>` keys no longer collide); NaN no
  longer reads as 0; BigInteger/BigDecimal no longer wrap into Int or Long; a Double beyond Float no longer becomes
  Infinity; `"NaN"` and `"1e999"` text no longer make a non-finite Double. No stored or wire shape changes.

## Fix batch F7 (2026-12-09)

Datetime (`builtin/datetime`), gate standard, on `wt/slumber-fixes`. Commit `c12db0c2`. Not yet through the review gate.

**Fixed** (known-defect markers removed in `C12DatetimeSpec`, assertions kept as regression tests and widened to
every date type): P5A-1 (with P5B-1, P5B-6: a `ZoneId` holding an offset round-trips), H4 (with P5B-8 a: a field
declared `ZoneOffset` has an awaker), P5A-4 (with P5B-5, P5C-4: a `ts` outside the Long range, NaN, Infinity or a
fraction is refused, no wrap or saturation), P5A-2 (with P5B-4: values beyond the range are a `SlumbererException`,
never a raw `ArithmeticException` or a saturated `ts`), P5C-3 (the lowest Long `ts` is refused on read), P5A-3
(java.time `LocalTime` whole seconds only), P5A-7 (with P5B-9, P5C-5 b, H6: `java.util.Date`'s `human` is ISO-8601
in UTC), P5A-8 (each zoned value built once per write; a `"UTC"` fast path and one shared `MpTimezone` UTC instance on
read), P5A-9 (dead `format` removed, `java.util.Date` imported, `isAssignableFrom` instead of `isSuperclassOf`, the
`LocalTimeCodecSpec` test renamed). Also P5C-1 (decision 25) and the decision pins of C-12 (P5A-6, P5C-2, H7, P5C-5 a,
P5B-7, the fractional `ts` pin), rewritten as decision tests.

**Decisions applied:** 21, 22 (KDoc states the precision per type), 23, 25, 26, 27, 28.

**What the code does now.** One shared reader in `common.kt`:

- `tsOrNull`: the `ts` entry only as a Number holding a whole value (F6's `ExactNumbers.toLong`, unchanged) within
  +/-8.64e15 ms (the JavaScript `Date` range); a fraction, NaN, Infinity, a BigInteger or BigDecimal beyond the range
  give null, so the awaker refuses. A numeric String stays refused, as before. Used by all eleven map-reading awakers.
- `wholeOrNull`: the same whole-number rule for java.time `LocalTime` (seconds, then `0..86399`) and `MpLocalTime`
  (millis; exactly 86,400,000 is `EndOfDay`, every other whole number wraps into the day as before). `MpLocalTimeSlot`
  reads its `from` and `to` through `MpLocalTimeAwaker`, so a fractional `from` refuses the slot.
- `checkedTs`: every slumberer that writes `ts` checks it against the same range and throws a `SlumbererException`
  naming the path (the java.time `ArithmeticException` of `toEpochMilli` is caught and mapped there).
- Zones: one text check for every zone reader: a String of at most 64 characters (as `TimezoneEngine`), not
  `"SYSTEM"`. `ZoneId` reads what `ZoneId.of` reads (region and offset ids); `ZoneOffset` reads offset ids;
  `MpTimezone` and `MpZonedDateTime` read zones kotlinx knows.
- Local types (`MpLocalDate`, `MpLocalDateTime`, kotlinx and java.time `LocalDate`/`LocalDateTime`) never read the
  `timezone` entry; zoned types (`ZonedDateTime`, `MpZonedDateTime`) keep their zone.

**QUESTION** (pick of the reading closest to the words, built as described; all four answered by the maintainer on
2026-12-09: 1 by decision 37, 2 by decision 40 (b), 3 by decision 38, 4 by decision 39; kept as asked):

1. Decision 26, `MpLocalTime`: "a fractional, NaN or out-of-range number refused". I read "out-of-range" as beyond
   the Long range (Double.MAX_VALUE, 2^63 as a Double), because the H2 row "no range validation on MpLocalTime" was
   REFUTED in step D (wrapping is the type's own normalisation, also in its kotlinx serializer). So `-1000` still
   reads 23:59:59 and 2^32 still wraps. Should whole numbers outside `0..86_400_000` be refused instead?
2. Decision 23 makes Slumber's `MpLocalDate` and `MpLocalDateTime` ignore `timezone`, while ultra/datetime's kotlinx
   serializers (`MpLocalDateSerializer`, `MpLocalDateTimeSerializer`, read-only here) still compute in the stored
   zone. Both write `"UTC"`, so only foreign documents differ. Widened after gate round 1 (R1-3): those serializers and
   `MpZonedDateTimeSerializer`, `MpTimezoneSerializer` also diverge from decisions 27 and 28, because `MpTimezone.of`
   maps `"SYSTEM"` to the server's zone and accepts any id. Not reachable from funktor-rest today (request bodies go
   through Slumber). Align the serializers (datetime track)?
3. `MpLocalTimeSlot`'s `duration` still saturates and still truncates a fraction (its own documented rule, not a
   `ts` and not named in decision 26). Leave it, or apply decision 2 there too?
4. (Gate round 1, open, no code.) `MpTimezoneSlumberer` writes any `MpTimezone` id, so Slumber can store a document
   it cannot read back under decision 27 (for example an Intl zone newer than the server's tzdata, or `"SYSTEM"`).
   Validate on write too (`SlumbererException`)?

**BLOCKED:** none.

**Changed pins** (each with the decision number in a comment): `WrongTypeAwakeSpec` rows for every date type (the
`ts`-NaN probe, ULTRA-00211, is now refused; `LocalTime` and `MpLocalTime` refuse 4.2 and NaN, `MpLocalTime` refuses
Double.MAX_VALUE and 2^63; `ZoneOffset` refuses every probe instead of the raw `IllegalStateException`; `MpTimezone`
refuses unknown strings); `RoundTripMatrixSpec` rows "j.u.Date" (`human`) and "j.t.ZoneOffset" (a plain round trip,
no pins); `DateAwakersMalformedInputSpec` (local types no longer refuse a missing or unknown zone; "SYSTEM" and a
65-character id are unknown zones; the "valid zones" test reads through the zoned types, plus a local-types test);
`MpLocalDateCodecSpec`, `MpLocalDateTimeCodecSpec`, kotlinx `LocalDateTimeCodecSpec` (a Bucharest or US/Pacific
document reads in UTC); `MpLocalTimeEndOfDayCodecSpec` (86,400,000.5 is refused, wrapped to 00:00 before).

**Mutants** (each backed up with `cp`, restored and `cmp`-verified identical; full `:ultra:slumber:jvmTest`, counts
from the XML, 3,028 tests each run, the failing cases read from the console):

| Mutant | Result |
|---|---|
| M1 `ts` range check dropped on read | RED (2: P5C-1, P5C-3) |
| M2 whole check replaced by a truncating `toLong()` | RED (9) |
| M3 write range check dropped | RED (2: both P5A-2 tests) |
| M4 `"SYSTEM"` accepted | RED (3) |
| M5 zone length cap dropped | survived: equivalent in behaviour. No id over 64 characters is a valid zone, so the cap only saves the lookup cost (`ZoneId.of` and `TimeZone.of` are linear in the length); kept because decision 27 names it |
| M6 `"UTC"` fast path gives null | RED (1) |
| M7 `Date` `human` via `toString()` | RED (10) |
| M8 `ZoneIdAwaker` region whitelist again | RED (1: P5A-1) |
| M9 `ZoneOffset` awaker unregistered | RED (25) |
| M10 `MpTimezone` unvalidated | RED (6) |
| M11 `MpLocalDate` honours the zone | RED (3) |
| M12 kotlinx `LocalDateTime` honours the zone | RED (3) |
| M13 `LocalTime` truncates | RED (3) |
| M14 `MpLocalTime` truncates | RED (6) |
| M15 java.time overflow mapped into the range | RED (1) |

**Tests** (from the XML): `:ultra:slumber:jvmTest` 3,028, 0 failures (3,025 before the batch). Consumers, after the
change: `:ultra:vault:jvmTest` 398/0, `:karango:core:test` 1,714/0, `:monko:core:test` 440/0, `:funktor:rest:jvmTest`
134/0, `:funktor:core:jvmTest` 789/0 (2 skipped).

**Docs** (for the docs track; not edited here): `pages/ultra/slumber/datetime.astro:26` and `data/llms/slumber.md:649`
"deserialization uses only `ts` and `timezone`" is now false for the local types, which read only `ts` (decision 23).
Incomplete, not false: neither page names the `ts` range (+/-8.64e15 ms, refused both ways), that `ts`, `LocalTime`
seconds and `MpLocalTime` millis must be whole numbers, that `ZoneOffset` is supported (the java.time type lists at
`datetime.astro:61` and `slumber.md:687`), that `"SYSTEM"` and unknown zones are refused for `MpTimezone`, and the
per-type precision (decision 22: millis for `ts`, whole seconds for java.time `LocalTime`).

**Gate round 1 ledger** (three charters; CLEAN: 0 CRITICAL, 0 MAJOR; MINORs fixed as one batch, checked by the
coordinator from the diff, no new round):

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MINOR | `DateCodec.kt:39` | R1-1 (all three): `data.toInstant()` throws `UnsupportedOperationException` for `java.sql.Date` / `java.sql.Time` given as `java.util.Date` (worked before F7 via `data.time`) | FIX | `checkedTs(data.time, data)`, `human` from `Instant.ofEpochMilli`. Verified first: the claim holds when slumbered through the declared type (`slumber(typeOf<Date>(), sqlDate)`); in a data-class field slumber dispatches on the runtime class and finds no slumberer for `java.sql.Date` at all, before and after F7 (P5A-5, batch F5), so the test uses the declared type. Test "R1-1 (F7 gate)" in `C12DatetimeSpec`; mutant "back to `toInstant()`" RED (1) |
| 1 | MINOR | CHANGELOG draft | R1-2 (implementation, domain): "Slumber always wrote UTC" is false (pre-0.7 kotlinx `LocalDateTime` records hold `"Z"`); "SYSTEM refused by every zone reader instead of becoming the server's zone" was only true of the Mp readers | FIX | both sentences corrected; AQL and Mongo queries for out-of-range `ts` and the tzdata sentence added |
| 1 | MINOR | QUESTION 2 | R1-3 (security): the ultra/datetime kotlinx serializers also diverge from decisions 27 and 28 | FIX | QUESTION 2 widened |
| 1 | open | `MpTimezoneCodec.kt` | the slumberer writes any id, so Slumber can store what it cannot read back | QUESTION 4 | for the maintainer, no code |

Counts after the round-1 fixes (XML): `:ultra:slumber:jvmTest` 3,029/0.

**Decisions 37 to 40 (2026-12-09).** Reviewed in ULTRA-00383's gate (round 1 "with decisions 38/39", CLEAN in
round 4). 37: no code (wrapping stays). 38: `MpLocalTimeSlotAwaker` reads `duration` through `wholeOrNull`
(`ExactNumbers.toLong`); the saturating `toSaturatedLong` and its BigInteger/BigDecimal bounds are gone. A whole
duration above `MpLocalTimeSlot.MAX_DURATION_MILLIS` is still cut to it by the slot itself (the type's rule, not a
conversion), `Long.MIN_VALUE` (the raw shape's "absent" marker) and every negative duration still give an empty slot.
`MpLocalTimeSlotCodecSpec` pins changed: NaN, Infinity, fractions and numbers beyond Long now give null (Infinity was
the longest or an empty slot, `14400000.9` was truncated, `1e30` and 2^64 saturated). 39: `MpTimezoneSlumberer` throws
a `SlumbererException` when `mpTimezoneOrNull(id)` refuses the id. `MpZonedDateTime`'s slumberer is left unchecked: an
`MpZonedDateTime` cannot hold such a zone, because it computes its wall-clock time on construction
(`fromEpochMillis(0, MpTimezone.of("Mars/Olympus_Mons"))` throws; asserted in the decision 39 test), and the check
would add a zone lookup to every write. 40: recorded only (F5 row; ticket to follow).

Mutants (same protocol): duration read with a truncating `toLong()` RED (4); the `MpTimezone` write check dropped RED
(1). Counts (XML): `:ultra:slumber:jvmTest` 3,030/0; `:ultra:vault:jvmTest` 398/0; `:karango:core:test` 1,714/0;
`:monko:core:test` 440/0.

**Proposed CHANGELOG entries:**

- Breaking: every Slumber date codec reads and writes `ts` only within +/-8.64e15 ms (the JavaScript `Date` range).
  Stored documents with a `ts` beyond it (for example `Long.MAX_VALUE` written for `MpLocalDate.of(999999999, 12, 31)`
  or kotlinx far-future dates, which saturated) no longer load; slumbering such a value (also `Instant.MAX`,
  `LocalDate.MAX`) is a `SlumbererException` instead of a raw `ArithmeticException` or a silently saturated `ts`.
- Breaking: `ts` must be a whole number: a stored fractional `ts`, NaN or Infinity no longer loads (a NaN read as
  1970-01-01, a fraction was truncated, a huge BigInteger wrapped). java.time `LocalTime` (seconds) and `MpLocalTime`
  (millis, also the `from`/`to` of `MpLocalTimeSlot`) likewise refuse fractions and NaN; `MpLocalTime` still wraps a
  whole number into the day.
- Breaking: the local types (`MpLocalDate`, `MpLocalDateTime`, kotlinx and java.time `LocalDate`/`LocalDateTime`)
  ignore the stored `timezone` and read `ts` in UTC. Slumber writes `"UTC"` for them (kotlinx `LocalDateTime` records
  written before kotlinx-datetime 0.7 hold `"Z"`, also UTC), so only documents with another zone read differently (an `MpLocalDate` stored as `{ts: 2023-12-31T23:00Z, timezone:
  "Europe/Berlin"}` was 2024-01-01, is now 2023-12-31); a missing, non-string or unknown zone no longer makes them
  unreadable.
- Breaking: `MpTimezone` reads only zones kotlinx knows (ids over 64 characters refused); a stored unknown zone makes
  its document fail to load. Which ids read depends on the JDK's tzdata (kotlinx uses java.time on the JVM), so a
  zone newer than the server's JDK fails there. The zone `"SYSTEM"` is refused: `MpZonedDateTime` read it as the
  server's zone and `MpTimezone` accepted it (the java.time and kotlinx readers always refused it; the local types now
  ignore the zone).
- Before upgrading, find stored dates with a `ts` outside the range, per date field (`<field>` is its path):
  AQL `FOR d IN <collection> FILTER d.<field>.ts > 8640000000000000 OR d.<field>.ts < -8640000000000000 RETURN d._key`;
  Mongo `db.<collection>.find({ $or: [ { "<field>.ts": { $gt: 8640000000000000 } }, { "<field>.ts": { $lt:
  -8640000000000000 } } ] }, { _id: 1 })`.
- Breaking (stored shape of one field): `java.util.Date`'s `human` is ISO-8601 in UTC (`2022-04-05T00:00:00Z`) instead
  of `Date.toString()` in the JVM zone. No reader uses `human`.
- Breaking: `MpLocalTimeSlot`'s `duration` is lossless only: a stored fractional, NaN, Infinity or beyond-Long
  duration no longer loads (it was truncated or saturated to the longest or an empty slot). Slumber writes whole
  millis, so only documents written elsewhere are affected.
- Breaking: slumbering an `MpTimezone` whose id this JVM does not know (or one over 64 characters) is a
  `SlumbererException`; it was written and could not be read back.
- Fixes: a `ZoneId` holding an offset (`Z`, `+02:00`, `UTC+02:00`, `UT`) reads back (it was refused, or became null
  under `ZoneId?`); a field declared `ZoneOffset` can be awoken (it threw `IllegalStateException`). Mp date writes
  build each zoned value once.

41. Strict mode details (harvest D1 to D4; the maintainer, 2026-12-09: "there is no opt out. I want the codec to
    always behave the same way. There is also no need for backward compat. This should also have lower complexity,
    when we only have to implement and test one logical path"): the ENGINE enforces it (non-null input that any
    awaker, built-in or an app module's, turns into null is an AwakerException naming the path; modules need no
    change); unknown keys stay ignored; NO `strict` switch, one code path; an explicit `null` for a non-null
    parameter with a default takes the default; every nullable position (list elements, map values, `Any?`) is
    covered: an unreadable element is an error, not a silent null.
42. Error messages and depth (harvest D5 to D7): AwakerException gets a short first line ("Cannot read
    Order.items[3].price: expected Double, got ...") plus structured `path`, `expectedType`, `reason`; map keys in
    the path quoted and capped; the internal log stays out of the message (logged). funktor-rest builds its 400 from
    the structured parts (with ULTRA-00381). A constructor's `require(...)` message keeps reaching the 400 for
    IllegalArgumentException / IllegalStateException only. Depth = JSON container nesting, `maxDepth = 256`.
43. API breaks and release (harvest D8 to D11): hard breaks without a deprecation cycle for B2, B3, A5;
    `SlumberModule`'s `attributes` stays, deprecated, once the cache is gone; all Slumber batches ship in ONE release
    with an "Upgrading to Slumber" docs page, every stored-data and API change also a "Breaking:" CHANGELOG line.
    NO pre-upgrade scanner in vault.
44. Guiding principle for the rest of the plan (from 41): no backward-compatibility modes; one logical path.

45. Polymorphism (harvest D12 to D14): `defaultType` still applies, but must be a concrete subclass of the
    parent, checked when the codec is built; a property named like its parent's discriminator is an error when the
    codec is built; a separate codegen ticket after F4 and the features mirrors the wire rules.
    Codegen note (F5, coordinator 2026-12-10, for that ticket): `ultra/codegen` `model/reflect_helpers.kt`
    `isArrayLike` / `isMapLike` still type any `Iterable` as an array and any `Map` as a record. Since F5 a data class
    that is a Collection or Map is an object on the wire, only a `Collection` or an array is a list (a range or `Path`
    has no wire shape), scalar map keys are text and a key that writes as an object, a list or null is refused.
    `sdk/TsModelValidator.matches` still names `ObjectInstanceCodec`, unused for writing since F3 (objects go through
    `DataClassSlumberer`).
46. Collections (harvest D15 to D17): a data class that implements Iterable or Map is written and read as a data
    class; ranges, `Path` and other codec-less types are a clear error naming the type (ranges and `Path` join the
    value-codec feature list); `java.sql.Timestamp`/`Date` go through the `java.util.Date` codec; a null map key is
    refused on write.
47. Value codec wire shapes (harvest D18): date-likes (OffsetDateTime, kotlin.time Instant, kotlinx LocalTime) use
    Slumber's date shape; other values follow kotlinx: UUID string, Duration/Period ISO-8601 strings, BigDecimal and
    BigInteger strings, unsigned ints numbers.
48. Features and vault (harvest D19 to D24): property-level `@SerialName` honoured, the Kotlin name reads as an
    implicit alias, `@JsonNames` and `@AdditionalSerialName` add aliases; only kotlinx `@Transient`, KSP and codegen
    tickets in the same release; app Slumber modules registered once for REST, Karango and Monko (ULTRA-00151), the
    `restCodec {}` escape hatch dropped; public `Codec.checkSlumberAs(...)` (ULTRA-00180 section 3); vault checks a
    `Ref<T>`'s type when awoken with a Database present, else at resolution; a field declared `Storable<T>` is an
    error at resolution.
49. ULTRA-00383 round 1 R1-1, the coordinator's call, CONFIRMED: an interface or abstract non-sealed class without
    a codec is read raw and accepted only as an instance (`InstanceOfAwaker`; collections and maps excluded).
    Amended after ULTRA-00383 round 2 (the maintainer, 2026-12-09: "Narrow it, round 3"): only for a class that a
    raw scalar class is assignable to (`Comparable`, `CharSequence`, `Constable`, `ConstantDesc`); every other
    interface or abstract class keeps the loud "no known way to awake" error.
    Second amendment after ULTRA-00383 round 3 (the maintainer, 2026-12-09: "Null reads, present loud"): a stored
    null under a declared type without a codec reads as null in a nullable slot; a present value stays loud.

## Fix batch F1 (2026-12-09)

Concurrency and caching (`SlumberConfig.kt`, `Codec.kt`, `SlumberModule.kt`, `DataClassSlumberer.kt`; `Cache.kt` in
ultra/cache), gate STRICT (Fable, Dec 11), on `wt/slumber-fixes`. Not yet through the review gate;
stays on the branch until then (decision 31).

**Fixed** (known-defect markers removed in `C7ConcurrencySpec` and `C8SlumberCacheSpec`, assertions kept as
regression tests):

- P1A-1 (A1, P1C-7, P7A-1): the `Lookup` maps are `ConcurrentHashMap`s, read with `get` and written with
  `putIfAbsent` (never `computeIfAbsent`, which refuses a recursive update), so two threads racing on one type both
  get the instance the `Lookup` kept. Evidence, a stress test in the normal run ("8 threads resolving 1,600 types"):
  8 threads, 1,600 `Pair<A, B>` types, 5 rounds per run. With the `LinkedHashMap` back (mutant M1) it was RED in 5 of
  5 runs, every time on duplicate keys in the iteration (a corrupted map); the baseline probe of step D measured the
  same corruption in 5 of 5 rounds before the fix (keys iterated: between 8 and 1,596 of 1,600 types missing, once an
  `ArrayIndexOutOfBoundsException`). With `put` instead of `putIfAbsent` (M8) RED in 3 of 3 runs on "a caller got an
  instance the Lookup did not keep".
- A4: `class2typeCache` is a `ClassValue` (`class2type`): safe for concurrent use and it pins no ClassLoader. The
  step D probe measured no failure for A4 before the fix either (confirmed by reading), so the regression test is
  structural; the computation it moved is guarded by behaviour tests (M3).
- A2 (P1A-7, P1B-9): `appendModules` and `prependModules` keep the attributes.
- A5: `SlumberConfig` equality is `modules` and `attributes`; the `Lookup` takes no part (`equals`/`hashCode`
  overridden). The `Lookup` maps are `internal` (no longer public and mutable).
- A6: a type no module can slumber is stored in the `Lookup` as a private `NoSlumberer` marker, so the modules are
  asked once; it still throws `IllegalStateException` on every call (that half is P1A-8, decision 18, not this
  batch). The awaker half was fixed by ULTRA-00383 (decision 49); its test is kept.
- Decision 17, the Slumber half: Slumber no longer caches slumbered values. `DataClassSlumberer.Cached` is gone,
  `DataClassSlumberer(type)` always builds a fresh map, `getSlumberCache` is gone. This settles P2A-4, P7B-2, P2B-14,
  D3 (equality and context), D4, P7A-6 and P2C-6 (hashing: 0 `hashCode` calls for a chain of 200, was 135,650),
  P7C-7 (nothing retained) and A3 / P2A-5 / P1A-6 (no built-in module reads `attributes` at resolution any more, so
  `plusAttributes` keeping the `Lookup` is right; `SlumberModule`'s KDoc says the `attributes` parameter is
  deprecated, decision 43).
- D6: the deprecated `SlumberCache.remove` honours the exclusion guard like the other four members.
- P2A-4, FastCache sub-claim (ultra/cache): measured first (probe, deleted): with `maxEntries(2)`, a key mutated
  after insertion stayed in the cache through 20 more puts, unreachable (`get`, `has`, `remove` miss it), and kept its
  slot against the bound; `clear()` frees it. Fixed by contract, as for any hash map: `Cache`'s KDoc states that keys
  must keep `equals` and `hashCode` while cached and what happens otherwise. No runtime guard (see QUESTION 2).

**Decisions applied:** 17 (Slumber half), 43 (`SlumberModule` `attributes` deprecated in KDoc; A5 break), 49 kept.

**BLOCKED:**

1. Decision 17, deleting the API: `SlumberCache` and the three `withSlumberCache` overloads stay as `@Deprecated`
   inert shims (`withSlumberCache` returns the config unchanged; nothing reads a `SlumberCache`), because
   `funktor/rest/src/jvmMain/kotlin/index_jvm.kt:20,65-88` builds a `SlumberCache` and calls `withSlumberCache`.
   Change needed there (ULTRA-00381): delete `rawCache`, `slumberCache` and `.withSlumberCache(slumberCache)`, the
   `FastCache` and `withSlumberCache` imports, and the comment at `:57-62` (the `Lookup` is now thread-safe and
   attributes no longer steer resolution, so the hand-made fresh `Lookup` at `:63` is no longer needed either). Then
   Slumber deletes the shims and the D6 test. Until then funktor-rest's response cache is OFF (by design of decision
   17): every response is slumbered.
2. A5, `lookup` out of the primary constructor: kept as a constructor parameter, because funktor-rest calls
   `codecConfig.copy(lookup = SlumberConfig.Lookup())` (`index_jvm.kt:63`). Equality and the public maps are fixed;
   removing the parameter waits for the same ULTRA-00381 change.

**QUESTION:**

1. Decision 17 with decision 43 ("hard breaks without a deprecation cycle"): the inert deprecated shims are a
   transition only because the consumer is read-only here (BLOCKED 1), not a deprecation cycle. Reading closest to the
   words: the behaviour is removed now, the names go with ULTRA-00381 in the same release. Confirm.
2. FastCache mutable keys: contract only (KDoc). A runtime guard is possible (on `Eviction.ABSENT`, an identity scan
   of the map removes the entry by its stored node), but the behaviours' own tracking maps, keyed by the same key,
   have the same blind spot, so it reaches into every behaviour of a module that is otherwise settled. Leave it at
   the contract?

**Changed pins:** `C7ConcurrencySpec` "A5 pin" (configs never equal) is now "A5: ... equal, whatever their Lookup";
"A6 pin" keeps its assertions, a slumberer test added. `C8SlumberCacheSpec`: every former marker and pin restated
under decision 17 (A3 tests: the cache stays empty, it was "the cached config caches"; P7C-7 pin: nothing retained;
D6 pin: `remove` refuses an excluded key). `SlumberBenchmarkSpec` (tagged): the two "SlumberCache" rows and the
same-instance check removed. `AdjudicationProbeSpec` (tagged) "C-7 A4": reads results instead of the removed map.

**Mutants** (each backed up with `cp`, restored and `cmp`-verified identical; full `:ultra:slumber:jvmTest`, counts
from the XML, 3,048 tests each run, the failing cases read from the console):

| Mutant | Result |
|---|---|
| M1 `Lookup.awakers` back to `mutableMapOf()` (get/put) | RED (2: the structural test and the stress test at its duplicate-key line), 5 of 5 runs |
| M2 the "no slumberer" marker not stored | RED (1: A6 slumberer) |
| M3 `Nothing` special case in `createType` dropped | survived: equivalent. `Nothing::class.java` is `Void` and `Void::class == Nothing::class` (probe), so the special case was removed from the code |
| M3b `createType` projects onto `*` instead of the upper bound | RED (2: C10 `Array<String>`, C2 P1A-3 bounded parameter) |
| M4 equality includes the `Lookup` identity | RED (1: A5) |
| M5 `prependModules` drops the attributes | RED (1: A2) |
| M6 `DataClassSlumberer` memoises its map per instance | RED (3: P2A-4, D4, P7A-6) |
| M7 `SlumberCache.remove` without the guard | RED (1: D6) |
| M8 `put` instead of `putIfAbsent` for awakers | RED (1: stress test, "instance the Lookup kept" line), 3 of 3 runs |

**Tests** (from the XML, after the change): `:ultra:slumber:jvmTest` 3,048, 0 failures (3,046 before: the stress test
and the A6 slumberer test added, no test removed); `:ultra:cache:jvmTest` 295/0;
`:ultra:vault:jvmTest` 398/0; `:karango:core:test` 1,714/0; `:monko:core:test` 440/0; `:funktor:rest:jvmTest` 134/0
(two deprecation warnings at `index_jvm.kt:71,88`, BLOCKED 1); `:funktor:core:jvmTest` 789/0 (2 skipped).

**Docs** (for the docs track; not edited here): `pages/ultra/slumber/custom-modules.astro:92-122` and
`data/llms/slumber.md:999-1033` ("Passing context via attributes": "Modules receive `TypedAttributes` ... Use this to
pass runtime context") should say the module's `attributes` parameter is deprecated and context is read from the
`Awaker.Context` / `Slumberer.Context` only (the example already does). No page mentions `withSlumberCache` or the
response cache. Missing, not false: the cache pages do not state that keys must not change while cached, and no
Slumber page states that a `Codec` is safe to share between threads (it now is, resolution included).

**Not done here:** the step-5 benchmark re-run after F1 (the cache rows are gone; the cold-resolution and 8-thread
rows are the ones to compare).

**Proposed CHANGELOG entries:**

- Breaking: Slumber no longer caches slumbered values (ULTRA-00340 decision 17). `withSlumberCache` returns the config
  unchanged and `SlumberCache` is unused, both deprecated and removed with funktor-rest's call (ULTRA-00381);
  `getSlumberCache` is removed. funktor-rest's response cache is off. Fixes equal-but-different values getting another
  value's output (for example `HttpStatusCode` descriptions), shared caches serving another config's shape, a mutated
  result changing later results, quadratic hashing of deep graphs and the retention of every response object.
- Breaking: `SlumberConfig` equality ignores its `Lookup`; `Lookup.awakers` and `Lookup.slumberers` are internal.
- Breaking (deprecation, no compile change): `SlumberModule.getAwaker` / `getSlumberer` must not depend on their
  `attributes` parameter; read request-scoped values from the context.
- Fixes: `SlumberConfig`'s resolution caches and the per-class type cache are safe for concurrent use (a burst of
  first resolutions on several threads could corrupt the shared map); the type cache no longer pins ClassLoaders.
- Fixes: `appendModules` and `prependModules` keep the config's attributes.
- Fixes: a type no module can slumber is resolved once per `Lookup`, not on every call.
- Fixes (ultra/cache): `Cache` documents that keys must keep `equals` and `hashCode` while cached.

50. F1 QUESTIONs, coordinator decisions (2026-12-09): (1) the inert `@Deprecated` `SlumberCache`/`withSlumberCache`
    shims are a transition inside this branch only; they are deleted together with the funktor-rest change in
    ULTRA-00381 before the release, so decision 43 (hard breaks, no deprecation cycle) holds for the release.
    (2) FastCache keys: the KDoc contract (keys keep equals/hashCode while cached) is enough; no runtime guard.

## Fix batch F2 (2026-12-09)

Hostile input, error content and `JsonUtil` (row F2 of the Step D ledger), gate STRICT (Fable, Dec 11), on
`wt/slumber-fixes`. Not yet through the review gate; stays on the branch until then (decision 31).

**Design.** One pass (decision 44): the fast and tracking contexts and the retry are gone. Each step allocates one small
context; the path is a parent-linked chain (`contexts.kt`, internal) rendered only when an error is built. Depth is
counted on that chain, so every codec is held to `SlumberConfig.maxDepth` (default 256, decision 4) on awake and on
slumber; a depth error is not recoverable (an optional field does not swallow it). Messages follow decision 42:
`Cannot read <path>: <reason>` / `Cannot write <path>: <reason>`, plus `path`, `expectedType` and `reason` on
`AwakerException` and `path`, `reason` on `SlumbererException`; the logs stay on `.logs` (at most 100 lines) and out
of the message.

**Fixed** (known-defect markers removed, assertions kept; new tests in `HostileInputSpec`):

- P1C-1 (P2C-2, P3C-X1, P1A-10e): the message no longer carries the logs and the retry is gone. Probe "C-9 P1C-1",
  rejected body of 1,000 / 2,000 / 4,000 / 8,000 pairs: before 57 / 134 / 444 / 1,660 ms median, message 100,679 to
  810,679 characters; after 8 / 19 / 15 / 24 ms (accepted bodies 8 / 9 / 14 / 9 ms), message 38 characters.
- P1C-2 (P4C-1, P4C-4): a map key in the path is quoted and cut after 64 characters; a path over 300 characters keeps
  its head and tail. Probe "C-9 P1C-2", 10,000 elements under one key of 1 / 1,000 / 10,000 characters: before 2 / 12
  / 102 MB allocated, message up to 10,134 characters; after 1 / 1 / 1 MB, message at most 123 characters.
- P1C-5 (P7A-4, P7C-3): `"`, `\`, line breaks and tabs in a key are escaped, other control characters and
  U+2028/2029 become `?`; a key cannot forge a line of the message.
- P2C-4: a failure under `Redacted` is rejected again with input null, no cause, no logs and a reason naming only the
  inner type.
- P1C-6 (B5), P1A-10a, B4: one pass. A one-shot `Iterable` is read once, a rejected body constructs each object once
  (pin was 2 inits), a slumberer runs once (pin was 1 call; kept).
- P2A-7, P1A-12: a constructor failure is an `AwakerException` at the path with the failure as `cause`, not
  recoverable; `require`/`check` messages (IAE/ISE only) become the reason, any other exception gives "its
  constructor threw X" (decision 42).
- P1C-4: `SlumberException.fillInStackTrace` does nothing; `Codec` records the trace once when the exception
  leaves it. A swallowed optional fallback costs no stack walk.
- P1A-F1, P4C-3: a cycle or a deep `Map<String, Any?>` value on slumber ends in a `SlumbererException` at the depth
  limit. `AnyAwaker` walks its raw input for depth.
- P1C-3, P3C-2, P7C-2 (the Slumber part): a deep data class, sealed type or JSON value is an `AwakerException`
  (awake), `SlumbererException` (slumber) or `SerializationException`/`IllegalArgumentException` (`JsonUtil`), never
  a `StackOverflowError`. Probe after the fix, without the limit, the stack's margin: awake overflows from 1,364
  levels, slumber from 718, `unwrap` from 8,067, kotlinx's own `parseToJsonElement` from 2,128 (that part is
  funktor-rest's pre-parse check, ULTRA-00381).
- P6A-2 (P6C-3): `unwrap` reads numbers by the JSON grammar instead of trying parsers in turn. Probe, 300,000 numbers:
  before `unwrap` of `1.5` 2,347 ms, 1,566 MB allocated; after 13 to 21 ms, 25 MB.
- P6A-3 (P7C-4, I3 S1): a literal that is not `true`, `false`, `null` or a JSON number is a `SerializationException`
  (`TRUE`, `NaN`, `1d`, `0x1p3`, `007`, `abc`); the message never quotes the token.
- P6A-4: a number whose Double is infinite is refused.
- R3-4 (decision 33): a non-zero literal a Double reads as 0 (`1e-400`) is refused; `0e5`, `0.000e-400` read as 0.0.
- Decision 5 in `unwrap`: an integer beyond `Long` is a `BigInteger` up to 2,000 characters, refused beyond (JS:
  refused, no `BigInteger`).
- P6A-5, P6A-6: a non-null `JsonPrimitive` or `JsonElement` reads null as `JsonNull` and writes `JsonNull` as null.
  Decision 7: a nullable `JsonElement?` reads null as `null` (the `KotlinxJsonCodecSpec` and matrix pins changed).
- P6A-8, decision 8 (P6C-6): `toJsonElement` takes any `Iterable`, every array and `Char`; anything else, and a
  non-String map key, is an `IllegalArgumentException` naming the type, never its value.
- P6B-8: `Polymorphic` checks, for children given as `PolymorphicChildrenToSerializers`, that Slumber's identifier
  equals the kotlinx serializer's `serialName`, and names both when not.
- I3 S2 (dead casts in the kotlinx codecs removed), S4 (the shadowing type parameter of `with` renamed).
- Incidentally fixed (rows of other batches, markers removed): P2A-11 (F3, nested slumber path), B8 (F8,
  `SlumberException` takes a `cause`, decision 18 in part; B1 stays F8), P4A-8 and the overflow part of P4A-11 (F5), I2
  (F5, the `MapWithIntKey` raw entries of `WrongTypeAwakeSpec`).

**Decisions applied:** 4 (Slumber half), 5 (`unwrap`), 7, 8, 18 (cause only), 33 (R3-4), 42, 44.

**BLOCKED:**

1. P6A-10 (two trees per REST body and per response): the change is in funktor-rest `SlumberRestCodec`
   (`SlumberRestCodec.kt:61,162`), read-only here. Needed (ULTRA-00381): read the body with `unwrap` once and
   build the response with `toJsonElement` once, or stream; Slumber offers nothing new for it.
2. P7C-2, decision 4's funktor-rest half: kotlinx's `parseToJsonElement` overflows from 2,128 nested arrays before
   Slumber sees the body; the 10 MB body limit and the pre-parse depth check are ULTRA-00381.
3. Decision 42's 400: funktor-rest's `SlumberRestCodecSpec` pins the old messages and its `safeAwakerMessage` reads
   `[KEY]`/`[VAL]`, which no longer appear. Needed (ULTRA-00381): build the 400 from `path` and `reason`.
4. The deprecated `Codec.firstPassAwakerContext`, `createSecondPassAwakerContext`, `firstPassSlumbererContext`
   and `secondPassSlumbererContext` stay as shims to `createAwakerContext`/`createSlumbererContext`, because vault's
   tests call the first-pass ones (ULTRA-00382). Deleted with that change (decision 43, as decision 50 (1)).

**QUESTION:**

1. Decision 42's example path is `Order.items[3].price`; the path keeps the `root` prefix (`root.items[3].price`),
   because vault tests and funktor-rest read `root.`. Keep `root`, or the root type's name?
2. Decision 42 says the logs are "logged"; Slumber has no logger, so they stay on `AwakerException.logs` (capped at
   100 lines) for the caller to log. Enough?
3. An exception's `.input` is still the raw input of the failing level, which can be a parent map holding a
   `Redacted` secret (P2C-4 cleans only the inner failure). Documented as before ("do not log it"); leave it?
4. A `Number` field read from a JSON `1e3` is now a Double (the JSON grammar: an exponent makes a decimal), it was a
   Long. Confirm.
5. funktor-rest hid every path inside a map because the raw key was part of it. Under decision 42 the key is quoted,
   escaped and cut at 64 characters, and the 400 now names it (`root.attrs["Secret-Marker-4711.with.dots"]`): the
   client's own key, echoed back. Acceptable, or should ULTRA-00381 drop map keys from the 400?

**Changed pins:** `RoundTripMatrixSpec` JsonElement null-into-nullable is `Is(null)` (decision 7), a JsonPrimitive
null-into-non-null pin added; `KotlinxJsonCodecSpec` nullable awake expects null; C11 P4A-2 and P6A-1 expect the
`IllegalArgumentException` (decision 8); C13 P6C-6 asserts the exception; C15 P2B-7, `NonNullAwakerSpec`,
`NonNullSlumbererSpec`, `AwakerErrorReportingSpec`, the collection, map, data-class and array specs: the new message
format. `AdjudicationProbeSpec` (tagged): the overflow probes run with `maxDepth = Int.MAX_VALUE`, plus a line for the
default codec at depth 100,000.

**Surprising:** the escalation probe (refuted in run D3) now REPRODUCES without the limit: after a run of overflows
during the first resolution of a class, kotlin-reflect's `LockBasedStorageManager` fails with "Recursion detected in a
lazy value" for every later awake, also on a fresh `SlumberConfig`, so one hostile body could disable reflection for
the JVM. The depth limit keeps it out of reach; the `SlumberConfig.maxDepth` KDoc says to stay well below the stack.

**Mutants** (each backed up with `cp`, restored and `cmp`-verified identical; full `:ultra:slumber:jvmTest`, 3,069
tests, counts from the XML, failing cases read from the console). 33 RED, 2 did not compile and were replaced:

| Mutant | Result |
|---|---|
| M1 the retry pass back in `Codec` | RED (2: P1C-6, P1A-10a) |
| M2 the awake depth check off | RED (4) |
| M3 a depth error recoverable | RED (3) |
| M4 the slumber depth check off | RED (4: depth, P4A-11, P4C-3, P1A-F1) |
| M5 a line break in a key not escaped | RED (1: P1C-5) |
| M6 a key not cut | RED (1: P1C-2) |
| M7 the logs uncapped | RED (1: P1C-1) |
| M8 `Redacted` rethrows the inner failure | RED (1: P2C-4) |
| M9 `Redacted` keeps the logs | RED (1: P2C-4) |
| M10 (did not compile); M10b a constructor failure rethrown raw | RED (3) |
| M10c any constructor failure quotes its message | RED (1) |
| M11 a constructor failure recoverable | RED (2) |
| M12 `fillInStackTrace` walks the stack | RED (2) |
| M13 no trace recorded at the boundary | RED (1) |
| M14 `007` accepted | RED (1: P6A-3) |
| M15 the underflow accepted | RED (1: R3-4) |
| M16 an infinite number accepted | RED (1: P6A-4) |
| M17 the 2,000-character cap off | RED (1) |
| M18 a big integer read as Double | RED (2: decision 5, I1) |
| M19 `toJsonElement` without `Iterable` | RED (22) |
| M20 `toJsonElement` writes `toString()` | RED (1: P6C-6) |
| M21 the `unwrap` depth check off | RED (2) |
| M22 a non-null `JsonPrimitive` reads null as null | RED (4) |
| M23 `JsonNull` refused on write | RED (1: P6A-6) |
| M24 a nullable `JsonElement` reads null as `JsonNull` | RED (4) |
| M25 (did not compile); M25b the serialName check off | RED (1: P6B-8) |
| M26 nested slumber without its step | RED (2: depth, P2A-11) |
| M27 `AnyAwaker` not walked | RED (2) |
| M28 the missing-field reason dropped | RED (4) |
| M29 a key's step marked as a value | RED (1) |
| M30 the expected type dropped | RED (21) |
| M31 `unwrap` reads `TRUE` | RED (1: P6A-3) |

**Tests** (from the XML, after the change): `:ultra:slumber:jvmTest` 3,069, 0 failures (3,048 before: 21 tests in
`HostileInputSpec` added, none removed); JS compiles (main and test; the browser run discovers no tests on this
machine). Consumers, one after another via `wt-gradle.sh`: `:ultra:vault:jvmTest` 398/0;
`:karango:core:test` 1,714/0; `:monko:core:test` 440/0; `:funktor:core:jvmTest` 789/0 (2 skipped);
`:funktor:rest:jvmTest` 134, 4 failures, all in `SlumberRestCodecSpec` and all the expected message change
(BLOCKED 3): the `require` message now comes as "Cannot read root.id: VcId must not be blank"; a missing field as
"Cannot read root: missing field 'email'" (was "Value at path 'root' must not be null"); a bad zone as "Cannot read
root.at: expected MpZonedDateTime, got Map" (the zone value is not in it); a failure in a map as "Cannot read
root.attrs["<key>"]: expected String, got null" where the spec wants no path (QUESTION 5).

**Docs** (for the docs track; not edited here), statements now false:

- `pages/ultra/slumber/index.astro:68-69` and `data/llms/slumber.md:42`: "Two-Pass Error Handling, fast pass first".
- `pages/ultra/slumber/error-handling.astro:7,12-21` and `data/llms/slumber.md:777-786`: the two-pass strategy, and
  "graceful degradation" in the description.
- `error-handling.astro:34,55,66,77` and `slumber.md:799,822,835,848`, `collections.astro:87` and `slumber.md:610`:
  "Value at path 'root...' must not be null" is now "Cannot read root.name: expected String, got null" (indices as
  `[1]`, a missing field as "missing field 'age'").
- `error-handling.astro:80-98` and `slumber.md:855-873`: the exception classes (`cause`, `path`, `expectedType`,
  `reason`, `recoverable`).
- `error-handling.astro:101` and `slumber.md:875`: "The message names the path, the root type and the input's type":
  now the path and the reason; the root type is on `rootType`.
- `error-handling.astro:107-115` and `slumber.md:880-888`: "Deserialization failed at: extracted from message"; the
  path is `e.path`.
- Missing, not false: `SlumberConfig.maxDepth`, the JSON grammar of `JsonUtil.unwrap`, decision 7.

**Proposed CHANGELOG entries:**

- Breaking: Slumber reads in one pass; a failure is reported as `Cannot read <path>: <reason>` (`Cannot write ...`
  on slumber) with `path`, `expectedType` and `reason` on the exception; the logs are no longer in the message. Code
  that parses the old "Value at path '...' must not be null" text must use the properties.
- Breaking: `SlumberConfig.maxDepth` (default 256): deeper input or object graphs, and cycles, are refused with an
  `AwakerException` / `SlumbererException` instead of a `StackOverflowError`.
- Breaking: a constructor that throws gives an `AwakerException` with the failure as `cause` (not recoverable: an
  optional field's default no longer hides it); `SlumberException` takes a `cause`.
- Breaking: `JsonUtil.unwrap` follows the JSON grammar: non-JSON literals, non-finite numbers and underflowing
  numbers are a `SerializationException`; integers beyond `Long` are a `BigInteger` (JVM).
- Breaking: `toJsonElement` throws for a type it cannot convert instead of writing `toString()`; a nullable
  `JsonElement?` reads null as `null`.
- Breaking: the `Awaker.Context` / `Slumberer.Context` API (`stepInto*`, `reject`); `Codec.firstPassAwakerContext`
  and the other pass contexts are deprecated.
- Fixes: error messages are bounded (no quadratic time on a wide rejected body), map keys are escaped and cut,
  `Redacted` failures carry no secret, a one-shot `Iterable` is read once, constructors run once per value.
- Fixes: `JsonUtil.unwrap` is about 100 times faster on decimal numbers; `toJsonElement` handles sets, arrays and
  `Char`; a `JsonPrimitive` field holding `JsonNull` round-trips.
- Fixes: a kotlinx-bridged polymorphic child whose `serialName` differs from Slumber's identifier is refused when the
  codec is built.

## Fix batch F4 (2026-12-09)

Polymorphism (row F4 of the Step D ledger, with ULTRA-00154), gate STRICT (Fable, Dec 11), on `wt/slumber-fixes`.
Not yet through the review gate; stays on the branch until then (decision 31). Files: `builtin/polymorphism/*`
(new `ScalarChildSlumberer.kt`), `polymorphic.kt`, `BuiltInModule.kt`, `DataClassSlumberer.kt` (shared
`slumberFields`), common `Polymorphic.kt`, `AdditionalSerialName.kt`.

**Design.** One resolution path for both directions. `PolymorphicParentUtil.resolveDiscriminator(cls)` collects the
discriminators of every polymorphic parent at or above a class (a sealed class without a Parent companion inherits
from the companions above it, else `_type`) and throws when they differ (decision 13). `resolveDefaultType(cls)`
takes the nearest declared `defaultType` that is a subclass of `cls` and checks every declared one (decision 45).
The parent awaker is built from the DECLARED `KType` and stores each child's type with the parent's arguments bound
into it; the parent slumberer only re-dispatches on the runtime class. Every misconfiguration is an
`IllegalStateException` naming the classes when the codec for the type is built (not cached, so it repeats on each
use); bad input is an `AwakerException`, a value that cannot be written a `SlumbererException`.

**Fixed** (markers removed in `C2GenericPolymorphismSpec` and `C5PolymorphismSpec`, assertions kept or, where a
decision chose a refusal, rewritten to the refusal):

- P1A-3 (P3A-1, P1B-2, P3B-1, E6), P3C-1, the bounded parameter: children are awoken with the parent's type
  arguments bound, also when the parameter is nested (`Many<E> : P<List<E>>`); a star leaves it to its bound; the KClass
  overload binds to the bounds. Decision 10: a child type parameter that does not occur in its supertype for the parent
  is an error when the parent's awaker is built (the child read as itself keeps ULTRA-00383's bound). B7 was already
  fixed by ULTRA-00383 (tests kept).
- E1 (P3A-4, P3B-3a), ULTRA-00154: the awaker of an intermediate reads the root's discriminator and inherits the
  root's default when it is below the intermediate (P3B-14's second half); its child map stays the intermediate's own.
- Decision 13 (P3B-3 b, c): two polymorphic parents with different discriminators: error at resolution naming both
  parents and both fields.
- E3 (P3A-3, P3B-4a) and P3A-3 open intermediate: the parent slumberer never writes a null identifier. A child that a
  polymorphic parent above it cannot reach through `getChildren` (an unregistered child of a non-sealed parent, a leaf
  past an abstract non-sealed intermediate) is refused when its slumberer is built: it was written and could not be
  read back through the parent. Read as its own type it still awakes. See QUESTION 1.
- E2 (P3A-2, P3B-9a): an instance of an instantiable `Polymorphic.Parent` is a `SlumbererException` ("only its children
  can be written"), no overflow. The KDoc example is now an `abstract class`. See QUESTION 2.
- P3C-5 (P3A-7a, P3B-9b), P3B-14 (P3A-7b), decision 45: a `defaultType` that is not a concrete subclass of its parent,
  or is a polymorphic parent itself (that covers the parent), is an error at resolution.
- P3A-8a (P3B-9c), E11 (P18): `childTypes` listing the parent or a non-subclass is an error at resolution (was a stack
  overflow, resp. silently dropped). E11 P17 (the self-import) removed. E11 P10: the PROPERTY target of
  `@AdditionalSerialName` stays, documented as not read yet (decision 48 feature).
- E4 (P3A-6, P3B-6): two children sharing an identifier, primary or alias, are an error at resolution naming both.
- E5 (P3A-8b): `getChildren` returns each child once (also for vault's and codegen's callers).
- E7 (P3A-11, P3B-7), decision 45: a written field or a constructor parameter named like the discriminator is an error
  at resolution, on both sides.
- P3B-5 (P1B-5, P2B-12, P3A-9a, P3C-4): a concrete non-data polymorphic child with a primary constructor is awoken
  by `DataClassAwaker`, the shape its slumberer writes (was a raw `IllegalStateException`, a 500).
- P3A-9b: a polymorphic child without a primary constructor (and not an object) has no slumberer, as outside a
  hierarchy (was written as `{_type}` alone).
- P3B-11: a child slumberer re-dispatches a value whose runtime class is not its own (a declared abstract or open child).
- P3B-15: the discriminator is the first key of the written map. One map copy per child instead of two (part of
  P3A-13).
- E9 (P3A-12), decision 1 (a), decision 2 (P3B-13): `PolymorphicAwaker` rejects itself, for a nullable type too:
  not a map ("expected X, got Y"), discriminator missing or unknown ("the discriminator 'kind' holds an unknown
  identifier (known identifiers: ...)", at most 10, never the input's value), discriminator not a String.
- P3A-13: the identifier is read directly (no `StringAwaker` lookup) and the child `KType` is stored (no
  `class2type` lookup per value). Not measured (step B's "sealed hierarchy list" row can).
- Decision 12 (P1B-4, P1A-2b, P2B-5, P3A-5, C1): an enum (an entry with a body included) or a value class with a
  polymorphic parent is refused on write with a `SlumbererException` naming the class; a bare scalar under the parent
  is an `AwakerException`. The open check: kotlinx JSON 1.11.0 refuses them too (its bytecode carries "Enums cannot
  be serialized polymorphically with 'type' parameter" and "Primitives cannot be ..."; read, not run).
- E10 (P3A-10a, P3B-12, P3C-3), decision 16: `indexedSubClasses()` is `@Deprecated` (pointing to sealed or explicit
  `childTypes`), throws for a receiver that is not a companion, lets index errors propagate (no stderr trace, no
  empty set). P3A-10b: the index is read through the parent's class loader. P3A-10c: KDoc says `by lazy`. An empty
  index is NOT an error: the fixtures (and likely apps) use `indexedSubClasses()` on sealed parents without
  `@IndexSubclasses`.
- P3B-18: the `PolymorphicAwakerSpec` test sends A's real identifier.
- Decisions 14 and 15: KDoc (`isPolymorphicChild`, `getIdentifier`); no behaviour change.

**Not fixed here:** P3B-2c and P3B-16 stay with F5 and F3 (markers kept). The C5 pin P3C-3 (an empty child set seen
at first resolution is cached) stays: an empty set is not a failure.

**Stored and written data** (documents written by master):

- Still read: a discriminator in any key position (pinned, `PolymorphicResolutionSpec`); an intermediate-typed field
  written with the root's discriminator (now reads; failed before); a non-data child (now reads); generic children (now
  typed; the raw map came back before); an unregistered child read as its own type (pinned in the matrix).
- No longer read: a document with a stale or missing identifier under a NULLABLE polymorphic field (was null, now an
  `AwakerException`, decision 1 (a); an optional field still takes its default until F3); a non-String discriminator
  (decision 2); every document of a hierarchy that is now refused at resolution (duplicate identifiers, disagreeing
  discriminators, a property named like the discriminator, an invalid `defaultType`, a generic child that cannot be
  bound). No such hierarchy exists in this repository outside test fixtures (ULTRA-00154: no Parent companion in
  production code).
- Written differently: the discriminator comes first (key order only; a MongoDB query that matches a whole embedded
  document by equality is order-sensitive, ArangoDB and kotlinx are not); refused writes as listed above.

**QUESTIONs** (my reading, taken as implemented; the maintainer may overrule):

1. E3 / P3A-3: the step D spec stated "written with its identifier" for an unreachable leaf. I refuse the write
   instead, because a field write (runtime dispatch) would otherwise store data the parent cannot read, and the leaf
   cannot be found past an abstract non-sealed class. Consequence: an app that writes such a leaf and reads it only as
   its own class can no longer write it. Alternative: delegate (write it), and refuse only through a parent-typed write.
2. E2: an instantiable parent as its own variant (feature P3A-F1) is not supported; its instances are refused on
   write. Decision 45 "concrete subclass of the parent" read as a proper subclass, so `defaultType = Parent::class` is
   an error.
3. P3B-15 changes the key order of every stored polymorphic object (see above). Kept, as the ledger lists it with no
   decision; say if the MongoDB exact-match concern weighs more.

**BLOCKED:** none. Codegen mirrors the old rules (decision 45: its own ticket after F4): `TypeWalker` uses
`getDiscriminator(getParent(cls) ?: cls)`, not `resolveDiscriminator`, and does not know the new refusals.

**Mutants** (`cp` backup, mutate, `:ultra:slumber:jvmTest`, restore, `cmp` identical; counts from the XML, 3,083
tests each): 22 mutants, all RED. M1 binding off (11 failures), M2 awaker discriminator from `cls` only (4), M3 no
conflict check (2), M4 no own-instance check (1, overflow), M5 no reachability check (3), M6 discriminator last (2),
M7 no runtime-class re-dispatch (1), M8 / M8b no property check on write / read (1 / 1), M9 discriminator `toString`
(1), M10 no "not a polymorphic parent" check on the default (1, overflow), M11 no duplicate check (2), M12 duplicate
children (1), M13 / M13b value class / enum written bare (2 / 2), M14 `indexedSubClasses` empty on a non-companion
(1), M15 no awaker for non-data children (1), M16 slumberer without a constructor (1), M17 non-subclass in
`childTypes` accepted (1), M18 no default inheritance (1), M19 non-map input null (13), M20 no discriminator
inheritance (13). In the first run M7 and M10 survived: M7 had no test with a concrete open child (added); M10 was
equivalent (`default != parent` is implied by "not a polymorphic parent"; the redundant clause removed, the mutant
moved to the remaining clause).

**Tests:** `:ultra:slumber:jvmTest` (XML) 103 files, 3,083 tests, 0 failures, 0 errors (before F4: 102 files,
3,069). New: `PolymorphicResolutionSpec` (8). Pins changed, with the decision named: `WrongTypeAwakeSpec`
SealedParent row (decision 1), matrix [E6] (generic parent, plus the decision 10 pin), [C1] (decision 12), [E3],
`C15LenientAwakeSpec` P3B-8 (decision 1 (a)), `AwakerErrorReportingSpec` (the message), `PolymorphicAwakerSpec` (two
"must return null" tests now expect the error, decision 1 (a)). Consumer suites: one after another via
`wt-gradle.sh`, from the XML: `:ultra:vault:jvmTest` 398/0; `:karango:core:test` 1,714/0; `:monko:core:test` 440/0;
`:funktor:core:jvmTest` 789/0 (2 skipped); `:funktor:rest:jvmTest` 134, 4 failures, the same four `SlumberRestCodecSpec`
message pins F2 recorded (BLOCKED there on ULTRA-00381), none polymorphic; `:ultra:codegen:test` (extra, it mirrors
these rules) 331, 1 failure: `KotlinxJsonClaimParitySpec` "a NON-NULLABLE JsonElement holding JsonNull refuses to
slumber", the F2 change P6A-6 (it now writes null), not F4; codegen is read-only for this track, so it goes with the
codegen ticket of decision 45.

**Docs** (for the docs track; not edited here), statements now false or incomplete:

- `pages/ultra/slumber/index.astro:64-65`, `getting-started.astro:86`, `error-handling.astro:36`,
  `data/llms/slumber.md:40,174,801`: "a nullable field receives bad data, returns null": not for a polymorphic field
  (decision 1 (a); the rest follows with F3).
- `polymorphism.astro:145-147` and `slumber.md:497-499` "Nested sealed hierarchies, Slumber traverses them
  correctly": true for sealed intermediates; an abstract non-sealed intermediate hides its leaves, which are now
  refused on write.
- `polymorphism.astro:86` and `slumber.md:432` (default type): missing that it must be a concrete subclass and that
  intermediates inherit it.
- Missing, not false: decisions 10, 12, 13, 45 (errors at resolution), the deprecation of `indexedSubClasses()`, the
  discriminator as first key, a non-data child class is supported.

**Proposed CHANGELOG entries:**

- Breaking: a polymorphic field (nullable too) with a missing or unknown identifier, a non-String discriminator or a
  value that is not an object is an `AwakerException` naming the discriminator; it was null.
- Breaking: misconfigured hierarchies fail when their codec is built: duplicate identifiers or aliases, parents with
  different discriminators, a property named like the discriminator, a `defaultType` that is not a concrete subclass,
  `childTypes` listing the parent or a non-subclass, a generic child whose type parameter the parent cannot bind.
- Breaking: an enum or value class under a sealed parent, a child its parent cannot reach (unregistered, or behind an
  abstract non-sealed class), and an instance of a `Polymorphic.Parent` class itself are refused on write.
- Breaking: `indexedSubClasses()` is deprecated and no longer swallows failures; `PolymorphicAwaker`,
  `PolymorphicParentSlumberer` and `PolymorphicChildSlumberer` have new constructors.
- Breaking (written shape): the discriminator is written as the first key. MongoDB compares embedded documents
  field by field in order, so an equality filter or a unique index on an embedded polymorphic value no longer
  matches documents written before this release; re-save them, or query by fields (decision 53).
- Fixes: generic sealed children are awoken with the parent's type arguments; a field typed as an intermediate sealed
  class reads the root's custom discriminator and default; a non-data child class can be read back; a declared
  open or abstract child writes the runtime class; no stack overflow for self-referencing parents or defaults.

## Fix batch F3 (2026-12-10)

Data-class and value-class integrity (row F3 of the Step D ledger) plus decision 1 (strict everywhere), gate STANDARD,
on `wt/slumber-fixes`. Not yet through the review gate. Files: `Codec.kt`, `NonNullAwaker.kt`, `NonNullSlumberer.kt`,
`exceptions.kt`, `Awaker.kt` (KDoc), `builtin/BuiltInModule.kt`, `builtin/objects/DataClassAwaker.kt` (rewritten),
`DataClassSlumberer.kt`, `ValueClassAwaker.kt`, `ValueClassSlumberer.kt`, `EnumCodec.kt`, `ObjectInstanceCodec.kt`,
`builtin/model/RedactedCodec.kt` (comment).

**Design.** Decision 1 as decision 41 states it: the ENGINE enforces it. `Codec.awake` (root and nested) refuses a
present value that any awaker, built-in or a module's, turns into null: `Cannot read <path>: expected <T>, got <kind>`
(the note of the awaker, e.g. "missing field 'zip'", wins as the reason). `DataClassAwaker` has no catch any more:
per parameter, by the REIFIED type's nullability, an absent key gives the default, else null when nullable, else
"missing"; an explicit null gives null when nullable, else the default, else is read under the non-null type (a
non-null `JsonElement` gets `JsonNull`, anything else the NonNull error); any other value is read and a failure
propagates. One logical path, no switch (decision 44). `AwakerException.recoverable` stays as a marker; nothing reads
it any more.

**Fixed** (markers removed, assertions kept unless a decision chose otherwise):

- Decision 1 (C-15: P1B-1, P2B-2, P5C-6; sub-cases (a) for an optional field, the nullable half was F4, and (b) P2B-7),
  decisions 9 and 41: as above. Every nullable position is covered: list elements, map keys and values, `Any?`, the
  top-level nullable type. The C-15 spec now states the decided behaviour; `WrongTypeAwakeSpec` refuses in all three
  columns (`Wt.RejectsNested` merged into `Wt.Rejects`).
- P1A-4 (C-3; P2A-1, P2B-4, P7A-2, and the Slumber half of P7A-3 a, P7B-6, R1-5 of ULTRA-00383): a generic `T` reads
  null when its reified type is nullable (`C3Box<String?>`, `C3Box<*>`, the KClass overload, `Pair<String, Int?>`), also
  under an optional field or with a default.
- D1 / P2A-2 (P2B-3, P7B-4), decision 9: an absent key on a nullable parameter with a default takes the default (56
  matrix "nullable default" cells); an unreadable value is an error.
- D11, D10, P2A-12 (awake side), P1A-11 (b, d, e): `nullables` gone; no `withNullability` per call; a
  `DataClassAwaker` resolves its child awakers once per `SlumberConfig.Lookup` (lazily, so recursive types work), and
  re-resolves when run with another lookup; a null nested value is slumbered without a lookup.
- D2 (P2A-10, P2B-8, R1-5): a null under a nullable use site of a value class over a nullable inner (`val x: N?`) is
  null, not `N(null)`; a non-null use site still reads `N(null)`, which is how it slumbers.
- D9 (part of P2A-13): `DataClassAwaker(type)` without a primary constructor is an `IllegalArgumentException` when
  built (was a null with the wrong "missing" log).
- D13: `EnumCodec(type)` for a non-enum is an `IllegalArgumentException` naming the type (was an NPE); the inert
  `@Suppress` is gone.
- D14: `NonNullAwaker` and `NonNullSlumberer` are final and expose `inner` and `type` (codegen's workaround in
  `TsModelValidator` can use them; not changed here).
- C4 (P1A-11 e): `primaryConstructor` is computed lazily in `BuiltInModule`, only for the branches that read it.
- P3B-16 (P2A-14 first half, P2B-10): a plain `object` is written by `DataClassSlumberer`, so its `@Slumber.Field`
  properties are kept, as for an object under a sealed parent; it still awakes as the singleton.
- P2A-13: dead code and wrong KDoc removed (`DataClassSlumberer`'s `primaryCtor` and accessibility `init`, `javaMethod`
  on constructors in both classes, `nullables`, the `"n/a"` key, the null-constructor arm, `ValueClassAwaker`'s dead
  `primaryCtor ?: return null` and backstop, `EnumCodec`'s `@Suppress`, "Raw cls of the rootType",
  `ValueClassSlumberer`'s "INNER type's codec"). `SlumberCache.remove` (D6) was F1.
- P2A-15: `DataClassAwakerSpec` asserts the explicit-null default (was a call without an assertion) and expects
  `AwakerException` with message or path instead of `Throwable`.
- P2A-11 (D5, B10) was fixed in F2; P7A-3 b by ULTRA-00383.
- Codegen (F2 leftover): `KotlinxJsonClaimParitySpec` "a NON-NULLABLE JsonElement holding JsonNull" now pins
  decision 7 (it slumbers to null, as kotlinx writes it); the codegen side needed no change, the `unknown` claim
  matches exactly now. Only the pin changed.

**Not fixed, with the reason:**

- P2A-12 / P1A-11, slumber side (QUESTION 2): the per-value runtime-class lookup in `DataClassSlumberer`, `KProperty1.get`
  per field, and `ValueClassAwaker`'s `callBy(mapOf(...))` stay. A slumber short-cut for String/Number/Boolean would
  bypass a prepended module that handles them; worth it only if step B's benchmark rerun shows it.
- ULTRA-00383 MINOR-3 (`T & Any` use sites reify nullable) and MINOR-4 (`in` projections reify to the projected type),
  deferred to F3 there: BLOCKED, both are `ReifiedKType` (ultra/reflection, read-only for this track). Needed: in
  `ReifiedKType.reifyType`, a definitely-non-null use site (`T & Any`) keeps non-null after substitution, and an `in`
  projection reifies to the parameter's bound.
- Decision 11 (a null for a NON-NULL type passing an unwrapped module, P7B-9 / P7C-6): not in F3's row and BLOCKED on
  vault (ULTRA-00382: `StoredAwaker` is deliberately unwrapped, a missing row reads null). Pinned under
  `knownDefect("decision 11")` in C14. F3 implements the other half (a present value never awakes to null).
- D7 / P2B-13 (an object singleton from any input, decision 2 (d)) is in no batch row; unchanged, flagged for the
  coordinator.

**Stored and wire data** (documents written by master), pinned on both backends by `E2E-Crud-StrictRead-Spec`
(Karango) and `MonkoStrictReadSpec` (Monko):

- No longer read (`AwakerException` naming the path, was null or the default): any present but unreadable value under
  a nullable field or a parameter with a default, at any depth, including a nested object with a missing required
  field under a nullable or optional field (it took the whole section's default or null); an unreadable list element,
  map key or map value under a nullable element type (was a null element, or keys collapsing onto null); an unknown
  polymorphic identifier under an OPTIONAL field (the nullable case was F4); any value a module's awaker returns null
  for (vault: a `Stored` map without a String `_id`, a `Ref?` read without a `Database` in the attributes).
- Read differently: an absent key on a nullable parameter with a default gives the default (was null, D1); a stored
  null under `val x: N?` (value class over a nullable inner) gives null (was `N(null)`, D2); a stored null under a
  generic `T` reified as nullable reads (was an error or the default, P1A-4).
- Written differently: a plain `object` with `@Slumber.Field` properties writes them (was `{}`); such a document still
  reads.

**QUESTIONs** (my reading, implemented; the maintainer may overrule):

1. Decision 41 vs the ULTRA-00383 M5 pin: `X(val t: C3Theme = C3ThemeImpl)` with `{t: null}`. M5 said "refused";
   decision 41 says an explicit null for a non-null parameter with a default takes the default. I followed decision 41
   (the pin now expects the default); the optional-ancestor half of M5 (`{x: {t: null}}`) is refused. Same rule for a
   non-null `JsonElement` with a default: an explicit null gives the default, not `JsonNull`.
2. P2A-12 slumber side, as above: leave until the benchmark says otherwise?
3. `AwakerException.recoverable` is now read by nothing; remove it in F8 (API) or keep it as a marker?

**Mutants** (`cp` backup, mutate, full `:ultra:slumber:jvmTest`, restore, `cmp` identical; counts from the XML):
10 + 1, all RED. M1 engine check off (853 failures), M2 nullability from the declared parameter type, not the reified
one (1, P7A-2; the absent-key case had no test: added, then 2), M3 absent key nullable before optional (58: the matrix
column, C4, StrictAwake), M4 explicit null on a non-null parameter with a default read instead of the default (3),
M5 the per-field null check off (14), M6 the awaker memo ignores the lookup (1), M7 D2 use-site nullability ignored
(1), M8 objects written by `ObjectInstanceCodec` (1, P3B-16), M9 `EnumCodec` without its guard (1, D13), M10
`DataClassAwaker` without its constructor guard (1, D9). DB: M5 against `:monko:core:test` RED (1,
`MonkoStrictReadSpec`). Equivalent, not run: the slumber null short-cut (behaviour identical by construction).

**Tests** (XML): `:ultra:slumber:jvmTest` 104 files, 3,096 tests, 0 failures (before F3: 103 files, 3,083). New:
`StrictAwakeSpec` (11), C3 absent-key test, C4 D1 test. Changed pins, decision named in each: `WrongTypeAwakeSpec`
(decision 1, all rows; Unit now refuses a present value), `MatrixFixtures` nullable default (decision 9), matrix D2,
C3 (markers removed; M5 per QUESTION 1), C4, C5 P3B-16, C9 P1C-1 (the wide body now fails at its first item) and B2
(awake half of the contract holds), C10 (Boolean? and Int? keys), C12 (MpTimezone?), C14 (decision 41, plus the
decision 11 marker), C15 (rewritten to the decision), `AwakerSpecHelper` (nullable samples: null gives null, a value
throws), the date, zone, enum, null, slot and end-of-day codec specs ("returns null" became "is refused"),
`DateAwakersMalformedInputSpec` (the nullable box refuses), `RedactedCodecSpec` C-1, `DataClassAwakerSpec`.
Consumers, one after another via `wt-gradle.sh`: `:ultra:vault:jvmTest` 398, 3 failures, all `StoredAwakerSpec`
"awake returns null when `_id` is missing / not a String / more than one slash": intended by decision 1 (a malformed
`Stored` document is now an `AwakerException`, not null); vault-owned, the pins and `StoredAwaker`'s KDoc change with
ULTRA-00382. `:karango:core:test` 1,717/0 (3 new); `:monko:core:test` 443/0 (3 new); `:funktor:rest:jvmTest` 134, 4
failures, the same four `SlumberRestCodecSpec` message pins F2 recorded (BLOCKED on ULTRA-00381), nothing new;
`:funktor:core:jvmTest` 789/0 (2 skipped); `:ultra:codegen:test` 331/0. Karango's KSP test outputs went stale once
(generated accessors missing after a cached `kspTestKotlin`); deleting `generated/ksp/test` and `kspCaches/test` and
running with `--no-build-cache` fixed it.

**Docs** (for the docs track; not edited here), statements now false:

- `pages/ultra/slumber/index.astro:64-65`, `data/llms/slumber.md:40`: "Graceful Degradation: a nullable field
  receives bad data, returns null".
- `getting-started.astro:86-88`, `slumber.md:174-176`: "Invalid data on nullable field -> null (graceful
  degradation)".
- `error-handling.astro:7` (description), `:28`, `:36-38`; `slumber.md:792`, `:801-803`: "nullable fields absorb
  errors, non-nullable fields report them".
- `error-handling.astro:116-127`, `slumber.md:891-903`: "Default parameter fallback": invalid data for a defaulted
  field is now an error; only an absent key (or an explicit null for a non-null parameter) takes the default.
- `custom-modules.astro:77`, `slumber.md:982`: "`Money?` (nullable) returns null gracefully": a present value the awaker
  returns null for is now an `AwakerException`.
- `data-classes.astro:62-74`, `slumber.md:269-280`: true for the example (no `@Slumber.Field`); missing that an
  object's `@Slumber.Field` properties are written.
- Missing, not false: decisions 9 and 41 (absent key, explicit null), a generic `T?` reads null, the KDoc of
  `DataClassAwaker` states the rules.

**Proposed CHANGELOG entries:**

- Breaking (strict, decision 1): a present value that cannot be read is an `AwakerException` naming its path, under a
  nullable type and under a parameter with a default too, at any depth and in every position (list elements, map keys
  and values, `Any?`, a custom module's awaker returning null). Stored documents with such values no longer load; REST
  bodies get a 400. Only a null or an absent key gives null or the default.
- Breaking (stored data): an absent key on a nullable parameter with a default now takes the default (was null); a
  null for `val x: N?` (value class over a nullable inner) reads null (was `N(null)`).
- Breaking (written shape): a plain `object` writes its `@Slumber.Field` properties (was `{}`).
- Breaking: `NonNullAwaker` and `NonNullSlumberer` are final (they expose `inner` and `type`); `DataClassAwaker(type)`
  and `EnumCodec(type)` throw `IllegalArgumentException` for a type they cannot handle.
- Fixes: a generic `T` whose argument is nullable reads a null (`Box<String?>`, `Box<*>`, `Pair<A, B?>`); an explicit
  null for a non-null parameter with a default takes the default; fewer allocations per data-class read.

**Decision recorded for the coordinator:**

51. F2 QUESTION 1, maintainer (2026-12-10): keep the `root.` prefix in error paths (vault and funktor-rest parse it;
    the root type stays on the exception as a field).

52. F3 QUESTION 4, coordinator (2026-12-10): accepted; the two test-only files in karango and monko
    (`E2E-Crud-StrictRead-Spec`, `MonkoStrictReadSpec`) stay, no other track owns those modules. D7 joins the F5 row.

53. Strict gate round 1, F4 Q3, maintainer (2026-12-10), discriminator order: **"First, accept risk"**. F4's
    discriminator-first key order stays. The proposed CHANGELOG (Breaking) carries the MongoDB caveat: embedded
    documents compare field by field in order, so an equality filter or a unique index on an embedded polymorphic
    value no longer matches documents written before this release; re-save them, or query by fields.

54. Strict gate round 1, MINOR 7, maintainer (2026-12-10), integers beyond `Long`: **"Refuse on read"**. An integer
    beyond the `Long` range is refused when read: a non-recoverable `AwakerException` at its path (a 400 on REST),
    never a `BigInteger`. Replaces m7's "record only". This NARROWS decision 5: "keep exact" now means the JSON reader
    hands the exact value to the engine so the refusal can name its path; "an `Any`/`Number` field receives the
    exact value" no longer holds, every target refuses it. A `BigInteger`/`BigDecimal` value codec stays for later
    (decisions 30 and 47).

55. Strict gate round 2, maintainer (2026-12-10), big numbers: **"Both"**. (1) The Karango driver path reads an
    integer beyond `Long` as the `Double` it is (ArangoDB stores such numbers as doubles): at the driver/untyped-read
    boundary, not in Slumber's generic engine. (2) Amends decision 54: a `Double`/`Float`/`Number` target reads an
    integer literal beyond `Long` as the nearest double, from any input (e.g. JavaScript prints 2^63 in plain
    digits). Integer targets and free-form targets (`Any`, `JsonElement`) still refuse it, except as (1) makes
    Karango never deliver one. The write side (refuse a `BigInteger` beyond `Long` on write) is NOT answered:
    QUESTION 5 of round 1 stays open.

56. Strict gate round 2, maintainer (2026-12-10), depth: **"Count containers only (Rec.)"**. `fitsDepth` gets
    `JsonUtil`'s rule: it refuses only a container enclosed by more than `steps` containers; a scalar is never
    counted.

57. Strict gate round 2, maintainer (2026-12-10): **"Fix all, round 3 (Rec.)"**.

58. Strict gate round 3, D3-M1, maintainer (2026-12-10), time keys: **"Read the integer text (Rec.)"**. `MpLocalTime`
    and `java.time.LocalTime` map keys read the exact integer text they write (key-only, as decision 2 / 40a). The
    "F5 Q" pin goes; both scalar-key specs: insert, `findById`, save over, `findById`, plus a Karango document
    written in the old shape reads.

59. Strict gate round 3, NaN on ArangoDB, maintainer (2026-12-10): **"Double/Float read the text (Rec.)"**. `Double`
    and `Float` targets accept exactly `"NaN"`, `"Infinity"`, `"-Infinity"` as text (master's behaviour, decision
    3); other text stays refused; `Any` keeps the string (recorded). Both-backend specs with non-finite `Double`,
    `Float` and `Any`, insert/`findById`/save/`findById`, raw text pinned per backend. D3-m2 (a NaN inside a
    `JsonElement` read on MongoDB, then refused on save): recorded for the docs/upgrading note, no change.

60. Strict gate round 3, maintainer (2026-12-10): **"Fix all, round 4 (Rec.)"**.

## Fix batch F5 (2026-12-10)

Collections and dispatch (row F5 of the Step D ledger), gate STANDARD, on `wt/slumber-fixes`. Not yet through the
review gate. Files: `Codec.kt` (one internal overload), `codec_helpers.kt` (stale TODO), `builtin/BuiltInModule.kt`,
`builtin/collections/` (`CollectionAwaker.kt`, `MapAwaker.kt` and `MapSlumberer.kt` rewritten, `CollectionSlumberer.kt`,
new `arrays.kt`), `builtin/objects/` (`any.kt`, `EnumCodec.kt`, `NullCodec.kt`, `ObjectInstanceCodec.kt`, new
`UnitAwaker.kt`), `builtin/datetime/javatime/JavaTimeModule.kt`.

**Design.** Awake: a declared collection type gets an awaker when a concrete class satisfies it: `ArrayList` for
`Iterable`, `Collection`, `List` and `ArrayList`; `LinkedHashSet` or `TreeSet` for the set types; `LinkedHashMap` or
`TreeMap` for the map types. A star projection reads as `Any?`. The element (key, value) awaker is resolved once per
call, and the result is built directly, with no intermediate lists or maps. An element the target cannot hold (a null
in a primitive array, a non-Comparable in a sorted set, a non-String in a `String[]`) is an `AwakerException` at its
index. Slumber: only a `Collection` (or a declared `Iterable` root) and an array write as a list, and only if it is
not a data class; the same holds for `Map`. A map key writes as a JSON object key: a String as is, a number, Boolean
or Char as its text; anything else is a `SlumbererException`.

**Fixed** (markers removed, assertions kept unless a decision chose otherwise):

- P1A-2 (a) and P3B-2 (c), decision 46: a data class that is an `Iterable`, a `Collection` or a `Map` (also a sealed
  child) is written and read as a data class (was a bare list or map, its other fields lost).
- P1B-3 (ranges, `Path`), decision 46: written only if a `Collection`, so an `IntRange` or `Path` field is the "no
  known way to slumber the type 'kotlin.ranges.IntRange'" error (was expanded with no way back, or a stack overflow).
- P1A-14 (C2): an enum entry with a body is written by the enum's codec in every position (was refused nested).
- P1A-13 (C6): a `Unit` field round-trips; `Unit` reads a null and a map (kotlinx writes `{}`); `Unit?` reads null.
- P1A-2 (c) (C3), C8: declared `Collection`, `MutableCollection`, `ArrayList`, `HashSet`, `LinkedHashSet`,
  `SortedSet`, `HashMap`, `LinkedHashMap`, `SortedMap` read back as an instance of the declared type; the dead
  `MutableX` operands are gone.
- F1, F2, P4A-7: `List<*>`, `Set<*>`, `Array<*>`, `Map<*, V>` and `Map<K, *>` read as `Any?` (was a raw NPE, an Int
  key turned into "2", a refused null value).
- P2A-8 (C7): a bare `Any()` is a `SlumbererException` with its path (was a `StackOverflowError`).
- P5A-5, decision 46: `java.sql.Date`, `Time` and `Timestamp` values are written by the `java.util.Date` codec. A
  DECLARED `java.sql.Timestamp` field still has no awaker (it would read a `java.util.Date`).
- P4C-7 (F3, both sides): two raw keys that read as the same key are an `AwakerException`; two keys that write the
  same text are a `SlumbererException` (was last one wins).
- P4A-9, P4A-10: one awaker resolution per collection or map instead of per element, no intermediate list or map.
  No dedicated test (an equivalent mutant: same results, only cost); the step B rerun measures it.
- P4A-14: `CollectionAwakerSpec`'s Set tests use set types and `forSet`; the MutableList tests name their type.
- F5: a null element of a primitive array is an `AwakerException` at its index also through a module that forgets
  `wrapIfNonNull` (was a raw `IllegalArgumentException` from `Array.set`).
- F6: `awake(Array<String>::class, ...)` gives a `String[]` (the array class's component type wins over the
  approximated `Any?` argument; was a raw `ClassCastException` at the call site).
- F9 (C13): one array view (`arrays.kt`) for both directions, no copy.
- P4A-2 (C-11), decision 20: scalar keys are written as text (`{"2026": 1}`), so REST, Monko and `toJsonElement` can
  write them; a key that writes as a map, a list or null is refused naming its type.
- P6A-1, decision 46: a null map key is refused on write.
- Decision 40 (a): `Map<Double, *>` and `Map<Float, *>` keys read `"NaN"`, `"Infinity"`, `"-Infinity"`, the text they
  write; values still refuse it (decision 3).
- D7 / P2B-13, decision 2 (d) (added to this row, see decision 52): an `object` singleton reads only from a map.
- Already fixed before F5, no change: P4A-8 (F2; the spec's key is now a value class, a data-class key is refused by
  decision 20), I2 (F2).

**Not fixed:**

- P4C-8 (QUESTION 1): a `Set` (or map keys) of a non-Comparable type whose hash codes collide is quadratic in the JDK's
  `HashMap`; Slumber cannot change the elements' `hashCode`. Options: an opt-in element budget on `SlumberConfig`
  (decision 4 chose no default), documenting that a value class used in sets from untrusted input should be
  `Comparable`, or leave it.

**Codegen (consumer, read-only here):** `TypeWalker` still types any `Iterable` as an array and any `Map` as a record
(`reflect_helpers.kt` `isArrayLike`, `isMapLike`): a data class that is a Collection or Map is now an object on the
wire, a range or `Path` has no wire shape, a map key that writes as a map or list is refused. Belongs to the codegen
ticket of decision 45. `TsModelValidator.matches` still names `ObjectInstanceCodec`, unused for writing since F3.

**Stored and wire data:**

- Written differently: scalar map keys as text in the slumbered value (JSON writers already wrote text; Monko and REST
  refused the typed keys before, so no stored document changes); a data class that is a Collection or Map as an
  object (the bare list it was written as never read back); an enum entry with a body nested (was refused).
- No longer written (`SlumbererException` or the "no known way" error): range and `Path` fields, keys that write as a
  map, a list or null, a null key, keys that collide as text, a bare `Any()`.
- No longer read: an `object` from anything but a map; keys that collide after reading; elements a sorted target
  cannot order.
- Read differently: a null `Unit` reads `Unit`; star projections keep raw keys and values; `Map<K, *>` reads null
  values; declared `Collection`, `ArrayList`, `HashSet`, `SortedSet`, `HashMap`, `SortedMap` read.

**QUESTIONs** (my reading, implemented; the maintainer may overrule):

1. P4C-8, above.
2. A `java.time.LocalTime` or `MpLocalTime` map key writes as its number's text, which their awakers do not read
   (pinned in the matrix as "F5 Q"). Before F5 the key stayed a number, which JSON refused. Read exact integer text
   in those awakers (decision 2 allows "42" to 42), or refuse such keys on write?
3. `Unit` keeps writing null (codegen types it `null`); it reads null and `{}`. Write `{}` as kotlinx does instead?
4. A runtime value that is an `Iterable` but not a `Collection` (an anonymous `Iterable { ... }`) is now refused like a
   range; only a declared `Iterable` root still writes one. Acceptable, or keep writing any Iterable that is not a
   range or `Path`?
5. A `Number` key reads back as a `Long` (`ExactNumbers.toNumber("42")`), an exact but different boxed type.

**Mutants** (`cp` backup, mutate, full `:ultra:slumber:jvmTest`, restore, `cmp` identical; counts from the XML): 19,
all RED in the end. M1 numeric keys not written as text (18 failures), M2 slumber key collision unchecked (1), M3 null
key check off (did not compile, as the key stays nullable; M3b writes "null" instead: 1), M4 awake key collision
unchecked (2), M5 NaN key texts off (1), M6 star key back to String (2), M7 the element storage check off (1), M8
array component ignored (1), M9 data classes not excluded from the Collection branch (SURVIVED: the specs' data
classes were Iterables, not Collections; test added in `CollectionsDispatchSpec`, then 1), M10 every Iterable written
as a list (2), M11 enum entries with a body not dispatched (8), M12 exact-class list match (4), M13 data classes not
excluded from the Map branch (1), M14 `java.util.Date` exact match (1), M15 `Unit` reads null as null (8), M16
objects from any input (13), M17 star projection NPE (1), M18 sorted sets as `LinkedHashSet` (2), M19 the bare `Any`
guard off (2). The third machine crash hit during M19: the mutant was found in place after the reboot, restored by
hand against the intended text (no backup survived), and M18 and M19 were run again. Backups and scripts now live in
`.build-claude/f5-mut/` of the worktree.

**Tests** (XML): `:ultra:slumber:jvmTest` 105 files, 3,108 tests, 0 failures (before F5: 104 files, 3,096). New:
`CollectionsDispatchSpec` (10). Changed pins, each naming the fix: `RoundTripMatrixSpec` (the "as Map key" column
writes scalar keys as text and refuses non-scalar keys, decision 20; `Unit`, `EnumWithBody`; the F2 and F3 tests
rewritten), `MatrixFixtures` (key text), `WrongTypeAwakeSpec` (`Unit`, `Object` only from maps; F1, C3, C7),
`C5` P3B-2c, `C6` (all markers removed), `C10` (P4C-7, F6, the P4A-8 key), `C11` (P4A-2, plus null key, decision 20
and decision 40 (a) tests), `CollectionAwakerSpec` (P4A-14), `MapSlumbererSpec` and `DataClassSlumbererSpec` (key
text). Consumers, one at a time under `flock /tmp/ultra-heavy-build.lock`: `:ultra:codegen:test` 331/0,
`:ultra:vault:jvmTest` 398 with the same 3 `StoredAwakerSpec` failures as F3 (ULTRA-00382), `:karango:core:test`
1,717/0, `:monko:core:test` 443/0, `:funktor:rest:jvmTest` 134 with the same 4 `SlumberRestCodecSpec` failures as F2
(ULTRA-00381), `:funktor:core:jvmTest` 789/0 (2 skipped). Nothing new in any consumer.

**Docs** (for the docs track; not edited here):

- `collections.astro:70`, `slumber.md:592`: "Key and value types are preserved through serialization": keys are
  written as text and read back typed; non-scalar and null keys are refused.
- `collections.astro:33`, `slumber.md:548`: the list of supported types is short (also `Collection`, `ArrayList`,
  `HashSet`, `SortedSet`, `HashMap`, `SortedMap`, star projections); a range or `Path` is not a collection.
- `data-classes.astro:62-74`, `slumber.md:269-280`: missing that an object reads only from a map.

**Proposed CHANGELOG entries:**

- Breaking (written shape): map keys are written as JSON object keys: a number, Boolean or Char key as its text. A key
  that writes as an object, a list or null, a null key, and two keys with the same text are a `SlumbererException`.
- Breaking (read): two keys that read as the same key are an `AwakerException`; an `object` singleton reads only from a
  map.
- Breaking (dispatch): a data class that implements `Iterable`, `Collection` or `Map` is written and read as a data
  class; only a `Collection` or an array is written as a list, so a range or a `Path` is an error naming the type.
- Breaking (API): `CollectionAwaker` and `MapAwaker` constructors are private (use `forList`, `forSet`, `forArray`,
  `forMap`).
- Fixes: star projections (`List<*>`, `Map<*, V>`, `Map<K, *>`), declared `Collection`, `ArrayList`, `HashSet`,
  `SortedSet`, `HashMap`, `SortedMap`; enum entries with a body; `Unit` fields; `java.sql` dates; a bare `Any()`;
  `awake(Array<String>::class, ...)`; `NaN` and infinite `Double`/`Float` keys; fewer allocations per collection.

## Fix batch F8 (2026-12-10)

API (row F8 of the Step D ledger), gate STANDARD, on `wt/slumber-fixes`; hard breaks without a deprecation cycle
(decision 43). Not yet through the review gate. Files: `exceptions.kt`, `Codec.kt`, `codec_helpers.kt`, `Awaker.kt`,
`builtin/polymorphism/Polymorphic.kt` (import), `commonMain/kotlin/slumber_helpers.kt`, `README.MD`.

**Fixed** (markers removed):

- B1 (P1A-8, P1C-4), decision 18 completed: `SlumberException` extends `RuntimeException` (the `cause` came in F2), so
  `catch (e: Exception)` handles it (live: `BackgroundJobQueued.calcHash`).
- P1A-9 (B2): `Codec.slumber(KType, Any?)` has no contract any more (a non-null `Unit` or `JsonNull` slumbers to null).
  `Codec.awake(KType, Any?)` keeps `(data != null) implies returnsNotNull()`, sound since decision 1.
- P1A-15 (B3): `Codec.slumber(KClass<*>, Any?): Any?` (was `<T> ... : T?`, raw data typed as the source class). The
  internal nested `slumber` overloads lost their `T` too.
- B6: no erased `as? T?` in `awakeInternal` / `slumberInternal`.
- B9: `Awaker.Context.reportNullError(input)`; the unread `context` parameter is gone.
- B11: the three typed `awake` overloads (`KClass`, `TypeRef`, reified) check the result against the type's class
  alike (`checkedAwoken`): a module that returns another class is a `ClassCastException` in each (was only in the
  reified one). The `KType` overload returns what the awaker made.
- P6A-9: `PolymorphicChildrenToSerializers` (still a data class) takes the `Set`'s `equals` and `hashCode`, so it equals
  a Set of the same types both ways.
- I3 DS2, decision 32: `ultra/slumber/README.MD` says JVM with a small common part; its "graceful degradation" bullet
  now states the strict errors (decision 1).
- P1A-16: the companion `KClass<*>.createType()` is `approximatedType()` (no shadowing of
  `kotlin.reflect.full.createType`); `SlumberConfigSpec` imports `KType` instead of 8 qualified names.
- Already done: B8 (F2), A5 and the `attributes` deprecation (F1).

**Not done here:** `AwakerException.recoverable` (F3 QUESTION 3, with the maintainer); the deprecated pass contexts in
`Codec` (kept for ULTRA-00382's vault tests) and the `SlumberCache` shims (removed with ULTRA-00381, decision 50).

**Mutants** (backups in `.build-claude/f8-mut/`, full `:ultra:slumber:jvmTest`, restore, `cmp` identical): N1
`SlumberException` back to `Throwable` (first try did not compile: the new test's `is` check was rejected by the
compiler, not by the test; rewritten as a runtime class-name check, then RED 2: C9 B1, `ApiContractSpec` B1), N2 the
class check off (1), N3 the Set equality off (1). N4, a compile experiment for the type-level fixes:
`val a: Any = codec.slumber(typeOf<Unit>(), 1)` and `val b: F8Probe? = codec.slumber(F8Probe::class, ...)` are both
rejected ("expected 'Any', actual 'Any?'", "expected 'F8Probe?', actual 'Any?'"); the probe file was removed. B6, B9 and
P1A-16 change no behaviour (no mutant).

**Tests** (XML): `:ultra:slumber:jvmTest` 106 files, 3,112 tests, 0 failures (before F8: 105 files, 3,108). New:
`ApiContractSpec` (4). Changed: C9 (B1 marker removed; the B2 and B3 pins state the new signatures), C13 (P6A-9),
`SlumberConfigSpec`, `AdjudicationProbeSpec` (rename). Consumers under the flock: `:ultra:codegen:test` 331/0,
`:ultra:vault:jvmTest` 398 with the same 3 `StoredAwakerSpec` failures (ULTRA-00382), `:karango:core:test` 1,717/0,
`:monko:core:test` 443/0, `:funktor:rest:jvmTest` 134 with the same 4 failures (ULTRA-00381), `:funktor:core:jvmTest`
789/0 (2 skipped). Compile sweep (main and test) clean: `:ultra:security`, `:funktor:insights`, `:funktor:cluster`,
`:funktor:auth`, `:funktor:all`.

**Docs** (for the docs track): `error-handling.astro:85-99`, `slumber.md:858-872` show `SlumberException : Throwable`
and one-argument constructors; it is a `RuntimeException` with a `cause`, the subclasses carry `path`, `reason`,
`expectedType`.

**Proposed CHANGELOG entries:**

- Breaking: `SlumberException` is a `RuntimeException`; `catch (e: Exception)` now catches Slumber errors.
- Breaking: `Codec.slumber(KType, data)` has no contract (the result may be null for non-null data);
  `Codec.slumber(KClass, data)` returns `Any?`; `Awaker.Context.reportNullError(input)` takes no context.
- Breaking: the `KClass` and `TypeRef` `awake` overloads throw `ClassCastException` when a module returns another
  class, as the reified one did.
- Breaking: `PolymorphicChildrenToSerializers.equals` / `hashCode` are the Set's on the child types: `base` and the
  serializers take no part, and it equals any Set of the same types, both ways (P6A-9).

### F8 gate round 1 (rung 1, 2026-12-10)

Opus high, three charters (implementation and code style, domain expert, security): CLEAN, 0 CRITICAL, 0 MAJOR. MINORs
taken as one batch, no new gate (the coordinator checks the diff):

| # | Finding (all three charters unless named) | Verdict | Change |
|---|---|---|---|
| 1 | `Codec.awake(KClass<T>, data, context)`, reached by the public `Awaker.Context.awake(KClass)`, still cast erased, so the `checkedAwoken` KDoc ("every overload alike") was false | FIX | routed through `checkedAwoken`; KDoc names the checked overloads and says the `KType` ones are raw. Test `ApiContractSpec` "the nested Awaker.Context.awake(KClass) checks ..."; mutant N5 (check removed) RED (1) |
| 2 | P6A-9 test: no List case, no different-base case | FIX | `c2s == listOf(...)` false; another `base`, same child types: equal, equal hash code. The asked mutant `is Set<*>` to `is Collection<*>` (N6) stays GREEN and is EQUIVALENT: the comparison is still `typeSet == other`, and `AbstractSet.equals` is false for a non-Set. A non-equivalent variant, member-wise (`is Collection<*>` and `containsAll` both ways, N6b), is RED (1) on the new List assertion |
| 3 | CHANGELOG: P6A-9 is a behaviour break | FIX | moved to Breaking, says base and serializers take no part |
| NIT | import order `Polymorphic.kt`; `codec_helpers.kt` line length; `ApiContractSpec` B1 duplicates C9 | FIX | sorted (kotlinx in the first group, as ktlint orders it); KDoc wrapped; the duplicate removed, C9 keeps B1 |
| NIT | `reportNullError` | LEFT | decision 44, the maintainer's |

After the batch: `:ultra:slumber:jvmTest` 106 files, 3,112 tests, 0 failures (XML). N5, N6, N6b restored `cmp`
identical.

## Strict gate F1 to F5, round 1 (rung 2, Fable, 2026-12-10)

Not clean: one MAJOR per charter. Round 2 runs at rung 3 (strict gate 2, 3, 3). Verdicts after the fixer's check
against the code; "RED" names the experiment run before the fix.

| # | Charter | Finding | Verdict | Change |
|---|---|---|---|---|
| A | security | Depth rules disagree: `JsonUtil` counts containers (the 257th throws), the engine counts steps; the date slumberer's `toMap` and an empty collection emit a container without a step. A 256-level self-recursive DTO awakes, slumbers and is stored, then `toJsonElement` throws on every render. Regression against master. Also m: `json_codecs.kt:22,29,40` overflow at `maxDepth = Int.MAX_VALUE`; `JsonElement` slumbers one level deeper than it awakes | CONFIRMED. RED before the fix: chain(255) of `Node(next, tags = emptyList())` and of a defaulted `MpInstant` awoke and slumbered, then `toJsonElement` threw "Nested deeper than 256 levels"; `maxDepth = Int.MAX_VALUE` gave "Nested deeper than -2147483648 levels"; a JsonElement one level deeper slumbered but did not awake (4 RED) | One rule, the engine's: `JsonUtil` refuses a container enclosed by more than `maxDepth` containers (was: more than `maxDepth` containers counting itself), so whatever the engine writes renders. Chosen over charging a step per written container because that would refuse on awake what master stored and what decision 4 tests pin (chain(5) at `maxDepth = 5`), and one more level is harmless to the stack. `json_codecs`: no `+ 1` (no overflow), slumber walks `fitsDepth` before unwrapping, as awake does. `HostileInputSpec` 4 tests; mutants A1 (JsonUtil back to `depth + 1`) RED 4, A2 (slumber walk off) RED 1, A3 (`steps + 1`) RED 1 |
| B | domain | `RandomCacheStorage.put` / `getOrPut` on Monko awake `result.resolve()`, the typed object there, not a map; F3's `checkPresent` throws after the write | CONFIRMED. RED before the fix: `MonkoRandomCacheStorageSpec` 4 of 5 failed with "Cannot read root: expected RcsItem, got RcsItem" (the write had happened); Karango 5 of 5 green | `Adapter.Vault.put` builds the result from the value in hand: `result.resolve().asTyped { data }`, not an awake of the saved entity. `RandomCacheStorageSpecBase` with Karango and Monko subclasses (5 tests each: put, put over an entry, getOrPut produces once, storage put). The pre-fix run is the mutant |
| C | impl | F5 writes scalar map keys as text to both stores with no backend test (`Map<Double, V>` with a fractional key is a dotted BSON field name) | CONFIRMED (no test existed). Not a defect in the code: MongoDB accepts the dotted field names `"1.5"` and `"-0.25"` (the server allows dots in field names; only `$`-prefixed top-level names are refused) and both stores round-trip every key type | Both-backend round-trip specs `E2E-Crud-ScalarKeys-Spec` (karango) and `MonkoScalarKeysSpec` (monko): `Map<Int>`, `Map<Long>` (`Long.MAX_VALUE`), `Map<Double>` with fractional and negative keys, `Map<Boolean>`, enum keys; insert, read back, compare, and the stored key texts. Mutant MC1 (F5's M1: raw keys, not text): RED on Monko (1, `ClassCastException`); on Karango EQUIVALENT, the ArangoDB driver writes number and Boolean keys as the same text, so no test there can tell |
| m1 | | `callConstructor`: rethrow a JVM `Error`; reflection's own `IllegalArgumentException` gets a fixed reason | CONFIRMED | `callConstructor` rethrows an `Error` with a `SlumberException`; reflection's own `IllegalArgumentException` is "an argument does not fit its constructor parameter". 2 tests; M1a, M1b RED 1 each |
| m2 | | reason text through the key character filter; filter extended to C1 and bidi controls; surrogate-safe cut | CONFIRMED | `isUnsafeChar` (C0, DEL, C1, U+2028/9, U+202A..E, U+2066..9), `safeText` in both `reject`s (the interface defaults too), `cutAt` never splits a surrogate pair (path keys and `oneLine`). 1 test; M2a to M2d RED 1 each; M2e (`safeText` in `oneLine` too) survived as redundant, removed |
| m3 | | `KotlinXJsonNullCodec` reads any input as `JsonNull` | CONFIRMED | only a null reads as `JsonNull`; the matrix pin A-3 changed. M3 RED 15 |
| m4 | | a `defaultType` not in `childTypes` reads but cannot be written | CONFIRMED | refused at the parent when the codec is built (`resolveDefaultType`): writing it would make a class readable through a parent that does not list it. 1 test; M4 RED 1 |
| m5 | | unresolved KDoc `[SlumbererException]` in `json_codecs.kt` | CONFIRMED | `SlumbererException` imported |
| m6 | | `C7ConcurrencySpec`: slumberer identity, no thread alive after join | CONFIRMED | slumberer identity and size, no thread alive after join. M6 (`put` for `putIfAbsent`, slumberer side) RED 1 |
| m7 | | BigInteger beyond Long in a `JsonObject` and an `Any` field: what each driver does (no semantic change) | SUPERSEDED by decision 54 (refuse on read) | Decision 54 implemented: `JsonUtil` still reads the exact value (so the refusal names its path); `Codec.awake` refuses a `BigInteger` beyond `Long` at every engine position (`DataClassAwaker` now awakes its fields through the codec, it bypassed it), `AnyAwaker` and the `JsonElement` awakers walk free-form values for one, `Number` refuses integer text beyond `Long`; a `BigInteger` within `Long` still reads. Tests: `HostileInputSpec` (6 free-form paths, the root, text into `Number`, the within-Long side), C10, C13, `NumberCodecSpec` updated. Mutants B1 (codec check off) RED 4, B2 (Any walk off) RED 1, B3 (JsonElement walk off) RED 1, B4 (`>= 63`) RED 5, B5 (Number text back to `BigInteger`) RED 5, B6 (`DataClassAwaker` past the codec) RED 15. Drivers on write: QUESTION 5 |
| m8 | | stale comment `karango/core/.../aql/printer.kt:21-23` | CONFIRMED | comment rewritten (toJsonElement throws since decision 8) |
| n4 | | operand order `BuiltInModule.kt:255,261` | CONFIRMED | the class test first, `isData` (Kotlin metadata) second |

Runs after the batch (counts from the XML; heavy runs under the machine-wide lock, once each):

| Suite | Tests | Failures | Notes |
|---|---|---|---|
| slumber | 3,122 | 0 | 106 files |
| codegen | 331 | 0 | |
| vault | 398 | 3 | `StoredAwakerSpec`, ULTRA-00382, as before |
| karango | 1,719 | 0 | +2 (`E2E-Crud-ScalarKeys-Spec`) |
| monko | 445 | 0 | +2 (`MonkoScalarKeysSpec`) |
| funktor-rest | 134 | 4 | `SlumberRestCodecSpec`, ULTRA-00381, as before |
| funktor-core | 789 | 0 | 2 skipped |
| funktor-cluster | 187 | 0 | incl. the 10 `RandomCacheStorage` tests |
| funktor-insights | 120 | 0 | |
| funktor-auth | 444 | 0 | |
| funktor-messaging | 67 | 0 | |
| funktor-all | 689 | 0 | |

No new failure outside the ULTRA-00381 and ULTRA-00382 lists.

**Proposed CHANGELOG entries:**

- Breaking: an integer beyond the `Long` range is read as the nearest `Double` by a `Double`, `Float` or `Number`
  target, and refused at its path (`AwakerException`, a 400 on REST) by any other, `Any`, `Map` values,
  `JsonElement`s and `String` included; it was a `BigInteger` (decisions 54, 55). Karango reads a double that
  ArangoDB prints as such an integer (2^64 and up) as the `Double` it is.
- Fixed: a `Double`, `Float` or `Number` reads the texts `"NaN"`, `"Infinity"` and `"-Infinity"` exactly, as before; ArangoDB's
  driver stores a non-finite number as such text. A free-form position (`Any`, `Serializable`, `Comparable`, and elements and values of those types)
  reads it back as the String (decision 59). Upgrading
  note: a NaN inside a `JsonElement` read on MongoDB is refused when written back (JSON has no NaN).
- Fixed: `MpLocalTime` and `java.time.LocalTime` map keys read the integer text they are written as (decision 58).
- Breaking: depth counts containers only: a null field takes no step on write, and a free-form field (`Any`, `Map`,
  `JsonElement`) reads whatever the engine wrote at the limit (decision 56).
- Breaking: `JsonUtil.unwrap` and `toJsonElement` count depth as the codec does: a container enclosed by more than
  `maxDepth` containers is refused, one level more than before. Whatever the codec writes now renders.
- Breaking: a `JsonNull` field reads only a null; anything else is an `AwakerException`.
- Breaking: a `defaultType` that is not among its parent's children fails when the codec is built.
- Fixes: a JVM `Error` from a constructor passes unchanged; reflection's own argument mismatch no longer leaks JVM
  type names into the reason; C1 and bidi control characters in a reason or a key become `?`; a key is never cut
  inside a surrogate pair; `maxDepth = Int.MAX_VALUE` works for `JsonElement`s.
- funktor-cluster: `RandomCacheStorage.put` and `getOrPut` work for a data-class category on MongoDB (they threw
  after the write since strict mode).

QUESTIONs for the maintainer from this round (recorded, no code):

1. Decision 12 also refuses an enum or a value class that implements a sealed interface when the field is declared
   as the enum or value class itself: it reads, but writing it fails. Allow writing it as its own type?
2. The 400 for an unknown polymorphic identifier lists the qualified class names as the known identifiers. Keep, or
   list only the `@SerialName` identifiers?
3. `JsonUtil`'s default of 256 is not tied to a raised `SlumberConfig.maxDepth` in `SlumberRestCodec` (m8 of the
   gate): a raised config still parses at most 256. For ULTRA-00381 (funktor-rest).
4. `BackgroundJob`'s `dataHash` changes once after the upgrade (keys are now written in another order or form), so
   a job queued before the upgrade does not deduplicate against the same job queued after it. Accept?

5. Decision 54 refuses an integer beyond `Long` on read only. Recorded on write (both-backend specs): in an `Any`
   field Slumber refuses it (`IllegalStateException`, no slumberer for `BigInteger`, A-6); in a `JsonObject` field it
   is written as a `BigInteger`, and then ArangoDB stores it ROUNDED to a double without a word
   (`1.2345678901234566E29`), while the MongoDB driver throws `CodecConfigurationException`. Refuse it on write too
   (a `SlumbererException` at its path), so neither store gets it? Round 2 experiment: ArangoDB stores
   `12345678901234567890` (in a `JsonObject`) as `12345678901234567168.0`, read back as `1.2345678901234567E19`; the
   MongoDB driver throws `CodecConfigurationException`. Still open after round 2 (decision 55).
6. A typed value handed to an awaker is reported as "expected RcsItem, got RcsItem" (MAJOR B's RED): `kindOf` names
   the class, so the message reads like a contradiction. Say "got an already typed RcsItem"?

F4 Q3 (discriminator order) is answered by decision 53, m7 by decision 54.

## Strict gate F1 to F5, round 2 (rung 3, 2026-12-10)

Not clean: 2 MAJORs. Decisions 55 to 57 answer it; round 3 at rung 3 follows. Verdicts after the fixer's check.

Experiment before grading (domain M1, the claim that Karango awakes an INSERT result holding an integer beyond
`Long`). Insert, then `findById`, raw text from the driver:

| Value | Karango | MongoDB |
|---|---|---|
| `JsonObject` `12345678901234567890` | insert ok, read ok but ROUNDED: raw `12345678901234567168.0`, read `1.2345678901234567E19` | insert throws `CodecConfigurationException` (no BSON codec for `BigInteger`), nothing stored |
| `Double` `9.223372036854775807E18` | ok / ok, raw `9223372036854775808.0` | ok / ok, raw `9.223372036854776E+18` |
| `Double` `1.0E19` | ok / ok, raw `10000000000000000000.0` | ok / ok |
| `Double` `1.8446744073709552E19` (2^64) | insert throws `AwakerException` AFTER the write, `findById` throws: raw `18446744073709552000`, no `.0`, the driver's untyped read gives a `BigInteger` | ok / ok |

| # | Charter | Finding | Verdict | Change |
|---|---|---|---|---|
| D-M1 | domain | Decision 54 breaks Karango documents holding a double ArangoDB prints as an integer beyond `Long` (2^64 and up), master-written ones included; insert throws after the write | CONFIRMED (experiment) | Decision 55: `KarangoCursor` turns such a `BigInteger` from the untyped read into the `Double` (`doublesBeyondLong`, a copy only where one is found); `Double`/`Float`/`Number` read an integer beyond `Long` (value or text) as the nearest double; `Any`, `JsonElement`/`JsonPrimitive`, `String`, `Comparable` and integer targets still refuse it. The central check in `Codec` is gone; the free-form awakers refuse. Both-backend specs: the four doubles insert, `findById`, save, `findById`; the `JsonObject` `12345678901234567890` reads and saves as `1.2345678901234567E19` on Karango, `CodecConfigurationException` and nothing stored on MongoDB |
| I-M1 / S1 | impl, security | Depth: engine-written boundary output (date maps, `MpLocalTimeSlot`, a field-less sealed leaf) read through `Any`, `Map<String, Any?>`, `JsonElement` is refused, `fitsDepth` counts scalars | CONFIRMED | Decision 56: `fitsDepth` counts containers only. Test reads an engine-written chain (date, slot, leaf, empty list in the innermost) through the typed class, `Any`, `Map<String, Any?>` and `JsonElement` at maxDepth 5 and 256; one more object is refused on write. The `JsonElement` symmetry test moves one list deeper |
| m-1 / S2 | impl, security | `DataClassSlumberer` steps into a null field, so the engine refuses on write what it reads | CONFIRMED | A null field takes no step. The pin moves: `chain(5)` (six objects) now writes, `HiNode(chain(5))` is refused; the 256 test writes `chain(256)`. The non-null innermost case: QUESTION 7 |
| m-2 / S3 | impl, security | `refuseBigIntegers` rescans each subtree on the way down (quadratic in depth) | CONFIRMED | One depth-first search carrying the path; contexts are built only for the hit. Count test: every map of a 7-deep nest has its entries read the same number of times |
| S4 | security | the decision-54 refusal carries a `Redacted` secret as `input`; `RedactedCodec` KDoc | CONFIRMED | The refusal sets no `input`; nothing refuses ahead of `RedactedAwaker` now (the `Codec` check is gone), so the secret's failure is reported at the Redacted's path with no input, logs or digits. Test; `RedactedCodec` KDoc says so |
| m-3 | impl | C10 reaches the `ExactNumbers` beyond-`Long` branches no more (unreachable after decision 54) | RESOLVED by decision 55 | The branches are live again: C10 and `NumberCodecSpec` read 2^64, 10^23, 2^1023 and 10^300 text through them (mutants R4, R5 RED). No dead path left to remove |
| m-4 | domain | scalar-key specs: also save over an existing document; `Float`, `Char`, NaN/Infinity keys | CONFIRMED | Both specs save over the existing document and re-read; a second document type holds `Float`, `Char` and NaN/Infinity keys, inserted and saved over |
| impl m-3 | impl | m4: the `defaultType` condition belongs in `Polymorphic.Parent.defaultType`'s public KDoc | CONFIRMED | KDoc: it must be among the parent's children (sealed, or listed in `childTypes`) |
| NIT | impl | integer text into `Number` refused, but recoverable | SUPERSEDED | Decision 55: `Number` reads it as the nearest double; text that overflows a double stays refused |
| N2 | security | log provider text is not filtered | CONFIRMED | Log lines go through `safeText` |
| N3 | impl | pin `9223372036854775808` and `-9223372036854775809` | CONFIRMED | Test: `JsonUtil` gives the `BigInteger`; `Long` and `Any` refuse; `Double` and `Number` give the nearest double |
| N4 | impl | `exceptions.kt` KDoc list | CONFIRMED | The `recoverable` list names every non-recoverable refusal |
| NIT | security | `isUnsafeChar` misses bidi marks (U+200E/F, U+061C), zero-width characters and the BOM: use a category rule | CONFIRMED | `Character.getType`: CONTROL, FORMAT, LINE_SEPARATOR, PARAGRAPH_SEPARATOR. Test over reason, log line and key path |

Mutants (backup, mutate, full suite, restore, `cmp`): Slumber R1 `fitsDepth` counts scalars again (RED 2), R2 a null
field takes a step (2), R3 the search rescans each map (1), R4 a `BigInteger` stays exact in `Number`/`Double` (5),
R5 integer text beyond `Long` gives null (5), R6 `String` takes it (1), R7 `JsonPrimitive` takes it (1), R8 `InstanceOfAwaker`
(`Comparable`) takes it (1; relabelled in round 3, was "`Any`"), R12 `AnyAwaker` takes it (4, run in round 3), R9 FORMAT dropped from `isUnsafeChar` (2), R10 log line unfiltered (1), R11 the central `Codec` check
back (2). All restored identical. Karango K1 (the cursor hands the driver's `BigInteger` on unchanged): first
SURVIVED, as a `Double` field reads it itself since decision 55 (2); the spec now also holds the double in an `Any`
and a `JsonObject` field, and K1 is RED 1 ("Cannot read root.any: an integer beyond the Long range is not read").
Restored identical. Karango 1,723 tests and Monko 447, 0 failures; NaN, Infinity, `Float` and `Char` keys
round-trip on both.

QUESTION 7 (S2, recorded, no code): with a null field taking no step, the remaining case is a non-null value in the
innermost position that awake accepts and slumber refuses; the `chain(5)` pin is otherwise unchanged. The free-form
side (round 3): a value read through `Any` at the limit cannot be written back, since a scalar in the innermost
container takes a step on write (the `HiTagged` `chain(256)` face); pinned by a test.

## Strict gate F1 to F5, round 3 (rung 3, 2026-12-10)

Not clean: 2 MAJORs. Decisions 58 to 60 answer it; round 4 at rung 3 follows.

Experiment (the NaN probe, scratch specs, removed): a non-finite number in a `Double`, `Float` and `Any` field, and
a `JsonObject` holding NaN; insert, `findById`, save, `findById`.

| Value | ArangoDB | MongoDB |
|---|---|---|
| `Double` NaN, `Double` +Infinity, `Float` -Infinity | stored as the strings `"NaN"`, `"Infinity"`, `"-Infinity"` (the driver's Jackson); insert throws `AwakerException` "expected Double, got String" AFTER the write, `findById` too | BSON doubles (`{"$numberDouble": "NaN"}`); all four steps ok |
| `Any` NaN | stored `"NaN"`; every step ok, but it reads back as the String `"NaN"` | a BSON double; ok, reads a Double |
| `JsonObject` NaN | refused on write (`SlumbererException` "Not JSON"), nothing stored | the same |

Master's `DoubleAwaker` and `FloatAwaker` read the text (`toDoubleOrNull`/`toFloatOrNull`) and master wrote the same
strings, so master-written ArangoDB documents with a non-finite number stop loading on this branch.

| # | Charter | Finding | Verdict | Change |
|---|---|---|---|---|
| D3-M1 | domain | `MpLocalTime` and `java.time.LocalTime` map keys are written as integer text that the time awakers refuse (the "F5 Q" pin, `RoundTripMatrixSpec.kt:57-58`) | CONFIRMED (coordinator) | Decision 58: `MapAwaker` hands such a key's text `0` or `[1-9][0-9]{0,18}` to the awaker as a number; as a key only, a value still refuses the text. Pin removed, the matrix rows round-trip. C11 test (written forms, refused forms `037230`, `+37230`, `-1`, padded, fractional). Both-backend specs: insert, `findById`, raw keys, save over, `findById`; a Karango document written in master's shape (the same object key) reads |
| NaN | security probe | a non-finite `Double`/`Float` on ArangoDB: insert throws after the write, master-written documents stop loading | CONFIRMED (experiment) | Decision 59: `Double` and `Float` read exactly `"NaN"`, `"Infinity"`, `"-Infinity"`; other spellings refused, `Any` keeps the String. (Round 4: `Number` reads them too; this row said "`Number` refuses them", which no decision says.) `MapAwaker`'s own key texts removed (redundant). Both-backend specs, raw text pinned: ArangoDB `"d":"NaN"` (text, `Any` reads the String back), MongoDB `{"$numberDouble": "NaN"}` (a Double) |
| D3-m2 | domain | a NaN inside a `JsonElement` read on MongoDB is refused on save | recorded (decision 59) | none: docs/upgrading note |
| m | impl | `refuseBigIntegers` walks a scalar in `KotlinXJsonPrimitiveCodec`, `InstanceOfAwaker`, `StringAwaker` | CONFIRMED | `refuseBigInteger`: the scalar check alone |
| m | impl | the big-integer search allocates on the no-hit path | CONFIRMED | `pathToBeyondLong` returns null or the path, built innermost first only on a hit; scalars are not descended into. Map and collection iterators remain (behaviour-equivalent, no test: an allocation count is too fragile on the JIT) |
| m | domain | QUESTION 7's free-form side, pinned by a test | CONFIRMED | QUESTION 7 extended; test pins both faces: `HiTagged` from `chain(256)` refused on write, a value read through `Any` at maxDepth 5 refused on write at `root[0][0][0][0][0][0]` |
| m | domain | both-backend number specs: negative, `Float` and `Number` fields, nested in a list, `Double.MAX_VALUE`, 1e21 | CONFIRMED | `BigDoubleDoc` holds the value as `Double`, `Any`, `JsonObject`, `Float`, `Number` and in a `List<Double>`; values add -2^64, `Double.MAX_VALUE` (its Float is Infinity, read back by decision 59 on ArangoDB) and 1e21 |
| NIT | security | a big integer at the limit gets the depth reason while the path is rebuilt | CONFIRMED | The path is rebuilt without the depth check (`unlimitedChild`); test |
| NIT | security | `isUnsafeChar` by code point: supplementary FORMAT characters (tag characters), lone surrogates | CONFIRMED | `isUnsafeCodePoint` (adds SURROGATE); `safeText` and `quoteKey` walk code points, one `?` per code point; test |
| NIT | impl | KDocs `JsonUtil.kt:37-38`, `SlumberConfig.kt:21-23`, `exceptions.kt:37-39` | CONFIRMED | Corrected for decisions 55 and 56 |
| NIT | impl | `UNTYPED_MAX_DEPTH` in `cursor.kt`: pin it or derive it from the codec's `maxDepth` | CONFIRMED | Derived: `doublesBeyondLong(raw, codec.config.maxDepth)` walks the containers the codec reads; unit test at the boundary |
| NIT | impl | `HostileInputSpec.kt:290` expectation computed by the code under test | CONFIRMED | Built by a test helper (`jsonOf`) without `JsonUtil` |
| NIT | impl | ledger: R8 mislabelled, the `AnyAwaker` mutant missing | FIXED | R8 relabelled, R12 added (RED 4) |

Mutants (backup, mutate, run, restore, `cmp`; all restored identical): Slumber T1 `Double` drops the non-finite texts
(RED 8), T2 `Float` (6), T3 time keys not read as text (3), T4 any integer text for a time key (1), T5 `String`
takes a big integer (1), T6 `InstanceOfAwaker` (1), T7 `JsonPrimitive` (1), T8 the path rebuilt with the depth check
(1), T9 a lone surrogate kept (1), T10 `quoteKey` unfiltered (4), T11 `safeText` by UTF-16 unit (1). Karango (the
scalar-keys spec): K2 the walk one level deeper (1), K3 one level shallower (1), K4 the cursor hands the driver's
`BigInteger` on (1). Not mutated: skipping scalars in the search (behaviour-equivalent).

For the maintainer list (notes, no change): U+200C/U+200D (ZWNJ, ZWJ) are FORMAT characters and are replaced in
messages, which touches Persian and Indic text in a reason or key path; a Karango document written by another client
with an exact uint64 beyond `Long` is rounded to a Double by the cursor (decision 55 (1)).


## Strict gate F1 to F5, round 4 (rung 3, 2026-12-11)

Not clean: 1 MAJOR, found by all three charters and confirmed by the coordinator. The fixes go in one commit; round 5
waits for the maintainer (the fourth round without a clean one).

| # | Charter | Finding | Verdict | Change |
|---|---|---|---|---|
| S4-1 | all three | `ExactNumbers.toNumber` refuses `"NaN"`, `"Infinity"`, `"-Infinity"`: a `Number` field holding a non-finite value is written as a Double, ArangoDB stores the text, the document does not load. Master read it (`toDoubleOrNull`); decision 59 names `Double`, `Float` and `Any`, and decision 3 keeps a stored non-finite double readable. The round-3 ledger's "`Number` refuses them" was no decision | CONFIRMED | `toNumber` reads the three texts as the non-finite Double. `NumberCodecSpec` and C10 accept them; the both-backend `NonFiniteDoc` gains `n: Number`, raw text pinned (ArangoDB `"n":"NaN"`, MongoDB `{"$numberDouble": "NaN"}`). The round-3 row is corrected |
| R4-m1 | all three | a value class over `MpLocalTime`/`LocalTime` as a map key is not read from its integer text | CONFIRMED | `MapAwaker` unwraps value classes, at any depth, to find a time key; C11 case (`C11Slot(C11Time(MpLocalTime))`, `C11Opening(LocalTime)`) |
| NIT | impl | `exceptions.kt:37-39`: `recoverable = false` for an integer beyond `Long` only in free-form targets | CONFIRMED | KDoc names them: `Any`, the `JsonElement` family, `String`, an abstract scalar supertype |
| NIT | impl | `SlumberConfig.kt:24` over 160 characters | CONFIRMED | Rewrapped |
| NIT | impl | `FloatAwaker` keeps its own table | CONFIRMED | Reads `nonFiniteDoubles[data]?.toFloat()`; `nonFiniteFloats` removed |
| NIT | impl | the Karango walk-limit test does not read the result through a codec | CONFIRMED | It also awakes it through `Any` at maxDepth 3: read at the limit, refused one deeper |
| REST | coordinator | the REST side | handled on master (ULTRA-00381 amended) | none here |

Mutants (restored identical, `cmp`): U1 `toNumber` drops the texts: Slumber RED 5 (C10, `NumberAwakerSpec`), and on
the Karango spec RED 1 ("Cannot read root.n: expected Number, got String"); U2 no value-class unwrap: RED 1 (C11).

## Strict gate F1 to F5, round 5 (rung 3, 2026-12-11)

CLEAN in all three charters: the strict gate for F1 to F5 is passed. One MINOR batch follows in one commit, checked by
the coordinator's diff review.

| # | Charter | Finding | Verdict | Change |
|---|---|---|---|---|
| R5-m1 | security MINOR, domain and impl NIT | a time key's integer text is always handed over as a number: an app codec for `MpLocalTime`/`LocalTime` that reads digits as text breaks | CONFIRMED | `MapAwaker` offers the number first and, when the key awaker refuses it, the original text (in a fresh context). The simpler of the two options: checking for the built-in chain would unwrap the non-null and value-class wrappers. Residual: an app awaker that reads both a number and digit text gets the number. C11 case with a prepended module writing `"HHMM"` |
| R5-n1 | ledger | the round-3 NaN row is broken over two lines | FIXED | Joined |
| R5-n2 | impl | `number.kt` cites decision 59 for the non-finite texts | FIXED | "decision 3; strict round 4, S4-1" |
| R5-n3 | domain | proposed CHANGELOG: "an `Any` field" | FIXED | "a free-form position (`Any`, `Serializable`, `Comparable`, and elements and values of those types)" |
| R5-n4 | impl | "Awaking a X? must give null" in the primitive codec specs is stale | FIXED | "must throw too; only a null gives null", in the ten specs that carry it |
| R5-n5 | impl | `NumberAwakerSpec` lacks the text `"NaN"` | FIXED | `NumberAwakerNaNSpec`, checked by `isNaN` (`shouldBe` never equals NaN) |
| R5-n6 | domain | a `Map<JsonPrimitive, V>` with a numeric key round-trips in master's shape | NOTE | Not a regression; no fix |

Mutant (restored identical, `cmp`): V1 no retry with the text: RED (C11).

## Fix forward after the master merge, gate round 1 (rung 2, 2026-12-11)

Master went red after the merge (16 failures); 20efde917 fixed it forward. Its strict gate round 1 was NOT clean (2
MAJORs, ledger `ledger-340-fwd.md` of the coordinator). The batch, one commit on top:

| ID | Change |
|---|---|
| FW1-M1 | `AwakerException.constructorFailure`, set by `callConstructor`. `SlumberRestCodec.awakeBody` rethrows the cause when it is set and the cause is no `IllegalArgumentException`/`IllegalStateException`: a constructor's bug is a 500 again (ULTRA-00053). Not by cause type: CollectionAwaker and MapAwaker refuse client data with ClassCastException/NullPointerException causes |
| FW1-M2 | `AwakerException.unknownDiscriminator`, set by `PolymorphicAwaker` for a missing or unknown identifier. The REST answer says "the type discriminator is missing or unknown"; Slumber's line, with the known identifiers, goes to the log only. Slumber's message is unchanged (QUESTION 2 stays open) |
| MINORs | map arm specs (require under a map value, a map key, a map in a list, an escaped 64+ character key; trace free of the secret); `logs` dropped from `isThroughMap`; cause-rule comment; the `InvocationTargetException` fallback documented as for custom awakers; stale KDocs (awakeBody, the spec class, saas StackOverflowError prose, StoredAwakerSpec); the `StackOverflowError` arm of `OrgOwnedTypes.explain` kept as a defence; `CsrfSecretStartCheck` names the override idiom and what an unset variable does, pinned by a spec |

Mutants, each RED for the right reason and restored identical: FM1 (constructor arm never fires), FM1b (marker not
set in `callConstructor`), FM2 (discriminator arm dropped), FM2b (marker not set in `PolymorphicAwaker`), FM3 (the
require arm wins over the map arm), FM4 (`[key "` operand dropped).

**Proposed CHANGELOG entries:**

- `AwakerException.constructorFailure`: true when a constructor threw the failure (its `cause`). Funktor's REST codec
  answers a 500 for one that is no `IllegalArgumentException`/`IllegalStateException`.
- `AwakerException.unknownDiscriminator`: true when a polymorphic discriminator is missing or unknown. Funktor's REST
  codec answers fixed words for it; the known identifiers go to the log only.

### Fix forward, gate round 2 (rung 3, 2026-12-11)

CLEAN in all three charters (0 CRITICAL, 0 MAJOR); the gate is done. The MINOR batch, one commit:

| Finding | Change |
|---|---|
| arm order | specs: a constructor NPE under a map value propagates (500), a missing discriminator under a map value gives the map words; traces free of the secret |
| a cause that is not from a constructor | spec: a `SortedSet` of a non-Comparable type is a 400 with Slumber's line (a ClassCastException cause) |
| `isThroughMap` read the reason | reads the path, the message only without one; spec: a require text holding `["` gets the require words |
| marker lost | `MapAwaker`'s time-key retry rethrows a failure marked `constructorFailure`; spec with a value class over `MpLocalTime`. Known residual: inside a `Redacted` the marker is lost, as the redacted rejection carries no cause (P2C-4), so a constructor bug there is a 400 with Slumber's line; named in the `awakeBody` KDoc, maintainer question pooled |
| e2e | `ErrorDisclosureE2eSpec` (test and prod): a body whose `init` throws an NPE is a 500 with the generic text, an error id and nothing disclosed; a sealed body without `_type` is a 400 with the fixed words and nothing disclosed. The `awakeBody` KDoc says the bare cause reaches `ApiStatusPages` |
| CSRF wording | the placeholder message names an unset `CSRF_SECRET` under the override idiom, pinned; the bare `${?}` spec asserts the cause names `csrfSecret` |
| coordinator / pooled | CHANGELOG ULTRA-00387 csrf advice and the docs (coordinator, on master and in the DOCS follow-up); the discriminator 400 has no path and the two booleans against one kind (maintainer questions, pooled) |

Mutants, each RED and restored identical: GM1 (map arm above the constructor arm), GM2 (discriminator arm above the map
arm), GM3 (`e.constructorFailure &&` dropped), GM4 (`isThroughMap` reads the message again), GM5 (the time-key retry
drops the marker).

## History

- 2026-11-14: created on the maintainer's word ("plan the deep review of the slumber module next"); briefing by a
  read-only planning agent; not yet confirmed.
- 2026-11-29: ULTRA-00300 removed the input value from the `AwakerException` message (`Awaker.kt`); `input` stays
  a property. The briefing's point 2 bullet on the 8,192 characters describes the code before that.
- 2026-12-08: the maintainer started steps A and B ("Start A and B now, C after"), with the extra budget of the week.
  Decided for these steps: decision 1, the whole module in one pass; decision 12, round C blind, ULTRA-00163 merged in
  step D; decision 13, the benchmark as a tagged spec in `ultra/slumber` (no build change). Step C starts after A and
  B are merged, on that snapshot, at a reviewer level the maintainer picks then. The other decisions of section 6 come
  to the maintainer one at a time after step D, before any fix. A and B run in two worktrees, in parallel with the
  datetime track.
- 2026-12-08: IN PROGRESS.
- 2026-12-08: step A done on `wt/slumber-matrix` (section "Step A"): 1,470 characterization tests, 35
  mutants; merged to master as `a7753fe3`.
- 2026-12-08: step A review round 1 clean (no CRITICAL/MAJOR); four MINORs applied: JSON container type compared,
  comment wording, A-6 (BigDecimal/BigInteger) pinned, `Array<*>` pin for F1. Now 1,475 tests, 38 mutants.
- 2026-12-08: step B, the baseline benchmark spec (tagged, out of the normal run) and three runs; spread above 10 %
  for most rows on the shared machine, see "Step B: baseline".
- 2026-12-08: the maintainer decided "Compare back to back, 5 JVMs"; the procedure and `slumber_bench.py` are in
  "Step B: baseline".
- 2026-12-08: steps A and B merged (`a7753fe3`, `76bb0d42`). The maintainer chose the level of step C: "Fable high,
  as planned": 21 `reviewer-fable-high` runs, blind, on master `76bb0d42`.
- 2026-12-08: step C done (section "Step C"). 21 reports, every part has MAJORs; 15 clusters for step D. The Fable
  limit (resets Dec 11) stopped four runs; the maintainer chose "Finish C on Opus high" for them.
- 2026-12-08: C-1 confirmed and fixed ahead of step D (section "C-1 fast fix"); gate on Opus high, clean in round 1;
  merged `552130fc`. A Fable high second opinion is owed after Dec 11.
- 2026-12-08: step D run D1 (C-2, C-3, C-4, C-15, ULTRA-00163 section D) in "Step D ledger": 26 tests in four specs in
  `adjudication/`, four mutation samples, five decision questions.
- 2026-12-08: step D run D2 (C-5, C-6, ULTRA-00163 sections C and E) in "Step D ledger": 46 tests in two specs
  in `adjudication/`, two mutation samples, six decision questions.
- 2026-12-08: step D run D3 (C-7, C-8, C-9, ULTRA-00163 sections A and B) in "Step D ledger": 33 tests in three
  specs in `adjudication/` plus the tagged `AdjudicationProbeSpec`, four mutation samples, four decision questions.
- 2026-12-08: step D run D4 (C-10, C-11, C-12, C-13, ULTRA-00163 sections F, G, H, I) in "Step D ledger": 34 tests
  in four specs in `adjudication/` plus two tagged measurements, four mutation samples, fifteen decision questions.
- 2026-12-08: step D run D5 (C-14, leftovers, closing sweep) in "Step D ledger": 2 tests in `C14CallersSpec`,
  probes in `ultra/vault` and `funktor/rest` (deleted), one mutation sample, two decision questions. Step D closed: every
  step C ID and ULTRA-00163 row has a verdict; the summary at the top of the ledger lists 28 de-duplicated decision
  questions for step E and maps the decision-free confirmed defects to F1 to F8.
- 2026-12-08: step D closed (runs D1 to D5, merged `915fe3a3`); step E: the maintainer answered all 28 ledger
  decisions (section "Step E decisions"; 26 follows from 2).
- 2026-12-08: the maintainer chose "Wait for Fable": the fix batches F1 to F8 start on Dec 11 (after 12:00 Berlin)
  in plan order, every gate as written. Worktree `slumber-adjudicate` removed (merged).
- 2026-12-08: the maintainer: "go ahead with the impl now"; decisions 29 to 32 recorded; consumer tickets
  ULTRA-00381 to ULTRA-00384 created; fix batch F6 started on `wt/slumber-fixes`.
- 2026-12-08: fix batch F6 (primitives) on `wt/slumber-fixes` (section "Fix batch F6"): decisions 2, 3 (codec
  part) and 5 (awaker part) applied, 13 of 14 mutants RED (one equivalent), seven QUESTIONs; review gate pending.
- 2026-12-08: F6 gate round 1 not clean (3 MAJOR, 7 MINOR, all confirmed by probe and fixed); ledger, fixes,
  QUESTION 8 and 10 new mutants in section "Fix batch F6"; round 2 pending.
- 2026-12-09: F6 gate round 2 not clean (3 MAJOR against the exact-or-shortest rule, confirmed by probe); the
  maintainer decided 33 to 36 ("Nearest value" for Double and Float); F6 reworked, 8 new mutants RED; round 3 pending.
- 2026-12-09: F6 gate round 3 CLEAN (0 CRITICAL, 0 MAJOR); its MINORs fixed in one batch (R3-1 to R3-4, nit), one
  open question for the maintainer (non-finite map keys).
- 2026-12-09: fix batch F7 (datetime) on `wt/slumber-fixes` (section "Fix batch F7"): decisions 21 to 23
  and 25 to 28 applied, 14 of 15 mutants RED (one equivalent), three QUESTIONs; review gate pending.
- 2026-12-09: F7 gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); MINORs R1-1 to R1-3 fixed in one batch, QUESTION 4
  recorded; ledger in section "Fix batch F7".
- 2026-12-09: the maintainer answered the F7 QUESTIONs (decisions 37 to 40, in "Step E decisions"); 38 and 39
  implemented on `wt/slumber-fixes`, 2 mutants RED, reviewed with the next batch gate; 40 (a) added to the F5 row.
- 2026-12-09: ULTRA-00383 (reflection, `ReifiedKType`) implemented on `wt/slumber-fixes`, record in that ticket: an
  unresolved or star-projected parameter becomes its upper bound; P7A-3 b, P7C-8 and the reflection part of P7A-8
  fixed; P7A-3 a fixed on the reflection side, its Slumber marker re-labelled P1A-4 (F3); 3 mutants RED; IN REVIEW.
- 2026-12-09: ULTRA-00384 (ultra/common, kotlinx `RedactedSerializer`) implemented on `wt/slumber-fixes`, record in
  that ticket: the raw JSON token is checked, P2B-15 fixed and its C14 marker removed; non-JSON decoders refused;
  3 mutants RED; IN REVIEW.
- 2026-12-09: ULTRA-00384 gate round 1 CLEAN; maintainer decisions D1 (format-agnostic) and D2 (no input in inner
  errors) recorded and implemented there; P2B-15 row and the C-1 owed list updated; round 2 pending.
- 2026-12-09: ULTRA-00384 gate round 2 NOT clean (R2-1 MAJOR, contextual string-backed `T` on non-JSON formats);
  R2-1 to R2-5 fixed there; round 3 pending.
- 2026-12-09: fix batch F1 (concurrency and caching) on `wt/slumber-fixes` (section "Fix batch F1"): P1A-1, A4, A2,
  A5, A6, D6 fixed, decision 17 applied on the Slumber side (settles P2A-4, D3, D4, P7A-6, A3), the FastCache key
  contract documented; 8 of 9 mutants RED (one equivalent); two BLOCKED on ULTRA-00381, two QUESTIONs; strict gate
  on Dec 11.
- 2026-12-09: ULTRA-00384 gate round 3 NOT clean (R3-1 MAJOR); maintainer decision D3 "Guarding decoder" recorded
  and implemented there; P2B-15 row and C-1 owed list corrected to the true scope; round 4 pending.
- 2026-12-09: ULTRA-00384 gate round 4 CLEAN; MINOR batch applied there; QUESTION Q1 (format-specific serializers
  inside `Redacted` are a cost of D3) for the maintainer.
- 2026-12-09: fix batch F2 (hostile input, error content, JsonUtil) on `wt/slumber-fixes` (section "Fix batch F2"):
  decisions 4 (Slumber half), 5, 7, 8, 18 (cause), 33 (R3-4), 42 and 44 applied, one pass and `maxDepth` 256;
  33 mutants RED; four BLOCKED on ULTRA-00381/00382, five QUESTIONs; strict gate on Dec 11.
- 2026-12-09: fix batch F4 (polymorphism, with ULTRA-00154) on `wt/slumber-fixes` (section "Fix batch F4"): every ID
  of the F4 row fixed, decisions 1 (a), 2 (discriminator), 10, 12, 13, 14, 15, 16 and 45 applied; 22 mutants RED;
  three QUESTIONs, nothing BLOCKED; strict gate on Dec 11.
- 2026-12-10: fix batch F3 (data-class and value-class integrity, decision 1) on `wt/slumber-fixes` (section "Fix
  batch F3"): decisions 1, 9 and 41 applied in the engine and `DataClassAwaker`; P1A-4, D1, D2, D9, D10, D11, D13, D14,
  C4, P3B-16, P2A-13, P2A-15 and the awake side of P2A-12/P1A-11 fixed; 11 mutants RED; two BLOCKED (ULTRA-00383
  MINOR-3/4 in reflection, decision 11 on vault), three QUESTIONs; decision 51 recorded; standard gate pending.
- 2026-12-10: fix batch F5 (collections and dispatch) on `wt/slumber-fixes` (section "Fix batch F5"): every ID of the
  F5 row fixed but P4C-8 (QUESTION), plus D7 (added to the row); decisions 2 (d), 20, 40 (a) and 46 applied; 19
  mutants RED (one survivor closed by a new test); five QUESTIONs; codegen mirror for the codegen ticket; decision 52
  recorded; standard gate pending.
- 2026-12-10: codegen note for the decision 45 ticket recorded under decision 45 (F5 wire changes).
- 2026-12-10: fix batch F8 (API) on `wt/slumber-fixes` (section "Fix batch F8"): B1, P1A-9 (B2), P1A-15 (B3), B6, B9,
  B11, P6A-9, I3 DS2 and P1A-16 fixed (B8 was F2); decisions 18, 32 and 43 applied; 3 mutants RED plus a compile
  experiment; no consumer change needed; standard gate pending.
- 2026-12-10: F8 gate round 1 (rung 1) CLEAN in all three charters; MINOR batch applied (nested `awake(KClass)`
  checked, P6A-9 test widened, CHANGELOG entry moved to Breaking, three NITs); N5 and N6b RED, N6 equivalent.
- 2026-12-10: strict gate F1 to F5 round 1 (rung 2) NOT clean; batch applied: MAJOR A (one depth rule, JsonUtil
  counts as the engine), B (`RandomCacheStorage` result from the value in hand), C (both-backend scalar-key specs;
  MongoDB takes dotted keys), MINORs 1 to 8 and n4; decisions 53 (discriminator order, accept risk) and 54 (an
  integer beyond `Long` refused on read) recorded and 54 implemented; 19 mutants RED, M2e redundant (removed), MC1
  equivalent on Karango; six QUESTIONs for the maintainer. Round 2 at rung 3 next.
- 2026-12-10: strict gate F1 to F5 round 2 (rung 3) NOT clean (2 MAJORs); decisions 55 (big numbers: "Both"), 56
  (depth counts containers only) and 57 (fix all) recorded; all findings fixed, 12 mutants RED (K1 after one spec fix); QUESTION 7 added,
  QUESTION 5 still open with the experiment facts. Round 3 at rung 3 next.
- 2026-12-10: strict gate F1 to F5 round 3 (rung 3) NOT clean (2 MAJORs: time keys, NaN on ArangoDB); decisions 58
  (time keys read their integer text), 59 (`Double`/`Float` read the non-finite texts) and 60 (fix all) recorded;
  all findings fixed, 14 mutants RED; R8 relabelled, R12 added. Round 4 at rung 3 next.
- 2026-12-11: strict gate F1 to F5 round 4 (rung 3) NOT clean (1 MAJOR, S4-1: `Number` refused the non-finite
  texts); fixed with the value-class time key and four NITs; 2 mutants RED. Round 5 waits for the maintainer.
- 2026-12-11: strict gate F1 to F5 round 5 (rung 3) CLEAN in all three charters; the MINOR batch (time-key text retry,
  six ledger and spec NITs) applied in one commit.
- 2026-12-11: master red after the merge, fixed forward (20efde917); its gate round 1 NOT clean (FW1-M1, FW1-M2);
  both MAJORs and the MINORs fixed with two `AwakerException` markers, 6 mutants RED.
- 2026-12-11: fix forward gate round 2 (rung 3) CLEAN in all three charters; MINOR batch applied (arm-order and
  cause specs, `isThroughMap` on the path, time-key retry keeps the marker, two e2e cases, csrf wording); Redacted
  named as a known residual; 5 mutants RED.
- 2026-12-11: F1 to F8 merged into master (923aaed24) with ULTRA-00383 and ULTRA-00384; master red (16 failures, incident line), fixed forward through a strict gate (round 1 not clean, round 2 CLEAN) and merged (0ce76aa70); full suite 18,476/0. CHANGELOG written; DOCS follow-up ULTRA-00397. Open: QUESTIONs 2, 5, 6, 7; ULTRA-00381, ULTRA-00382.
