# ULTRA-00103: Vault: startup hook-consistency checks / auto-attach hooks

> **Status (2026-11-30): DONE.** Gate CLEAN in round 1 (MINORs applied); merged into master; full suite on the branch 20 267 tests, 0 failures.
>
> **Part of:** ULTRA-00254 (Persistence epic)

**Area:** ultra:vault (repositories, hooks), app startup validation.

## Idea (user, 2026-07-23)

Today an entity can implement a hook-marker interface (e.g. `Timestamped` from
`ultra.vault.hooks`) while the repo silently **forgets to mount the matching hook** — timestamps
just never get written, with no error. Two escalation levels:

1. **Fail-fast startup check:** on app start (natural place: alongside
   `Database.ensureRepositories()`), for every registered repository inspect the entity type
   (`storedType` is already reified on `EntityRepository`): if the entity implements a known
   hook-marker interface but the repo does not have the corresponding hook mounted → **fail startup**
   with a precise message (repo name, entity type, missing hook).
2. **Better — auto-attach:** when such a marker is detected, **automatically attach the hook** to
   the repo instead of failing. The marker interface *is* the intent; requiring a second manual
   registration is redundant ceremony and the source of the bug class.

## Sketch

- A registry of `marker interface → hook factory` pairs (e.g. `Timestamped::class → TimestampedHook`),
  extensible so future hooks join the mechanism — notably the mutation-tracking hook
  ([[ULTRA-00101]]) and any future `@Pii`/anonymization hooks.
- Detection via the repo's stored type: `storedType.classifier` implements marker?
- Auto-attach fits the framework's "no magic, but sane defaults" stance IF it is discoverable:
  log at startup what was auto-attached, and keep an explicit opt-out (e.g. repo flag) for the
  rare case a repo genuinely wants the marker without the hook.
- Explicitly-mounted hooks stay untouched — auto-attach only fills gaps, never duplicates
  (idempotence: skip if a hook of that type is already present).
- Failure mode choice per hook type: some hooks may be auto-attachable (Timestamped), others may
  need config and can only fail-fast (e.g. mutation tracking needing a target collection).

## Open questions

- Where does vault learn all repos at startup — `ensureRepositories()` walk is the candidate.
- Hooks with constructor deps (kontainer-resolved) — auto-attach needs access to the kontainer or a
  hook factory registered there.
- Should the check also catch the inverse (hook mounted but entity does NOT implement the marker) —
  probably a warning, not a failure.

## Decided (maintainer, 2026-11-30)

**"Fail fast (Recommended)":** at app start, alongside `Database.ensureRepositories()`, every registered repository's
stored type is checked against a registry of marker-to-hook pairs (`Timestamped` -> `TimestampedHook`,
`TimestampedMillis` -> `TimestampedMillisHook`; extensible so new hooks join). A marker without its hook stops the app
with a message naming the repository, the stored type and the missing hook; a hook mounted on a repository whose
entity lacks the marker is a startup WARNING. No auto-attach (hooks stay explicit). Auto-attach is not planned; it
could be filed later under ULTRA-00370 if wanted.

**No opt-out (maintainer, 2026-11-30, gate round 1):** "No opt out and fail fast. If someone wants a different
mechanism they need to roll their own." No exemption flag. A repository that does not expose its hooks (`getHooks()`
null) is not checked; that is the way to roll your own, and the check warns when such a repository stores a marker.

## Implementation (2026-11-30, wt/hook-check)

API chosen (the ticket did not fix one):

- `Repository.getHooks(): Hooks<T>?`, default null = "not inspectable" (`ultra/vault/src/jvmMain/kotlin/Repository.kt:167`).
  Karango `EntityRepository` and `MonkoRepository` return their hooks (`karango/core/src/main/kotlin/vault/EntityRepository.kt:64`,
  `monko/core/src/main/kotlin/MonkoRepository.kt:37`). The in-memory test doubles keep null and are skipped.
- Registry: `HookMarkers` interface with `pairs: List<HookMarkerPair>`; `HookMarkerPair(marker, hookName, isHook)`
  (`ultra/vault/src/jvmMain/kotlin/hooks/HookMarkers.kt:12,25`). Kontainer-registered, matching how `Database` gets
  its repositories: every registered `HookMarkers` joins. Vault ships `VaultHookMarkers` (`HookMarkers.kt:32`),
  registered as a dependency-free singleton (`vault_module.kt:51`), so no semi-dynamic trap. The built-in pairs live
  in the hooks' companions (`TimestampedHook.kt:22`, `TimestampedMillisHook.kt:23`), so `isHook` can see the private
  hook class.
- Check: `HookCheck.check(repositories, pairs)` (`ultra/vault/src/jvmMain/kotlin/hooks/HookCheck.kt:30`) returns a
  `HookCheckReport(errors, warnings, skipped)`. Marker via `isSubclassOf` (interfaces and super classes, `:68`); a
  hook counts in any of the three hook lists. Only the stored type is checked, not its polymorphic children (a hook
  typed to the parent cannot be mounted when only a child has the marker). Pairs are de-duplicated.
- `Database.validateHooks()` (`ultra/vault/src/jvmMain/kotlin/Database.kt:75`) runs it. `Database` takes a third
  constructor parameter `hookMarkers: Lazy<List<HookMarkers>>` (`:23`); `Database.of(hookMarkers = built-ins, repos)`
  and `withNoRepos` default to the built-in pairs.
- App start: `ValidateRepositoryHooksOnAppStarting` (`funktor/cluster/src/jvmMain/kotlin/vault/ValidateRepositoryHooksOnAppStarting.kt`),
  order `ExtremelyEarly + 1` (`:21`), so before `EnsureRepositoriesOnAppStarting`; registered next to it
  (`funktor/cluster/src/jvmMain/kotlin/index_jvm.kt:158`). Logs skipped at DEBUG, warnings at WARN, throws
  `AppStartException` (the only throwable the lifecycle does not swallow) listing every error. Fails closed: any
  throwable from `validateHooks()` becomes `AppStartException("Repository hook check could not run", e)`
  (`validateOrThrow`, `:32-38`).
- Gate round 1 fixes: a repository without exposed hooks whose stored type carries a registered marker is a WARNING
  ("... stores X (Timestamped) but does not expose its hooks; cannot verify TimestampedHook."), other skips stay
  DEBUG (`HookCheck.kt:46-62`); fail closed (above); the misconfigured-app e2e proves the check runs before ensure.
- Not done: no CLI command; `vault:repositories:ensure` does not run the check. Apps without the funktor cluster
  module do not run it at start; they can call `Database.validateHooks()` themselves.

In-repo violations found: none. Static scan of every main-source repository (funktor modules, funktor-demo): all
19 repositories storing a `Timestamped` entity (12 in funktor auth, messaging, cluster, saas; 7 in funktor-demo) mount
`TimestampedHook`; no `TimestampedMillis` entity exists. The
e2e specs run the check on the funktor-all app on Karango and on an app with every funktor module on Monko: no
error, no warning, nothing skipped. The funktor-demo suite boots the demo app with the check on (8 spec files): green.

## Test evidence

- Unit: `ultra/vault/src/jvmTest/kotlin/hooks/HookCheckSpec.kt` (13 tests): marker without hook (error naming repo,
  type, hook), unrelated hook does not count, TimestampedMillis pair, clean case, inheritance through an interface
  and through a super class, hook without marker (warning), unexposed hooks (skipped), `Database.of` built-ins, a
  kontainer-registered custom pair (after-save hook) joining the built-ins, custom hook without marker (warning),
  unexposed hooks with a marker (warning), the same pair registered twice (one error).
- Unit: `funktor/cluster/src/jvmTest/kotlin/vault/ValidateRepositoryHooksOnAppStartingSpec.kt` (3 tests): a
  `HookMarkers` whose `isHook` throws stops the start with "Repository hook check could not run"; an error stops it;
  a clean check passes.
- E2E: `funktor/all/src/jvmTest/kotlin/RepositoryHookCheckE2eSpec.kt`: a Funktor app with an `EntityRepository` of a
  `Timestamped` entity and no hook does not start; the `AppStartException` names repo, type and `TimestampedHook`.
  After the failed start the bad repository's collection does not exist (the spec drops it first, since AppSpec
  ensures every repository before the test). Clean counterpart on Karango and on Monko (no errors, warnings or skips).
- RED before: with `HookCheck.check` stubbed to an empty report, HookCheckSpec 11 tests / 10 failures (all on the
  assertions; the clean case passed). Before the start hook was registered, the misconfigured-app e2e failed with
  "Expected a throwable, but nothing was thrown."
- RED before (gate round 1): the unexposed-with-marker test failed (the repository landed in `skipped`, not
  `warnings`); the fail-closed test failed ("Expected AppStartException but a IllegalStateException was thrown").
- Mutants (backups by cp in the track scratchpad, restored and checked with cmp):
  - warning branch removed: 2 failures (both warning tests). Killed.
  - inheritance not followed (direct supertypes only): 2 failures (interface and super class). Killed.
  - only before-save hooks scanned: 2 failures (kontainer custom pair, custom warning). Killed.
  - `Database.validateHooks` ignoring registered `HookMarkers`: 1 failure (kontainer custom pair). Killed.
  - start check skipped (`throwOnErrors` not called): misconfigured-app e2e failed. Killed.
  - Karango and Monko `getHooks()` overrides removed: all three e2e specs failed (no throw; skipped not empty). Killed.
  - start order below Ensure (`ExtremelyEarly - 1`): misconfigured-app e2e failed (the collection existed). Killed.
  - `distinct()` removed: 1 failure (same pair twice). Killed.
- Suites, counts from the test-results XML (one run, `--no-build-cache`, karango KSP test caches cleared):
  ultra/vault 317/0 failed, karango/core 1707/0, monko/core 321/0, funktor/core 775/0 (2 skipped), funktor/cluster
  162/0, funktor/auth 322/0, funktor/messaging 67/0, funktor/saas 58/0, funktor/logging 14/0, funktor/insights
  119/0, funktor/rest 126/0, funktor/all 298/0, funktor-demo/server 57/0.
- Suites after gate round 1 fixes (XML): ultra/vault 319/0 failed, funktor/cluster 165/0, funktor/all 298/0,
  funktor-demo/server 57/0. Karango and Monko untouched in that round.
- Docs: vault repository page and `llms/vault.md` gained "Hook check at app start" (round 1: no opt-out, roll your
  own via `getHooks()` null, fail closed); `pnpm astro build` green (119 pages).

## Changelog text

```text
New
- vault: Database.validateHooks() checks every repository's stored type against marker-to-hook pairs
  (Timestamped -> TimestampedHook, TimestampedMillis -> TimestampedMillisHook) and reports errors (marker without
  its hook), warnings (hook without its marker) and skipped repositories. Register your own pairs with a
  HookMarkers singleton in the kontainer. (ULTRA-00103)
- vault: Repository.getHooks() exposes a repository's hooks; Karango and Monko repositories implement it. A
  repository that does not expose them (the default for a custom Repository implementation) is not checked; when
  its stored type carries a marker, the check warns that the hook cannot be verified.
- funktor: apps with the cluster module run the check at start, before the repositories are ensured. A check that
  cannot run stops the start as well. (ULTRA-00103)

Breaking
- funktor: an app whose repository stores a Timestamped or TimestampedMillis entity without mounting the built-in
  hook (TimestampedHook / TimestampedMillisHook) no longer starts; it fails with an AppStartException that names
  the repository, the stored type and the missing hook. This holds also when the app stamps the fields another way
  or on purpose not at all. There is no opt-out. Fix: mount the hook, or roll your own mechanism: a repository
  that does not expose its hooks (getHooks() returns null) is not checked, only warned about.
- vault: the Database constructor takes a third parameter, hookMarkers: Lazy<List<HookMarkers>>. The kontainer
  module supplies it; only code calling the constructor directly must pass it.
- vault: Database.of has a new first parameter, hookMarkers (defaulting to the built-in pairs). A call with the
  repositories lambda as a positional, non-trailing argument, Database.of(x), no longer compiles; use the trailing
  lambda or Database.of(repos = x).
```

## Related

- [[ULTRA-00101]] — first big beneficiary of auto-attach.
- Known trap in this area: `kontainer-semidynamic-singleton-trap` (memory) — hook factories with
  ctor deps must mind kontainer semantics.

## History

- 2026-10-21: numbered ULTRA-00103 (was `docs/tasks/future/20260723-vault-hook-consistency-checks.md`).
- 2026-11-30: decided by the maintainer (fail fast); starts after wt/vault-small merges.
- 2026-11-30: DESIGNED.
- 2026-11-30: IN PROGRESS.
- 2026-11-30: implemented on wt/hook-check (startup check, registry, docs, tests, mutants); review gate next.
- 2026-11-30: gate round 1 CLEAN; maintainer: no opt-out. Applied: WARN for unverifiable repositories, fail closed,
  start-order e2e, distinct test, Breaking text and docs on rolling your own.
- 2026-11-30: merged into master after a full suite on the branch (20 267 tests, 0 failures, 4 skipped); monko, vault
  and funktor-all re-run on master after the merge (MonkoRepository.kt changed on both sides), green. CHANGELOG
  written. Docs changed in the same branch: no DOCS follow-up. Auto-attach: asked by the maintainer as a
  possibility (driver-level, no kontainer support needed); not filed yet. DONE.
- 2026-11-30: DONE.
