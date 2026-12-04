# ULTRA-00377: Vault: SharedRepoClassLookup caches misses for any name, unbounded

> **Status (2026-12-04): DONE.**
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

- [x] A test: resolving many distinct unknown names leaves the lookup's cache at its fixed size; known names still
      resolve. RED first.
- [x] The e2e (`RefPrefixLookupE2eSpec`) ran green on both backends (2026-12-04, see Test evidence).

## Implementation notes

**Choice: cache only names that resolved** (not a map precomputed at start). `SharedRepoClassLookup` is a kontainer
singleton with no constructor dependencies, by design (`vault_module.kt:28-31`): the repositories reach it only through
the dynamic `Database` of each request. Precomputing would need the repository list in the singleton, i.e. a new
constructor dependency (which makes the kontainer downgrade it to one instance per request, losing the cache) or a
new public method. Caching only hits keeps every signature and gives the same bound: the registered names are fixed
at start, so the map holds at most one entry per repository. An unknown name scans `repositories.all()` each time,
in memory and without I/O, the same cost as the first miss of a name today.

- `ultra/vault/src/jvmMain/kotlin/caching.kt:110`: the name map is a `ConcurrentHashMap` (it never holds a null now).
- `ultra/vault/src/jvmMain/kotlin/caching.kt:118`: `getOrPut(name)` returns a cached hit, else computes; only a
  non-null result is put (`putIfAbsent`, so a racing caller gets the same class).
- `ultra/vault/src/jvmMain/kotlin/caching.kt:121,124`: `internal` `cachedNameCount` and `isNameCached(name)` for
  the tests. No public API change.
- `ultra/vault/src/jvmMain/kotlin/caching.kt:99-104`: class KDoc says which map caches misses and why names do not.
- Unchanged: the type map (`caching.kt:108`) still caches misses; `RefCodec`'s answer and message
  (`slumber/RefCodec.kt:56-57`) and `Database.getRepository(name)`'s message (`Database.kt:208-210`).

### Other caches checked (keyed by something a caller can influence)

| Cache | Key | Verdict |
|---|---|---|
| `SharedRepoClassLookup` names, `ultra/vault/.../caching.kt:110` | ref id prefix (stored or client data) | FIXED here |
| `SharedRepoClassLookup` types, `ultra/vault/.../caching.kt:108` | `KClass` from code: route param types (`funktor/core/.../broker/vault/vault.kt:26`), `Ref<T>` type args (`tools/DatabaseGraphBuilder.kt:80`) | bounded by loaded classes, no input reaches it; kept |
| `DefaultEntityCache`, `ultra/vault/.../caching.kt:63` | ref ids, misses included (`RefCodec.kt:74`) | per kontainer (dynamic, `vault_module.kt:45`), dropped with the request; bounded by what one request reads; kept. See "For the review gate" |
| `DatabaseGraphBuilder.visitedTypes`, `ultra/vault/.../tools/DatabaseGraphBuilder.kt:47` | `KType` of code | per builder, from code; kept |
| slumber `PolymorphicAwaker.map`, `ultra/slumber/.../polymorphism/PolymorphicAwaker.kt:38` | discriminator | fixed allow-list built at construction, read only; bounded |
| slumber `SlumberConfig.Lookup`, `ultra/slumber/.../SlumberConfig.kt:41-42` | `KType` | declared types, polymorphic targets and runtime classes of slumbered values; bounded by loaded classes |
| slumber `Codec.class2typeCache`, `ultra/slumber/.../Codec.kt:30` | `KClass` | bounded by loaded classes |
| slumber `SlumberCache`, `funktor/rest/.../index_jvm.kt:67` | slumbered values (responses) | `FastCache` capped at a tenth of the heap; slumber side only; bounded |
| slumber `EnumCodec.lookUp`, `ultra/slumber/.../objects/EnumCodec.kt:27` | enum name | fixed at construction; bounded |
| funktor `IncomingConverter`/`OutgoingConverter`/`IncomingConverterLookup`, `value_class.kt:45,84` | `KType` of routes | from code; bounded |
| funktor auth `SessionCache`, `funktor/auth/.../SessionStore.kt:392,413` | session id, user id | TTL per entry, session id length gate (`SessionStore.kt:156`), expired entries pruned past 10k (`:434-438`); designed in ULTRA-00136; bounded |
| karango/monko `dbCache` (`karango/core/.../index.kt:57`, `monko/core/.../index.kt:44`), `MonkoDriver.versions:73` | config, client | from config; bounded |

No other unbounded cache keyed by request input was found, inside or outside ultra/vault. (The slumber TODO(scan) notes on
unsynchronized maps are concurrency, not growth, and not this ticket's.)

## Test evidence

**RED before the fix** (`console/wt-gradle.sh :ultra:vault:jvmTest`, XML: 394 tests, 4 failures, 0 errors):

- `SharedRepoClassLookupSpec` "getOrPut by name does not cache a miss": callCount expected 2, was 1.
- `SharedRepoClassLookupSpec` "many distinct unknown names leave the name cache at its size": expected 1, was 1001.
- `DatabaseSpec` "many distinct unknown names leave the name cache at the registered names": expected 1, was 1001.
- `RefCodecSpec` "refs naming many distinct unknown collections leave the name cache at its size" (refs awoken from a
  document, as a JSON body gives it, resolved through `RefCodec`): expected 1, was 1001.

**GREEN after the fix**, final tree: `:ultra:vault:jvmTest` XML 29 suites, 394 tests, 0 failures, 0 errors, 0
skipped. `:funktor:all:compileTestKotlinJvm` compiles the e2e.

**e2e GREEN** (2026-12-04,
`console/wt-gradle.sh :funktor:all:jvmTest --tests "io.peekandpoke.funktor.RefPrefixLookupE2eSpec"`, XML: 4 tests, 0 failures, 0 errors:
KARANGO and MONKO x KNOWN_FIRST and UNKNOWN_FIRST).
`funktor/all/src/jvmTest/kotlin/RefPrefixLookupE2eSpec.kt` boots an app via `AppSpec`, posts 5 requests of 100
distinct unknown ref prefixes each to a test route that awakes `List<Ref<Any>>` from the JSON body and resolves them,
and asserts: every answer is exactly "A ref id names the collection '<prefix>', which has no repository"; the
process-wide lookup's size is unchanged and holds none of the prefixes; a seeded document under a known prefix
resolves before or after the flood, and its name is then in the lookup (proof the spec reads the same singleton the
requests use); the lookup never holds more names than there are repositories.

Whole suites on the final tree: `:funktor:all:jvmTest` XML 43 suites, 644 tests, 0 failures, 0 errors;
`:funktor-demo:server:test` XML 9 suites, 57 tests, 0 failures, 0 errors.
`:ultra:vault:jvmTest` 29 suites, 394 tests, 0 failures, 0 errors.

### Mutants (each: `cp` backup, mutate, `:ultra:vault:jvmTest`, restore with `cp`, `cmp` OK)

| # | Mutation | Result | Killed by | e2e |
|---|---|---|---|---|
| M1 | name map back to a `NullableCache` that caches misses (in a second map) | red, 4 | callCount (`SharedRepoClassLookupSpec:112`); the other three fail at the known-name count (0, not 1): wrong reason, so M1b | red, 4: known name not in the lookup (`RefPrefixLookupE2eSpec:193`), wrong reason as in vault; M1b covers it |
| M1b | misses cached in the same map under a marker class | red, 4 | the count after the flood: `SharedRepoClassLookupSpec:112,127`, `DatabaseSpec:113`, `RefCodecSpec:162` | red, 4: no unknown prefix is cached (`RefPrefixLookupE2eSpec:210`), e.g. expected 1 but was 501 |
| M2 | hits not cached | red, 4 | "caches the first value", the three count tests | not run |
| M3 | the cache is never read | red, 2 | "caches the first value", "must not be computed again" (`SharedRepoClassLookupSpec:129`) | not run |
| M4 | the first put returns null | red, 14 | known names resolve (`DatabaseSpec`, `RefCodecSpec`, `SharedRepoClassLookupSpec`) | not run |
| M5 | `isNameCached` always false | red, 1 | `SharedRepoClassLookupSpec:121` | not run |
| M6 | `cachedNameCount` capped at 1 | red, 1 | `DatabaseSpec:119` (count 2 after both known names) | not run |
| M7 | `RefCodec` miss message changed | red, 4 | the new `RefCodecSpec` test and three existing ones | not run |
| M8 | `Database.getRepository(name)` miss message changed | red, 1 | the new `DatabaseSpec` test (only it pins that message) | not run |

The e2e was run against M1 and M1b only (each: `cp` backup, mutate, run the spec, restore with `cp`, `cmp` OK).

### For the review gate

- `DefaultEntityCache` still caches ref-id misses, per kontainer. Not changed here. Long-lived kontainers checked
  (2026-12-04), none keeps one entity cache across unbounded input:
  - Requests: one kontainer per call (`funktor/core/src/jvmMain/kotlin/ktor_call.kt:27-30`, demo
    `funktor-demo/server/src/main/kotlin/kontainer.kt:23-35`).
  - Workers: a fresh kontainer per tick (`funktor-demo/server/src/main/kotlin/server.kt:31`, `init.clone()`), and one
    per worker within it (`funktor/cluster/src/jvmMain/kotlin/workers/WorkersFacade.kt:54-56`).
  - Background jobs: one tick drains every due job in one kontainer
    (`funktor/cluster/src/jvmMain/kotlin/backgroundjobs/BackgroundJobs.kt:475-535`), but the entity cache is cleared
    before each job (`BackgroundJobs.kt:487`), so it is bounded per job. Job data awakes through `DataCodec`
    (`BackgroundJobs.kt:42`, `SlumberConfig.default`, no vault module), so job data never reaches `RefCodec`.
  - SSE: the session keeps the call's kontainer for its life (`funktor/rest/src/jvmMain/kotlin/routing.kt:324-345`).
    The only SSE routes are the demo showcase
    (`funktor-demo/server/src/main/kotlin/api/showcase/SseShowcaseApi.kt:18,36`), which resolve no refs.
    A future SSE handler that resolves client-chosen refs in a loop would grow that cache.
  - Websockets: no server-side websocket in funktor or the demo (only the test client, `AppUnderTest.kt:226`).
  - The `init` kontainer (`funktor/core/src/jvmMain/kotlin/app.kt:138`) lives for the app, used for lifecycle setup;
    nothing found that resolves refs through it.
- An unknown name now scans the repository list on every resolve (in memory, no I/O) instead of once.

## Changelog text

- **Vault:** `SharedRepoClassLookup` no longer caches repository names that resolve to nothing. A ref id's collection
  prefix comes from stored or client-sent data, so refs with many distinct unknown prefixes grew this process-wide
  cache without bound. Only registered names are cached now; the answer and message for an unknown name are
  unchanged (ULTRA-00377).

## Gate round 1 (2026-12-04)

CLEAN on both charters: 0 CRITICAL, 0 MAJOR. MINORs (wording only, no behaviour change), all applied:

- `Database.kt` class KDoc: says what is cached (by type, misses included; by name, only names that resolve).
- `caching.kt` `nameLookup`: comment that the singleton is shared across request threads, so it must stay a
  `ConcurrentHashMap` (ULTRA-00012 H2). Added a stress smoke test to `SharedRepoClassLookupSpec` (8 threads x
  known and unknown names; count and values checked).
- Ticket: "no other unbounded cache"; `SessionCache` row; `SlumberConfig.Lookup` row widened; `BackgroundJobs.kt:487`.
- `funktor/rest/.../routing.kt` `handleSse` KDoc: SSE is installed in funktor-demo (two public showcase routes), not
  dormant; the in-session 401/404 is what stays unexercised.

## History

- 2026-12-02: created.
- 2026-12-02: filed at the maintainer's request (from the ULTRA-00374 review).
- 2026-12-03: IN PROGRESS.
- 2026-12-03: implemented (cache only resolved names), unit RED then GREEN, 9 mutants all red; e2e written, not run
  (local Arango and Mongo down).
- 2026-12-04: DBs restarted; the e2e still cannot run: the worktree's Arango database `ultra_wt_miss_cache` is gone
  (1228 database not found, 15 of 16 repositories failed in beforeSpec; Mongo fine). `:ultra:vault:jvmTest` again: 29
  suites, 394 tests, 0 failures, 0 errors. Long-lived kontainer check for `DefaultEntityCache` added above.
- 2026-12-04: databases recreated by the maintainer. e2e GREEN (4 cases), RED under M1b (right reason) and M1 (wrong
  reason, as in vault); `:funktor:all:jvmTest` and `:funktor-demo:server:test` green. Acceptance item ticked.
- 2026-12-04: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); wording MINORs applied, stress smoke test added;
  `:ultra:vault:jvmTest` XML 29 suites, 395 tests, 0 failures, 0 errors.
- 2026-12-04: DONE.

## Archive (2026-12-04)

Merged to master as c63b8737. Gate: round 1 CLEAN on both charters (rung 1); the MINORs fixed in 33b82666 and
checked by the coordinator (comments and KDoc only). Full suite green on the final tree: 20955 tests, 0 failures,
0 errors, 4 skipped. No public API change, so no DOCS follow-up.
