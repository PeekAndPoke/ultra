# ULTRA-00060: Vault after-save/after-delete hooks: re-entrancy can loop forever

> **Status (2026-11-30): DONE.** Gate CLEAN in round 1 (MINORs applied); merged into master (e001225a); full suite on the branch 20 190 tests, 0 failures.
>
> **Part of:** ULTRA-00254 (Persistence epic)

**Plan:** none — surfaced by ULTRA-00061 (vault hook scope)
**Security-critical:** no (availability/DoS risk, not a data-boundary issue)

## Spec

An `OnAfterSave` hook that writes back into the same repository re-triggers itself, unbounded:

```
repo.save(x) → onAfterSave(x) → repo.save(x') → onAfterSave(x') → …
```

Nothing in `Repository.Hooks` or `VaultHookScope` bounds this. Same for `OnAfterDelete` via a hook
that deletes. This is a realistic shape for the work these hooks invite — denormalisation, audit
trails, search re-indexing, "touch the parent aggregate".

- [x] Hook re-entrancy is bounded in **both** `Inline` and `Deferred` modes, with identical
      observable semantics
- [x] The guard catches direct self-recursion **and** mutual recursion across repositories
- [x] Tripping the guard does not fail the originating write (consistent with the established
      contract that after-save hook failures are contained, never propagated)
- [x] Tripping the guard is loud in logs — it must not look like normal operation
- [x] The depth limit is a named constant, ideally configurable
- [x] Tests cover both modes and cannot wedge CI if the guard regresses

## Decided (maintainer, 2026-11-30)

**"Build as designed (Recommended)":** a depth guard carried in the coroutine context (`HookDepth`, an internal
`CoroutineContext.Element` next to `VaultHookScope`), explicitly re-attached on every deferred launch
(`bound.launch(Dispatchers.IO + next)`); past the limit the hook is skipped and an ERROR is logged (skip-and-log, not
throw); the originating write still succeeds; identical semantics in Inline and Deferred; the limit is a named
constant, default 5, configurable in `VaultConfig`. Catches self- and mutual recursion; fan-out stays out of scope.
Tests as listed under "Test evidence" (both modes, the re-attachment regression, mutual recursion, a legitimate 3-deep
chain, bounded by `withTimeout`). Built on `wt/hook-depth`.

## Analysis

> **Line drift (checked 2026-11-30, before the change, master 49751904).** The `VaultHookScope.kt` references below
> are from July. At master 49751904: `Inline` was at 45-49 (not 39-43), `DeferredVaultHookScope.runHook` at 89-105
> (not 84-100), the `bound.launch(Dispatchers.IO)` at 102 (not 97), the no-Job comment at 99-101 (not 94-96),
> `runHookContained` at 111 (not 106). Its catch is now split by ULTRA-00140's Q5: a `CancellationException` (114)
> is logged and contained while the surrounding coroutine is active and rethrown only when it is not; every other
> `Throwable` (126) is logged and contained. The analysis still holds; the lines in "Implementation notes" below are
> the current ones.

### Current failure modes — verified

| Mode | Mechanism | Bound | Symptom |
|---|---|---|---|
| `VaultHookScope.Inline` (`VaultHookScope.kt:39-43`) | `runHookContained` calls `block()` on the caller's coroutine, so each nested save deepens the **same** stack | JVM stack depth | `StackOverflowError`, fails fast and loudly. Contained by `runHookContained` (`VaultHookScope.kt:114`) and logged, so the originating write still succeeds |
| `DeferredVaultHookScope` bound (`VaultHookScope.kt:97`) | `bound.launch(Dispatchers.IO)` — every iteration is a **fresh coroutine**; the previous one returns immediately | **none** | No stack to exhaust. Grows until something else gives out |

The deferred case is the dangerous one, and it degrades in this order: unbounded DB write
throughput first (each iteration is a real `save`), then `Dispatchers.IO` thread-pool saturation as
coroutines pile up faster than they complete, then heap pressure from the queued coroutines. Because
`runHookContained` catches and logs (`VaultHookScope.kt:114-116`), the operator sees **log spam and
rising DB load**, not a crash — so it will be diagnosed late and may look like a traffic spike.

> Pre-existing, not introduced: before the hook-scope work, hooks were always launched detached, so
> the unbounded row was the only behaviour. But the deferred path is now the *intended* production
> path for heavy hooks — exactly where someone is most likely to write a hook that saves.

### Re-entrancy shapes, and which guard catches which

| Shape | Depth guard | Per-entity in-flight set |
|---|---|---|
| Direct self-write (A saves A) | yes | yes |
| Mutual recursion (A's hook writes B, B's hook writes A) | yes | **no** — different entities, set never collides |
| Fan-out (one save → N saves, each → N) | bounds depth, **not breadth** | no |

Mutual recursion is why the depth guard is the stronger primitive. Neither bounds fan-out; that
needs a separate breadth/budget notion and is out of scope here (note it, don't solve it).

### The context-propagation trap — the crux

`VaultHookScope.kt:97` is `bound.launch(Dispatchers.IO)`. The new coroutine's context derives from
`bound` (the **application** scope) plus `Dispatchers.IO` — **the caller's `CoroutineContext` is not
inherited**. So the obvious implementation of a depth guard, a `CoroutineContext.Element` read via
`currentCoroutineContext()`, **silently resets to zero on every deferred hop** and provides no bound
at all in precisely the mode that needs it.

This is the single most important fact for the implementer. A depth guard is still the right answer,
but the depth must be captured *before* the launch and re-attached *explicitly*:

```kotlin
// in DeferredVaultHookScope.runHook, before launching
val next = currentCoroutineContext()[HookDepth]?.next() ?: HookDepth(1)

bound.launch(Dispatchers.IO + next) {          // safe: an Element is not a Job, so the
    runHookContained(description, log, block)  // application job stays the parent
}
```

Adding a non-`Job` element to `launch` does **not** replace the parent job, so this does not
reintroduce the detachment problem documented at `VaultHookScope.kt:94-96`.

### Where the check goes, and what it does when it trips

Not obvious, and the asymmetry matters. If the guard **throws**:

- in `Inline`, the throw happens on the caller's coroutine inside `runHookContained`, so it is
  caught at `VaultHookScope.kt:114` and logged — the write still succeeds;
- in `Deferred`, it is caught inside the launched coroutine — same.

So a throwing guard *does* terminate the loop (the hook body never runs, so no nested save), and the
containment does not defeat it. But it produces an `error`-level log with a stack trace for what is a
policy decision, and it relies on the containment behaving identically in both modes forever.

**Recommendation: skip-and-log rather than throw.** Check the depth in `runHook` before dispatching;
if over the limit, log at `error` with the description and depth and return without running the
hook. Deterministic, identical in both modes, no exception-control-flow, and cannot be accidentally
re-classified by a future change to `runHookContained`.

### Options considered

| # | Option | Verdict |
|---|---|---|
| 1 | Depth guard via `CoroutineContext.Element` | **Recommended.** Catches self- and mutual recursion. Requires the explicit re-attachment above — without it, it is a no-op in deferred mode |
| 2 | Per-`(repo, key)` in-flight set | Rejected as primary: misses mutual recursion, and needs a concurrent set with careful removal on every exit path (including cancellation). More machinery, less coverage |
| 3 | Forbid repository writes inside hooks entirely | Rejected: too restrictive — denormalisation is a legitimate and common reason to have an after-save hook at all |
| 4 | Document only | Rejected: leaves a process-killing footgun armed, and the deferred symptom is quiet |

### Cost

Reading a `CoroutineContext` element is a cheap map lookup. The real cost is making the depth
visible to the hook body in `Inline` mode, which needs `withContext(next) { block() }` — a genuine
(if small) overhead on the write path. Measure before worrying; if it matters, `Inline` could skip
depth tracking entirely and rely on `StackOverflowError`, at the price of the semantics no longer
being identical across modes. Prefer identical semantics unless the numbers say otherwise.

### Choosing the limit

Legitimate chains exist: save → hook updates denormalised parent → parent's hook updates a search
index is depth 3. Suggest a default of **5** with a named constant, and make it configurable via
`VaultConfig` if a downstream app has a deeper legitimate chain. Too low is a correctness bug; too
high just delays the runaway.

## Implementation notes

- `HookDepth` belongs next to `VaultHookScope` in `ultra/vault/src/jvmMain/kotlin/VaultHookScope.kt`
  as an `internal` `CoroutineContext.Element` with a `companion object : CoroutineContext.Key`.
- Both `VaultHookScope.Inline.runHook` (`VaultHookScope.kt:39-43`) and
  `DeferredVaultHookScope.runHook` (`VaultHookScope.kt:84-100`) need the check; putting it in a
  shared helper alongside `runHookContained` (`VaultHookScope.kt:106`) keeps them honest.
- Callers are `fireOnAfterSaveHooks` / `fireOnAfterDeleteHooks` in
  `karango/core/src/main/kotlin/vault/EntityRepository.kt` and
  `monko/core/src/main/kotlin/MonkoRepository.kt` — they should need no change if the guard lives in
  the scope.
- There are currently **zero** concrete `OnAfterSave`/`OnAfterDelete` implementations in production
  code (only marker interfaces resolving to empty lists), so nothing is broken today. This is about
  disarming the trap before the first real hook lands — and therefore a good time to do it, since no
  existing behaviour can regress.

### As built (2026-11-30)

- `ultra/vault/src/jvmMain/kotlin/VaultHookScope.kt`
  - `:42-45` `VaultHookScope.DEFAULT_MAX_HOOK_DEPTH = 5`, the named constant.
  - `:63-77` `Inline(log, maxHookDepth)`: the shared check, then `runHookInline`, which runs the block under
    `withContext(next)` so nested writes in the hook body see the deeper depth.
  - `:98-146` `DeferredVaultHookScope(maxHookDepth)`: the shared check first (so it covers the unbound inline
    fallback too, `:132-135`), then `bound.launch(Dispatchers.IO + next)` at `:142`, the explicit re-attachment.
  - `:153-158` `internal class HookDepth : AbstractCoroutineContextElement`, `companion object Key`, `next()`.
  - `:161-163` `requireValidMaxHookDepth`: a limit below 1 is rejected (it would skip every hook).
  - `:170-182` `nextHookDepth`, the one shared check: past the limit it logs at ERROR with the hook description,
    the depth and the limit, and returns null (skip). Never throws.
  - `:187-193` `runHookInline`: `withContext(depth)` sits INSIDE `runHookContained`, so a caller cancelled before
    the hook starts is logged and rethrown exactly as before.
- `ultra/vault/src/jvmMain/kotlin/VaultConfig.kt:16` `maxHookDepth: Int = VaultHookScope.DEFAULT_MAX_HOOK_DEPTH`,
  optional (a config without the key loads with 5, proven through Slumber), rejected below 1 (`:18-20`).
- `ultra/vault/src/jvmMain/kotlin/vault_module.kt:52` `singleton(DeferredVaultHookScope::class) {
  DeferredVaultHookScope(maxHookDepth = config.maxHookDepth) }`: the factory takes no services, so the scope stays
  a true static singleton (`VaultHookScopeWiringSpec` still green).
- Depth semantics: a hook fired by a plain write runs at depth 1; a hook fired from inside it at 2. With limit N
  the hook at depth N runs, the one at N+1 is skipped. A self-saving hook therefore runs N times and causes N+1
  saves in total (the original included).
- Callers unchanged: karango `EntityRepository` and monko `MonkoRepository` call `runHook` as before.
- In a Funktor app the setting is `funktor.vault.maxHookDepth` (`FunktorConfig.vault` is a `VaultConfig`). No
  config file needs it; the demo's `vault {}` blocks load unchanged.
- Not bounded: work a hook hands off outside its own coroutine (another scope, an injected application scope, a
  background job, `runBlocking`) starts again at depth 1. Said in the interface KDoc (`VaultHookScope.kt:32-38`)
  and the docs. The KDoc also says implementations must bound the depth themselves; `HookDepth` and
  `nextHookDepth` stay internal, so only `Inline` and `DeferredVaultHookScope` do.
- Not measured: the `withContext` cost on the Inline path (the ticket's "Cost" section). Same-dispatcher
  `withContext` takes the undispatched fast path.

### Open questions

- Should the guard count *total* hook invocations per originating request rather than depth? That
  would also bound fan-out, but needs a request-scoped budget and is a bigger design. Deliberately
  not proposed here.
- Should tripping the guard be surfaced anywhere other than logs (a metric, an insights entry)?
  Depends on whether this repo has a metrics facility — not investigated.

## Test evidence

- [x] Inline: a hook that unconditionally re-saves terminates, the originating `save` still
      succeeds, and the guard is logged
- [x] Deferred: same, asserting the number of saves is bounded by the limit — **must** be wrapped in
      `withTimeout` and assert on a bounded counter, so a regressed guard fails the test instead of
      hanging CI
- [x] A regression test proving the deferred guard actually chains: without the explicit
      `+ next` on the `launch`, this test must fail
- [x] Mutual recursion across two repositories terminates
- [x] A legitimate 2–3 deep chain is **not** blocked (guards against a too-low limit)
- [x] End-to-end: not required — the guard is in `ultra/vault` and testable with a fake scope; the
      karango/monko e2e hook-routing test already exists
      (`karango/core/src/test/kotlin/e2e/crud/E2E-Crud-HookScope-Spec.kt`)
- [x] Full test command(s) run + green: `./gradlew :ultra:vault:jvmTest :karango:core:test
      :monko:core:test`

Tests (all in `ultra/vault/src/jvmTest/kotlin/`; a fake repository counts saves and hands its after-save hook to the
scope; every chain is hard-capped at 200 saves and every wait sits in `withTimeout(10.seconds)`, so a regressed guard
fails, never hangs):

- `VaultHookScopeSpec.kt:234` Inline self-recursion: originating save does not throw, 6 saves, exactly one ERROR
  naming `a.onAfterSave`, "skipped", "depth 6", "limit of 5", no exception attached.
- `:254` Deferred self-recursion: same, plus the application scope stays active.
- `:280` / `:296` mutual recursion a -> b -> a, Inline and Deferred: 3 saves each, the ERROR names `b.onAfterSave`.
- `:315` / `:333` a legitimate 3-deep chain (order -> customer -> search index), both modes: runs, no ERROR.
- `:353` Deferred carries the depth into the launched hook (1, then 2); `:371` Inline makes it visible (1, then 2).
- `:383` / `:394` a configured limit of 2, both modes: 3 saves, "depth 3 exceeds the limit of 2".
- `:409` / `:426` a chain exactly as deep as the limit (3 with limit 3) still runs its last hook and logs no ERROR,
  Inline and Deferred; the Deferred one is bound to a `SupervisorJob` scope, so it goes through the launch path.
- `:446` a limit below 1 is rejected by both scopes.
- `VaultConfigSpec.kt`: default 5; `maxHookDepth` optional when awoken by Slumber (the path `AppConfig` uses);
  read when present; below 1 rejected, directly and through Slumber (an `IllegalArgumentException` in the cause
  chain: fail-fast on the config-load path).
- `VaultHookScopeWiringSpec.kt`: the kontainer's scope uses `VaultConfig(maxHookDepth = 2)` (3 saves).

RED before the fix (tests that compile against the unchanged code, master 49751904): `:ultra:vault:jvmTest` 293
tests, 4 failures, all four for the right reason: Inline and Deferred self-recursion "expected:<6> but was:<200>",
Inline and Deferred mutual recursion "expected:<3> but was:<200>" (the runaway hit the cap). The 3-deep chain tests
were green there, as they must be (nothing blocked a chain before). The API-dependent tests (configured limit,
depth visibility, config, wiring) were added with the change and proven by the mutants below.

Mutants (each: `cp` backup in the track's scratchpad, mutate, `:ultra:vault:jvmTest -x generateDocs`, restore,
`cmp` OK, `git status` clean of leftovers). All killed:

| Mutant | Failures (of 304) | Killed by |
|---|---|---|
| M1 no re-attachment: `bound.launch(Dispatchers.IO)` | 4 | Deferred self-recursion, Deferred mutual, Deferred carries the depth, Deferred configured limit |
| M2 check removed (`if (false)`) | 7 | both self-recursions, both mutual, both configured limits, wiring |
| M3 off-by-one (`>=` for `>`) | 8 | the above plus the "exactly as deep as the limit" chain |
| M4 throw instead of skip-and-log | 6 | both self-recursions, both mutual, both configured limits (the log then shows a contained exception, not one skip ERROR) |
| M5 Inline without `withContext(depth)` | 5 | Inline self-recursion, Inline mutual, Inline depth visible, Inline configured limit, wiring |
| M6 module ignores `config.maxHookDepth` | 1 | wiring |
| M7 Inline ignores its configured limit | 1 | Inline configured limit |
| M3b off-by-one again, after review round 1 (Deferred limit chain now bound) | 9 of 306 | the above plus both "exactly as deep as the limit" tests |
| M8 `VaultConfig` without its `require` | 2 of 306 | both `VaultConfigSpec` below-1 tests (direct and through Slumber) |

Green after the fix, counts from the test-results XML (fresh runs, task not up-to-date):

| Task | Tests | Failures | Errors | Skipped |
|---|---|---|---|---|
| `:ultra:vault:jvmTest` | 306 (304 before the round-1 MINORs) | 0 | 0 | 0 |
| `:karango:core:test` (incl. `E2E-Crud-HookScope-Spec`) | 1681 | 0 | 0 | 0 |
| `:monko:core:test` (incl. `MonkoRepositoryRemoveHookSpec`) | 302 | 0 | 0 | 0 |
| `:funktor:core:jvmTest` (`VaultHookScopeBinder`) | 775 | 0 | 0 | 2 |

Plus the root project's `:compileKotlinJvm` (it builds a `VaultConfig`). Docs: `docs-site` built with
`pnpm astro build`, 119 pages, the new paragraph present in the page and the `vault.md` mirror.

### Changelog text

```
Changed: ultra/vault: after-save and after-delete hooks that trigger further hooks (a hook that saves into its own
repository, or two repositories whose hooks save into each other) are now bounded in depth, in both
VaultHookScope.Inline and DeferredVaultHookScope. Past the limit the hook is skipped and an ERROR is logged; the
write that fired it still succeeds. The limit defaults to 5 and is set with VaultConfig(maxHookDepth = ...), in a
Funktor app config as funktor.vault.maxHookDepth. Before, a deferred hook loop ran without end. Work a hook hands
off outside its own coroutine (another scope, a background job, runBlocking) starts again at depth 1 and is not
bounded. Binary change: VaultHookScope.Inline gains a constructor parameter (maxHookDepth), so code calling its
constructor must be recompiled; DeferredVaultHookScope stays binary-compatible (its new parameter has a default,
so the no-argument constructor remains). (ULTRA-00060)
```

## Review record (filled by /feature-review)

| Reviewer | Verdict | Confirmed findings |
|---|---|---|
| 1. Implementation & code style | | |
| 2. Domain expert | | |
| 3. Security | | |

Fixes applied: ...

## History

- 2026-10-21: numbered ULTRA-00060 (was `docs/tasks/20260720-vault-hook-reentrancy.md`).
- 2026-11-30: design confirmed by the maintainer (build as designed); built on `wt/hook-depth`.
- 2026-11-30: IN PROGRESS.
- 2026-11-30: built on `wt/hook-depth`: `HookDepth` guard in both scopes, `VaultConfig.maxHookDepth` (default 5),
  docs page and mirror; RED 4 of 293, 7 mutants killed, vault 304 / karango 1681 / monko 302 / funktor core 775
  green. Review gate next.
- 2026-11-30: review round 1 CLEAN (0 CRITICAL, 0 MAJOR); the five MINORs applied: hand-off limit in KDoc and docs,
  implementations must bound depth themselves, binary note in the changelog text, the Deferred limit-chain test
  bound to a real scope, fail-fast config test through Slumber. Vault 306 green, M3b and M8 killed, docs built.
- 2026-11-30: merged into master (e001225a) after a full suite on the branch (20 190 tests, 0 failures, 4 skipped);
  CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. Noted by the gate, not in scope: an
  OnBeforeSave hook that saves into its own repository still recurses without bound. DONE.
- 2026-11-30: DONE.
