# ULTRA-00364: Datetime: MpLocalTimeSerializer declares STRING but encodes a Long

> **Status (2026-12-08): DONE.**
>
> **Part of:** ULTRA-00255 (Epic: Ultra libraries (module scans and defects))
> **Plan:** ULTRA-00316 (close the open epics from the foundation upwards), datetime track

## Why this exists

Found by the ULTRA-00343 planner (2026-11-26): `MpLocalTimeSerializer` declares `PrimitiveKind.STRING` but encodes the
time as a Long, milliseconds of the day (`ultra/datetime/src/commonMain/kotlin/MpLocalTimeSerializer.kt:12-17`).
Plain JSON works; formats or tools that trust the declared kind (schema generation, some non-JSON formats) get it
wrong. The maintainer: a separate ticket.

## The work

- Declare `PrimitiveKind.LONG`; the wire format stays unchanged.
- A test that serializes and deserializes a value and checks the descriptor's kind.
- Check the other datetime serializers for the same mismatch.

## Acceptance

- [x] Descriptor kind matches the encoding for every datetime serializer; wire format unchanged (pinned by a test)
  except map keys of the four object types, as decided (option a), pinned in their new form.

## Batch 1

Worktree `wt/datetime-fixes`, 2026-12-08. Stopped half way for the maintainer's word; continued in round 2.

**Done**

- `MpLocalTimeSerializer` declares `PrimitiveKind.LONG`; the serial name stays `MpTimeSerializer`.
- `MpTimezoneSerializer` checked: writes a String, declares STRING. Stays.

**Was stopped (round 1): the four object serializers** (`MpInstant`, `MpZonedDateTime`, `MpLocalDateTime`, `MpLocalDate`). A
structured descriptor would change kotlinx JSON output for maps keyed by these types. Json picks the map-key mode from
the key descriptor's kind. Today (STRING) `Json.encodeToString(Map<MpLocalDate, Int>)` writes the object as the key,
`{{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"}:1}`: not valid JSON, but kotlinx Json reads
it back (probe on JVM, and the pin below passes on JVM, JS and native; `allowStructuredMapKeys` writes the same).
`encodeToJsonElement` of such a map already throws. A probe with the descriptor below (JVM, 2026-12-08): plain Json
throws `JsonEncodingException` on encode, `allowStructuredMapKeys = true` writes
`[{"ts":1649116800000,...},1]`, and both fail to decode today's `{{...}:1}`. So maps written that way could no longer
be read. A single value and a property encode byte for byte the same (probed). No
`Map<Mp...` keyed by these types exists in this repo; downstream apps may have them. Options for the maintainer:
(a) structured descriptor, accept the map-key change (CHANGELOG as a breaking change); (b) keep STRING and document why;
(c) structured descriptor only after a deprecation note. The idiomatic way for (a), from the kotlinx.serialization
surrogate guide: `SerialDescriptor("MpInstantSerializer", MpDateTimeRawData.serializer().descriptor)`, a copy of the
raw data's CLASS descriptor under the serializer's own serial name (the guide: a serial name must be unique, so the
surrogate's descriptor is not reused as is).

**Descriptor consumers searched** (codegen, slumber, funktor, kraft, karango, monko, insights): nothing reads the
kotlinx descriptor of these serializers. `ultra/codegen` claims the datetime types by `KClass` in
`MpDateTimeTsContributor` and ships hand-written TypeScript; `KotlinxJsonTsContributor` and funktor's
`TsSdkGenerateCliCommand` only use `Json` / `JsonElement`. Slumber, karango and monko read `@Slumber.As`, not kotlinx
descriptors. The only descriptor reads are tests on other types (`ultra/security` value classes,
`ultra/remote` `ApiSerializersSpec` on `ApiResponse`). Generated output elsewhere does not change with the LONG kind;
`ultra:codegen` tests 331/331 and slumber JVM 1281/1281 green.

**Tests** (`SerializerWireFormatSpec`, commonTest, 10 tests): exact JSON both ways for a fixed value of each of the six
types; the LONG kind and serial name of `MpLocalTime`, the STRING kind of `MpTimezone`; `MpLocalTime` as a map key
(`{"39045123":1}`, unchanged by LONG); `MpLocalDate` as a map key pinned as it is today (turns RED if the descriptor
changes). JVM, JS (jsBrowserTest) and linuxX64: 10/10.

**Mutants**

- `PrimitiveKind.LONG` back to `STRING`: killed by "MpLocalTime's descriptor is a LONG". The map-key test survives
  it, as it should: both kinds are primitive, so the JSON is the same.

**Proposed CHANGELOG**

Breaking:

- datetime: the kotlinx serializers of `MpInstant`, `MpZonedDateTime`, `MpLocalDateTime` and `MpLocalDate` declare a
  structured descriptor (the shape of `MpDateTimeRawData`) instead of a STRING. A single value or a property is
  written byte for byte as before. Maps keyed by these types change: plain `Json` used to write the object as the key,
  `{{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"}:1}`, which is not valid JSON; it now
  throws a `SerializationException` on encode and on decode of that old text. Migrate by setting
  `allowStructuredMapKeys = true` (written as `[{"ts":...},1]`, key and value in an array; old text must be
  rewritten), or by keying the map by a String (for example the ISO date). A value class wrapping one of the four
  types, used as a map key, breaks the same way. (ULTRA-00364)

Fixed:

- datetime: `MpLocalTimeSerializer` declares `PrimitiveKind.LONG`, matching the milliseconds of the day it writes.
  JSON unchanged. (ULTRA-00364)

### Batch 1, round 2

Maintainer, 2026-12-08: option (a), "Change it, breaking".

- `MpInstantSerializer`, `MpZonedDateTimeSerializer`, `MpLocalDateTimeSerializer`, `MpLocalDateSerializer`:
  `SerialDescriptor("<own serial name>", MpDateTimeRawData.serializer().descriptor)`, a one-line KDoc each. Serial names
  unchanged.
- Tests (`SerializerWireFormatSpec`, now 13): the exact-JSON pins of all six types kept and green; a descriptor test
  for the four (kind CLASS, own serial name, elements `ts` LONG, `timezone` STRING, `human` STRING and optional), with
  the LONG test of `MpLocalTime` that makes five; plain Json refuses a map keyed by each of the four
  (`SerializationException`, "can't be used in JSON as a key in the map"); `allowStructuredMapKeys` writes
  `[{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"},1]` and reads it back; the old
  `{{...}:1}` text fails to decode with both settings (`SerializationException`, plain: the key-kind message;
  structured: "Expected start of the array"). The public type is asserted: kotlinx's `JsonEncodingException` /
  `JsonDecodingException` are internal. JVM, JS, linuxX64: 13/13.
- Mutants, each serializer back to `PrimitiveKind.STRING`: `MpInstant`, `MpZonedDateTime`, `MpLocalDateTime` each
  killed by the descriptor test and the plain-Json map-key test; `MpLocalDate` killed by those two and both map-key
  tests built on it (4). The exact-JSON pins stay green under every mutant, as they should.
- Docs: no datetime page or LLM mirror mentions serializer kinds or map keys; no change.
- Descriptor consumers: as in round 1, none; `ultra:codegen` 331/331 and slumber JVM 1281/1281 green after the change.

### Batch 1, gate round 1 and MINOR batch

Gate round 1 (standard, level 1, three charters): CLEAN, 0 CRITICAL, 0 MAJOR. MINORs (coordinator, 2026-12-08):

- Opt-in check: `console/wt-gradle.sh :ultra:datetime:compileKotlinJvm --rerun` compiled the four serializer files with
  no "opt-in" or "Experimental" warning (0 matches in the output; the build prints other `w:` lines, so warnings are
  shown), and no project-wide opt-in for `ExperimentalSerializationApi` exists in `buildSrc` or the build scripts.
  `SerialDescriptor(String, SerialDescriptor)` needs no opt-in in 1.11.0; no `@OptIn` added.
- Value classes: test "as a map key inside a value class, the same": a `@JvmInline` value class around `MpLocalDate`
  as a map key is refused by plain Json and written as an array with `allowStructuredMapKeys`. Killed by `MpLocalDate`
  back to STRING (with the other 4 tests). `SerializerWireFormatSpec` now 14: JVM, JS, linuxX64 14/14.
- Breaking entry extended with value classes; Acceptance reworded (map keys excepted, as decided) and ticked.

## History

- 2026-11-26: created.
- 2026-12-08: IN PROGRESS.
- 2026-12-08: started as batch 1 of the datetime track. Scope decided by the maintainer ("Go as planned"): all five
  serializers get a descriptor that matches what they write. `MpLocalTime` writes a Long; `MpInstant`,
  `MpZonedDateTime`, `MpLocalDateTime` and `MpLocalDate` declare STRING but write an `MpDateTimeRawData` object. The
  JSON stays byte for byte the same, pinned by tests.
- 2026-12-08: DONE.

## Archive (2026-12-08)

Merged as `2b17bb91` (wt/datetime-fixes, datetime batch 1 with ULTRA-00342, ULTRA-00363 and ULTRA-00364). Gate,
standard tier: round 1 at level 1 (three charters, `reviewer-opus-high`) CLEAN with MINORs; the MINOR batch touched
production code, so a delta round at level 1 followed, CLEAN with MINORs; the last small batch (`18373f53`) was checked
by the coordinator, no further round. Mutation checks: every fix killed by its tests (see the Batch 1 sections). Full
suite on `18373f53`: 21178 tests, 0 failures, 0 errors, 4 skipped. CHANGELOG entries written on master.

Decisions: the maintainer chose the breaking descriptor change (ULTRA-00364) and the reverse `LocalTime.mp` fix
(ULTRA-00342); the coordinator decided the empty and reversed range rule (ULTRA-00363), after the security reviewer's
validity-window scenario. Open for the maintainer, not changed: a zoned range with ends in different zones can give 0
days (ULTRA-00363 notes). Docs were updated inside the batch (`ranges.astro`, `mp-local-time.astro`, the LLM mirror);
no separate DOCS ticket, the datetime API is settled.
