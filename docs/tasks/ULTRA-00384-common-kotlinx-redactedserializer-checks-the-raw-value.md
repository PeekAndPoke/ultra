# ULTRA-00384: common: kotlinx RedactedSerializer checks the raw value

> **Status (2026-12-09): IN REVIEW.** Implemented on `wt/slumber-fixes`; gate round 1 CLEAN, decisions D1 and D2
> implemented; round 2 NOT clean (R2-1 MAJOR), R2-1 to R2-5 fixed; round 3 pending.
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
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5. (Suites green; gate round 2 pending.)
- [x] CHANGELOG entry proposed for behaviour changes.

## Maintainer decisions

- **D1 (2026-12-09, on the round-1 QUESTION): "Format-agnostic"** instead of refusing non-JSON decoders. Every
  kotlinx format reads. If `inner.descriptor` is STRING-kinded or inline over STRING, read `decodeString()` (through
  `decodeInline` for a value class), refuse the placeholder, then hand the string to `inner` through a minimal
  one-value decoder. JSON may keep the raw-token path (the lenient unquoted placeholder stays refused). Any other `T`
  decodes normally. Writing unchanged.
- **D2 (2026-12-09, maintainer and a security MINOR):** an inner decode error never quotes the input: a
  `SerializationException` or `IllegalArgumentException` from the inner decode is rethrown as a
  `SerializationException` with a fixed message and no cause.

## Implementation notes

`ultra/common/src/commonMain/kotlin/model/Redacted.kt`, `RedactedSerializer.deserialize`:

- JSON (`JsonDecoder`): reads the raw token with `decodeJsonElement()` and refuses a `JsonPrimitive` whose content is
  `Redacted.PLACEHOLDER` BEFORE the inner serializer sees it; then `decoder.json.decodeFromJsonElement(inner, raw)`,
  so the caller's `Json` configuration still applies. `isString` is deliberately not required: a lenient `Json` reads
  the unquoted token `***redacted***` as a non-string primitive that a String `T` accepts. A JSON number, boolean or
  null can never have that content.
- Other formats, string-backed `T` (D1): the descriptor kind is STRING, or it is inline over a string-backed
  descriptor (nested value classes too); a `SerialKind.CONTEXTUAL` descriptor is first resolved through
  `decoder.serializersModule.getContextualDescriptor`, at the top and in every inline layer (round 2, R2-1). The
  string is read through one `decodeInline` per value-class layer, checked against the placeholder, then handed to
  `inner` by a private `OneStringDecoder` (`decodeString` returns it, `decodeNotNullMark` says whether it is null;
  `decodeInline` and `decodeNull` are `AbstractDecoder`'s defaults; same `serializersModule`). A nullable `T`
  (`String?`, a nullable value class) is covered: a nullable descriptor reports its original's kind and inline-ness,
  and `decodeNotNullMark` is consulted first.
- Scope of that branch: it decides by the DESCRIPTOR. A custom serializer with a STRING descriptor must read with
  `decodeString()`; one that reads anything else fails on non-JSON formats now (CHANGELOG). A contextual type with no
  registration in the module, or a polymorphic `T`, is not recognised as string-backed.
- Other formats, any other `T`: `inner.deserialize(decoder)`, then the decoded value is compared with the placeholder
  (put back in round 2, R2-1; master had it). That catches a `T` the descriptor does not reveal but that yields a
  plain String (a polymorphic `Any`, an unregistered contextual String). A placeholder cannot decode into a number,
  boolean or structure, so for those the check is a no-op.
- D2: both inner decodes run inside `decodeInner`, which turns ANY `Exception` (round 2, R2-2: an `init` `check`
  throws `IllegalStateException`; `deserialize` does not suspend) into a `SerializationException` "A Redacted value
  could not be read as <serialName>. The input is not shown." with no cause. For a `MissingFieldException` the
  missing field NAMES are appended (round 2, R2-3); nothing else from the cause. Errors outside the inner decode
  (malformed JSON in `decodeJsonElement`) are the format's own and unchanged. Side effect: a placeholder refused by a
  NESTED `Redacted` inside a structured `T` now surfaces as this generic message (still a `SerializationException`).
- Dependencies (round 1 M2): commonMain depends on `kotlinx-serialization-json` (implementation; needed by the JSON
  path); the now redundant commonTest entry is removed. Same artifact and version the repo already uses.
- KDoc (round 1 M1): names JSON, HOCON and YAML as read paths, keeps the warning that a format driving decoding from
  the outer descriptor (protobuf, cbor) breaks on a structured `T`, and states D2. "Deliberately equivalent" is true:
  Slumber `RedactedAwaker` compares the raw node with the placeholder, kotlinx the raw token or raw string.
- Superseded: the first version refused every non-JSON decoder, reasoning that the decoded comparison was "the only
  option" without a raw token. That was wrong (round 1 M1): `decodeString()` IS the raw token for a string-backed
  `T`, which is exactly the case P2B-15 is about. D1 replaced it.

Items:

| ID | Result |
|---|---|
| P2B-15 | FIXED. `Redacted<C14Email>` (string-backed custom serializer) and `Redacted<Email>` (value class) refuse the placeholder, on JSON and on a non-JSON decoder; the C14 `knownDefect("P2B-15")` marker and its `// Today:` pin removed, the assertion kept; real values still read on both sides |
| D1 | DONE: non-JSON formats read; placeholder refused for String, value class, custom string serializer and `String?` |
| D2 | DONE: inner errors carry a fixed message, no input, no cause; only missing field names kept |
| R2-1 | FIXED: contextual descriptors resolved; decoded check back in the else branch |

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

## Test evidence

Round 2 fixes: suites via `console/wt-gradle.sh`, counts from the XML (2026-12-09), all green:

| Task | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `:ultra:common:jvmTest` | 403 | 0 | 0 | 0 |
| `:ultra:common:jsTest` (jsBrowserTest) | 217 | 0 | 0 | 1 (`WeakReferenceSpec`, unrelated) |
| `:ultra:slumber:jvmTest` | 3048 | 0 | 0 | 0 |

The slumber run includes the F1 implementer's uncommitted `ultra/slumber` changes in the same worktree.

After D1 and D2 (round 1 fixes), counts from the XML:

| Task | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `:ultra:common:jvmTest` | 395 | 0 | 0 | 0 |
| `:ultra:common:jsTest` (jsBrowserTest) | 209 | 0 | 0 | 1 (`WeakReferenceSpec`, unrelated) |
| `:ultra:slumber:jvmTest` | 3044 | 0 | 0 | 0 |
| `:ultra:vault:jvmTest` | 398 | 0 | 0 | 0 |
| `:karango:core:test` | 1714 | 0 | 0 | 0 |
| `:monko:core:test` | 440 | 0 | 0 | 0 |
| `:funktor:rest:jvmTest` | 134 | 0 | 0 | 0 |
| `:funktor:core:jvmTest` | 789 | 0 | 0 | 2 |

`RedactedSpec` (23 tests, JVM and JS): value class refuses the placeholder (string and tree decoder) and reads a real
value; lenient `Json` refuses the unquoted placeholder; a non-JSON toy decoder reads a real value, a null for
`String?`, and refuses the placeholder for `String`, a value class, a custom string serializer and `String?`; a
contextual `ApiToken` with a module reads and refuses; a `T` with a non-STRING descriptor that yields a String is
caught by the decoded check; a decoder whose inline layer is a different decoder (`InlineAwareDecoder`) reads one
and two value-class layers; Properties (a real tag-based format) reads `Redacted<String>`, a value class, a nullable
value class, a value class over a value class, `List<Redacted<Email>>`, `Redacted<Inner>` (structured, else branch),
`Redacted<String?>?` absent and present, `Redacted<String?>` with a default, and refuses the placeholder in each of
the seven string-backed positions; inner errors (`Int` from `"s3cret"`, a `require`, an `init` `check`) do not quote
the input and have no cause; a missing field is named without its sibling's value.

webq could not confirm the newest `kotlinx-serialization-properties` release (two asks blocked, `chamber_error`);
1.11.0 was taken because it must match `serialization_core` 1.11.0 in `Deps.kt`, and Gradle resolved it. The
coordinate is written in `ultra/common/build.gradle.kts`; a `Deps.kt` constant would be the usual home (outside this
track).

Mutants (`cp` backup, mutate, `:ultra:common:jvmTest`, restore, `cmp`), counts from the XML, each RED for the
intended test:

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

- Fixes: the kotlinx `RedactedSerializer` refuses `Redacted.PLACEHOLDER` as Slumber does: it checks the raw input
  (the JSON token on JSON; on other formats the string read for a `T` whose descriptor is STRING or a value class
  over one, contextual descriptors resolved) instead of only the decoded value, so a string-backed `T` (a value
  class, a custom or contextual string serializer) no longer reads the placeholder back as a real value. A lenient
  `Json` refuses the unquoted placeholder too. Any other `T` keeps the decoded comparison.
- Security: an error while reading the inner value of a `Redacted` no longer quotes the input; it is a
  `SerializationException` with a fixed message and no cause, naming only missing fields.
- Breaking: on non-JSON formats a custom serializer with a STRING descriptor that reads anything but
  `decodeString()` now fails.
- Breaking: errors from the inner value lose their subtype and detail: code catching `MissingFieldException` or
  `JsonDecodingException` by subtype now gets a plain `SerializationException`; only missing field names remain.
- `ultra:common` depends on `kotlinx-serialization-json` at runtime (was test-only).

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P2B-15 fixed, C14 marker removed); 3 mutants RED; IN REVIEW.
- 2026-12-09: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); the maintainer decided D1 (format-agnostic) and D2 (inner
  errors never quote the input); implemented with R1-M1 and R1-M2; 4 mutants RED; round 2 pending.
- 2026-12-09: gate round 2 NOT clean (R2-1 MAJOR: contextual string-backed `T` on non-JSON formats); R2-1 to R2-5
  fixed, ledger in "Review record"; 10 mutants RED (Mb after a new test); round 3 pending.
