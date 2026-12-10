# Datetime — Multiplatform Date & Time

Multiplatform date, time, timezone, and range types for Kotlin. Built on kotlinx-datetime with a type system designed to
prevent common date/time mistakes.

- Package: `io.peekandpoke.ultra:datetime`
- Platforms: JVM, JS, Native (linuxX64, linuxArm64, macosArm64, mingwX64)
- Docs: https://peekandpoke.io/ultra/datetime/

## Design Philosophy: Guard Rails

The library enforces correct usage through its type system:

- **MpLocalDateTime has no arithmetic** — adding time to a local datetime is ambiguous near DST transitions. Convert to
  MpZonedDateTime or MpLocalDate first.
- **MpInstant requires a timezone for calendar operations** — `plus(1, DateTimeUnit.DAY, timezone)` is DST-aware;
  `plus(1.days)` adds exactly 24 hours. The library makes you choose.
- **MpLocalDate has calendar arithmetic without a timezone** — pure date math (plusMonths, plusDays) is unambiguous
  without a clock.
- **MpZonedDateTime has full arithmetic** — it carries its timezone, so DST is handled automatically.
- **Every local-to-absolute conversion requires a timezone** — `MpLocalDateTime.toInstant(timezone)`,
  `MpInstant.atZone(timezone)`.

### Duration vs DateTimeUnit

```kotlin
val instant = MpInstant.parse("2025-03-08T17:00:00Z")  // 12:00 in New York
val nyTz = MpTimezone.of("America/New_York")

// Duration: exactly 24 hours, always
instant.plus(1.days)                     // 2025-03-09T17:00:00Z

// DateTimeUnit: one calendar day, DST-aware (23 or 25 hours on a DST day)
instant.plus(1, DateTimeUnit.DAY, nyTz)  // 2025-03-09T16:00:00Z, 23 hours: New York springs forward on March 9
```

## Core Types

| Type              | Represents                   | Arithmetic                        | Timezone required |
|-------------------|------------------------------|-----------------------------------|-------------------|
| `MpInstant`       | Absolute point in time (UTC) | Duration: yes. Calendar: needs tz | For calendar ops  |
| `MpLocalDate`     | Calendar date (no time)      | Days, months, years               | No                |
| `MpLocalTime`     | Time of day (no date)        | Duration only                     | No                |
| `MpLocalDateTime` | Date + time (no timezone)    | **None** (by design)              | For conversion    |
| `MpZonedDateTime` | Date + time + timezone       | Full, DST-aware                   | Carries its own   |
| `MpTimezone`      | IANA timezone ID             | N/A                               | N/A               |

## MpInstant

```kotlin
val now = kronos.instantNow()
val parsed = MpInstant.parse("2025-03-15T10:30:00Z")
val fromEpoch = MpInstant.fromEpochMillis(1710499800000L)

// Convert — requires timezone
val zoned = parsed.atZone(MpTimezone.of("Europe/Berlin"))
val date = parsed.toLocalDate(MpTimezone.of("Europe/Berlin"))

// Arithmetic
val later = parsed + 2.hours           // absolute
val tomorrow = parsed.plus(1, DateTimeUnit.DAY, timezone)  // calendar, DST-aware

MpInstant.Epoch      // 1970-01-01T00:00:00Z
parsed.toIsoString() // "2025-03-15T10:30:00.000Z"
```

## MpLocalDate

```kotlin
val date = MpLocalDate.of(2025, 3, 15)
date.year           // 2025
date.month          // MpMonth.MARCH
date.dayOfWeek      // MpDayOfWeek.SATURDAY
date.numDaysInMonth // 31
date.toIsoString()  // "2025-03-15T00:00:00.000Z" (midnight UTC)

// Calendar arithmetic (no timezone needed)
date.plusMonths(1)  // 2025-04-15
date.plusDays(7)    // 2025-03-22
// Month-end clamping: Jan 31 + 1 month = Feb 28

// Anchoring
date.atFirstOfMonth()         // 2025-03-01
date.atLastOfMonth()          // 2025-03-31
date.atStartOfQuarterOfYear() // 2025-01-01
date.atStartOfNext(MpDayOfWeek.MONDAY)

// Week queries
date.getDatesInMonth(listOf(MpDayOfWeek.MONDAY)) // all Mondays

// Convert
date.atTime(MpLocalTime.of(14, 30))               // MpLocalDateTime
date.atTime(MpLocalTime.EndOfDay)                 // 2025-03-16T00:00, the start of the next day
date.atStartOfDay(MpTimezone.of("Europe/Berlin"))  // MpZonedDateTime
```

`month` and `dayOfWeek` (on `MpLocalDate`, `MpLocalDateTime`, `MpZonedDateTime`) return `MpMonth` / `MpDayOfWeek`
(`number` / `isoDayNumber`, `of(n)`, `ofOrNull(n)`, `ofOrDefault(n, default)`; converters `kotlinx` / `mp`, on the JVM
`jvm` / `mp`). Functions that take a month or a weekday accept the kotlinx enums too. Gotcha: `date.month ==
Month.MARCH` does not compile, and an untyped comparison with a kotlinx entry (`equals`, kotest `shouldBe`, a
`Set<Any>`) is false.

## MpLocalTime

```kotlin
val time = MpLocalTime.of(14, 30, 15)
time.plus(2.hours)    // wraps around midnight
time.formatHhMm()     // "14:30"

// Constants
MpLocalTime.Min       // 00:00:00
MpLocalTime.Max       // 23:59:59.999
MpLocalTime.Noon      // 12:00:00
MpLocalTime.EndOfDay  // 24:00, also MpLocalTime.parse("24:00")
```

`EndOfDay` is one millisecond after `Max`, for the end of a half-open slot: `hour` is 24, `formatHhMm()` is `"24:00"`.
In arithmetic it is 00:00 of the next day. `of`, `ofMilliSeconds` and `ofSecondOfDay` wrap and never return it
(`MpLocalTime.of(24, 0)` is 00:00).

## MpLocalDateTime

```kotlin
val dt = MpLocalDateTime.of(2025, 3, 15, 14, 30)

// NO arithmetic — by design (DST-ambiguous)

// Decompose
dt.toDate()  // MpLocalDate
dt.toTime()  // MpLocalTime

// Convert to absolute — REQUIRES timezone
dt.toInstant(MpTimezone.UTC)
dt.atZone(MpTimezone.of("Europe/Berlin"))

dt.toIsoString()  // "2025-03-15T14:30:00.000Z" (written as if in UTC)
```

## MpZonedDateTime

```kotlin
val zoned = MpZonedDateTime.of(
    MpLocalDateTime.of(2025, 6, 15, 14, 0),
    MpTimezone.of("Europe/Berlin"),
)
MpInstant.parse("2025-06-15T12:00:00Z").atZone(MpTimezone.of("Europe/Berlin"))  // the same value
MpZonedDateTime.parse("2025-06-15T14:00:00[Europe/Berlin]")                     // the same value; an offset is refused

// Full DST-aware arithmetic
zoned.plus(1, DateTimeUnit.DAY)   // same local time tomorrow
zoned.plus(1.days)                // exactly 24 hours
zoned.atStartOfMonth()
zoned.atStartOfDay()

// Formatting (only type with timezone offset support)
zoned.format("dd MMM yyyy HH:mm Z")  // "15 Jun 2025 14:00 +0200"
zoned.toIsoString()                  // "2025-06-15T14:00:00.000[Europe/Berlin]" (no offset, see below)
zoned.toString()                     // "MpZonedDateTime(2025-06-15T14:00:00.000+02:00[Europe/Berlin])"

// Convert
zoned.toInstant()        // MpInstant
zoned.toLocalDate()      // MpLocalDate
zoned.toLocalDateTime()  // MpLocalDateTime
```

Built with `MpInstant.atZone` (keeps that instant) or `MpZonedDateTime.of(localDateTime, zone)`; no public constructor,
no `copy`. Equality is instant and zone; `isSameInstant` compares the instant alone. `compareTo` orders by instant, then
local date-time, then zone id. `plus(Duration)` is a function, not an operator.

`parse(iso, zone)` reads the text as an instant (its own zone, none = UTC), then shows it in `zone`. Gotcha:
`toIsoString()` has no offset, so `parse(toIsoString())` gives back the later of two equal wall times in a DST overlap
as the earlier one, one hour off (`2025-10-26T01:30Z` in Berlin is 02:30+01:00 and comes back as 02:30+02:00). To
round-trip (to the millisecond), store the instant: the kotlinx serializer and slumber write `ts`.

## MpTimezone

```kotlin
val berlin = MpTimezone.of("Europe/Berlin")
val utc = MpTimezone.UTC
val system = MpTimezone.systemDefault

berlin.offsetSecondsAt(instant)   // 7200 in summer, 3600 in winter
berlin.offsetMillisAt(instant)    // 7200000 in summer

MpTimezone.supportedIds  // 591: the 590 zone ids java.time, Intl and native all resolve (tzdb 2025b), plus "Z"
```

`MpTimezone.of` takes any id; one outside `supportedIds` may still resolve on some platforms.

## Timezones on Kotlin/JS

No setup. On JS, zone offsets come from the browser's IANA database via `Intl.DateTimeFormat` — no bundled data. The
zone math is shared with JVM/Native and follows java.time: a DST-gap local time moves forward by the gap (02:30 reads
back as 03:30 in `hour` / `datetime`); an overlap takes the earlier offset; adding days/months keeps the time of day (and
the current offset in an overlap); a start of day whose midnight is in a gap is the end of the gap. A zoned value built
from an instant (`MpInstant.atZone`) keeps it, so both sides of an overlap are distinct values (keep the instant
when storing them; the ISO text loses the later one).

Case variants of the supported ids are refused on the JVM and JS: JS rejects them (`europe/berlin`) with
`IllegalTimeZoneException`, like java.time. JS still resolves case variants of unlisted ids, and ids java.time refuses
such as `EST` or `ROC`. Native does not refuse a case variant itself; on a case-insensitive file system (macOS,
Windows) it may resolve.

Only RAW kotlinx zones (`TimeZone.of("Europe/Berlin")`) need data in the browser. Add `io.peekandpoke.kraft:addons-datetime`
and call one loader once at startup (DCE keeps just that dataset):

- `installFullTimezones()` / builder `fullTimezones()` — all zones, full history, ~713 KB / 37 KB gzip
- `installTimezones1970to2030()` / `timezones1970to2030()` — ~130 KB / 18 KB gzip
- `installTimezones10YearRange()` / `timezones10YearRange()` — ~±5 years from build, ~40 KB / 10 KB gzip

## Periods

```kotlin
// Date-only period (years, months, days)
val datePeriod = MpDatePeriod(years = 1, months = 2, days = 15)
val parsed = MpDatePeriod.parse("P1Y2M15D")

// Full period with time components (all default to 0)
val fullPeriod = MpDateTimePeriod(days = 5, hours = 3, minutes = 30)

// Apply to dates and instants
date.plus(datePeriod)
instant.plus(fullPeriod, timezone)
```

## Comparisons

The date and time types implement `ComparableTo<T>` with standard operators and readable infix functions:

```kotlin
val a = MpLocalDate.of(2025, 1, 1)
val b = MpLocalDate.of(2025, 6, 15)

a < b                          // true
a.isLessThan(b)                // true
b.isGreaterThan(a)             // true
a.isLessThanOrEqualTo(b)       // true
```

## Ranges

A two-ended range always has both ends. An open range is the type's `Partial`: `from = null` is no start, `to = null`
no end; both default to null.

- **MpLocalDateRange**: half-open `[from, to)`, with `numberOfDays`, `numberOfNights`, `asListOfDates()`,
  `asDatePeriod`, `asClosedRange`, `toZonedTimeRange(tz)`, `asPartialRange()`, `compareTo(MpDatePeriod)`
- **MpClosedLocalDateRange**: closed `[from, to]` (`from == to` is one day; a shared boundary day intersects), with the
  same members, `asOpenRange` in place of `asClosedRange`
- **MpInstantRange**: half-open, with `duration`, `atZone(tz)`, `atSystemDefaultZone()`, `plus` / `minus` (`Duration`,
  or `value, DateTimeUnit, timezone`); factory `of(from, duration)`
- **MpZonedDateTimeRange**: half-open, ends compared by instant, with `duration`, `asDateRange()`, `toInstantRange()`,
  `atZone(tz)`, `plus` / `minus` (`Duration`, or `value, DateTimeUnit` in the range's own zones),
  `compareTo(MpTemporalPeriod)` (throws when `from` plus the period lies past the platform's dates); factories
  `of(from, duration)`, `of(from, period)`; `cutAway` gives its pieces the zone of `from`, and with nothing to cut
  returns the range itself
- All four: `isValid`, `isNotValid`, `contains(point)`, `contains(range)`, `intersects()`, `touches()`,
  `isAdjacentTo()`, `mergeWith()`, `cutAway()`; `forever`, `beginningAt(x)`, `endingAt(x)` return the Partial

```kotlin
val fromMarch = MpLocalDateRange.beginningAt(MpLocalDate.of(2025, 3, 1))  // Partial(from = 2025-03-01, to = null)
MpLocalDateRange.forever == MpLocalDateRange.Partial.empty                 // true: Partial()

fromMarch.contains(MpLocalDate.of(2030, 1, 1))  // true: a null end is unbounded
fromMarch.hasStart                              // true; also hasEnd, isOpen, isNotOpen
fromMarch.asValidRange()                        // null unless both ends are set and in order
```

- A Partial answers `contains(point)`, `contains(range)`, `contains(partial)`, `intersects(range)`,
  `intersects(partial)`; ends in the wrong order contain nothing, no exception. The zoned Partial compares by instant and
  has `contains(MpLocalDateTime, zone)`.
- Conversions keep a null end null: `atZone` (instant, zoned Partial), `toInstantRange()` (zoned), `asClosedRange` /
  `asOpenRange` (date Partials); `asDateRange(tz)` / `asDateRange()` give a `MpClosedLocalDateRange.Partial` whose last
  date is that of the last instant before `to` (an end at midnight ends on the day before); an empty or reversed
  range gives an invalid one, 0 days. The two
  date Partials do not query each other: convert with `asOpenRange`.
- A Partial has no arithmetic and no length (`plus`, `mergeWith`, `cutAway`, `numberOfDays`, `asListOfDates`,
  `duration` are on the two-ended ranges).
- Querying an open range in a database needs the null case per end. "contains t" for the half-open types, karango:
  `(IS_NULL(r.p.from) OR r.p.from.ts LTE t) AND (IS_NULL(r.p.to) OR r.p.to.ts GT t)`; monko:
  `and(or(Filters.eq(from.toFieldPath(), null), from.property<Long>("ts") lte t), or(Filters.eq(to.toFieldPath(), null), to.property<Long>("ts") gt t))`.
  `MpClosedLocalDateRange.Partial` stores `to` as the `ts` of that day's start in UTC: use `GTE` / `gte` with `t` the
  day's `ts`; `GT` drops the last day.

The same rules on every range type:

- `isValid` is `from < to` (closed date range: `from <= to`).
- `isAdjacentTo` needs both ranges valid; the zoned range compares by instant (one instant in two zones is adjacent).
- `touches` is false when either range is reversed; an empty range touches as a point. `mergeWith` follows.
- Invalid: `duration` is `Duration.ZERO`, `numberOfDays` 0, `asListOfDates()` empty.
- `numberOfDays` counts calendar days (`to` minus `from`, plus 1 when closed), at most `Int.MAX_VALUE`;
  `numberOfNights` is one less, never below 0. `[2025-03-10, 2025-03-15)` has 5 days and 4 nights.
- `asListOfDates()` is a lazy `ComputedList` (ultra:common): each date computed when read, read-only. `size`, `get`,
  `first`, `last`, iteration are cheap at any length; `toList()`, `map`, `filter` build every date. Up to
  `Int.MAX_VALUE` dates: with user input, check `size` before `map` / `toList()`.
- `MpClosedLocalDateRange.asOpenRange` on a `to` of 999999999-12-31 and `MpLocalDateRange.asClosedRange` on a `to` of
  -999999999-01-01 throw `DateTimeArithmeticException` (no day after / before); so do their Partials, the closed
  range's `asDatePeriod` and `fromMorningToEvening`, and `asDateRange` of an empty or reversed instant or zoned range
  whose `from` is on -999999999-01-01. The predicates, `numberOfDays` and `asListOfDates()` work there.

### MpLocalTimeSlot

A slot of the day: `from` and `duration`; `to` is derived (`EndOfDay` for an end at midnight). It may cross midnight and
last longer than a day; always finite. No public constructor.

```kotlin
val morning = MpLocalTimeSlot.of(from = MpLocalTime.of(9, 0), to = MpLocalTime.of(12, 0))  // also of(from, 3.hours)
val night = MpLocalTimeSlot.of(from = MpLocalTime.of(22, 0), to = MpLocalTime.of(6, 0))   // overnight, 8h
MpLocalTimeSlot.ofSecondsOfDay(32400, 43200)  // 09:00 - 12:00
MpLocalTimeSlot.completeDay                   // 00:00 for 24h, to = 24:00
night.crossesMidnight                         // true; endDayOffset 1
night.formatHhMm()                            // "22:00 - 06:00"

// On a date, by the clock: 7 real hours on the night clocks spring forward
MpLocalDate.of(2025, 3, 29).toRange(night, MpTimezone.of("Europe/Berlin")).duration  // 7h
```

- The factories normalise: the start wraps into the day, below zero is empty, every length from `MAX_DURATION_MILLIS`
  (2^53 - 1 ms, about 285,000 years) on, `Duration.INFINITE` included, is cut to it.
- Without a date a slot is a daily pattern: `contains`, `intersects`, `touches`, `isAdjacentTo`, `mergeWith`,
  `cutAway` work on the 24-hour clock, across midnight; 24 hours or more covers the whole clock.
- `splitWithGaps(duration, gap)` returns a lazy `ComputedList`, at most `Int.MAX_VALUE` parts: check `size` with user
  input.
- `MpLocalDate.toRange(slot, zone)` always returns a two-ended `MpZonedDateTimeRange`. A time in a skipped hour moves to
  the transition (02:30 becomes 03:00; `atTime` gives 03:30), a repeated hour takes its first occurrence. A start the
  platform cannot represent throws `IllegalArgumentException`; an end past it stops at the last representable time.
  In a region zone: JS -271821-04-22T00:00 to +275760-09-11T00:00 local, native -999999999-01-04T00:00 to
  +999999999-12-29T00:00 local; no limit on the JVM or for fixed offsets (an end past 999999999-12-31 stops there).
- `MpLocalTimeSlot.Partial(from, to)`: a null `from` is 00:00, a null `to` is 24:00 (`Partial()` the whole day,
  `Partial(from = 22:00)` 22:00 to 24:00, no wrap). `beginningAt(time)` / `endingAt(time)` return it; no `forever`.
  Same queries and flags as the range Partials; `asValidSlot()` is `of(from, to)` or null (an end missing, or empty).

Create ranges from types:

```kotlin
val range = instant.toRange(2.hours)                    // MpInstantRange
val dateRange = date.toRange(MpDatePeriod(days = 7))    // MpLocalDateRange
val zonedRange = zoned.toRange(MpDateTimePeriod(months = 1))
```

## Kronos — Testable Clock

```kotlin
// Production
val kronos = Kronos.systemUtc
kronos.instantNow()

// Tests — fixed clock
val frozen = Kronos.fixed(MpInstant.parse("2025-01-01T00:00:00Z"))
frozen.instantNow()  // always the same

// Advancing clock: chained advances (also repeated mutate { advanceBy(..) }) collapse into one offset
val advanced = frozen.advanceBy(2.hours)

// Lazy offset: called once, on the first read, never while chaining; retried if it throws
val shifted = Kronos.systemUtc.advanceBy { loadOffsetFromDb() }

// Mutable clock: advanceBy on a mutable returns a NEW clock that follows it; mutate moves it
val mutable = frozen.mutable()
mutable.mutate { advanceBy(1.hours) }
mutable.set(Kronos.fixed(MpInstant.parse("2030-01-01T00:00:00Z")))
// set/mutate throw IllegalArgumentException for a clock that reads the mutable itself —
// seen through mutable and advanceBy layers only (not lambdas or custom clocks); not safe for concurrent writers

// Serializable description; a chain describes as ONE AdvancedBy, old nested descriptors still load
val descriptor = advanced.describe()   // KronosDescriptor.AdvancedBy(durationMs, inner)
val again = descriptor.instantiate()
// Gotcha: a fixed clock describes as SystemClock — it does not round-trip

// Inject via Kontainer
val blueprint = kontainer {
    singleton(Kronos::class) { Kronos.systemUtc }
}
```

## Formatting Tokens

`yyyy`, `yy`, `MM`, `MMM`, `dd`, `HH` (24 for `EndOfDay`), `mm`, `ss`, `SSS`, `Z` (`+0200` on a zoned value, `Z` at UTC
and on the other types), `'literal'`

The formatter never throws: unknown or malformed tokens pass through as literals.

## Serialization

All types are `@Serializable` with kotlinx.serialization. Slumber codec support via `MpDateTimeModule`.

`MpInstant`, `MpZonedDateTime`, `MpLocalDateTime` and `MpLocalDate` are stored as `{ts, timezone, human}`
(`MpDateTimeRawData`); `MpLocalTime` as milliseconds, `MpTimezone` as its id. Karango and Monko generate query paths
for that shape: query on `ts` (epoch millis), `import io.peekandpoke.ultra.datetime.ts`, e.g.
`FILTER(job.dueAt.ts LTE now.toEpochMillis())`. Only `ts` is a contract: `timezone` is a literal `"UTC"` for all but
`MpZonedDateTime` (a filter on it compiles and matches nothing), and `human` is a debug rendering with no stable format.

A null end of a `Partial`: kotlinx `Json` (default settings) writes no key (`forever` is `{}`) and reads a missing key as
null; slumber (karango, monko) writes `"to": null`. A slot is stored as `{"from", "duration", "to"}` in milliseconds;
`duration` decides, `to` is derived for queries (86400000 for an end at midnight, `to < from` overnight).

## JVM Interop

```kotlin
// Mp -> java.time
val javaInstant = mpInstant.jvm
val javaDate = mpDate.jvm

// java.time -> Mp
val mpInstant = javaInstant.mp
val mpDate = javaDate.mp
```

## kotlinx-datetime interop

kotlinx types appear in the API as inputs (e.g. `atZone(TimeZone)`, `plus(1, DateTimeUnit.DAY, tz)`) and through these
converters (all targets):

```kotlin
mpInstant.kotlinx        // kotlin.time.Instant          instant.mp
mpDate.kotlinx           // LocalDate                    localDate.mp
mpDateTime.kotlinx       // LocalDateTime                localDateTime.mp
mpTime.kotlinx           // LocalTime (EndOfDay: 23:59:59.999999999) localTime.mp (truncated to millis)
mpTimezone.kotlinx       // TimeZone                     timeZone.mp
mpDatePeriod.kotlinx     // DatePeriod (months -> years) datePeriod.mp
mpDateTimePeriod.kotlinx // DateTimePeriod (normalised)  dateTimePeriod.mp   (truncated to millis)
```

Gotcha: `MpTimezone.kotlinx` throws on JS for region ids unless a js-joda dataset is loaded — ultra itself never needs it.
