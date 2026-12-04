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

- [x] Tests with controlled timings (a fake clock or stopwatch) on both drivers: no double counting, explain apart,
      Monko `timeMs` filled. RED first.

## Done (2026-12-04)

- `Entry.totalNs` leaves out `measureExplain` (KDoc states the rule). The clock seam (`nanoTime`) is an internal
  constructor of `StopWatch.Impl`, `Entry.Impl` and `DefaultQueryProfiler`; the public constructors are unchanged.
- Karango: bind-variable serialization in `measureSerializer`; each later batch (`nextBatch`) in `measureIterator`.
- Monko: documents fetched under `measureQuery`, then deserialized apart; `countDocuments` of a filtered find is a
  second `measureQuery` entry; `MonkoCursor.timeMs` reads the profiler entry's total. The driver hands the entry in
  through an internal constructor; the public constructor, `_timeMs` included, is unchanged. No public API changes.
- Insights (Kraft and Vue): every Explain cell carries the hint "not in the total".
- Docs: `cursor.timeMs` in `vault/cursor.astro` and the `vault.md` mirror.
- Tests, RED first for the right reason, then GREEN: `QueryProfilerSpec` (fake clock), `E2E-QueryProfiling-Spec`
  (Karango, with a later-batch test), `MonkoQueryProfilingSpec`, `MonkoCursorSpec` (timeMs), `InsightsVaultBindValuesSpec`
  (both backends end to end), `InsightsPagesSpec` (jsTest), `tabs.spec.ts` (vueVerify). The driver specs use a
  test-only `TickingQueryProfiler`; its total is the `Entry` interface's own getter.
- Mutants on the final code, each killed, then restored and rerun green: Monko `timeMs` adding the explain
  (`MonkoCursorSpec`, `MonkoQueryProfilingSpec`); Karango's later batches in `measureQuery` (later-batch test); Monko's
  count in `measureIterator` (count test). The RED runs before the fix are the mutants for the other parts.
- Green: vault 394, Karango 1714, Monko 434, funktor:all 642 (EntityCacheCoherenceE2eSpec 157), inspect jsTest 20,
  vueVerify 112; docs build.

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-12-03: IN PROGRESS.
- 2026-12-04: implemented on wt/profiling; awaiting `/feature-review`.
- 2026-12-04: `MonkoCursor`'s public constructor restored (`_timeMs`); the profiler entry goes in through an internal one.
