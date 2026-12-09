# ULTRA-00384: common: kotlinx RedactedSerializer checks the raw value

> **Status (2026-12-09): IN REVIEW.** Implemented on `wt/slumber-fixes`; review gate pending.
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
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5.
- [x] CHANGELOG entry proposed for behaviour changes.

## Implementation notes

`ultra/common/src/commonMain/kotlin/model/Redacted.kt`, `RedactedSerializer.deserialize`:

- Reads the raw token with `JsonDecoder.decodeJsonElement()` and refuses it when it is a `JsonPrimitive` whose content
  is `Redacted.PLACEHOLDER`, BEFORE the inner serializer sees it; then decodes the inner value with
  `decoder.json.decodeFromJsonElement(inner, raw)`, so the caller's `Json` configuration still applies.
- Quoted or not: a lenient `Json` reads the unquoted token `***redacted***` as a non-string primitive that a String
  `T` accepts, so `isString` is deliberately not required. A JSON number, boolean or null can never have that content.
- Non-JSON decoders are refused with a `SerializationException` ("Redacted can only be read from JSON"), also for a
  real value. The brief allowed "refuse/narrow": core `Decoder` gives no raw token, so the decoded comparison was the
  only option there, and that is exactly the P2B-15 hole. No non-JSON kotlinx format is used in the repo (grep for
  hocon, properties, cbor, protobuf: none). Writing to any format is unchanged.
- `ultra/common` commonMain now depends on `kotlinx-serialization-json` (implementation; it was test-only). Same
  artifact and version the repo already uses, so no new dependency for the project.
- KDoc: "Kotlinx-json only" now says other formats throw; "deliberately equivalent" now states the common rule
  (both compare the RAW input) and is true afterwards: Slumber `RedactedAwaker` compares the raw node
  `data == PLACEHOLDER`, kotlinx the raw JSON token.

Items:

| ID | Result |
|---|---|
| P2B-15 | FIXED. `Redacted<C14Email>` (string-backed custom serializer) and `Redacted<Email>` (value class) refuse the placeholder; the C14 `knownDefect("P2B-15")` marker and its `// Today:` pin removed, the assertion kept; real values still read on both sides |

## Test evidence

Suites via `console/wt-gradle.sh`, one after another, counts from the XML (2026-12-09), all green:

| Task | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `:ultra:common:jvmTest` | 393 | 0 | 0 | 0 |
| `:ultra:common:jsTest` (jsBrowserTest) | 207 | 0 | 0 | 0 |
| `:ultra:slumber:jvmTest` | 3038 | 0 | 0 | 0 |
| `:ultra:vault:jvmTest` | 398 | 0 | 0 | 0 |
| `:karango:core:test` | 1714 | 0 | 0 | 0 |
| `:funktor:rest:jvmTest` | 134 | 0 | 0 | 0 |
| `:funktor:core:jvmTest` | 789 | 0 | 0 | 2 |
| `:monko:core:test` | not run: MongoDB down | | | |

`RedactedSpec` (13 tests, 4 new, JVM and JS): value class refuses the placeholder (string and tree decoder), value
class reads a real value, lenient `Json` refuses the unquoted placeholder (with a guard that lenient reads `abc`),
a non-JSON decoder is refused.

Mutants (`cp` backup, mutate, `:ultra:common:jvmTest`, restore, `cmp`), counts from the XML:

| Mutant | Result |
|---|---|
| M1: compare the decoded value again (the old check) | RED, 1 of 13: "a string-backed T (value class) refuses the placeholder" |
| M2: require `raw.isString` | RED, 1 of 13: "a lenient Json refuses the UNQUOTED placeholder" |
| M3: non-JSON decoder falls back to `inner.deserialize(decoder)` | RED, 1 of 13: "a non-JSON decoder is refused" |

## Proposed CHANGELOG

- Fixes: the kotlinx `RedactedSerializer` refuses `Redacted.PLACEHOLDER` for any `T`, as Slumber does: it checks the
  raw JSON token instead of the decoded value, so a string-backed `T` (a value class) no longer reads the placeholder
  back as a real value. A lenient `Json` refuses the unquoted placeholder too.
- Breaking: `RedactedSerializer` reads only from kotlinx JSON (`JsonDecoder`); any other format throws a
  `SerializationException` on read. Writing is unchanged.
- `ultra:common` depends on `kotlinx-serialization-json` at runtime (was test-only).

## History

- 2026-12-08: created.
- 2026-12-09: implemented on `wt/slumber-fixes` (P2B-15 fixed, C14 marker removed); 3 mutants RED; IN REVIEW.
