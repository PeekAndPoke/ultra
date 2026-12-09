# ULTRA-00384: common: kotlinx RedactedSerializer checks the raw value

> **Status (2026-12-09): IN REVIEW.** Implemented on `wt/slumber-fixes`; gate round 1 CLEAN, then decisions D1 and D2
> implemented; round 2 pending.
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
  descriptor (nested value classes too). The string is read through one `decodeInline` per value-class layer, checked
  against the placeholder, then handed to `inner` by a private `OneStringDecoder` (`decodeString` returns it,
  `decodeInline` returns itself, same `serializersModule`). A nullable `T` (`String?`, a nullable value class) is
  covered: a nullable descriptor reports its original's kind and inline-ness, `decodeNotNullMark` is consulted first,
  and the one-value decoder answers null for a null.
- Other formats, any other `T`: `inner.deserialize(decoder)` directly. No decoded comparison: a placeholder cannot
  decode into a number, boolean or structure, and every string-backed shape takes the branch above.
- D2: both inner decodes run inside `decodeInner`, which turns a `SerializationException` or
  `IllegalArgumentException` into a `SerializationException` "A Redacted value could not be read as <serialName>. The
  input is not shown." with no cause. Errors outside the inner decode (malformed JSON in `decodeJsonElement`) are the
  format's own and unchanged.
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
| D2 | DONE: inner errors carry a fixed message, no input, no cause |

## Review record: the LEDGER

Round 1 (blind, on `118a1a08`): CLEAN, 0 CRITICAL, 0 MAJOR. Entries as relayed by the coordinator.

| ID | Severity | Finding | Disposition |
|---|---|---|---|
| R1-Q | QUESTION | Refusing every non-JSON decoder is a behaviour choice the maintainer should make | ANSWERED: D1 "Format-agnostic", implemented |
| R1-S | MINOR (security) | An inner decode error can quote the input (the secret) in its message or cause | FIXED by D2; test and mutant M5 |
| R1-M1 | MINOR | KDoc should name HOCON and YAML; the ticket's "only option" sentence is wrong | FIXED (KDoc, "Superseded" note above) |
| R1-M2 | MINOR | commonTest `serialization_json` is redundant once commonMain has it | FIXED (test entry removed) |

## Test evidence

Suites via `console/wt-gradle.sh`, one after another, counts from the XML (2026-12-09, after D1 and D2), all green:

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

`RedactedSpec` (15 tests, JVM and JS): value class refuses the placeholder (string and tree decoder) and reads a real
value; lenient `Json` refuses the unquoted placeholder (with a guard that lenient reads `abc`); a non-JSON decoder
(an `AbstractDecoder` in the spec) reads a real value and refuses the placeholder for `String`, a value class, a
custom string serializer and `String?`; an inner error does not quote `s3cret` and has no cause, on JSON
(`Int` from `"s3cret"`) and on the non-JSON path.

Mutants (`cp` backup, mutate, `:ultra:common:jvmTest`, restore, `cmp`), counts from the XML, each RED for exactly
the intended test:

| Mutant | Result |
|---|---|
| M1: JSON path compares the decoded value instead of the raw token | RED, 1 of 15 (13 in round 0): "a string-backed T (value class) refuses the placeholder" |
| M2: require `raw.isString` | RED, 1 of 15: "a lenient Json refuses the UNQUOTED placeholder" |
| M3 (round 0, obsolete with D1): non-JSON falls back to `inner.deserialize` | was RED, 1 of 13 |
| M4: drop the placeholder check on the non-JSON path | RED, 1 of 15: "a non-JSON format refuses the placeholder for a string-backed T" |
| M5: let the inner error through with its message and cause | RED, 1 of 15: "an inner decode error never quotes the input" |

## Proposed CHANGELOG

- Fixes: the kotlinx `RedactedSerializer` refuses `Redacted.PLACEHOLDER` for any `T`, as Slumber does: it checks the
  raw input (the JSON token, or the string a non-JSON format reads for a string-backed `T`) instead of the decoded
  value, so a string-backed `T` (a value class, a custom string serializer) no longer reads the placeholder back as a
  real value. A lenient `Json` refuses the unquoted placeholder too.
- Security: an error while reading the inner value of a `Redacted` no longer quotes the input; it is a
  `SerializationException` with a fixed message and no cause.
- `ultra:common` depends on `kotlinx-serialization-json` at runtime (was test-only).

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P2B-15 fixed, C14 marker removed); 3 mutants RED; IN REVIEW.
- 2026-12-09: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); the maintainer decided D1 (format-agnostic) and D2 (inner
  errors never quote the input); implemented with R1-M1 and R1-M2; 4 mutants RED; round 2 pending.
