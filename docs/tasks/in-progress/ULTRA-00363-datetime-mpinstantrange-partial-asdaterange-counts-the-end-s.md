# ULTRA-00363: Datetime: MpInstantRange.Partial.asDateRange counts the end's date

> **Status (2026-12-08): IN PROGRESS.**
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

**Noted:** an empty range `[x, x)` follows the rule: with `x` at midnight it gives a closed range that ends the day
before it starts (invalid, 0 days), elsewhere a one-day range, as before. Decided in round 2, below. A range ending at the platform's
very first instant would ask for an instant one nanosecond before it.

**Proposed CHANGELOG** (behaviour change, no compile signal):

- datetime: `asDateRange` on `MpInstantRange.Partial`, `MpZonedDateTimeRange` and `MpZonedDateTimeRange.Partial` no
  longer counts the end's date when the end is the first instant of that day: `[2024-01-01T00:00Z, 2024-01-03T00:00Z)`
  gives `[2024-01-01..2024-01-02]`, was `..2024-01-03`. The last date is that of the last instant before `to`, in the
  zone of the conversion (the zoned range: the zone of `to`). (ULTRA-00363)

### Batch 1, round 2

Coordinator's decision, 2026-12-08: "keep the rule (an empty [x, x) at midnight gives an invalid closed range, 0 days,
consistent with isValid / asValidRange / empty asListOfDates)".

- One line in the KDoc of all three `asDateRange`: an empty range at midnight gives an invalid closed range, 0 days.
- Test "an empty range at midnight gives an invalid closed range: 0 days, no dates": the instant Partial gives
  `Partial(2024-01-03, 2024-01-02)` and `asValidRange()` null; the zoned range gives `isValid` false, `numberOfDays` 0,
  `asListOfDates()` empty; the zoned Partial's `asValidRange()` null. `AsDateRangeHalfOpenSpec` now 11 tests: JVM,
  JS, linuxX64 11/11.
- **Point for the gate:** an empty range off midnight, e.g. `[2024-01-03T10:00Z, 2024-01-03T10:00Z)`, still gives the
  one-day range `[2024-01-03..2024-01-03]`, as before this ticket. Left as it is.

## History

- 2026-11-26: created.
- 2026-12-08: IN PROGRESS.
- 2026-12-08: started as batch 1 of the datetime track (maintainer confirmed the plan).
