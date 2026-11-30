# ULTRA-00371: Monko TTL indexes expire nothing (expiresAt is a Long, not a BSON Date)

> **Status (2026-11-30): IN PROGRESS.**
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

- [ ] E2e on a real Mongo: a document past its expiry is deleted by the server's TTL monitor (it runs every 60 s; the
      test may lower `ttlMonitorSleepSecs` on the test server or poll with a bound), for each of the four repos or a
      shared mechanism tested once plus a per-repo shape check.
- [ ] Old documents without the Date field: handled as decided, tested.
- [ ] Karango unchanged (its TTL tests still green).
- [ ] Mutation-checked (persistence).

## History

- 2026-11-29: created.
- 2026-11-29: shape and old-document handling decided by the maintainer; starts after wt/vault-small merges.
- 2026-11-30: IN PROGRESS.
