# ULTRA-00377: Vault: SharedRepoClassLookup caches misses for any name, unbounded

> **Status (2026-12-03): IN PROGRESS.**
>
> **Part of:** ULTRA-00254 (Epic: Persistence (vault, Karango, Monko))

## Why this exists

Found by the ULTRA-00374 review (round 2, 2026-12-02), pre-existing on master. `SharedRepoClassLookup` is a kontainer
singleton that caches lookups by collection name, misses included. `RefCodec` resolves a ref by the prefix of its id
(`Database.getRepositoryOrNull(name)`), and that prefix comes from stored or client-sent data. Resolving refs with
many distinct unknown prefixes grows the cache for the life of the process, without bound (a slow memory leak an
outside caller can drive through any endpoint that awakes a `Ref` from a request body).

The maintainer (2026-12-02): "File a ticket (Recommended)".

## The work

- The set of repositories is fixed at start: answer an unknown name from that set without caching it (cache only
  registered names, or precompute the map at start). Keep the miss answer and message unchanged.
- Check other caches keyed by caller-influenced names in ultra/vault (and the codec's type caches) for the same shape.

## Acceptance

- [ ] A test: resolving many distinct unknown names leaves the lookup's cache at its fixed size; known names still
      resolve. RED first.

## History

- 2026-12-02: created.
- 2026-12-02: filed at the maintainer's request (from the ULTRA-00374 review).
- 2026-12-03: IN PROGRESS.
