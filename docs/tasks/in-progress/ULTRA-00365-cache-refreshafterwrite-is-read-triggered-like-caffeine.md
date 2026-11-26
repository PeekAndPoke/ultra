# ULTRA-00365: Cache: refreshAfterWrite is read-triggered, like Caffeine

> **Status (2026-11-26): IN PROGRESS.**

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

## History

- 2026-11-26: created.
- 2026-11-26: the four design questions decided by the maintainer; built on `wt/cache-refresh` after ULTRA-00321.
- 2026-11-26: IN PROGRESS.
