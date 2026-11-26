# ULTRA-00365: Cache: refreshAfterWrite is read-triggered, like Caffeine

> **Status (2026-11-26): DONE.** Gate PASS in round 2; merged into master (9823374b); full suite on the branch 19 357 tests, 0 failures; CHANGELOG cf6aefb3.

**Security-critical:** no

## Why this exists

The ULTRA-00321 review (2026-11-26) found that `refreshAfterWrite` is proactive: every loop pass reloads every stale
key in `writeTimestamps`, read or not (`FastCache.kt` RefreshAfterWriteBehaviour.process). Caffeine and Guava refresh
only when a stale entry is read. Example: `refreshAfterWrite(5.minutes)` with `maxEntries(10_000)` reloads up to
10 000 keys every 5 minutes forever, about 33 loads/s, even if nobody reads them. The maintainer chose
"Read-triggered, like Caffeine".

## Decided (maintainer, 2026-11-26)

Asked one at a time, with an example each:

1. **Trigger:** a caller's `get` or `getOrPut` that returns the cached value (a hit) on a stale entry. `has()` only
   checks presence and triggers nothing (as in Caffeine).
2. **Start:** the read returns the stale value at once (stale-while-revalidate). The read is recorded as today; the
   loop sees a read of a stale key and launches the refresh on its next pass (at most one loop period later). No lock
   or coroutine launch on the read path.
3. **Failed load:** the stale value stays; the next read of the key triggers the next attempt (as in Caffeine). No
   retry every pass.
4. **Hard TTL:** unchanged. The loop evicts any key whose last write is older than `hardTtl`, read or not; it becomes
   the natural bound for keys nobody reads. Without a `hardTtl`, an unread stale key stays until another behaviour
   evicts it.

Kept from ULTRA-00321 (same branch): a refresh is no access; a refresh write renews `expireAfterWrite` and the hard
TTL; it counts as a put in the statistics. Kept from ULTRA-00159: identity compare, a dropped result is silent, one
refresh per key at a time (claim token, a caller write frees it).

## The work

- Tests first (RED on the current code): an unread stale key is never reloaded; a read of a stale key returns the stale
  value and the reload starts on the next pass; `has()` triggers nothing; a failed load is retried only on the next
  read, not every pass; the hard TTL evicts an unread key; a `getOrPut` hit triggers; a miss does not refresh (it loads
  through getOrPut as today).
- Change `RefreshAfterWriteBehaviour` (claim stale keys only when the batch holds a caller read hit for them).
- Docs: refresh page, eviction page if it mentions refresh, LLM mirror: read-triggered, like Caffeine; the stale value
  is served while the reload runs; failures retried on the next read; hard TTL bounds unread keys.
- CHANGELOG: behaviour change (no compile signal).

## Acceptance

- [ ] Tests green on JVM, JS and native, RED without the change; mutants on the trigger, the has() exclusion and the
      retry rule.
- [ ] Docs page and mirror true against the code; docs build green.
- [ ] Review gate passed.

## Implementation notes

All in `ultra/cache/src/commonMain/kotlin/FastCache.kt`.

- `:234` `ReadAction` carries an `internal val byHas`; the public constructor `ReadAction(key, value)` stays (a read by
  `get` / `getOrPut`). No public API change, no compile signal. `has()` (`:1180`) records `byHas = true` through
  `readAndRecord` (`:1194`). It stays an access and a hit for every other behaviour (ULTRA-00321); only the refresh
  ignores it. A `getOrPut` hit records the same `ReadAction` as `get` (fast path, and the "another thread won"
  branch); a `getOrPut` miss records a `MissAction` and a `PutAction`, as before, so it starts no refresh.
- `:888` `RefreshAfterWriteBehaviour.process` collects the keys with a caller read (`ReadAction`, not `byHas`) in the
  batch. Write timestamps are updated first, as before, so a put in the same batch makes the key fresh.
- `:918` hard TTL: every tracked key, read or not, by the age of its last write (unchanged rule, own loop now).
- `:929` soft TTL: the tracked keys (the stored instances) that are stale, not hard-expired and in the batch's read
  keys become candidates. Nothing is claimed there (review round 1, MAJOR 1).
- `:949`, `:955` each candidate is claimed in the try; the one open claim (`open`) is cleared once launched or once
  its inline release succeeded, and the `finally` (`:1016`) releases what is still open, counting a release that
  throws as a "refresh release" failure (review round 2). `:1042` `onRelease` is a test seam to make a release throw; the loader, `replaceIfUnchanged` and the claim use the stored key instance, as before
  ULTRA-00365 and as in Caffeine. The read path takes no extra lock and launches nothing.
- `:995` a failed load releases its claim as before; nothing re-claims it until a read: the next read retries.
- Kept: ULTRA-00321 (refresh write is no access, renews write TTLs, counts as a put) and ULTRA-00159 (identity compare,
  dropped result, token claims, a caller write frees the key, a put pending skips the launch).
- Staleness is judged when the loop sees the read, not at the read itself: a read just before the TTL passes, seen by
  a pass just after, triggers. At most one loop period early, the same resolution as every TTL here.
- KDoc: the class (`:826`), the builder (`:195`), `has()`.
- Docs: `docs-site/src/pages/ultra/cache/refresh.astro` (intro and the Caffeine aside: read-triggered; example
  comments; hard TTL bounds unread keys; deduplication; no-access paragraph; error handling and its aside: retried on
  the next read; Combining adds `expireAfterAccess(1.hours)` to drop keys nobody reads), `eviction.astro` (summary
  table row), `docs-site/src/data/llms/cache.md` (matrix trigger, the section intro, deduplication, no access, hard
  TTL, error retry, example comment).

## Test evidence

New: `ultra/cache/src/commonTest/kotlin/FastCacheReadTriggeredRefreshSpec.kt` (7 tests, `TestTimeSource`, every
platform). RED on the unchanged code (branch at 50ae2db0, jvmTest: 278 tests, 7 failed, all for proactivity):

| Test | Failure on the old code |
|---|---|
| a stale key nobody reads is never reloaded | loads 1, expected 0 |
| a get of a stale key returns the stale value, and the reload follows | loads 1 before any read |
| has() triggers no refresh | loads 1, expected 0 |
| a getOrPut hit on a stale key triggers the refresh | loads 1 before the getOrPut |
| a miss refreshes nothing, and a value getOrPut produced is not reloaded unread | loads of "y" 1, expected 0 |
| a failed load is retried on the next read, not on every pass | loads kept rising past 1 without a read |
| the hard TTL evicts a key nobody reads | never evicted: the proactive refresh renewed its write time |

Existing specs updated (each assumed the proactive refresh; each now reads the stale key, or feeds a `ReadAction` to
a hand-driven behaviour):

- `FastCacheRefreshAfterWriteSpec`: all five tests read after the TTL; "failed refresh allows retry on next
  iteration" became "a failed refresh is retried on the next read" (exactly 2 attempts, the second from a read);
  "only one refresh per key" reads in every pass during its window; "hard ttl evicts even during refresh" reads to
  start the slow refresh it is about.
- `FastCacheRefreshIsNoAccessSpec` (ULTRA-00321): a refresh now follows a read, so "refreshed but unread" became
  "not read again after its refresh" (renamed). Gated loaders separate the read time from the refresh write time;
  the statistics test now expects 1 hit (the triggering read), 2 puts.
- `FastCacheRefreshRaceSpec`: reads until each gated load starts; the hand-driven tests feed a read; `FlakyKey.equals`
  returns true for itself first, so the behaviour's own lookups of the instance it holds (equals is called there on
  JS and native) do not spring the trap before the cache's lookup does.
- `ActionTap.refreshStillTracksA` (used by `CacheKnownDefectsSpec` Q1a, `FastCacheClearSpec`, `FastCacheBatchOrderSpec`)
  feeds a read of "a": with an empty batch it could never load, so those three tests would have passed vacuously.
- `FastCacheRefreshConcurrencySpec` (jvm): every pass feeds a read of every key.
- `FastCacheRefreshFailureSpec` (jvm), `FastCacheLoopResilienceSpec`, `FastCacheNonErrorThrowSpec` (js): retries now
  read; the zero-TTL tests read in every poll (else "no load" held trivially); the sub-ms TTL test feeds a read.
- `FastCacheOverBudgetEntrySpec`: reads "k" to refresh it. `FastCacheEvictionDeclineSpec`: the hard-TTL test feeds a
  read, so "hard wins over refresh" is a real choice.

Mutants: jvmTest, own scratchpad folder, `cp` backup, restore, `cmp` equal after each; all 12 red.

| Mutant | Red tests |
|---|---|
| R1 trigger dropped: every tracked key checked each pass (proactive again) | 7 of the new spec, `FastCacheRefreshAfterWriteSpec` x2, `FastCacheOverBudgetEntrySpec` refresh test |
| R2 `has()` counted as a trigger | has() triggers no refresh |
| R3 retry every pass (a failed key re-claimed each pass) | failed load retried on the next read; `FastCacheRefreshAfterWriteSpec` retry test |
| R4 refresh keeps the write time of a removed key | Q1a, the clear test, the miss test (the `refreshStillTracksA` tests are not vacuous) |
| R5 the launch ignores a pending put | a refresh does not start from a value written after the batch |
| R6 no 1 ms floor | the sub-ms expiry and sub-ms refresh TTL tests |
| R7 no release in `finally` of the launch loop | a throwable cutting process() short |
| M1 / M2 / M3 / M3b / M8 (ULTRA-00321, against the reworked spec) | each its reworked test (M3 also the tie test) |

Suites: `console/wt-gradle.sh :ultra:cache:allTests -x generateDocs --continue`, BUILD SUCCESSFUL, counted from
`.build-claude/ultra/cache/test-results/*/TEST-*.xml`, no stale file: jvmTest 278 tests / 40 files, jsBrowserTest
265 / 33, linuxX64Test 243 / 31; 0 failures, 0 errors, 0 skipped on each; the new spec 7 of 7 on each. A rerun after the mutants: jvmTest ran again (278, 0 failed); js and linuxX64 were
up to date, the sources being byte-identical (`cmp`) to that run.

Docs: `pnpm astro build` in `docs-site`: 118 pages, no error.

## Review record (ledger)

Round 1 (two charters): NOT CLEAN, 2 MAJOR (both verified by the coordinator against the code), MINORs.

| Round | Sev | `path:line` | Claim | Disposition | Reason / evidence |
|---|---|---|---|---|---|
| 1 | MAJOR | `FastCache.kt` soft-TTL loop (was `:927-938`) | claims made inside `RunSync` before the `try` whose `finally` releases; lookups with the reader's key instance; an `equals()` throw for read key 2 left key 1 claimed for good | fix | candidates first, no claim, from the stored key instances (`:929`); each claim inside the `try`, released in `finally` unless launched, each release on its own (`:946-1012`); the loader gets the stored key. New test `FastCacheRefreshRaceSpec` "an equals() that throws while the read keys are matched leaves no claim behind" (distinct read instances, "b" read before "a"): RED on 0f781130 (`loaded` was `[a]`, "b" stuck claimed), green with the fix. Mutant X1 (no release in `finally`) -> "a throwable cutting process() short" red |
| 1 | MAJOR | `CacheKnownDefectsSpec.kt:135-162` Q5 | vacuous: nothing read, so no refresh ran across the hard eviction | fix | reads "a" four times between 110 and 190 ms; mutant X2 (`replaceIfUnchanged` replaces when the entry is gone) -> Q5 red |
| 1 | MINOR | `FastCacheEvictionDeclineSpec.kt:96-115` | `error()` in the loader is swallowed, `!hardExpired` unguarded | fix | loads counted, 0 after 50 ms; mutant X3 (drop `!hardExpired`) -> red (also the time-source test) |
| 1 | MINOR | `FastCacheTimeSourceSpec.kt:58-60` | `loads shouldBe 0` vacuous without a read | fix | reads before and after the real-time wait, and in the hard-TTL jumps; mutant X4 (refresh on `TimeSource.Monotonic`) -> red (and 3 `FastCacheRefreshIsNoAccessSpec` tests) |
| 1 | MINOR | (no test) | a read and a put of the same key in one batch | fix | `FastCacheBatchOrderSpec` "a read and a put of a stale key in one batch start no refresh"; mutant X5 (staleness judged on the write times before the batch) -> red |
| 1 | MINOR | docs | `has()` and the snapshots start nothing; "retries on each read" | fix | `refresh.astro` aside, hard TTL paragraph, backoff aside ("at most once per loop pass in which the stale entry was read"); `llms/cache.md` intro and error bullet |
| 1 | MINOR | (no test) | reads during an in-flight claim start no second load | fix | `FastCacheReadTriggeredRefreshSpec` "reads while a refresh is in flight start no second load"; mutant X6 (no dedup) -> red (also 2 older tests) |
| 1 | MINOR | `FastCache.kt:829`, `llms/cache.md:233,240`, `refresh.astro:96` | over-long lines | fix | wrapped |
| 1 | MINOR | `FastCacheLoopResilienceSpec.kt:297-315` | `loads shouldBe 0` with no read | fix (comment) | no read can start a refresh there (evicted at 100 ms, stale only at 200 ms); the comment says so and names where hard-over-refresh is pinned |
| 1 | MINOR | loader got the reader's key instance | | fix | with MAJOR 1 |

`FlakyKey`'s `other === this` shortcut stays: "a throwable cutting process() short" feeds reads with the very instances
the behaviour tracks, and on JS and native a map calls `equals()` also for the same instance; without the shortcut the
trap would spring in the candidate matching (before any claim) instead of in the cache's lookup after the claim, and
mutant X1 would survive there.

Vacuity scan (every refresh-related spec, assertions that hold without a read): `FastCacheRefreshAfterWriteSpec`,
`FastCacheRefreshIsNoAccessSpec`, `FastCacheRefreshRaceSpec`, `FastCacheReadTriggeredRefreshSpec`,
`CacheKnownDefectsSpec` (Q1a via `refreshStillTracksA`, Q5 fixed), `FastCacheClearSpec`, `FastCacheBatchOrderSpec`,
`FastCacheEvictionDeclineSpec` (fixed), `FastCacheOverBudgetEntrySpec`, `FastCacheLoopResilienceSpec` (zero TTLs
read; sub-ms feeds a read; hard-not-above commented), `FastCacheTimeSourceSpec` (fixed, both parts),
`FastCacheRefreshConcurrencySpec`, `FastCacheRefreshFailureSpec`, `FastCacheHotKeySpec` (hard TTL under reads, not
vacuous), `FastCacheNonErrorThrowSpec` (js). No further vacuous assertion found.

After the fixes: allTests BUILD SUCCESSFUL, from the XML, none stale: jvmTest 281 tests / 40 files, jsBrowserTest
268 / 33, linuxX64Test 246 / 31, 0 failures, errors or skipped. Docs build: 118 pages, no error. Mutants X1 to X6
(jvmTest, own scratchpad folder, `cp` / `cmp`): all red as listed.

**Verdict:** round 1 FAIL (2 MAJOR, fixed above); round 2 next.

Round 2: CLEAN (0 CRITICAL, 0 MAJOR); both round 1 MAJOR fixes hold. Two MINORs:

| Round | Sev | `path:line` | Claim | Disposition | Reason / evidence |
|---|---|---|---|---|---|
| 2 | MINOR | `FastCacheRefreshRaceSpec.kt:140-185` | the distinct-instance test is RED only for the old walk order; a claim made inside the new walk would stay green | fix | reads "a", "b" and `trapB` armed: the throw lands on the second key in both walk orders. RED on 0f781130 (plus only the `onRelease` seam, so the new tests compile) and on mutant Y1 (claims made in the soft-TTL walk); green on the fix |
| 2 | MINOR | `FastCache.kt` (was `:964-968`, `:1012`) | `handled++` ran before the inline release, so a release that throws left the key claimed; `runCatching` swallowed a failed release uncounted | fix | the open claim is tracked explicitly and cleared only once launched or released; `finally` releases it under `catchingAll` and counts a failure as "refresh release". Tests: `FastCacheRefreshRaceSpec` "a release that throws once leaves no claim behind" (common), `FastCacheRefreshFailureSpec` "a release that keeps throwing is counted as a failure" (jvm, stdout). Y0 (old code) and Y2 (positional tracking) -> both red; Y3 (`runCatching`, no count) -> the counting test red |

Round 2 mutants: jvmTest, own scratchpad folder, `cp` / `cmp` equal after each, all red as listed.
After the fixes: cache allTests BUILD SUCCESSFUL, from the XML, none stale: jvmTest 283 / 40 files, jsBrowserTest
269 / 33, linuxX64Test 247 / 31, 0 failures, errors or skipped. Full suite on the branch
(`console/wt-gradle.sh --full-suite`, b957d375): BUILD SUCCESSFUL in 14m 30s; all modules from the XML: 1210 files,
55 test-result folders, 19357 tests, 0 failures, 0 errors, 4 skipped, 0 stale.

**Verdict:** round 2 CLEAN.

## Changelog text

```
- ultra/cache: refreshAfterWrite is read-triggered, like Caffeine (ULTRA-00365). Behaviour change, no
  compile signal. Only a get or getOrPut that finds an entry older than the refresh TTL starts a reload: the
  read returns the stale value, the reload starts on the next loop pass. has() starts nothing, and an entry
  nobody reads is no longer reloaded; without a hardTtl it stays until another behaviour evicts it. A failed
  load is retried on the next read, no longer on every pass. The hardTtl still evicts by the age of the last
  write, read or not.
```

## History

- 2026-11-26: created.
- 2026-11-26: the four design questions decided by the maintainer; built on `wt/cache-refresh` after ULTRA-00321.
- 2026-11-26: IN PROGRESS.
- 2026-11-26: IN PROGRESS; implemented on `wt/cache-refresh` (tests RED first, mutants, docs); review gate next.
- 2026-11-26: review round 1 NOT CLEAN (2 MAJOR, MINORs); all fixed with tests and mutants; round 2 next.
- 2026-11-26: review round 2 CLEAN; its two MINORs fixed with tests and mutants.
- 2026-11-26: merged into master (9823374b); CHANGELOG written (cf6aefb3). Docs changed in the same branch
  (refresh, eviction, LLM mirror): no DOCS follow-up needed. DONE.
- 2026-11-26: DONE.
