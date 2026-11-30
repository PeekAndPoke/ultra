# ULTRA-00371: Monko TTL indexes expire nothing (expiresAt is a Long, not a BSON Date)

> **Status (2026-11-30): DONE.** Gate CLEAN in round 1 (MINORs applied); merged into master (189b4356); full suite on the branch 20 264 tests, 0 failures.
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

Found by the ULTRA-00300 security review (2026-11-29) and already noted in code at
`funktor/auth/src/jvmMain/kotlin/db/monko/MonkoAuthRecordsRepo.kt:71-74`: a MongoDB TTL index only deletes documents
whose indexed field is a BSON Date (or an array of Dates). Monko's TTL indexes sit on fields stored as a Long, so they
expire nothing, and the collections grow forever. Karango's TTL indexes work (Arango reads epoch seconds).

The four Monko TTL indexes (check each field's stored type; the first two are confirmed Long epoch seconds):
- `funktor/logging/src/jvmMain/kotlin/monko/MonkoLogRepository.kt:51-54` (`expiresAt`, 30 days): the persisted log,
  superuser-readable via `LoggingApi`, keeps every line for ever. With ULTRA-00300 lines no longer quote stored
  values, but URLs, referers and app log text stay.
- `funktor/auth/src/jvmMain/kotlin/db/monko/MonkoAuthRecordsRepo.kt:76-79` (`expiresAt`): expired auth records
  (one-shot tokens, sessions) accumulate; `hasNotExpired()` in `AuthRecordStorage` is the only expiry boundary.
- `funktor/cluster/src/jvmMain/kotlin/storage/monko/MonkoRandomCacheRepository.kt:46-49`.
- `funktor/cluster/src/jvmMain/kotlin/backgroundjobs/monko/MonkoBackgroundJobsArchiveRepo.kt:32-35`.

The maintainer (2026-11-29): "Ticket, this round (Recommended)".

## Decide before implementing

- The shape: a BSON Date field written beside the Long (e.g. `expiresAtDate`, written by the Monko repo or its
  slumberer on every insert / save) with the TTL index on it, versus changing how the Long is stored. The entity types
  are shared with Karango (`KarangoLogEntry`), so the Karango shape must not change.
- Old documents: they carry no Date field. Options: a one-off cleanup at boot (delete where `expiresAt < now`), a
  backfill, or accept that only new documents expire. A migration-free path is preferred.

## Decided (maintainer, 2026-11-29)

1. **Shape** ("Date field beside the Long (Recommended)"): the Monko repos write a BSON Date copy of `expiresAt`
   (e.g. `_ttl`) on every insert and save, through ONE shared Monko mechanism used by all four repos (a `ttlIndex`
   form or a repo write hook); the TTL index moves to the Date field. Entities and Karango unchanged.
2. **Old documents** ("Leave old rows"): rows written before the fix keep no Date field and are not cleaned up or
   backfilled; only rows written after the upgrade expire. Say so in the CHANGELOG and docs (how to delete the old
   ones by hand, e.g. `deleteMany({_ttl: {$exists: false}, expiresAt: {$lt: <now>}})`).

## The work

- Per index: write the Date, move the TTL index to it (the stricter index check of ULTRA-00141 sees the change; what
  ensure does with it follows that ticket's decision), handle old documents.
- Remove the stale note in `MonkoAuthRecordsRepo.kt:71-74`.
- Docs: the logging page and any Monko page that mentions TTL indexes; Monko `ttlIndex` KDoc says the field must be a
  Date (or the builder refuses a non-Date field, if that can be checked).

## Acceptance

- [x] E2e on a real Mongo: a document past its expiry is deleted by the server's TTL monitor (it runs every 60 s; the
      test may lower `ttlMonitorSleepSecs` on the test server or poll with a bound), for each of the four repos or a
      shared mechanism tested once plus a per-repo shape check.
- [x] Old documents without the Date field: handled as decided, tested.
- [x] Karango unchanged (its TTL tests still green).
- [x] Mutation-checked (persistence).

## Implementation notes (2026-11-30)

Stored types checked: all four `expiresAt` are `Long` epoch seconds (`KarangoLogEntry.kt:12`, `AuthRecord.kt:273`
`Long?`, `RawCacheData.kt:19`, `BackgroundJobArchived.kt:16`). The shared mechanism is a `ttlIndex` form:

- `monko/core/src/main/kotlin/MonkoIndexBuilder.kt:359` `ttlIndex { fromEpochSeconds { it.expiresAt } }`: typed to a
  `Long?` path; the index key is `_ttl` (`TtlIndexBuilder.DATE_FIELD`, :344); the default name stays
  `ttl-<field>` (:365); one per repository and no `field` beside it (:393, refused with `IllegalStateException`).
- `monko/core/src/main/kotlin/MonkoRepository.kt:27` writes `_ttl = Date(seconds * 1000)` (clamped against
  overflow; removed while the field is null). Insert (:216) and save (:227) pass it to `MonkoDriver.insertOne` /
  `replaceOne` as a `beforeWrite` (MonkoDriver.kt:401, :432); `protected fun withTtlDate(document)` (:76) is for
  repos that write whole documents themselves.
- Write paths of the four repos: insert, save (also the upsert of `RandomCacheStorage.put`), `tryInsert` of the log
  appender, and the direct `replaceOne` of `MonkoAuthRecordsRepo.replaceIfClaimedBy` (MonkoAuthRecordsRepo.kt:213,
  calls `withTtlDate`). No other write touches `expiresAt`: `MonkoLogRepository.bulkSetState` sets `state` only; the
  auth `deleteMany` / `deleteOne` paths remove. No batch insert exists in Monko.
- Repos: MonkoLogRepository.kt:53, MonkoAuthRecordsRepo.kt:74 (stale note removed), MonkoRandomCacheRepository.kt:47,
  MonkoBackgroundJobsArchiveRepo.kt:33.
- **MonkoLogRepository.kt:54 now uses `expireAfter(expireAfterSecs)` (30 days), as Karango does.** It had
  `expireAfter(0)` on `expiresAt`, which for a log entry is its CREATION time: once the index works, that would have
  deleted every log line within a minute. The unused `expireAfterSecs` parameter and the ticket's "30 days" say what
  was meant.
- Existing databases: the index keeps its name `ttl-expiresAt`, its keys change from `expiresAt` to `_ttl`, so the
  ULTRA-00142 rule "other key NAMES are rebuilt" applies: `ensureIndexes()` drops the old index by its stale key
  pattern and creates the new one in its place (`ReCreated`). Nothing lingers as excess, `validateIndexes()` is clean.
  Had the default name followed the key (`ttl-_ttl`), the old index would have stayed as excess (mutant M8).
- Old documents (decision 2): left as they are; tested that the TTL monitor leaves them and that the documented
  `deleteMany({_ttl: {$exists: false}, expiresAt: {$lt: <now epoch SECONDS>}})` removes exactly them.
- Reading ignores `_ttl` (Slumber skips unknown keys): checked by `findById` / `findAll` in both specs.

## Tests

- `monko/core/src/test/kotlin/io/peekandpoke/monko/MonkoTtlSpec.kt` (10): the definition (key, name, refusals), the
  Date copy (millis, nested path, null, overflow), and on a real MongoDB: insert / save / null expiry, the index on
  `_ttl`, the pre-existing collection (old `ttl-expiresAt` on `expiresAt` -> `ReCreated`, no excess, next ensure a
  no-op), and the **server's TTL monitor deleting an expired document** while a live one and a pre-fix one stay, then
  the hand clean-up. The test lowers `ttlMonitorSleepSecs` to 1 via `setParameter` on the test server (allowed for
  the root user; the old value is read with `getParameter` and put back in `finally`), and polls with a 30 s bound
  (75 s if the parameter cannot be set; the clue says which). Deleted within ~2 s.
- `funktor/all/src/jvmTest/kotlin/MonkoTtlE2eSpec.kt` (6): the app booted with logging, cluster and auth on Monko
  (own collection names): after start each of the four TTL indexes covers `_ttl` (logs: 2592000 s, others 0); an old
  index on `expiresAt` is rebuilt by `ensureIndexes()` for each; every write path writes `_ttl` = `expiresAt * 1000`:
  log appender (insert) and `LogsStorage.update` (save); auth `create` (insert), `save`, `replaceIfUnclaimed`
  (direct replace, follows a changed expiry); random cache first put (insert) and second put (save); archive save
  (insert).
- RED before the fix: MonkoTtlE2eSpec 6/6 failing on master code (index keys `["expiresAt"]`, `_ttl` null on every
  write path). MonkoTtlSpec with the builder form in place but the write path not wired: 3 of 10 failing: insert /
  save `_ttl` null, and the monitor did not delete within 30 s with `ttlMonitorSleepSecs` lowered (right reasons);
  the third, the pre-existing case, failed on a wrong expectation of mine (a repeated identical create is a no-op,
  `Ensured`, not `Kept`), corrected. Its rebuild was shown RED by mutants M4 and M8.

Mutants (cp backup, restored, cmp clean each time; counts from XML):

| # | Mutant | Result |
|---|---|---|
| M1 | insert writes no `_ttl` | MonkoTtlSpec 2/10 RED (writes, monitor); E2e 4/6 RED (all four insert paths) |
| M2 | save writes no `_ttl` | MonkoTtlSpec 1/10 RED; E2e 3/6 RED (log update, auth save, cache second put) |
| M3 | `replaceIfClaimedBy` without `withTtlDate` | E2e 1/6 RED (auth) |
| M4 | index key stays the epoch field | MonkoTtlSpec 4/10 RED; E2e 2/6 RED |
| M5 | Date from seconds, not millis | MonkoTtlSpec 4/10 RED (incl. the monitor deleting the live row) |
| M6 | archive repo still `field { it.expiresAt }` | E2e 3/6 RED |
| M7 | log index `expireAfter(0)` | E2e 2/6 RED (2592000 expected, 0 deployed) |
| M8 | default name from the key (`ttl-_ttl`) | MonkoTtlSpec 3/10 RED; E2e 2/6 RED (old index left behind) |

Suites (XML): `:monko:core:test` 331 tests, 0 failures, 0 errors; `:funktor:auth:jvmTest` 322/0/0;
`:funktor:logging:jvmTest` 14/0/0; `:funktor:cluster:jvmTest` 162/0/0; `:funktor:all:jvmTest` 301/0/0. These include
the Karango specs of those modules (LogsStorageKarangoSpec, AuthRecordStorageKarangoSpec, BackgroundJobWithKarangoSpec,
KarangoGlobalLockProviderSpec, ...); Karango code is unchanged. JVM compile sweep (compileKotlin, compileTestKotlin,
compileKotlinJvm, compileTestKotlinJvm): 0 errors. Docs build: 119 pages, clean.

Docs: `docs-site/src/pages/ultra/monko/indexes-and-hooks.astro` and `docs-site/src/data/llms/monko.md` (the form, `_ttl`,
the rebuild of the old index, the hand clean-up); `docs-site/src/pages/ultra/funktor/logging.astro` (a Retention
section) and a short Logging section in `docs-site/src/data/llms/funktor.md` (it had none).

## Review round 1 (2026-11-30)

CLEAN (0 CRITICAL, 0 MAJOR). The coordinator confirmed the log reading: `KarangoLogEntry.expiresAt = createdAt / 1000`
and Karango's log TTL is `expireAfter(expireAfterSecs)`, so `expireAfter(expireAfterSecs)` on Monko is right. Four
MINORs applied in one batch:

1. MonkoTtlSpec monitor test on the shared server: lowers `ttlMonitorSleepSecs` only when it reads more than 1,
   restores the server default 60 (never the value read, which may be an overlapping run's 1), always polls with the
   75 s bound; the comment says why and that a killed JVM leaves 1 s (harmless).
2. Changelog text: no mixed deployment or rollback (the old release rebuilds the index on `expiresAt`, it flaps).
3. Changelog text and both doc pages plus mirrors: clean up pre-upgrade rows BEFORE upgrading, while the old index
   serves the query; the first start builds the new index over the whole collection and waits for it.
4. The generic clean-up on the Monko page and mirror subtracts the index's `expireAfter` seconds.

## Changelog text

For the coordinator to put into `CHANGELOG.md`:

```
### Breaking changes
- `monko/core`, `funktor/logging`, `funktor/auth`, `funktor/cluster`, stored shape (no compile signal): the Monko
  TTL indexes of the log, the auth records, the random cache and the background jobs archive now cover `_ttl`, a BSON
  Date copy of `expiresAt` that every insert and save writes beside it. At the next start `ensureIndexes()` rebuilds
  each `ttl-expiresAt` index on `_ttl` (same name, other keys), over the whole collection; the start waits for it.
  Documents written before carry no `_ttl` and are not expired. Delete them by hand BEFORE upgrading, while the old
  index on `expiresAt` still serves the query (afterwards it is a full collection scan):
  `db.<collection>.deleteMany({ _ttl: { $exists: false }, expiresAt: { $lt: <now in epoch SECONDS> - <expireAfter
  seconds> } })`; expireAfter is 0 for `system_auth_records`, `system_random_cache` and
  `system_background_jobs_archive`, 2592000 for `system_logs`. Do not run instances of the previous release beside
  upgraded ones, nor roll back: an old instance rebuilds `ttl-expiresAt` on `expiresAt` (ULTRA-00142 rule), the next
  new one back on `_ttl`, so the TTL index flaps (ULTRA-00371).
- `funktor/logging`, behaviour change: on MongoDB a log line now expires 30 days after it was written, as on ArangoDB
  (`expireAfterSecs`, it was `expireAfter(0)` on an index that expired nothing) (ULTRA-00371).

### Fixes
- `monko/core`: Monko TTL indexes expired nothing: MongoDB expires only BSON Date fields, and Slumber stores
  `expiresAt` as a Long of epoch seconds. New `ttlIndex { fromEpochSeconds { it.expiresAt } }`: insert and save write
  the Date copy `_ttl` (none while the field is null), the index covers it, its default name stays `ttl-<field>`.
  One per repository. Code that writes whole documents itself calls the repository's `withTtlDate(document)`.
  `MonkoDriver.insertOne(collection, value, key)` and `replaceOne(collection, stored)` take an optional
  `beforeWrite` (ULTRA-00371).
- `funktor/auth`, `funktor/cluster`, `funktor/logging`: expired auth records, cache entries, archived jobs and log
  lines on MongoDB are deleted by the server again, as on ArangoDB (ULTRA-00371).
```

## History

- 2026-11-29: created.
- 2026-11-29: shape and old-document handling decided by the maintainer; starts after wt/vault-small merges.
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented on wt/monko-ttl (`ttlIndex { fromEpochSeconds }`, `_ttl`, the four repos, the log
  expiry fixed to 30 days); tests RED first, 8 mutants killed, suites green; review gate next.
- 2026-11-30: review round 1 CLEAN; four MINORs applied (monitor parameter on the shared server, upgrade order,
  no mixed deployment, clean-up subtracts expireAfter); log reading confirmed by the coordinator.
- 2026-11-30: merged into master (189b4356) after a full suite on the branch (20 264 tests, 0 failures, 4 skipped);
  CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. DONE. ULTRA-00136 is unblocked.
- 2026-11-30: DONE.
