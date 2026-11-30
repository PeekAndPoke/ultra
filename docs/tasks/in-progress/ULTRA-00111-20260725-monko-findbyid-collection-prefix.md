# ULTRA-00111: Monko `findById` silently coerces a foreign-collection `_id` — Karango does not

> **Status (2026-11-30): IN PROGRESS.** / not scheduled. Surfaced 2026-07-25 by the security review of ULTRA-00113 (value class userid). **Pre-existing** — not introduced by that work, and
> **not exploitable today** (see the guards below).
>
> **Part of:** ULTRA-00254 (Persistence epic)

## The asymmetry

`ultra/vault/src/jvmMain/kotlin/helpers.kt` —
```kotlin
val String.ensureKey get() = if (contains('/')) split('/')[1] else this
```

- **Monko** (`monko/core/src/main/kotlin/MonkoRepository.kt`, `findById`) applies `ensureKey`, so it
  STRIPS any collection prefix. `b2b2cUsers.findById("b2b_users/K")` happily resolves the
  `b2b2c_users` document with key `K` — a DIFFERENT entity than the caller asked for.
- **Karango** (`karango/core/src/main/kotlin/vault/EntityRepository.kt`) issues
  `DOCUMENT(collection, id)`; ArangoDB's two-argument form validates the collection prefix, so the
  same call returns nothing.

So the two supported backends disagree on what a cross-collection `_id` means. Any code that passes
a realm-qualified `_id` to the "wrong" repository is silently wrong on Mongo and correctly empty on
Arango.

## Why it matters (and why it is not urgent)

The exposed shape is: **realm comes from the URL, user id comes from the caller's token.**
`AuthUserAdapter.loadById` is a bare `repo.findById(id)` in all four demo realms, and both
`AuthRealm.refreshToken` and `EmailAndPasswordAuth.setPassword` are reachable that way.

Three independent guards currently hold, which is why this is an idea and not a bug report:
1. `refreshToken` re-validates `expectedUserType` against the freshly minted token.
2. `setPassword` re-derives `ownerId` from the LOADED `user._id`, and still requires the victim's
   current password.
3. `B2bMembersApi.b2bUserOf` has an explicit round-trip guard: `findById(x)?.takeIf { it._id == x }`.

Note that only #3 is explicit about the hazard. The others hold for unrelated reasons, which is a
fragile way to be safe.

## Options

1. **Align Monko with Karango (preferred):** `findById` rejects (returns null for) an id whose
   collection prefix is present and ≠ this repo's `name`. Framework-wide behaviour change — needs its
   own gated feature + a `MatrixTest2d` differential test asserting both backends agree.
2. **Type the boundary:** give `AuthUserAdapter.loadById` a `UserId` parameter and have adapters do
   `findById(id.value)?.takeIf { it._id == id.value }`, making the round-trip guard the default
   everywhere instead of a one-off in the demo.
3. Do nothing; keep it as a red-team probe (ULTRA-00112 (redteam value class userid)
   §3 and §4 cover it).

Option 1 and 2 are complementary — 1 fixes the framework, 2 makes the call sites self-documenting.

## Also worth folding in

`ensureKey` uses `split('/')[1]`, i.e. the segment after the FIRST slash — a key that itself contains
a slash is silently truncated. Decide whether that is a documented constraint or a latent bug.

## Decided (maintainer, 2026-11-30)

**"Align Monko + strict keys (Recommended)":** Monko's id lookups (`findById` and every lookup that uses `ensureKey`)
return null for an id whose collection prefix is present and is not this repository's name, as Karango does; an id
with more than one slash is refused on both backends (null on lookup, an error on write); a `MatrixTest2d`
differential test shows both backends agree. The auth adapters need no change.

## Finding at implementation: Karango coerced too

The premise above is wrong. Karango's `DOCUMENT(repo, id)` (`karango/core/src/main/kotlin/aql/functions_document.kt:28`)
builds `"${repo.name}/${id.ensureKey}"` and has done so since Karango was added: it never used ArangoDB's two-argument
form. The RED run (below) shows `findById("others/k")` on the things repository returning things/k on BOTH backends,
and `remove("others/k")` removing things/k on both. The decided end state (null, both backends agree) therefore changes
Karango as well; the change is breaking on both.

`ensureKey` was already `substringAfter('/')` (since c4379183), not `split('/')[1]`: "a/b/c" gave "b/c".

## Implementation notes

Contract: an id or key names a document of a repository when it is a bare key, or `<repo name>/<key>`. An id of
another collection finds nothing and removes nothing (count 0). A key never contains a slash: an id with more than one
finds nothing on a lookup, and a write given one throws `IllegalArgumentException` (via `require`, as
`VaultConfig.maxHookDepth` does; not `VaultException`, which extends `Throwable` and slips past `catch (e: Exception)`).
The messages carry no part of the id (ULTRA-00300).

- `ultra/vault/src/jvmMain/kotlin/helpers.kt:11` `ensureKey` throws for more than one slash; `:24` new `keyIn(collection)`
  (null for a foreign prefix or several slashes); `:40` new `keyInForWrite(collection)` (as `keyIn`, but several slashes
  throw); `:51` new `Storable.requireValidIds()` (key without slash, id with at most one).
- `ultra/vault/src/jvmMain/kotlin/Repository.kt:259` `insert(key, new)` applies `ensureKey` for every backend (Karango's
  own override did, Monko stored `"coll/k"` as a key with a slash); its override in `EntityRepository` is removed. KDoc
  of `findById`, `insert`, `save`, `remove(idOrKey)`.
- `monko/core/src/main/kotlin/MonkoRepository.kt:152` `findById` via `keyIn(name)`; `:162` / `:179` insert and save call
  `requireValidIds()`; `:198` `remove(entity)` by `_id`, as Karango (was `_key`, so an entity of another collection was
  removed here); `:240` `insert(key, value)` goes through `insert(key, new)`.
- `monko/core/src/main/kotlin/MonkoDriver.kt:444` `deleteOne` via `keyInForWrite(collection)`.
- `karango/core/src/main/kotlin/vault/EntityRepository.kt:273` / `:292` / `:516` insert, save and batchInsert call
  `requireValidIds()`; `:351` `remove(idOrKey)` via `keyInForWrite(name)`; `:428` `findById` via `keyIn(name)`; `:450`
  `findByIds` drops ids that `keyIn` refuses (Monko has no `findByIds`).
- `funktor/cluster/src/jvmMain/kotlin/locks/monko/MonkoGlobalLocksRepo.kt:51` its own `findById` via `keyIn(name)`.
- `ultra/vault/src/jvmMain/kotlin/slumber/RefCodec.kt`: KDoc only. A ref picks the repository by its own prefix, so a
  foreign prefix there is a reference to that collection; an id with several slashes is "not found". The entity cache
  is keyed by the full id string, unchanged.
- Legitimate keys: Arango forbids `/` in `_key`; Monko generates ObjectId hex; the lock keys are cleaned to
  `[a-zA-Z0-9-]`; depot key records use a SHA-256 hex key; no fixture or test uses a key with a slash.
- `B2bMembersApi.b2bUserOf` keeps its round-trip guard (still needed: a BARE key `x` resolves as `b2b_users/x`). Its
  KDoc ("findById matches by bare key ... `b2b2c_users/x` must not resolve as `b2b_users/x`") is now half stale; left
  alone, the other track edits that file.

Not changed (outside the decided scope, both backends agree):
- The AQL DSL `DOCUMENT(repo, id)`, `DOCUMENT(type, collection, ids)` and `REMOVE(entity)` still replace a foreign
  prefix with the repository's name (they use `ensureKey`, so several slashes now throw when the query is built).
- `save(Stored(_id = "other/k", _key = "k"))` writes k of this repository, and `insert(key = "other/k")` stores k here,
  on both backends: writes use the key, a foreign prefix is not refused.
- A `Stored` constructed, or awoken without `_key`, from an id with several slashes throws (its default `_key` is
  `_id.ensureKey`).

## Test evidence

- New `funktor/all/src/jvmTest/kotlin/ForeignIdLookupE2eSpec.kt` (AppSpec, both backends, `matrixTest2d`):
  backend x id shape (own prefix, bare key, foreign prefix, foreign prefix with a key that exists here, several
  slashes) for `findById`, `findByIds` (Karango), the `Stored<T>` route param over HTTP (200 / 404, id URL-encoded),
  `remove(idOrKey)`, `remove(entity)` and Ref resolution through the driver codec; and backend x write (insert with an
  id with several slashes, `New` with a slash key, save with a slash key, batchInsert with a slash key (Karango),
  insert with an own-prefixed id stored under the bare key) asserting `IllegalArgumentException` and nothing written.
- `ultra/vault/src/jvmTest/kotlin/HelpersSpec.kt`: the new contract of `ensureKey`, `keyIn`, `keyInForWrite`,
  `requireValidIds`, and that the messages carry no part of the id.
- `funktor/cluster/src/jvmTest/kotlin/locks/VaultGlobalLocksProviderSpecBase.kt`: `findById` of the lock repos by key,
  by own id, never by a foreign id or one with several slashes (Karango, Monko and the in-memory double, which now
  honours the contract).
- `karango/core/src/test/kotlin/e2e/crud/E2E-Crud-RemoveErrors-Spec.kt` "(1203) remove(entity)": removed a persons
  entity through a repository of another name, which now removes nothing without a query; it now removes an entity of
  that repository.

RED before the fix (unchanged code, new e2e spec): 64 tests, 22 failures, all for the right reason: foreign prefix
with a local key found / removed on BOTH backends (findById, findByIds, route param 200, remove count 1); Monko
`remove(entity)` of a foreign entity removed the local one; several slashes not refused on remove (both); writes:
Karango threw `KarangoQueryException` (not `IllegalArgumentException`), Monko wrote the slash key silently; Monko
`insert(key = "things/k")` stored the key `things/k`.

Mutants (each from a cp backup, restored, `cmp` clean):

| Mutant | Result |
|---|---|
| M1 Monko `findById` prefix check removed (`substringAfter('/')`) | RED: Monko foreign-prefix-local-key findById, route param |
| M2 several slashes accepted (`hasAtMostOneSlash() = true`) | RED: 6 HelpersSpec cases; remove(idOrKey), remove(entity) on both backends |
| M3 Monko `findById` compares with the entity type, not the repo name | RED: Monko own prefix findById, route param, refs |
| M4 Karango `findById` prefix check removed | RED: Karango foreign-prefix-local-key findById, route param |
| M5 Monko `remove(entity)` back to `_key` | RED: Monko remove(entity) foreign prefix, foreign local key, several slashes |
| M6 Karango `findByIds` without `keyIn` | RED: Karango findByIds foreign local key, several slashes |
| M7 Monko insert without `requireValidIds()` | RED: Monko INSERT_NEW_SLASH_KEY |
| M8 Monko `deleteOne` prefix check removed | RED: Monko remove(idOrKey) / remove(entity), foreign local key and several slashes |
| M9 Karango save without `requireValidIds()` | RED: Karango SAVE_SLASH_KEY |
| M10 `MonkoGlobalLocksRepo.findById` prefix check removed | RED: the new lock-repo case (and it showed the in-memory double ignored the contract) |

Survivors, by design: under M1 and M2 a lookup with several slashes stays null (no key with a slash exists to find);
the write cases still throw under M2 because `requireValidIds` checks the key too.

Suites (counts from the test-results XML, after the fix):

| Module | Spec files | Tests | Failures | Errors |
|---|---|---|---|---|
| `:ultra:vault:jvmTest` | 25 | 319 | 0 | 0 |
| `:karango:core:test` | 148 | 1681 | 0 | 0 |
| `:monko:core:test` | 30 | 302 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 11 | 165 | 0 | 0 |
| `:funktor:auth:jvmTest` | 27 | 322 | 0 | 0 |
| `:funktor:saas:jvmTest` | 7 | 50 | 0 | 0 |
| `:funktor:logging:jvmTest` | 2 | 14 | 0 | 0 |
| `:funktor:messaging:jvmTest` | 10 | 67 | 0 | 0 |
| `:funktor:core:jvmTest` | 9 | 775 (2 skipped) | 0 | 0 |
| `:funktor:rest:jvmTest` | 16 | 126 | 0 | 0 |
| `:funktor:all:jvmTest` | 31 | 359 | 0 | 0 |
| `:funktor-demo:server:test` | 9 | 52 | 0 | 0 |

Karango first ran 1681 with 1 failure (the 1203 case above, an expected consequence), then 1681 / 0 after adjusting
it. JVM compile sweep (`compileKotlinJvm compileTestKotlinJvm compileKotlin compileTestKotlin --continue`): no `e:`.

Docs: `docs-site/src/pages/ultra/vault/repository.astro` + `docs-site/src/data/llms/vault.md` (the contract),
`monko/entity-model.astro` + `llms/monko.md`, `karango/repositories.astro` + `llms/karango.md`. Site build: 119 pages,
clean.

## Changelog text

```
- Breaking (vault, monko, karango): an id lookup only finds a document of its own repository. findById, Karango's
  findByIds and remove(idOrKey) with an id of another collection ("other/key") now find nothing and remove nothing
  (count 0) on BOTH backends; before, both stripped the prefix and used the key in their own collection. Monko's
  remove(entity) removes by _id, as Karango does. (ULTRA-00111)
- Breaking (vault, monko, karango): a document key never contains a slash. An id with more than one slash finds
  nothing on a lookup; insert, save, batchInsert and remove given one throw IllegalArgumentException on both backends
  (Karango threw KarangoQueryException, Monko wrote the key). ensureKey throws for such an id; new helpers keyIn,
  keyInForWrite and requireValidIds. Monko's insert(key, value) drops an id's collection prefix, as Karango's did.
  (ULTRA-00111)
```

## Proposed red-team note for ULTRA-00112

- The AQL DSL `DOCUMENT(repo, id)` / `REMOVE(entity)` still map `other/k` to this collection's k: probe any hand-written
  query that takes a caller-supplied id.
- `save(stored)` with a caller-supplied `Stored` whose `_id` names another collection writes this repository's `_key`.
- A bare key still resolves in whichever repository it is given to: the realm-from-URL / id-from-token shape is closed
  for prefixed ids only; `B2bMembersApi.b2bUserOf`'s round-trip guard is what closes the bare-key case there.

## History

- 2026-10-21: numbered ULTRA-00111 (was `docs/tasks/future/20260725-monko-findbyid-collection-prefix.md`).
- 2026-11-30: decided by the maintainer (align Monko + strict keys).
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented (Monko and Karango aligned, strict keys); Karango found to coerce too. Review gate next.
