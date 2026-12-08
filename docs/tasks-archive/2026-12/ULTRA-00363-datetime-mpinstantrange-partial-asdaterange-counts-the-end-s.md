# ULTRA-00363: Datetime: MpInstantRange.Partial.asDateRange counts the end's date

> **Status (2026-12-08): DONE.**
>
> **Part of:** ULTRA-00255 (Epic: Ultra libraries (module scans and defects))
> **Plan:** ULTRA-00316 (close the open epics from the foundation upwards), datetime track

## Why this exists

Found by the ULTRA-00343 cross-type check (2026-11-26). `MpInstantRange.Partial.asDateRange` turns a half-open instant
range into a closed date range that includes the end's date:
`[2024-01-01T00:00Z, 2024-01-03T00:00Z)`, two days, becomes `[2024-01-01..2024-01-03]`, three days. The maintainer:
a separate ticket.

## The work

- RED test first with the example above (and an end not on midnight, and a null end).
- The end date comes from the last instant before `to` (half-open), in the zone the conversion uses.
- Check every other instant-to-date conversion for the same off-by-one.

## Acceptance

- [x] The example gives two days; tests on JVM, JS and native; CHANGELOG entry proposed below (behaviour change).

## Batch 1

Worktree `wt/datetime-fixes`, 2026-12-08.

**Changes**

- `MpInstantRange.Partial.asDateRange(timezone)`: the end date is the date, in `timezone`, of the last instant before
  `to`, i.e. `to` minus one nanosecond (`MpInstantRange.kt`, internal `MpInstant.lastInstantBefore()`).
- The same defect in `MpZonedDateTimeRange.asDateRange()` and `MpZonedDateTimeRange.Partial.asDateRange()`: fixed the
  same way, the end date in the zone of `to` (internal `MpZonedDateTime.lastDateBefore()`).
- One nanosecond, not one millisecond: `MpInstant` holds nanoseconds, so an end at 00:00:00.0005 touches that day.
- KDoc on all three; `ranges.astro` and `llms/datetime.md` say the end is excluded.

**Tests** (`AsDateRangeHalfOpenSpec`, commonTest, 10 tests): the ticket's example (2 days), ends after midnight (10:00,
one ms, one ns past), the zone of the conversion (Berlin vs UTC), null end and null start, the zoned range and its
Partial, the zone of the zoned end, and a day whose midnight is in a DST gap (America/Santiago 2022-09-11). RED before
the fix: 7 of 10 failed on JVM. After: JVM 10/10, JS (jsBrowserTest) 10/10, linuxX64 10/10, 0 failures.

**Mutants** (JVM, counted from XML)

- `MpInstantRange.Partial.asDateRange` back to `to?.toLocalDate(timezone)`: killed (3 tests: midnight, zone, null).
- `lastInstantBefore` with 1 ms instead of 1 ns: killed by "one nanosecond after midnight is already on that day".
- `MpZonedDateTimeRange.asDateRange` back to `to.toLocalDate()`: killed (3 tests: midnight, zone of the end, DST gap).
- `MpZonedDateTimeRange.Partial.asDateRange` back to `to?.toLocalDate()`: killed (2 tests).
- `lastDateBefore` in UTC instead of the end's zone: killed (2 tests: zone of the end, DST gap).

**Audit of instant-to-date and zoned-to-date conversions** (`ultra/datetime`, commonMain)

| Conversion | Verdict |
|---|---|
| `MpInstantRange.Partial.asDateRange(tz)` | defect, fixed |
| `MpZonedDateTimeRange.asDateRange()` | same defect, fixed |
| `MpZonedDateTimeRange.Partial.asDateRange()` | same defect, fixed |
| `MpLocalDateRange.asClosedRange` / Partial (`to - 1 day`) | clean, date to date |
| `MpClosedLocalDateRange.asOpenRange` / Partial (`to + 1 day`) | clean, date to date |
| `MpLocalDateRange.toZonedTimeRange` / `DateTimeRangeConverter` | clean, date to zoned; ends at `EndOfDay` of the last day |
| `MpLocalDate.toRange` / `toClosedRange` / `toEnclosingMonthRange` | clean, date to date |
| `MpLocalTimeSlot` `lastRepresentableTime` (`usable.endInclusive`) | clean, a closed end |
| `MpInstant.toLocalDate`, `MpZonedDateTime.toLocalDate`, Kronos `localDateNow`, `MpLocalDateSerializer` decode | clean, points, not range ends |
| `MpInstantRange` (two-ended) | has no `asDateRange` (gap G4, ULTRA-00362) |

A repo-wide grep for a range end turned into a date (`.to.toLocalDate`, `.to?.toLocalDate`) found nothing outside
datetime but one test.

**Noted (superseded by gate round 1, MINOR batch):** an empty range `[x, x)` follows the rule: with `x` at midnight it gives a closed range that ends the day
before it starts (invalid, 0 days), elsewhere a one-day range, as before. Decided in round 2, below. A range ending at the platform's
very first instant would ask for an instant one nanosecond before it.

**Proposed CHANGELOG** (behaviour change, no compile signal):

- datetime: `asDateRange` on `MpInstantRange.Partial`, `MpZonedDateTimeRange` and `MpZonedDateTimeRange.Partial` no
  longer counts the end's date when the end is the first instant of that day: `[2024-01-01T00:00Z, 2024-01-03T00:00Z)`
  gives `[2024-01-01..2024-01-02]`, was `..2024-01-03`. The last date is that of the last instant before `to`, in the
  zone of the conversion (the zoned range: the zone of `to`). An empty or reversed range (both ends set, `from` not
  before `to`) now gives an invalid closed range, 0 days, ending the day before `from`'s date. In the last release,
  which took `to`'s own date, it was a one-day range when both ends fell on the same date, and an already invalid
  range ending on `to`'s date otherwise. Such a range with `from` on the platform's first date (-999999999-01-01) now
  throws `DateTimeArithmeticException`: there is no day before. (ULTRA-00363)

### Batch 1, round 2

Coordinator's decision, 2026-12-08: "keep the rule (an empty [x, x) at midnight gives an invalid closed range, 0 days,
consistent with isValid / asValidRange / empty asListOfDates)".

- One line in the KDoc of all three `asDateRange`: an empty range at midnight gives an invalid closed range, 0 days.
- Test "an empty range at midnight gives an invalid closed range: 0 days, no dates": the instant Partial gives
  `Partial(2024-01-03, 2024-01-02)` and `asValidRange()` null; the zoned range gives `isValid` false, `numberOfDays` 0,
  `asListOfDates()` empty; the zoned Partial's `asValidRange()` null. `AsDateRangeHalfOpenSpec` now 11 tests: JVM,
  JS, linuxX64 11/11.
- **Point for the gate (superseded by gate round 1, MINOR batch):** an empty range off midnight, e.g. `[2024-01-03T10:00Z, 2024-01-03T10:00Z)`, still gives the
  one-day range `[2024-01-03..2024-01-03]`, as before this ticket. Left as it is.

### Batch 1, gate round 1 and MINOR batch

Gate round 1 (standard, level 1, three charters): CLEAN, 0 CRITICAL, 0 MAJOR. MINORs applied on the coordinator's
decision, 2026-12-08: "every half-open range with both ends set and from >= to (compared as instants) gives the same
invalid closed range as the midnight case". Reason: an empty or reversed range touches no date; the result depended on
the time of day (security reviewer: a window collapsed to `[now, now)` and gated by `asDateRange().contains(today)`
granted the whole day).

- All three `asDateRange`: both ends set and not in order (by instant) gives `to = from's date minus one day`. The
  KDoc line now states one rule: an empty or reversed range gives an invalid closed range, 0 days. Docs line in
  `ranges.astro` and `llms/datetime.md`.
- Tests (`AsDateRangeHalfOpenSpec`, now 16): empty off midnight, reversed within a day, reversed across days, for all
  three types (invalid, `asValidRange()` null or `isValid` false, 0 days, no dates, `contains(2024-01-03)` false); the
  same instant in two zones; round trips `MpClosedLocalDateRange.toZonedTimeRange(tz).fromMorningToEvening
  .asDateRange()` is the original, and the same for `MpLocalDateRange` via `asClosedRange`, in Europe/Berlin and
  America/Santiago (2022-09-11, midnight in a DST gap), five ranges each.
- The three old tests that asserted the inclusive end on `now()` (`MpZonedDateTimeRangeSpec` Partial and two-ended,
  `MpInstantRangeSpec` Partial) are rewritten on fixed instants with literal dates, each with an end at midnight.
- Mutants: removing the empty/reversed branch in each of the three, each killed by its own "empty or reversed" test;
  the "same instant in two zones" test survives the two-ended one (that fixture gives the same date either way; the
  main test kills it). `lastInstantBefore` returning `to` itself: killed by the three rewritten old tests (and the new
  spec).
- JVM, JS, linuxX64: `AsDateRangeHalfOpenSpec` 16/16, `MpInstantRangeSpec` 50/50, `MpZonedDateTimeRangeSpec` 63/63.

**For the maintainer (reviewers' note, not changed):** a zoned range whose ends are in different zones takes `from`'s
date in `from`'s zone and `to`'s date in `to`'s zone, so a non-empty range can give 0 days. Example: `from` 2024-01-04
00:30 Europe/Berlin (2024-01-03T23:30Z), `to` 2024-01-03T23:45Z in UTC: 15 minutes long, dates `[01-04..01-03]`.

**For the maintainer (domain reviewer's note, not changed, predates this branch):** a zone whose local date jumps
backwards (America/Juneau, America/Sitka, October 1867, the switch from Russian to American time) can also give 0 days
for a short non-empty range whose ends straddle the jump.

### Batch 1, delta round and last batch

Delta review (level 1, three charters): CLEAN. Its MINORs, applied (coordinator, 2026-12-08; no further review round,
the coordinator checks the diff):

- The "same instant in two zones" test could not fail. Fixture swapped (`from` in UTC, `to` in Berlin, the same
  instant 2024-01-03T23:30Z: without the guard `to`'s date is 2024-01-04), expected `(2024-01-03, 2024-01-02)`, with a
  row for `MpZonedDateTimeRange.Partial`. Mutants: guard removed in the range, killed (3 tests, the two-zone test among
  them); guard removed in the Partial, killed (3, the same); guard comparing by local time instead of instant, in the
  range and in the Partial, each killed by the two-zone test.
- The platform's first date: one KDoc clause on the three `asDateRange` (throws `DateTimeArithmeticException` when
  `from` is on the first date), `asDateRange` added to the edge-throw sentences of `ranges.astro` and
  `llms/datetime.md`, and a test pinning the throw for all three (`from = to` = -999999999-01-01T12:00Z, UTC). Passes
  on JVM, JS and linuxX64.
- CHANGELOG text above corrected (the old behaviour) and given the edge throw.
- `AsDateRangeHalfOpenSpec` now 17: JVM, JS, linuxX64 17/17. Module: JVM 3114, JS 2454, linuxX64 2446, 0 failures.

## History

- 2026-11-26: created.
- 2026-12-08: IN PROGRESS.
- 2026-12-08: started as batch 1 of the datetime track (maintainer confirmed the plan).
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
