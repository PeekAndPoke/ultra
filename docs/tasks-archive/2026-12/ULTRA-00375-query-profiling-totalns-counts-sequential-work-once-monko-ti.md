# ULTRA-00375: Query profiling: totalNs counts sequential work once; Monko timings

> **Status (2026-12-04): DONE.**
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
- Monko: the documents are streamed and each deserialized as it arrives (`measureDeserializer`); the wait for the
  first is `measureQuery`, a wait that blocks for a later one `measureIterator` (Gate round 1, MAJOR A);
  `countDocuments` of a filtered find is a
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

## Gate round 1 (2026-12-04): NOT CLEAN

Two MAJORs (A from both reviewers, verified by the coordinator) and six MINORs; all fixed in one batch.

- **MAJOR A, memory:** the Monko find read every raw document (`flow.toList()`) before deserializing, so every find
  held all raw maps beside all entities, and the plain `map` lost cancellation between documents. Fixed:
  `readDocuments` (monko, internal) streams through `buffer(Channel.BUFFERED).produceIn`; each document is
  deserialized as it arrives (`measureDeserializer`), the wait for the first is `measureQuery`, a wait for a later
  one `measureIterator`. **Batch timing:** only waits that block are timed; a document already buffered is taken
  untimed (`tryReceive`), so the iterator records at most one timing per document; how many depends on scheduling and
  the read-ahead, not on the database's batches.
  Accumulating into one timing per batch would need a new `StopWatch` method (public API), so not done. The
  producer is cancelled in `finally` (error and cancellation); `ensureActive` between documents. New
  `MonkoReadDocumentsSpec`: streaming (gated flow), the query/iterator split on one thread, error and cancellation
  close the producer, a database error is thrown as it is. RED against the old read-all-first behaviour (4 of 5;
  the error test is a guard). `MonkoQueryProfilingSpec` totals now add the waits a real MongoDB happens to need
  (one step each): a fixed literal cannot hold against a live server.
- **MAJOR B, docs:** `Cursor.timeMs` KDoc (only the in-memory cursors always 0.0; 0.0 when profiling is off; the
  sequential work, explain not in it; Karango's grows as collected) and `NullQueryProfiler` (Karango and Monko).
  No other claim found (docs-site, llms, skills); CHANGELOG left to the coordinator.
- MINOR 1: `measureQuery` / `measureIterator` KDoc true for both drivers.
- MINOR 2: the count comment says "when a filter is set"; behaviour unchanged (follow-up ticket by the coordinator).
- MINOR 3: `cursor.astro` and the `vault.md` mirror: read `timeMs` after collecting.
- MINOR 4: both insights UIs sum each entry's total from query + iterator + serializer + deserializer
  (Kraft `slices.kt`, Vue `slices.ts`; the tabs use it). Pinned with `record-vault.json`'s first query
  (stored 43696774 ns with the explain; parts 1.25 ms): vueVerify (that query and the strip, 15.81 ms) and jsTest
  (the same entry's numbers).
- MINOR 5: `QueryProfilerSpec` uses distinct durations (1, 2, 4, 8, 16; expect 15). Mutant explain-for-serializer:
  RED (1 failure), restored.

## Gate round 2 (2026-12-04): CLEAN

Both charters: 0 CRITICAL, 0 MAJOR. The MINORs, wording only, no behaviour change:

- `VaultTab.vue` heading said the per-query totals are not summed: now "Totals are summed here: each query's from
  its four parts, the header across queries"; the long line wrapped. Kraft's `VaultTab.kt` had no such wording.
- `measureIterator` KDoc: fetching that runs while the caller deserializes is not counted (Monko reads ahead), so
  the two drivers' Iterator figures are not directly comparable.
- "Done" above describes the streaming read.
- The proposed CHANGELOG below: Monko `timeMs` filled when profiling is on; Monko finds stream.
- `finally { channel.cancel() }` in `readDocuments` is belt-and-braces: `coroutineScope` already cancels the producer
  when the reading fails or is cancelled. Removing it is an equivalent mutant, so it is not counted as mutation-tested.

## Gate round 3 (2026-12-04): CLEAN at rung 2

Both charters clean. Recorded, without change:

- Records without measure parts would read 0 ms in the insights UIs, now that they sum the parts. Does not survive:
  `VaultCollector` has stored all five measures since its first commit (440160b8); only hand-reduced test fixtures
  lack them.
- The streaming producer also runs with profiling off (`Entry.Null`): a coroutine and a channel hop per document.
  Accepted and kept simple; an `Entry.Null` fast path is possible later.
- With profiling on, up to two timings per document (`measureIterator` and `measureDeserializer`) in
  `StopWatch.Impl`'s list. The insights record stores only `totalNs` and `count`; accumulating per batch would need a
  new public `StopWatch` method.
- Wording: the `totalNs` KDoc gives the reason for both drivers (Karango runs the EXPLAIN beside the query, Monko
  after the read); the proposed CHANGELOG says "a bounded read-ahead" instead of "up to 64".

## Gate round 4 (2026-12-04): CLEAN at rung 3, the gate has passed

Both charters clean. The last MINORs, fixed:

- The vueVerify old-record test read `record-vault.json`, which `refresh.mjs` regenerates; it now renders an inline
  old entry (stored total 43696774 ns, parts 1.25 ms), Kraft's `oldVaultSlice` twin. Mutant "slices.ts reads the
  stored totalNs": RED (that test only), restored, `cmp` equal, GREEN.
- `readDocuments` KDoc and the Gate round 1 note: at most one iterator timing per document, how many depends on
  scheduling and the read-ahead, not on the database's batches.
- The UI comments (`slices.kt`, `slices.ts`, `VaultTab.vue`) and the proposed CHANGELOG: an older Monko record's
  Query time still includes its deserialization; not repairable from the record.
- The proposed CHANGELOG no longer says Monko finds stream (master already did); it says they read ahead while the
  caller deserializes. The ULTRA-00374 line to correct at merge is noted there.

### Proposed CHANGELOG text (for the coordinator)

- Query profiling (ULTRA-00375): `Cursor.timeMs` and the profiler's `totalNs` are the work done in sequence for the
  caller, each part once; the EXPLAIN is no longer in them. Karango's `timeMs` now also includes the bind-variable
  serialization and the fetching of later batches. Monko's `timeMs` is filled when profiling is on (0.0 otherwise;
  it was always 0.0), and a filtered Monko find records two query timings (the find and its count). Monko finds
  read ahead (bounded) while the caller deserializes; Monko's Iterator time counts only waits that block, fetching
  hidden behind deserialization is not counted. Insights records written before this store totals that include the
  explain, and an older Monko record's Query time includes its deserialization; the insights UI now sums each
  query's total from its parts, which repairs the first but not the second.

Note for the merge: the ULTRA-00374 CHANGELOG line "always 0.0 with Monko" must be corrected (the coordinator, on
master).

## History

- 2026-11-30: created.
- 2026-11-30: filed from the ULTRA-00140 re-verification (maintainer: "Close both, 4 tickets").
- 2026-12-03: IN PROGRESS.
- 2026-12-04: implemented on wt/profiling; awaiting `/feature-review`.
- 2026-12-04: `MonkoCursor`'s public constructor restored (`_timeMs`); the profiler entry goes in through an internal one.
- 2026-12-04: gate round 1 NOT CLEAN (2 MAJOR, 6 MINOR); all fixed in one batch, see above.
- 2026-12-04: gate round 2 CLEAN; the wording MINORs fixed, see above.
- 2026-12-04: gate round 3 (rung 2) CLEAN; wording fixed, three points recorded, see above.
- 2026-12-04: gate round 4 (rung 3) CLEAN, the gate has passed; last MINORs fixed, see above.
- 2026-12-04: DONE.

## Archive (2026-12-04)

Merged to master as 28505025. Gate (standard): round 1 NOT CLEAN (2 MAJOR: Monko read every raw document first; the
`Cursor.timeMs` KDoc), fixed; rounds 2, 3 and 4 CLEAN. The coordinator ran the ladder wrong (incident 2026-12-04):
round 2 should have run at level 2 and ended the loop; rounds 3 (level 2) and 4 (level 3) were extra, both clean.
Full suite green on the final tree (97c73186): 20972 tests, 0 failures, 0 errors, 4 skipped. No public API change;
the docs page and the LLM mirror were updated in this ticket, so no DOCS follow-up. Out of scope, for a possible
follow-up: every filtered Monko find also runs `countDocuments`, including lookups by id (two round trips).
