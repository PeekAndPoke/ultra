# ULTRA-00339: Docs: ultra/datetime after ULTRA-00210 and ULTRA-00211 (Mp enums, zoned date-time keeps its instant)

> **Status (2026-11-26): DONE.** Truth review round 2 CLEAN; merged into master (fb2e6de9).
>
> **Part of:** ULTRA-00260 (Epic: Docs backlog)

## Why this exists

ULTRA-00210 and ULTRA-00211 changed public API and behaviour of `ultra/datetime` (`MpMonth`, `MpDayOfWeek`, removed
`offsetAt`, `MpZonedDateTime` built from an instant, equality and ordering, `isSameInstant`). Part of the docs sweep the
maintainer wants after the foundation modules and Slumber are done (2026-11-14). The 24:00 value of `MpLocalTime` and
the `MpLocalDateRange` cap are still to come on the datetime track: write the docs after those are merged too.

## The work

Pages `docs-site/src/pages/ultra/datetime/*` and the mirror `docs-site/src/data/llms/datetime.md`, which move together.

From ULTRA-00210:

- `docs-site/src/pages/ultra/datetime/mp-local-date.astro` 46 (`date.month // Month.MARCH`), 48 (`date.dayOfWeek //
  DayOfWeek.SATURDAY`): now `MpMonth.MARCH`, `MpDayOfWeek.SATURDAY`.
- `docs-site/src/pages/ultra/datetime/mp-local-date-time.astro` 50 (`Month.MARCH`), 56 (`DayOfWeek.SATURDAY`): same.
- `docs-site/src/pages/ultra/datetime/mp-zoned-date-time.astro` 66 (`Month.JUNE`), 72 (`DayOfWeek.SUNDAY`): same.
- `docs-site/src/pages/ultra/datetime/mp-timezone.astro` 49-50 (`berlin.offsetAt(summer) // +02:00`): `offsetAt` is
  removed; `offsetSecondsAt` / `offsetMillisAt`.
- Still compile, could show the Mp types: `mp-local-date.astro` 32, 117-121; `mp-local-date-time.astro` 32;
  `mp-zoned-date-time.astro` 131-132; `index.astro` 94 (kotlinx `Month.MARCH` / `DayOfWeek.X` inputs).
- `docs-site/src/data/llms/datetime.md` 155 (`berlin.offsetAt(instant) // +02:00 in summer…`): `offsetAt` is removed
  (corrected in review round 1; my first list missed it). Line 74 (`date.dayOfWeek // SATURDAY`) is still true by
  name; lines 86, 89 (kotlinx `DayOfWeek.MONDAY` inputs) still compile.

From ULTRA-00211:

- `docs-site/src/pages/ultra/datetime/js-timezones.astro` 31-36: still true, but add that an `MpZonedDateTime` built
  from an instant keeps it, so both sides of an overlap are distinct values (`MpInstant.atZone`), and that a time built
  from a gap reads back as the resolved time (02:30 → 03:30 in `.hour`/`.datetime`).
- `docs-site/src/pages/ultra/datetime/mp-zoned-date-time.astro`: two lines are false, and were before this change
  (corrected in delta round 2; my first list said none): line 41 shows
  `MpZonedDateTime.parse("2025-06-15T14:00:00+02:00[Europe/Berlin]")`, which the parser refuses (probe: "Could not parse
  MpZonedDateTime from '…'"); lines 155-156 show `toIsoString()` as `"2025-06-15T14:00:00.000+02:00[Europe/Berlin]"`, but
  it never carried the offset (probe: `2025-06-15T14:00:00.000[Europe/Berlin]`). A constructor or `copy` is not shown
  anywhere; worth a line that `MpZonedDateTime` is built with `atZone` / `of`, and that `toString()` now shows the offset.
- `docs-site/src/data/llms/datetime.md`: no line becomes false.

From ULTRA-00343 (new Genesis and Doomsday) and ULTRA-00341 (24:00, lazy views), added 2026-11-14:

- The sentinels: master's values (-10000-01-01, +10000-01-01) were restored for the merge of ULTRA-00341, so
  `llms/datetime.md:65-66`, `mp-instant.astro:49-50` and `mp-local-date.astro:37-38` are true again. Do not document
  them further: ULTRA-00343 drops Genesis and Doomsday (open ranges become `Partial`); write the range pages after it.
- To add: where `asListOfDates()` appears, that it returns a lazy view and what that means; `ComputedList` on the
  common page and its LLM mirror; the slot redesign of ULTRA-00341 batch 3b-2 (`MpLocalTimeSlot.of(from, duration)`,
  overnight slots, the skipped-hour rule on a date, the stored shape), after ULTRA-00343 made slots finite.
- False since ULTRA-00341 batch 3a: `ranges.astro:353` (`completeDay // 00:00 to 23:59:59.999`),
  `mp-local-time.astro:42` (`val endOfDay = MpLocalTime.Max`), `llms/datetime.md:103-106`; to add: `EndOfDay`,
  `parse("24:00")`, `atTime(EndOfDay)`; the TypeScript runtime comment `datetime.ts:42-48`.
- Already false before this work: `mp-zoned-date-time.astro:41` (a `parse` example with an offset, which the parser
  refuses) and `:155-156` (`toIsoString()` shown with an offset).
- After the slot redesign (ULTRA-00341 batch 3b-2): the whole `MpLocalTimeSlot` section of `ranges.astro` (334-353) and
  `llms/datetime.md:228-230`.

## Acceptance

- Every statement and example on the datetime pages is true against the merged code; `pnpm astro build` is green.

## Written (2026-11-26, on wt/datetime at 1e8f52ed)

Paths: `P` = `docs-site/src/pages/ultra/datetime/`, `M` = `docs-site/src/data/llms/datetime.md`. Every example on the
datetime pages and in the mirror was compiled and run on the JVM against the branch's jar (`ultra-datetime-jvm`, built
after `f523c2c5`) with a standalone kotlinc; the values in the comments are what it printed.

From ULTRA-00210:

| Item | Page | Mirror |
|---|---|---|
| `MpMonth` / `MpDayOfWeek` in place of kotlinx entries | `P/mp-local-date.astro:33,43,45,113-117`, `P/mp-local-date-time.astro:32,46,52`, `P/mp-zoned-date-time.astro:70,76,135-136`, `P/index.astro:87,93` | `M:72-73,86,89`; the enums, converters and the untyped-comparison gotcha `M:97-101` |
| `offsetAt` removed: `offsetSecondsAt` / `offsetMillisAt` | `P/mp-timezone.astro:50-52` | `M:177-178` |

From ULTRA-00211:

| Item | Page | Mirror |
|---|---|---|
| Built from an instant keeps it, both sides of an overlap distinct; a gap reads back as the resolved time | `P/js-timezones.astro:31-37` | `M:188-191` |
| Built with `atZone` / `of`, no constructor or `copy`; equality, `isSameInstant`, `compareTo` | `P/mp-zoned-date-time.astro:34,53-56` | `M:166-168` |
| `parse` with an offset is refused: the `[zone]` form and `parse(iso, zone)` | `P/mp-zoned-date-time.astro:43-45`, `P/operations.astro:107` | `M:146-147` |
| `toIsoString()` has no offset; `toString()` shows it | `P/mp-zoned-date-time.astro:158-164` | `M:157-158` |

From ULTRA-00341:

| Item | Page | Mirror |
|---|---|---|
| `EndOfDay`, `parse("24:00")`, `atTime(EndOfDay)`; `Max` is no longer called the end of the day | `P/mp-local-time.astro:41-50`, `P/mp-local-date.astro:133`, `P/operations.astro:59,106` | `M:93,111-119,363,397` |
| `asListOfDates()` is a lazy `ComputedList`; check `size` with user input | `P/ranges.astro:136-142,197` | `M:281-283` |
| `ComputedList`: no common docs page exists, so it is explained where it is returned | `P/ranges.astro:136-142,420-421` | `M:281,309` |
| Slot redesign: `of(from, duration)` / `of(from, to)`, overnight, longer than a day, always finite, `completeDay` to 24:00, clock-face operations, on a date (7 h night, skipped hour to the transition, platform limits), stored shape | `P/ranges.astro:353-469`, slot constructor fixed `P/mp-local-date.astro:161` | `M:288-316,374-375` |

From ULTRA-00343 (batches B and C):

| Item | Page | Mirror |
|---|---|---|
| No Genesis or Doomsday (removed from the four type pages and the ranges page) | `P/mp-instant.astro:48-49`, `P/mp-local-date.astro:30-36`, `P/mp-local-date-time.astro:29-38`, `P/mp-zoned-date-time.astro:31-52` | `M:63-64` |
| Open ranges are `Partial` (null ends, null defaults); `forever` / `beginningAt` / `endingAt` return it; `forever` equals `Partial.empty` | `P/ranges.astro:18-49` | `M:235-257` |
| Queries on `Partial` (`contains`, `intersects`, `hasStart` / `hasEnd` / `isOpen` / `isNotOpen`); wrong order contains nothing | `P/ranges.astro:31-55` | `M:254,259-261` |
| Conversions keep a null end null; no arithmetic or length on a Partial | `P/ranges.astro:56-64` | `M:262-266` |
| Slots: a null end is the edge of the day; `beginningAt` / `endingAt`; `completeDay`; `asValidSlot`; overnight | `P/ranges.astro:366-377,442-459` | `M:290-297,314-316` |
| The same predicate across types: `isAdjacentTo` needs valid ranges, `touches` false when reversed, `duration` zero when invalid, zoned by instant | `P/ranges.astro:293,325,336-352` | `M:244,273-278` |
| `numberOfDays` calendar-exact, capped at `Int.MAX_VALUE`; `numberOfNights` (the page said 5 nights for `[10, 15)`, it is 4) | `P/ranges.astro:116-118,132-135,146-149` | `M:279-280` |
| `asListOfDates` with user input: check size first | `P/ranges.astro:141-142` | `M:283` |
| Conversions past the representable edge throw (`asOpenRange` / `asClosedRange`; slot start on a date) | `P/ranges.astro:215-219,438-440` | `M:284-286,311-313` |
| Closed ranges intersect on a shared boundary day | `P/ranges.astro:202-204` | `M:240` |
| Serialization: kotlinx writes `{}` for null ends, reads a missing key as null; slumber writes null keys | `P/ranges.astro:67-72` | `M:372-374` |
| Querying an open range in karango and monko; GTE / `gte` on `to` for the closed date Partial | `P/ranges.astro:74-102` | `M:267-271` |

Found false outside the ticket's list and fixed (page and mirror):

- `P/index.astro:36-45`: the first example did calendar work on `MpInstant` (`plusDays`, `atStartOfMonth`, `toLocalDate()`
  without a zone): none of it compiles. Rewritten through `toLocalDate(zone)`. "identically on JVM and JS" now names Native.
- `P/types.astro:223,240-249`, `P/mp-instant.astro:114-121`, `M:27-34`: `2025-03-09T07:00Z` plus one calendar day in New
  York is 24 hours, not 23 (07:00Z is already after the switch). Now `2025-03-08T17:00Z`, 23 hours, results printed.
- `MpDatePeriod.of(..)` and `MpDateTimePeriod.of(years = ..)` do not exist (`of` takes a `Duration` or a kotlinx
  period): the constructors in `P/types.astro:357-361`, `P/mp-instant.astro`, `P/mp-local-date.astro:84,155`,
  `P/mp-zoned-date-time.astro`, `M:208-212,321-322`.
- `DateTimeRangeConverter.fromNoonToNoon(range, tz)` (static) does not exist: `range.toZonedTimeRange(tz).fromNoonToNoon`,
  with the printed ends (`P/operations.astro:143-155`).
- `MpLocalDate.atStartOfMonth()` does not exist (`atFirstOfMonth()`): `P/getting-started.astro:64`, removed from
  `P/mp-local-date.astro`.
- Format token `Z` prints `+0200`, not `+02:00`: `P/operations.astro:80,92`, `P/mp-zoned-date-time.astro:176`, `M:156,363`.
- `toIsoString()` of `MpInstant`, `MpLocalDate`, `MpLocalDateTime` prints `.000Z`, the date at midnight UTC:
  `P/mp-instant.astro:56`, `P/mp-local-date.astro:168`, `P/mp-local-date-time.astro:104`, `M:64,75,136`.
- `date.minus(MpDatePeriod(1, 2, 5))` from 2025-01-31 is 2023-11-25, not 11-26 (`P/mp-local-date.astro:86`).
- `supportedIds` has 591 entries (590 zones plus `Z`), not 600+; the per-region counts were wrong (Africa 54, Asia 99):
  `P/mp-timezone.astro:9,56-63`, `M:180-183`, `docs-site/src/data/llms/llms.txt:16`.
- "Zone ids are case-sensitive everywhere": native does not refuse case variants (`TimezoneEngine.kt:221`) and may
  resolve one on a case-insensitive file system: `P/mp-timezone.astro:19`, `M:193-195`.
- Two-ended `hasStart` / `hasEnd` / `isOpen` (gone) and the slot constructor on the ranges page; the "hotel stay" aside
  contradicted `numberOfNights`; "open-ended" meant half-open: `P/ranges.astro` rewritten.
- "All types" parse ISO strings / are comparable: `MpTimezone` is neither (`P/getting-started.astro:33`,
  `P/operations.astro:99`, `P/types.astro:371`, `M:221`). Platforms in the mirror lacked Native (`M:7`).
- `println(...)` comments that showed values `println` does not print: `P/getting-started.astro:77-80`,
  `P/index.astro:102`; `formatDdMmmYyyy` on the wrong receiver (`P/getting-started.astro:96`).

Not verified by running (left as stated in the code or its tests):

- JS and native behaviour: the probes ran on the JVM. Platform limits of `toRange(slot, zone)` are from the KDoc of
  `MpLocalTimeSlot.onDate`; the zone rules from `ZoneParitySpec` (commonTest) and `ZoneParityJvmSpec.kt:61`.
- Native case variants on macOS / Windows: from the code comment and the 0.119.0 changelog.
- The karango and monko queries: from `E2E-OpenRangeQuery-Spec.kt:75-100` and `MonkoOpenRangeQuerySpec.kt:102-134`
  (green in the batch C full suite), not rerun. Slumber's null keys: `MpDateTimePartialCodecSpec.kt:31-45`.
- kraft timezone dataset sizes: as in `kraft/addons/datetime/src/jsMain/kotlin/timezones.kt:17-19`.

For the code check (observed, documented as the code behaves, not changed here):

- `MpLocalDateRange.toZonedTimeRange(tz).fromNoonToNoon` of `[03-15, 03-20)` ends at noon on the 19th, the range's last
  day, not on the 20th; the page used to call it "hotel-style".
- `MpLocalDate.toIsoString()` and `MpLocalDateTime.toIsoString()` write a time and `Z` (`2025-03-15T00:00:00.000Z`).
- `MpLocalTime.parse` named `MpLocalDate` in its message, and the TypeScript runtime's `MpLocalTime` comment did not
  say that 24:00 is 86400000: both fixed in `008066c0`. No datetime page quotes either.
- `fromNoonToNoon`: the maintainer keeps the behaviour (2026-11-26); documented as "noon of the first day to noon of
  the last day".

Build: `pnpm install --frozen-lockfile`, `pnpm astro build` in `docs-site`: 118 pages, no error or warning.

### Truth review round 1 of `c4b9d223` (1 MAJOR, 6 MINOR), fixed

Line numbers after the fix. Each finding checked against the code first; all held.

| # | Finding | Fix (page / mirror) |
|---|---|---|
| M1 | "`parse()` reads it back" is false in a DST overlap: `toIsoString()` has no offset (`MpZonedDateTime.kt:276-294`), parse takes the earlier offset. Probe: `2025-10-26T01:30Z` in Berlin is 02:30+01:00, its ISO text parses to 02:30+02:00 | `P/mp-zoned-date-time.astro:159-166` (the exception and the probe as the example); `P/js-timezones.astro:35-38` (store the instant, `ts`); `M:157,170-174,196-197` |
| m1 | JS resolves case variants of unlisted ids and ids like `EST` (`TimezoneEngineJs.kt:16-18,134-140`) | "Case variants of the supported ids are refused on the JVM and JS": `P/mp-timezone.astro:19-20`, `M:199-202` |
| m2 | Slot limits named JS only | native and the JVM / fixed-offset case, JS only 00:00 on its last date: `P/ranges.astro:438-443`, `M:321-324` |
| m3 | "Partial (open ends)" yes for TimeSlot | "Partial (null ends; slot: null = 00:00 / 24:00)": `P/ranges.astro:577` |
| m4 | `parse(iso, zone)` reads the text as an instant (`MpZonedDateTime.kt:93-95`) | `P/mp-zoned-date-time.astro:45-46`, `M:170` |
| m5 | `// MpLocalDate(2025-03-15)` looked like `toString()` | `// 2025-03-15`, `// 14:30`: `P/mp-local-date-time.astro:79-80` |
| m6 | Mirror lacked the zoned `cutAway` rule and `asListOfDates` among what works on the last date | `M:253-255,295`; also the zoned `compareTo(period)` throw of `008066c0`, `M:253` |
| m7 | Maintainer: keep `fromNoonToNoon`, document it exactly; no "hotel-style" left | `P/operations.astro:149`, `P/ranges.astro:124`; no "hotel-style" anywhere (the `numberOfNights` aside `P/ranges.astro:146-149` mentions a hotel guest, not the converter) |

Build after the round: `pnpm astro build`, 118 pages, no error or warning.

## History

- 2026-11-14: created with the archive of ULTRA-00210 and ULTRA-00211.
- 2026-11-26: IN PROGRESS. Truth pass of every datetime page and the LLM mirror against wt/datetime (ULTRA-00343
  batches B and C), examples compiled and run on the JVM; section "Written". Next: review, then DONE.
- 2026-11-26: truth review round 1 of `c4b9d223`: 1 MAJOR (zoned ISO round trip in a DST overlap), 6 MINOR, all
  fixed in pages and mirror; section "Truth review round 1".
- 2026-11-26: merged into master (fb2e6de9) after a green full suite on the merged branch (19 993 tests, 0
  failures, XML); CHANGELOG written. Docs: ULTRA-00339 in the same merge. DONE.
- 2026-11-26: DONE.
