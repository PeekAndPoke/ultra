# ULTRA-00376: Monko: a String _id that looks like an ObjectId does not round-trip

> **Status (2026-12-02): IN PROGRESS.**
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

Found by the ULTRA-00111 review (round 2, security reviewer, 2026-11-30), pre-existing, verified by the coordinator.
`insert(key = "<24 hex chars>", value)` stores the key as a String `_id` (`MonkoDriver.insertOne`), but `findById`,
`save` and `remove(entity)` turn any key that looks like an ObjectId into an ObjectId
(`monko/core/src/main/kotlin/MonkoDriver.kt:84-86`, `toBsonId`). So the lookup misses the document, and saving the
`Stored` a query returned upserts a SECOND document under an ObjectId `_id`: a silent duplicate. A key that came from
Mongo's own ObjectId still round-trips. `funktor/cluster/.../locks/monko/MonkoGlobalLocksRepo.kt:46-52` works around it
with its own `findById`. Keys at risk: anything hash- or hex-derived of exactly 24 hex characters.

The maintainer (2026-11-30): "File a ticket (Recommended)".

## Decide before implementing

- How the driver knows the stored type: keep it on the `Stored` (the cursor records whether `_id` was an ObjectId),
  or try both forms on lookup / write (two-form filter `{_id: {$in: [String, ObjectId]}}`), or never convert and
  store auto-generated ids as hex Strings from now on (then old ObjectId documents need the conversion). Pick the
  one that keeps both kinds of existing documents working.
- The entity cache key must follow the chosen id form (from ULTRA-00372, whose Monko driver now caches every read and
  write under `"<collection>/<_key>"`). With the two-form match, an upper-case hex id names the same document as its
  lower-case form: it is an alias, so normalise it to lower case where the Ref id is built or the cache is keyed, or a
  Ref by one form misses what was cached by the other. Note for the track that owns `RefCodec` (keys the cache by the
  Ref id verbatim): ULTRA-00372 did not touch it.

## Decided (maintainer, 2026-12-02)

**"Two-form match + duplicate check (Recommended)":** lookups, saves and removes match `_id` in both forms (the String
and, when the key is 24 hex characters, the ObjectId: `{_id: {$in: [key, ObjectId(key)]}}`); `toBsonId` becomes that
two-form filter in one place. A save that finds nothing inserts with the form a new document would get (a String for a
caller-given key, an ObjectId for a generated one). A documented query or validate report finds existing duplicates
(the same hex as String and ObjectId in one collection) for manual clean-up. The lock repo's workaround is removed.

## The work

- The chosen round-trip for findById, save, remove(entity), deleteOne, the ULTRA-00111 legacy path
  (`replaceExisting`), and every direct driver use that filters by `_id`.
- Remove the lock repo's workaround once the default works.

## Acceptance

- [ ] Tests both ways on a real Mongo: a String `_id` of 24 hex chars and an ObjectId `_id`: query, findById, save
      (no second document), remove. RED first.
- [ ] Mutation-checked (persistence).

## History

- 2026-11-30: created.
- 2026-12-02: note from ULTRA-00372 (cache key follows the id form) added to "Decide before implementing".
- 2026-11-30: filed at the maintainer's request (from the ULTRA-00111 review).
- 2026-12-02: decided by the maintainer (two-form match + duplicate check).
- 2026-12-02: DESIGNED.
- 2026-12-02: IN PROGRESS.
