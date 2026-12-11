# ULTRA-00384: common: kotlinx RedactedSerializer checks the raw value

> **Status (2026-12-11): DONE.** Implemented on `wt/slumber-fixes`; round 1 CLEAN (D1, D2 followed), rounds 2 and 3 NOT clean (one MAJOR each), fixed; D3 "Guarding decoder" implemented; round 4 CLEAN, its MINOR batch applied (checked by the coordinator, no new gate). Merges with F3.
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

kotlinx's `RedactedSerializer` compares the DECODED inner value with the placeholder, Slumber the raw node; for a `Redacted<T>` with a string-backed `T` (e.g. a value class) kotlinx accepts the placeholder. Confirmed in ULTRA-00340 (P2B-15, run D5). No in-repo `Redacted` other than `Redacted<String>` today.

## Decide before implementing

Decided by the maintainer in ULTRA-00340 "Step E decisions" (numbers below). Independent; can run any time.

## The work

- Compare the raw token before delegating to the inner serializer (e.g. `JsonDecoder.decodeJsonElement()` on JSON; a sensible equivalent for other formats), or narrow the KDoc claim "deliberately equivalent".
- Remove the `knownDefect` marker for P2B-15 in the Slumber adjudication specs once green.

## Acceptance

- [x] Each item fixed or recorded as not done with a reason; a failing-then-green test per item (mutation-checked).
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5. (Suites green after
  round 3 fixes; gate round 4 pending.)
- [x] CHANGELOG entry proposed for behaviour changes.

## Maintainer decisions

- **D1 (2026-12-09, on the round-1 QUESTION): "Format-agnostic"** instead of refusing non-JSON decoders. Every
  kotlinx format reads. If `inner.descriptor` is STRING-kinded or inline over STRING, read `decodeString()` (through
  `decodeInline` for a value class), refuse the placeholder, then hand the string to `inner` through a minimal
  one-value decoder. JSON may keep the raw-token path (the lenient unquoted placeholder stays refused). Any other `T`
  decodes normally. Writing unchanged.
- **D2 (2026-12-09, maintainer and a security MINOR):** an inner decode error never quotes the input: a
  `SerializationException` or `IllegalArgumentException` from the inner decode is rethrown as a
  `SerializationException` with a fixed message and no cause. (Widened in round 2 to any `Exception`, R2-2; a
  `MissingFieldException` keeps its names, R2-3 and round 3 M2.)
- **D3 (2026-12-09, after the second unclean round, R3-1): "Guarding decoder".** Stop deciding by descriptor on
  non-JSON formats: decode EVERY `T` through a thin decoder that delegates to the real one but refuses the placeholder
  from `decodeString()`, wraps itself around `decodeInline` (any depth), and runs `decodeSerializableValue` and
  `decodeNullableSerializableValue` as `deserializer.deserialize(this)` so contextual fallback and re-dispatch stay
  guarded; `beginStructure`, `decodeNotNullMark` and `decodeNull` delegate unguarded. Remove machinery the guard makes
  redundant; keep the JSON raw-token path; one decoded-value check after every branch, JSON included.

## Implementation notes

`ultra/common/src/commonMain/kotlin/model/Redacted.kt`, `RedactedSerializer.deserialize` (as of round 3, D3):

- JSON (`JsonDecoder`): reads the raw token with `decodeJsonElement()` and refuses a `JsonPrimitive` whose content is
  `Redacted.PLACEHOLDER` BEFORE the inner serializer sees it; then `decoder.json.decodeFromJsonElement(inner, raw)`,
  so the caller's `Json` configuration still applies (array polymorphism included, pinned by a test). `isString` is
  deliberately not required: a lenient `Json` reads the unquoted token as a non-string primitive that a String `T`
  accepts.
- Other formats: `inner.deserialize(PlaceholderGuard(decoder))`. The guard is `Decoder by delegate` with four
  overrides: `decodeString()` refuses the placeholder; `decodeInline` wraps the delegate's inline decoder in a new
  guard (any depth); `decodeSerializableValue` and `decodeNullableSerializableValue` run the deserializer against the
  guard, so a `ContextualSerializer` (registered, unregistered with its `@Serializable` fallback, generic provider) and
  any re-dispatch stay guarded. `beginStructure`, `decodeNotNullMark` and `decodeNull` delegate unguarded.
- Scope: the guard refuses the placeholder wherever it is the value itself or reached through value classes and
  nested or contextual serializers that read with `decodeString()`. It does NOT look into a structured `T`: a String
  FIELD of `T` that holds the placeholder is accepted (pinned by a test; a nested `Redacted` field guards itself).
- After either path ONE decoded-value check: `value == Redacted.PLACEHOLDER` throws. It covers what neither path sees,
  e.g. a `JsonTransformingSerializer` that pulls the placeholder out of an object, or a polymorphic `Any`.
- Removed (D3, "simpler"): `isStringBacked`, `readString`, contextual resolution and `OneStringDecoder`. With them the
  round-2 crash on a generic contextual provider is gone (round 3 M1: no contextual lookup remains; tested).
- D2: both inner decodes run in `decodeInner`. The guard's own refusal (a private `PlaceholderReadException`) passes
  through unchanged, so a placeholder refused by a NESTED `Redacted` keeps its message. A `MissingFieldException` is
  rethrown as `MissingFieldException(missingFields, inner.descriptor.serialName)`: names only, subtype kept, JSON can
  add its path (round 3 M2). Any other `Exception` becomes `SerializationException` "A Redacted value could not be read
  as <serialName>. The input is not shown." with no cause. Errors outside the inner decode (malformed JSON in
  `decodeJsonElement`) are the format's own.
- Cost of D3 (round 4 M1; by reading, not run: none of these formats is a dependency here): outside JSON, `inner`
  sees the wrapper, not the format's own decoder. A serializer that casts to the format's decoder type fails there,
  even at the top level: kotlinx-hocon `HoconDecoder` serializers (`JavaDurationSerializer`,
  `ConfigMemorySizeSerializer`, a nested `Config`), kaml `YamlInput`, `CborDecoder`. A format's special reading of a
  value reached through a value class or a contextual serializer is lost, because the guard's
  `decodeSerializableValue` runs the plain serializer: HOCON duration syntax and polymorphism, cbor/protobuf
  `ByteArray`. A field of a structured `T` keeps the format's reading (`beginStructure` is not wrapped). The error is
  masked (D2). Open as a QUESTION for the maintainer below.
- Dependencies: commonMain `kotlinx-serialization-json` (JSON path); commonTest `Deps.KotlinX.serialization_properties`,
  a new constant in `buildSrc/src/main/kotlin/Deps.kt` built from `serialization_version` (round 3 M5).
- KDoc (round 4 M1, M4, M5): "JSON and formats whose serializers need only the plain `Decoder` API read"; the
  wrapper cost; no format names for the outer `STRING` descriptor caveat (unmeasured). `decodeInner` KDoc states what
  passes. Earlier: states the true scope (the value itself, value classes, nested and contextual serializers; not the fields of a
  structured `T`), the decoded check, D2 and the `MissingFieldException` rule. "Deliberately equivalent" is narrowed to
  the raw node comparison.

Items:

| ID | Result |
|---|---|
| P2B-15 | FIXED. `Redacted<C14Email>` (string-backed custom serializer) and `Redacted<Email>` (value class) refuse the placeholder, on JSON and on non-JSON formats; the C14 `knownDefect("P2B-15")` marker and its `// Today:` pin removed, the assertion kept; real values still read on both sides |
| D1 | DONE, then reshaped by D3: non-JSON formats read |
| D2 | DONE: inner errors carry a fixed message, no input, no cause; `MissingFieldException` keeps names only |
| D3 | DONE: guarding decoder; descriptor machinery removed; one decoded check after every branch |

## Review record: the LEDGER

Round 1 (blind, on `118a1a08`): CLEAN, 0 CRITICAL, 0 MAJOR. Entries as relayed by the coordinator.

| ID | Severity | Finding | Disposition |
|---|---|---|---|
| R1-Q | QUESTION | Refusing every non-JSON decoder is a behaviour choice the maintainer should make | ANSWERED: D1 "Format-agnostic", implemented |
| R1-S | MINOR (security) | An inner decode error can quote the input (the secret) in its message or cause | FIXED by D2; test and mutant M5 |
| R1-M1 | MINOR | KDoc should name HOCON and YAML; the ticket's "only option" sentence is wrong | FIXED (KDoc, "Superseded" note above) |
| R1-M2 | MINOR | commonTest `serialization_json` is redundant once commonMain has it | FIXED (test entry removed) |

Round 2 (two phases, on `3af513b25`): NOT clean, 1 MAJOR (security and implementation charters; the domain charter
rated it MINOR). Entries as relayed by the coordinator; R1 entries settled, none reopened.

| ID | Severity | Finding | Disposition |
|---|---|---|---|
| R2-1 | MAJOR | A contextual string-backed `T` skips the check on non-JSON formats: `ContextualSerializer`'s descriptor kind is `SerialKind.CONTEXTUAL`, so `Redacted<@Contextual ApiToken>` takes the else branch and reads the placeholder | FIXED within D1 (the resolved descriptor is STRING): contextual resolved in `isStringBacked` and per inline layer; decoded check put back in the else branch. Tests RED under mutants Md and Mc |
| R2-2 | MINOR | `decodeInner` misses non-IAE exceptions, e.g. `IllegalStateException` from a value-class `init` `check` | FIXED (coordinator decision, within D2): catch `Exception`; test with `Checked`; mutant Me |
| R2-3 | MINOR | Dropping the cause loses which field is missing | FIXED (coordinator decision): `MissingFieldException.missingFields` names appended, nothing else; mutant Mf |
| R2-4 | MINOR | No test through a real tag-based format; toy decoder cannot express null | FIXED: `kotlinx-serialization-properties` 1.11.0 in commonTest; Properties tests for every shape and the placeholder in each string-backed position; toy decoder supports null; mutants Ma to Md |
| R2-5 | MINOR | CHANGELOG silent on who now fails; over-claims in KDoc and ticket; redundant overrides | FIXED: CHANGELOG Breaking lines, KDoc and notes narrowed to the descriptor-based scope, `decodeNull`/`decodeInline` overrides removed |

Round 3 (two phases, on `325be8c52`): NOT clean, 1 MAJOR (security and domain charters; implementation rated it
MINOR). Second unclean round: the maintainer decided D3. Entries as relayed by the coordinator; earlier entries
settled, none reopened.

| ID | Severity | Finding | Disposition |
|---|---|---|---|
| R3-1 | MAJOR | An unregistered `@Contextual X` with `X` `@Serializable` (`Redacted<@Contextual ApiKey>`) falls back to `X.serializer()`; the descriptor stays CONTEXTUAL, the else branch reads `ApiKey("***redacted***")` on non-JSON formats | FIXED by D3 (guarding decoder). Test RED on the round-2 code (mutant G0) |
| R3-M1 | MINOR | A generic contextual provider crashes the contextual lookup | FIXED: no lookup remains (D3); test, RED on the round-2 code |
| R3-M2 | MINOR | A missing field should stay a `MissingFieldException` (names only) | FIXED; mutant G6 |
| R3-M3 | MINOR | No D2 test on the non-JSON path | FIXED: Properties `Redacted<Int>` from `s3cret` and a missing field in `Redacted<Inner>`; mutant G5 |
| R3-M4 | MINOR | CHANGELOG: JSON polymorphism loses the array form; HOCON `Duration`/`ConfigMemorySize`; over-claims | PARTLY REFUTED: the array form still reads (`useArrayPolymorphism = true`, same as master `4831c128`, measured; now pinned by a test), so no CHANGELOG line. HOCON stated by reading (notes above, CHANGELOG). Over-claims corrected in KDoc, ticket and ULTRA-00340 |
| R3-M5 | MINOR | `serialization_properties` belongs in `Deps.kt` | FIXED |
| R3-M6 | MINOR | Acceptance line stale | FIXED |

Round 4 (two phases, on `8b54dbc6d`): CLEAN in all three charters (0 CRITICAL, 0 MAJOR). MINORs applied as one batch,
checked by the coordinator without a new gate. Entries as relayed by the coordinator.

| ID | Severity | Finding | Disposition |
|---|---|---|---|
| R4-M1 | MINOR (all three) | The HOCON-only Breaking line is too narrow: a wrapper decoder breaks format-specific serializers in general | FIXED: general Breaking line, ticket notes, KDoc narrowed; D3 kept; QUESTION Q1 for the maintainer |
| R4-M2 | MINOR (security) | Security line over-claims: syntax errors are the format's own | FIXED: CHANGELOG Security line narrowed |
| R4-M3 | MINOR (impl, domain) | Missing tests: `decodeNullableSerializableValue` route, a leaky `MissingFieldException`, the non-JSON decoded check; two over-claiming test names | FIXED: three tests, mutants G7, Gb1, Gb2, G4n RED; tests renamed |
| R4-M4 | MINOR (impl) | `decodeInner` KDoc | FIXED |
| R4-M5 | MINOR (domain) | KDoc "(protobuf, cbor) ... breaks" unmeasured | FIXED: format names dropped |

## QUESTIONs for the maintainer

- **Q1 (round 4 M1): format-specific serializers inside `Redacted` are a cost of D3.** Outside JSON the inner
  serializer sees the guarding wrapper, so a serializer that needs the format's own decoder type (kotlinx-hocon
  `JavaDurationSerializer`, `ConfigMemorySizeSerializer`, a nested `Config`; kaml `YamlInput`; `CborDecoder`) fails,
  even at the top level, and special readings through value classes or contextual serializers are lost. D3 is kept
  as decided (no wrapper around the strategy instead of the decoder). Nothing in the repo uses these formats today.

## Test evidence

Round 4 MINOR batch: `:ultra:common:jvmTest` 413 tests, `:ultra:common:jsTest` (jsBrowserTest) 227 (1 skipped,
`WeakReferenceSpec`), 0 failures, 0 errors; `RedactedSpec` 33 on each. Round 4 mutants, on 33 tests:

| Mutant | Result |
|---|---|
| G7: guard's `decodeNullableSerializableValue` override removed | RED, 1 of 33: "a custom serializer reading through decodeNullableSerializableValue is guarded" |
| Gb1: `MissingFieldException` rethrown as is (`throw e`) | RED, 1 of 33: "a MissingFieldException from the inner serializer keeps only its field names" |
| Gb2: rethrown with the original message | RED, 1 of 33: same test |
| G4n: the decoded check limited to JSON | RED, 1 of 33: "the decoded check on a non-JSON format: a String read inside a structure is refused" |

The leaky `MissingFieldException` uses the `(missingFields, message, cause)` constructor, deprecated at error level;
the test suppresses that to build the case a format or hand-written serializer may still produce.

Round 3 fixes: suites via `console/wt-gradle.sh`, counts from the XML (2026-12-09), all green:

| Task | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `:ultra:common:jvmTest` | 410 | 0 | 0 | 0 |
| `:ultra:common:jsTest` (jsBrowserTest) | 224 | 0 | 0 | 1 (`WeakReferenceSpec`, unrelated) |
| `:ultra:slumber:jvmTest` | 3048 | 0 | 0 | 0 |

The slumber run includes the F1 implementer's uncommitted `ultra/slumber` changes in the same worktree. Earlier
rounds: round 2 common 403 / 217, slumber 3048; after D1 and D2 also `:ultra:vault:jvmTest` 398,
`:karango:core:test` 1714, `:monko:core:test` 440, `:funktor:rest:jvmTest` 134, `:funktor:core:jvmTest` 789
(2 skipped), all green.

`RedactedSpec` (30 tests, JVM and JS) covers: the JSON raw token (value class, tree decoder, lenient unquoted); a
non-JSON toy decoder (`String`, value class, custom string serializer, `String?` and null, a lying class descriptor
that reads `decodeString()`); `InlineAwareDecoder` (the inline layer is a distinct decoder); contextual registered,
unregistered with `@Serializable` fallback (also through Properties), inside a value-class layer (`TokenBox`), generic
provider; Properties for every shape and the placeholder in each of seven string-backed positions; a structured `T`
whose String field holds the placeholder is accepted; the decoded check after the JSON path
(`JsonTransformingSerializer`); polymorphism with discriminator and array form; D2 on JSON and Properties
(`Int`, `require`, `init` `check`, missing field as `MissingFieldException` with names only).

Mutants (`cp` backup, mutate, `:ultra:common:jvmTest`, restore, `cmp`), counts from the XML. Round 3, on 29 tests:

| Mutant | Result |
|---|---|
| G0: the round-2 `Redacted.kt` (`325be8c52`) | RED, 4 of 29: unregistered contextual, generic provider, `MissingFieldException`, decoded check after JSON |
| G1: guard's `decodeString` check removed | RED, 7 of 29 (toy decoder, contextual x4, Properties, inline layers) |
| G2: `decodeInline` returns the unwrapped delegate | RED, 5 of 29 |
| G3: `decodeSerializableValue` not routed through the guard | RED, 6 of 29 (every contextual test, Properties, inline layers) |
| G4: the after-branch decoded check removed | RED, 1 of 29: the `JsonTransformingSerializer` test |
| G5: `decodeInner` dropped on the non-JSON path | RED, 2 of 29: D2 tests (toy decoder, Properties) |
| G6: `MissingFieldException` rethrown as a plain `SerializationException` | RED, 2 of 29 |

Earlier rounds (machinery since removed by D3; kept as the record):

| Mutant | Result |
|---|---|
| M1: JSON path compares the decoded value instead of the raw token | RED, 1 of 15: "a string-backed T (value class) refuses the placeholder" |
| M2: require `raw.isString` | RED, 1 of 15: "a lenient Json refuses the UNQUOTED placeholder" |
| M3 (round 0, obsolete with D1): non-JSON falls back to `inner.deserialize` | was RED, 1 of 13 |
| M4: drop the placeholder check on the non-JSON path | RED, 1 of 15: "a non-JSON format refuses the placeholder for a string-backed T" |
| M5: let the inner error through with its message and cause | RED, 1 of 15: "an inner decode error never quotes the input" |
| Ma: delete the null arm in `readString` | RED, 1 of 22: "a null for a nullable string-backed T" |
| Mb: replace the per-layer `decodeInline` with a direct `decodeString` | SURVIVED on 22 tests: equivalent for every decoder in them (`AbstractDecoder` and Properties' tagged decoder return themselves from `decodeInline`). Added `InlineAwareDecoder` and its test; then RED, 1 of 23 |
| Mc: remove the else-branch decoded check | RED, 1 of 22: "any other T: the decoded value is compared" |
| Md: remove contextual resolution | RED, 1 of 22: "a contextual string-backed T on a non-JSON format" |
| Me: catch only `SerializationException` (no `Exception`) | RED, 2 of 22: the D2 test (`require` on the non-JSON path) and the R2-2 `init` `check` test |
| Mf: drop the missing field names | RED, 1 of 22: "a missing field is named" |

## Proposed CHANGELOG

- Fixes: the kotlinx `RedactedSerializer` refuses `Redacted.PLACEHOLDER` as Slumber does, on every kotlinx format:
  on JSON it checks the raw token (quoted or, for a lenient `Json`, unquoted); on other formats the inner value is
  read through a guarding decoder that refuses the placeholder from `decodeString()`, through value classes and
  nested or contextual serializers. A string-backed `T` (a value class, a custom or contextual string serializer) no
  longer reads the placeholder back as a real value. The decoded value is also compared. Not covered: a String field
  inside a structured `T` (a nested `Redacted` field guards itself).
- Security: an error of the inner serializer of a `Redacted` (type or validation) no longer quotes the input; it is
  a `SerializationException` with a fixed message and no cause, and a missing field stays a `MissingFieldException`
  that names the fields only. Syntax errors are the format's own and may still quote the document (as before).
- Breaking: errors from the inner value lose their subtype and detail (code catching `JsonDecodingException` or
  another subtype gets a plain `SerializationException`), except `MissingFieldException`, which keeps its subtype
  and the field names.
- Breaking: on formats other than JSON, a `T` inside a `Redacted` is read through a wrapper decoder: a serializer that
  needs the format's own decoder type (kotlinx-hocon `HoconDecoder` serializers such as `JavaDurationSerializer`,
  `ConfigMemorySizeSerializer` or a nested `Config`; kaml `YamlInput`; `CborDecoder`) fails there, even at the top
  level, and a format's special reading of a value reached through a value class or a contextual serializer is lost
  (HOCON duration syntax and polymorphism, cbor/protobuf `ByteArray`). The error is masked (D2).
- `ultra:common` depends on `kotlinx-serialization-json` at runtime (was test-only).

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P2B-15 fixed, C14 marker removed); 3 mutants RED; IN REVIEW.
- 2026-12-09: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); the maintainer decided D1 (format-agnostic) and D2 (inner
  errors never quote the input); implemented with R1-M1 and R1-M2; 4 mutants RED; round 2 pending.
- 2026-12-09: gate round 2 NOT clean (R2-1 MAJOR: contextual string-backed `T` on non-JSON formats); R2-1 to R2-5
  fixed, ledger in "Review record"; 10 mutants RED (Mb after a new test); round 3 pending.
- 2026-12-09: gate round 3 NOT clean (R3-1 MAJOR, unregistered contextual fallback); the maintainer decided D3
  "Guarding decoder"; implemented, descriptor machinery removed, R3-M1 to M6 done (M4 partly refuted, measured);
  7 mutants RED; round 4 pending.
- 2026-12-09: gate round 4 CLEAN (all three charters); MINOR batch R4-M1 to M5 applied (general Breaking line,
  Security line narrowed, 3 tests, 4 mutants RED, KDoc); QUESTION Q1 for the maintainer. Merges with F3.
- 2026-12-11: DONE.
- 2026-12-11: merged into master (923aaed24 with ULTRA-00340); master suite green after the fix forward (0ce76aa70): 41 modules, 18,476 tests, 0 failures. CHANGELOG written. DOCS follow-up ULTRA-00397.
