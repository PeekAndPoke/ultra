# ULTRA-00362: Datetime: fill the operation gaps across range types (after ULTRA-00343)

> **Status (2026-11-26): NOT STARTED.** 
>
> **Part of:** ULTRA-00255 (Epic: Ultra libraries (module scans and defects))
> **Plan:** ULTRA-00316 (close the open epics from the foundation upwards), datetime track

## Why this exists

The cross-type check for ULTRA-00343 (2026-11-26) found operations that exist on some range types but not on
others. They are additions, not behaviour fixes, so the maintainer put them after ULTRA-00343 batch C ("Separate
ticket after C"). The guiding rule: "the behaviour must be equivalent across all types for the same operations /
predicates".

## The work

Decide per gap whether it belongs on every type, then add it with tests on JVM, JS and native:

- `isEmpty`: only on `MpLocalTimeSlot`.
- `plus` / `minus`: only on `MpInstantRange` and `MpZonedDateTimeRange`.
- `compareTo(period)`: missing on `MpInstantRange` and `MpLocalTimeSlot`. Also revisit
  `MpZonedDateTimeRange.compareTo(period)`: it throws `DateTimeArithmeticException` when `from` plus the period lies past
  the platform's dates, where the two date ranges answer since ULTRA-00343 (batch C check). An exact answer needs zone
  offsets past the platform's dates; the throw is documented and pinned in `MpZonedDateTimeRangeSpec` for now.
- `asDateRange`: on `MpInstantRange.Partial`, not on the two-ended `MpInstantRange`.
- `contains(MpLocalDateTime, zone)`: only on `MpZonedDateTimeRange`.
- open-vs-closed `intersects`: only on the two-ended date ranges.
- Shortcuts between the open and closed date `Partial`s as extension methods (maintainer, 2026-11-26: "we can think
  about adding shortcuts as extension methods").

Source: the operations x types matrix in the ULTRA-00343 plan (section 9).

## Acceptance

- [ ] Each gap filled or recorded as not wanted, with the reason.
- [ ] Same behaviour across types for the same operation; docs (ULTRA-00339 pages) updated.

## History

- 2026-11-26: created.
- 2026-11-26: the zoned `compareTo(period)` throw added to the work (ULTRA-00343 batch C check).
