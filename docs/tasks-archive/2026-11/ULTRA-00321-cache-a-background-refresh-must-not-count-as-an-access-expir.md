# ULTRA-00321: Cache: a background refresh must not count as an access (expireAfterAccess, LRU)

> **Status (2026-11-26): DONE.** Gate PASS in round 1; merged into master (9823374b) with ULTRA-00365; CHANGELOG cf6aefb3.
>
> **Part of:** ULTRA-00255 (Ultra libraries epic)

**Plan:** ULTRA-00316 (close the open epics), track B. Found by the reviews of ULTRA-00159 (cache scan findings).

## Why this exists

`FastCache` with `refreshAfterWrite` reloads a value in the background. That reload is recorded like a read by a
caller: it renews `expireAfterAccess` and moves the key to the young end of the LRU order. A key that nobody reads
any more but that keeps being refreshed is therefore never idle and is evicted last.

The maintainer (2026-11-14): "I guess it should not count as access."

## Decide before implementing

- Confirm the rule: only a caller's `get`/`getOrPut` counts as an access; a refresh and its write count as neither an
  access nor (for `expireAfterAccess`) a renewal.
- Whether a refresh may still renew `expireAfterWrite` (it is a write) or whether the hard TTL of the refresh
  behaviour is the only bound.

## Decided (maintainer, 2026-11-26)

Asked one at a time, with an example each:

1. **A refresh is no access** ("Refresh is no access"). Only a caller's `get` / `getOrPut` / `has` counts as an
   access. A background refresh renews neither `expireAfterAccess` nor the LRU position. The refresh's write still
   counts as a put in the statistics.
2. **A refresh renews the write TTL** ("Refresh renews write TTL"). A refresh stores a new value, so it renews
   `expireAfterWrite` and the refresh's own hard TTL, as a caller's put does (as in Caffeine).

## The work

- Tests first: a refreshed but unread key expires after `expireAfterAccess`; a refreshed but unread key is evicted
  before a read one when the cache is full.
- Change the tracking in `ultra/cache/src/commonMain/kotlin/FastCache.kt`; mutation check on the new tests.
- Docs: the cache page and its LLM mirror say what counts as an access.

## Acceptance

- Both tests green on JVM and JS, red without the change.
- CHANGELOG names the behaviour change (no compile signal).

## Implementation notes

All in `ultra/cache/src/commonMain/kotlin/`; line numbers as of the review round 1 fixes.

- `FastCache.kt:240`: `PutAction` carries an `internal val byRefresh`; the public constructor `PutAction(key, value)`
  stays (a caller's put), the flag only through an internal one. No public API change, so no compile signal. Custom
  behaviours still see a refresh as a plain `PutAction` (not exposed; a maintainer call if wanted).
- `FastCache.kt:1301`: `replaceIfUnchanged` (the refresh path) records `PutAction(byRefresh = true)`. Everything
  settled in ULTRA-00159 is unchanged: identity compare, dropped result, retry every pass, token claims.
- `FastCache.kt:295`: `ActionUpdates.lastAccessByKey` (internal): per key the last action that is no refresh write,
  or the refresh write when the batch holds nothing else for the key. A refresh neither hides a read before it nor
  counts as one.
- `ExpireAfterAccessBehaviour` (`:345`, `:358`) and `MaxEntriesBehaviour` (`:471`, `:485`) iterate it; a refresh
  write keeps the stamp and only stamps a key not tracked yet (else such a key would never expire / never count).
- `MaxMemoryUsageBehaviour` (`:589`, `:644`): sizes the refreshed value anew (via `lastWriteByKey`, as before) but
  keeps the access stamp, through the new `ValueSortedMap.update` (`ValueSortedMap.kt:113`): an unchanged sort key
  keeps its node id, so the entry also keeps its place among entries stamped in the same pass. A key untracked
  because an over-budget eviction was spared by the pending refresh write is tracked anew at `now`.
- Sparing (`:1077`, `:1102`, `:1334`, `:1369`): `pendingKeys` holds two bits per key, `PENDING_BY_CALLER` (anything
  but a refresh write) and `PENDING_WRITE` (a put, a refresh's included). `SparedBy.ANY_PENDING_ACTION` is renamed
  `PENDING_CALLER_ACTION`: a pending refresh write no longer spares an access-ordered eviction (it is no access),
  while it still spares write-based expiry, the refresh hard TTL and the over-budget eviction (`PENDING_PUT`), as
  before. `refreshableValue` (`:1283`) still skips a key with any pending write.
- Unchanged and pinned: `ExpireAfterWriteBehaviour` and the refresh's `writeTimestamps` take a refresh write as a
  write (renews `expireAfterWrite` and `hardTtl`); `StatisticsBehaviour` counts it as a put.
- KDoc: `ExpireAfterAccessBehaviour`, `MaxEntriesBehaviour`, `MaxMemoryUsageBehaviour`, `RefreshAfterWriteBehaviour`,
  the builder's `maxEntries` / `maxMemoryUsage` (the soft bound is about reads and writes by a caller).
- Docs: `docs-site/src/pages/ultra/cache/refresh.astro` (the "open question" paragraph replaced),
  `eviction.astro` (what counts as an access, soft bound, table), `docs-site/src/data/llms/cache.md` (matrix,
  access definition, LRU soft bound, refresh features). An access is a `get`, `getOrPut`, `has` or `put` by a caller
  (a caller's `put` always renewed `expireAfterAccess`; unchanged).

## Test evidence

New: `ultra/cache/src/commonTest/kotlin/FastCacheRefreshIsNoAccessSpec.kt` (10 tests, `TestTimeSource`, every
platform), plus `ActionUpdatesSpec` "lastAccessByKey ..." and two `ValueSortedMapAdditionalSpec` "update ..." tests.

RED on the unchanged code (master 7273e892, jvmTest, 267 tests, 4 failed), each for the right reason:

| Test | Failure on the old code |
|---|---|
| expireAfterAccess: a refreshed but unread key expires, a read one stays | keys `[a, b]`, expected `[b]` |
| maxEntries: a refreshed but unread key is evicted before a read one | keys `[a, c]`: the read `b` was evicted |
| maxMemoryUsage: a refreshed but unread key is evicted before a read one | keys `[a, c]`: the read `b` was evicted |
| expireAfterAccess: a pending refresh write does not spare an expired entry | keys `[a]`, expected none |

Pins, green on the old code by design (the decision keeps that behaviour): refresh sized anew, `expireAfterWrite`
renewed, hard TTL renewed, a put and no hit in the statistics, a pending refresh write spares `expireAfterWrite`.
The tie test ("keeps its place among keys accessed in the same pass") was added after the RED run; the old code
fails it as well (mutant M0 below).

Mutants (jvmTest; backup with `cp`, restore, `cmp` equal after each):

| Mutant | Red tests |
|---|---|
| M0 `isRefreshWrite` always false (the old behaviour; allTests) | jvm, js and linuxX64 each 6 failed: the 4 RED tests above, the tie test, and the `lastAccessByKey` unit test |
| M1 expireAfterAccess stamps a refresh write | expireAfterAccess: refreshed but unread key expires |
| M2 maxEntries stamps a refresh write | maxEntries: refreshed but unread key evicted first |
| M3 maxMemoryUsage stamps a refresh write | maxMemoryUsage: refreshed but unread key evicted first; tie test |
| M3b maxMemoryUsage `data[key] = ...` instead of `update` (fresh id) | tie test |
| M4 a pending refresh write spares an access-ordered eviction | pending refresh write does not spare expireAfterAccess |
| M5 expireAfterWrite ignores a refresh write | expireAfterWrite: keeps refreshing, does not expire |
| M6 refresh `writeTimestamps` ignore a refresh write | hard TTL test (and 7 more: the key is then refreshed every pass) |
| M7 a pending refresh write is no pending write | pending refresh write spares expireAfterWrite |
| M8 statistics count a refresh as a hit | statistics: a put, not a hit |
| M9 maxMemoryUsage does not resize a refresh | sized anew; also `FastCacheOverBudgetEntrySpec` refresh test |

Suites after the change (`console/wt-gradle.sh :ultra:cache:allTests -x generateDocs --continue`, counted from
`.build-claude/ultra/cache/test-results/*/TEST-*.xml`, no stale file):
jvmTest 271 tests / 39 files, jsBrowserTest 258 / 32, linuxX64Test 236 / 30; 0 failures, 0 errors, 0 skipped on each;
`FastCacheRefreshIsNoAccessSpec` 10 of 10 on each platform. BUILD SUCCESSFUL.

Docs: `pnpm install --frozen-lockfile` and `pnpm astro build` in `docs-site`: 118 pages, no error.

## Review record (ledger)

Round 1 (rung 1, reviewer-opus-high x2): implementation and code style CLEAN, domain CLEAN. The "unsure" calls were
judged right: the refresh flag stays internal, a caller's `put` is an access, a pending refresh write no longer
spares an access-ordered eviction, and the `SparedBy` rename is free (private).

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MINOR | `docs-site/src/pages/ultra/cache/refresh.astro:29-31`, `llms/cache.md` | the refresh is proactive (every stale key, read or not), unlike Caffeine; say so and add `expireAfterAccess` to the example | out-of-scope | the maintainer decided refreshAfterWrite becomes read-triggered like Caffeine (new ticket, same branch); a note on the proactive refresh would be wrong soon |
| 1 | MINOR | `ValueSortedMapAdditionalSpec.kt:10-19` | the update test does not check the values in `ascending()` | fix | asserts `ascending().toList()`; mutant: drop `sorted[indexOfInSorted(prev)] = node` (`ValueSortedMap.kt:123`) -> red ("expected a2 but was a"), only that test |
| 1 | MINOR | `FastCacheOverBudgetEntrySpec.kt:214-216` | comment explains the old refresh-as-access rule | fix | reworded: "k" is put last, so it is the most recently accessed |
| 1 | MINOR | `FastCacheRefreshIsNoAccessSpec.kt` SpareRig | its scope is not cancelled when an assertion fails | fix | `SpareRig(time, scope)` takes `newScope(Dispatchers.Unconfined)`, cancelled in `afterTest` |
| 1 | MINOR | `llms/cache.md:99-101`, `eviction.astro:94` | broken and over-long lines | fix | reflowed |
| 1 | MINOR | `ValueSortedMap.kt:8`; `FastCache.kt` defensive branches | "six members" is seven now; say when each "stamp an untracked key" branch fires | fix | seven; comments at `FastCache.kt:355`, `:483`, `:640` |
| 1 | MINOR | `FastCache.kt:644` | a refresh as the only action for an untracked key stamps it `now` (youngest) | fix (comment only) | behaviour kept; the comment says once per key, only after an over-budget eviction the refresh write spared, or a `process()` that threw |

**Verdict:** round 1 CLEAN (no CRITICAL or MAJOR).

## Changelog text

```
- ultra/cache: a background refresh (refreshAfterWrite) no longer counts as an access (ULTRA-00321).
  Behaviour change, no compile signal. Its result renews neither expireAfterAccess nor the LRU order of
  maxEntries and maxMemoryUsage, so a key not read again after its refresh now expires and is evicted
  first (since ULTRA-00365 only a read starts a refresh). It is still a write: it renews expireAfterWrite and the refresh hardTtl, maxMemoryUsage sizes the
  new value, and the statistics count it as a put. An access is a get, getOrPut, has or put by a caller.
```

## History

- 2026-11-14: created on the maintainer's word ("yes followup ticket").
- 2026-11-26: both questions decided by the maintainer; implementation started on `wt/cache-refresh`.
- 2026-11-26: IN PROGRESS.
- 2026-11-26: implemented on `wt/cache-refresh` (tests RED first, 11 mutants red, docs); review gate next.
- 2026-11-26: review round 1 CLEAN on both charters; MINORs fixed, item 1 out of scope (refresh becomes
  read-triggered, maintainer).
- 2026-11-26: Changelog text adjusted for ULTRA-00365 (a refresh is read-triggered now; same branch).
- 2026-11-26: merged into master (9823374b); CHANGELOG written (cf6aefb3). Docs changed in the same branch
  (refresh, eviction, LLM mirror): no DOCS follow-up needed. DONE.
- 2026-11-26: DONE.
