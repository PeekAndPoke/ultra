# ULTRA-00375: Query profiling: totalNs counts sequential work once; Monko timings

> **Status (2026-12-03): IN PROGRESS.**
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

From the ULTRA-00140 re-verification against master d76f8dd0 (2026-11-30, read-only reviewer, spot-checked by the coordinator). Findings B4 and A6, plus two gaps found on the way.

- `QueryProfiler.kt:168-173` `totalNs` adds up all stopwatches: Karango runs query and EXPLAIN concurrently
  (`KarangoDriver.kt:132-157`), so with explain on a query looks twice as slow; Monko measures deserialization inside
  the query timing (`MonkoDriver.kt:519-546`), so it counts twice (a 500 ms query shows about 900 ms).
- Monko never fills `Cursor.timeMs` (`MonkoDriver.kt:553-562`, always 0.0) and does not measure `countDocuments`
  (`:549-551`). Karango's bind-variable serialization (`KarangoDriver.kt:120`) is unmeasured.

## Decided (maintainer, 2026-11-30)

**"Sequential work, explain apart (Recommended)":** `totalNs` is the wall time of the work done in sequence for the
caller: query + fetch + deserialization, each counted once; explain is shown separately and not added. Monko measures
fetch and deserialization separately, measures `countDocuments`, and fills `Cursor.timeMs` from the profiler as
Karango does; Karango wraps its bind-variable serialization in `measureSerializer`.

## The work

- The rule in `QueryProfiler` (KDoc + the sum), both drivers' measurements, the insights rendering of explain time.

## Acceptance

- [ ] Tests with controlled timings (a fake clock or stopwatch) on both drivers: no double counting, explain apart,
      Monko `timeMs` filled. RED first.

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-12-03: IN PROGRESS.
