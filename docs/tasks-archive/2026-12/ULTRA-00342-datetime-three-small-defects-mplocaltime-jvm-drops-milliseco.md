# ULTRA-00342: datetime: three small defects (MpLocalTime.jvm drops milliseconds, parse message names MpLocalDate, numberOfDays past Doomsday)

> **Status (2026-12-08): DONE.**
>
> **Part of:** ULTRA-00255 (Epic: Ultra libraries (module scans and defects))

**Plan:** ULTRA-00316 (close the open epics), track A, after the lazy list views of ULTRA-00341.

## Why this exists

Three small defects in `ultra/datetime` that track A found and left out of its batches. The maintainer (2026-11-14):
"yes fix all in one ticket."

1. **`MpLocalTime.jvm` drops the milliseconds.** `MpLocalTime.Max.jvm` is 23:59:59, not 23:59:59.999: the converter
   goes through `ofSecondOfDay`. Confirmed by a probe (track A, 2026-11-14) and pinned as current behaviour in
   `MpLocalTimeEndOfDayJvmSpec`; the fix turns that pin into the right expectation.
2. **`MpLocalTime.parse`'s error message names the wrong type:** "Could not parse MpLocalDate ...".
3. **`MpLocalDateRange.numberOfDays` for ranges that reach past Doomsday:** settled in ULTRA-00343 (maintainer,
   2026-11-14: "yes keep clamp and document it"). Not a fix: the clamp stays, the KDoc states the rule and a test pins
   it; done with ULTRA-00343.

## The work

- Tests first for each; mutation check on the converter (1).
- CHANGELOG: (1) and (3) are behaviour changes without a compile signal.

## Acceptance

- The three cases give the right result on JVM, JS and native where they apply; datetime and slumber suites green.

## Batch 1

Worktree `wt/datetime-fixes`, 2026-12-08.

**Changes**

- Item 1: `MpLocalTime.jvm` goes through `LocalTime.ofNanoOfDay(ms * 1_000_000)` instead of `ofSecondOfDay`
  (`ultra/datetime/src/jvmMain/kotlin/conversion.kt`). `MpLocalTime.Max.jvm` is now 23:59:59.999. KDoc says
  milliseconds are kept.
- `EndOfDay.jvm` checked: it stays `LocalTime.MAX` (23:59:59.999999999), as documented. Not wrong: java.time cannot
  hold 24:00 and `MAX` stays after `Max.jvm`, so the order is kept (pinned).
- Item 2: already pinned by `MpLocalTimeSpec` "parse: a string that is no time fails naming MpLocalTime and the input".
  No change.
- Item 3: already pinned by `NoSentinelsSpec` "a span of Int.MAX_VALUE days or more counts Int.MAX_VALUE; the list is
  cut there". No change.

**Tests** (`MpLocalTimeEndOfDayJvmSpec`, JVM only, java.time): the old pin flipped to 23:59:59.999, plus 12:34:56.789,
00:00:00.001 and `Min`; a test that `Max.jvm < EndOfDay.jvm`. RED before the fix at line 17 (`Max.jvm` was 23:59:59).
JVM XML: 3 tests, 0 failures.

**Mutants**

- `ofNanoOfDay(...)` back to `ofSecondOfDay(ms / 1000)`: killed by ".jvm keeps the milliseconds, Max is 23:59:59.999".

**Was open, fixed in round 2 (below):** the reverse, `java.time.LocalTime.mp`, also drops the milliseconds
(`1000 * (hour * 3600 + minute * 60 + second)`), and `MpLocalTimeEndOfDayJvmSpec` pins `LocalTime.MAX.mp` as
23:59:59. So `MpLocalTime.of(12, 0, 0, 500).jvm.mp` is 12:00:00.000. Same defect, other direction; it needs the
maintainer's word (fixing it makes `LocalTime.MAX.mp` 23:59:59.999, which is `Max`).

**Proposed CHANGELOG** (behaviour change, no compile signal):

- datetime: `MpLocalTime.jvm` keeps the milliseconds. `MpLocalTime.Max.jvm` is 23:59:59.999, was 23:59:59.
  `MpLocalTime.EndOfDay.jvm` stays `LocalTime.MAX`. (ULTRA-00342)
- datetime: `java.time.LocalTime.mp` keeps the milliseconds and truncates below them (not rounded).
  `LocalTime.MAX.mp` is `MpLocalTime.Max`, 23:59:59.999, was 23:59:59; `t.jvm.mp == t` for every `MpLocalTime` but
  `EndOfDay`. (ULTRA-00342)

### Batch 1, round 2

Maintainer, 2026-12-08, on the reverse direction: "Fix it in batch 1".

- `java.time.LocalTime.mp` is `MpLocalTime.ofMilliSeconds((toNanoOfDay() / 1_000_000).toInt())`: milliseconds kept,
  the part below a millisecond truncated. KDoc says so.
- Tests (`MpLocalTimeEndOfDayJvmSpec`, now 5): the pin flipped to `LocalTime.MAX.mp == MpLocalTime.Max`; 789 ms,
  789_999_999 ns gives 789 ms, 999_999 ns gives 00:00:00.000, 1_000_000 ns gives 1 ms; the round trip `t.jvm.mp == t`
  over 11 edge values and 12 spread over the day. JVM XML: 5 tests, 0 failures. The fix went in with the tests; the
  mutants below are the RED evidence.
- Mutants: back to whole seconds, killed by 3 tests (the MAX pin, truncation, round trip); rounding to the nearest
  millisecond instead of truncating, killed by 2 tests (the MAX pin, truncation).
- The other java.time to Mp conversions in `conversion.kt`, checked: `Instant.mp` (`toEpochMilli()`),
  `LocalDateTime.mp` (`nano / 1_000_000`), `OffsetDateTime.mp` (through `Instant.mp`), `ZonedDateTime.mp` (nanos cut
  to whole ms) all keep the milliseconds and truncate below; clean. `LocalDate.mp`, `Month.mp`, `DayOfWeek.mp`,
  `ZoneId.mp` carry no time of day; clean.

### Batch 1, gate round 1

Gate round 1 (standard, level 1, three charters): CLEAN, 0 CRITICAL, 0 MAJOR. No MINOR for this ticket.

## History

- 2026-11-14: created on the maintainer's word.
- 2026-12-08: IN PROGRESS.
- 2026-12-08: started as batch 1 of the datetime track (maintainer: "yes, go with the datetime track"). On master
  item 2 is already fixed (`MpLocalTime.kt:41` names MpLocalTime) and item 3 was settled with ULTRA-00343; this batch
  fixes item 1 and checks that 2 and 3 are pinned by tests.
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
