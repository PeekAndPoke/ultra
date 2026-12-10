# ULTRA-00224: Global locks: an opt-in maximum hold

> **Status (2026-12-10): IN PROGRESS.** IN REVIEW: maxHold, plus ttl, heartbeatInterval and maxHold on useKarango/useMonko
>
> **Part of:** ULTRA-00251 (Funktor framework epic)

**Plan:** follow-up of ULTRA-00219 (global locks heartbeat) (ledger row 14)
**Security-critical:** no

## Why

The heartbeat proves the holder's process is alive, not that its handler makes progress: a handler stuck forever (a
deadlock, a blocking call without a timeout) now holds its lock forever — every other caller of that key times out until
the server stops or `funktor:cluster:release-locks` frees it.

## Spec

- [x] `VaultGlobalLocksProvider(maxHold: Duration? = null)` — off by default. When a lock has been held longer than
      `maxHold`, its heartbeat stops with ONE warning naming the key; the lock then dies after `ttl` and others proceed.
      The stuck handler is not cancelled ("lost lock → log only" still holds), so the guarded work may then run twice.
- [x] Validation: `maxHold > ttl` (a shorter cap would kill locks before their first takeover window).
- [x] Tests on all three backends (in-memory, Karango, Monko): a handler beyond `maxHold` loses its lock after ttl, a
      contender then acquires it, exactly one warning; `maxHold = null` keeps today's behaviour. Mutation-checked.
- [x] KDoc on the provider; the docs follow-up covers it.

## Maintainer decisions (2026-12-09)

- `useKarango`/`useMonko` get `ttl`, `heartbeatInterval` and `maxHold` parameters.

## Implementation notes (2026-12-10)

- `VaultGlobalLocksProvider(maxHold: Duration? = null)`. `keepAlive` marks the acquisition on a monotonic clock; on the
  first beat past `maxHold` it logs ONE warning naming the key ("held longer than maxHold ... the guarded work may run
  twice") and returns, so the heartbeat stops and the lock dies after `ttl` by the existing takeover rule. The handler
  is not cancelled.
- The rules (heartbeatInterval positive and shorter than ttl, ttl at most 15 min, `maxHold > ttl`) moved into
  `VaultGlobalLocksProvider.validate` (internal), called by the provider's `init` and by `useKarango`/`useMonko` before
  anything is registered: a bad setting fails while the blueprint is built, not at the first lock.
- `useKarango`/`useMonko` gained `ttl = 60.seconds`, `heartbeatInterval = ttl / 3` and `maxHold = null` (the provider's
  defaults) and pass them to the provider.
- The cap is checked at beat time, so the last beat lies within one heartbeatInterval before `maxHold`: the lock dies
  between `maxHold + ttl - heartbeatInterval` and `maxHold + ttl`, never later; earlier when that last beat failed.

## Round-1 fix batch (2026-12-10)

- MAJOR: `VaultGlobalLockProviderSpec` "heartbeatInterval must be positive and shorter than the ttl": equal, longer,
  zero, negative are each refused with their message; `ttl - 1ms` and `1ms` pass. `GlobalLocksBuilderValidationSpec`
  (funktor/all, new): `useKarango` with heartbeatInterval == ttl and `useMonko` with zero are refused while the
  blueprint is built. Mutants below.
- (1) The window above corrected. (2) "within maxHold" now asserts no maxHold warning only. (3) Lower bounds widened
  to `maxHold + ttl - 2 * heartbeatInterval` (SpecBase 800 ms, e2e 2.6 s): the earliest death is one interval before
  `maxHold + ttl`, one more interval covers scheduling. An early cap still fails: at `maxHold / 2` the lock dies by
  600 ms (SpecBase) and 2 s (e2e). Kept as a bound rather than only `> maxHold` because it also pins the ttl part.
- (4) Provider KDoc: stuck handlers can pile up, one more every `maxHold + ttl`; give them their own timeouts. Builder
  KDoc: keep heartbeatInterval at `ttl / 3` or below, since above `ttl / 2` one failed beat loses a live lock. The
  validate rule is unchanged (QUESTION). (5) Recorded under Docs.
- NITs: the contender's token is asserted to differ from the holder's. The builder refusals moved out of the abstract
  e2e base into `GlobalLocksBuilderValidationSpec`, run once. Not done: taking the maxHold mark right after the insert
  (optional); the mark is taken when the heartbeat starts, right after acquisition, which only makes the cap later by
  the time between insert and the heartbeat's launch.
- Mutants: MH6 `heartbeatInterval < ttl` made `<=`: KILLED (1 of 185, the new provider case); MH7 `isPositive()`
  dropped: KILLED (1). Both restored, `cmp` clean.
- Suites (XML counts, working tree on HEAD b99b7ae5b): `:funktor:cluster:jvmTest` 185/0, `:funktor:all:jvmTest`
  713/0 (the two refusal runs from the abstract base became two tests in `GlobalLocksBuilderValidationSpec`).

## Evidence (2026-12-10)

- RED before the change: the new tests did not compile against the old provider and builders (no `maxHold`, `ttl`,
  `heartbeatInterval` parameters); the mutants below are the behavioural RED.
- Tests on all three backends (`VaultGlobalLocksProviderSpecBase`): "A handler held beyond maxHold loses its lock after
  the ttl, a contender acquires it, with one warning" (ttl 300 ms, maxHold 600 ms; the contender waits longer than
  maxHold + ttl - 100 ms; exactly one maxHold warning naming the key, no "taken over" warning); "A handler within
  maxHold keeps its lock past the ttl, without a warning". `maxHold = null` keeps today's behaviour: the existing
  heartbeat tests run with the default. In-memory: "maxHold must be longer than the ttl".
- AppSpec e2e `GlobalLocksMaxHoldE2eSpec` (funktor/all), Karango and Monko apps configured through
  `useKarango`/`useMonko(ttl = 1s, heartbeatInterval = 200ms, maxHold = 2s)`: the values reach the app's provider on
  the right backend; a lock held past maxHold is acquired by a contender after maxHold + ttl while the holder still
  runs; both builders refuse `maxHold <= ttl` while the blueprint is built.
- Suites of record (XML counts, at HEAD b91a62991, after another track's crash-left mutant in funktor/core was
  restored): `:funktor:cluster:jvmTest` 184/0; `:funktor:all:jvmTest` 713/0 (heavy-build lock).
- Mutants (backup, mutate, run, restore, cmp):
  - MH1 the cap never reached (`maxHold * 1000`): KILLED, "held beyond maxHold" fails on in-memory, Karango, Monko
    (3 of 184).
  - MH2 the `return` after the warning removed (warns, keeps beating): KILLED, same test on all three backends (3).
  - MH3 `require(maxHold == null || maxHold > ttl)` made `require(true)`: KILLED, "maxHold must be longer than the
    ttl" (1).
  - MH4 the builders no longer pass `maxHold`: KILLED, the e2e on Karango and Monko (2 each: the value check and the
    takeover). Three start-check e2es (Csrf, Insights, messaging NO_SENDER) also failed in that run, unrelated to
    locks; they passed in the baseline before and in MH5 after (another implementer's restore ran concurrently).
  - MH5 the builders' `validate` call removed: KILLED, the e2e's builder refusal on Karango and Monko (1 each).
  - All restored, compared with `cmp` (restored=True); cluster diff back to its intended 129+/10-.
  - A crash between sessions left a mutant in place (the maxHold `return` removed); found by the diff check after
    the reboot, restored by hand, then a clean baseline (184/0) before the mutants above.

## Review ledger

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 (rung 1) | MAJOR (security) | `funktor/cluster/src/jvmMain/kotlin/locks/VaultGlobalLocksProvider.kt:91-93` | The heartbeatInterval rule is untested and now reachable through the builders | FIX | Verified by the coordinator: no test builds a provider or calls `useKarango`/`useMonko` with an invalid heartbeatInterval |
| 1 | MINOR (all) | ticket, Implementation notes | The window of death is stated too late; it is `maxHold + ttl - heartbeatInterval` to `maxHold + ttl`, earlier after a failed last beat | FIX (1) | Coordinator-approved |
| 1 | MINOR (all) | `VaultGlobalLocksProviderSpecBase.kt:218` | "within maxHold" asserts no warning at all; a slow real beat logs "heartbeat failed" | FIX (2) | Coordinator-approved |
| 1 | MINOR | `VaultGlobalLocksProviderSpecBase.kt:190`, `GlobalLocksMaxHoldE2eSpec.kt:126` | Lower bounds too tight for the window | FIX (3) | Coordinator-approved |
| 1 | MINOR | provider KDoc, builder KDoc, CHANGELOG | Handlers past maxHold keep running and can pile up; heartbeatInterval above ttl / 2 loses a live lock on one failed beat | FIX (4), validate unchanged | Coordinator asks the maintainer, see QUESTIONs |
| 1 | MINOR | ticket | maxHold applies to every lock of the provider, including `tryToLockReloadAndSave` | RECORD (5) | For the DOCS follow-up |
| 1 | NIT | `VaultGlobalLocksProviderSpecBase.kt:184` | The contender assertion cannot fail | FIX | Asserts the contender's token differs from the holder's |
| 1 | NIT | `VaultGlobalLocksProvider.kt` keepAlive | Take the maxHold mark right after the insert | OPTIONAL | See round-1 fix batch |
| 1 | NIT | `GlobalLocksMaxHoldE2eSpec.kt` | The builder refusal runs twice from the abstract base | FIX | Moved to one spec |

Impl and domain charters: clean apart from the shared MINORs.

## QUESTIONs

- (Round 1, coordinator asks the maintainer:) should `validate` require `heartbeatInterval <= ttl / 2` (or `/ 3`)?
  Above `ttl / 2` one failed beat loses a live lock. Today only the KDoc advises it.

- The parameters on `useKarango`/`useMonko` are named `ttl`, `heartbeatInterval` and `maxHold`, as the decision words
  them, although those builders configure every cluster subsystem, not only the locks. `lockTtl` and so on would read
  clearer at the call site; renaming later is a breaking change.
- A lock past `maxHold` dies only when its handler still runs; one released normally is unaffected. Should the warning
  also go to insights or the start findings? Not done.

## Proposed CHANGELOG

- Features: global locks take an opt-in `maxHold`: a lock held longer stops its heartbeat with one warning and dies
  after `ttl`, so a stuck handler no longer blocks its key forever (the handler is not cancelled, so its work may run
  twice). `useKarango`/`useMonko` in `funktorCluster` take `ttl`, `heartbeatInterval` and `maxHold`, checked while the
  kontainer blueprint is built (ULTRA-00224). Handlers past `maxHold` keep running and can pile up (one more every
  `maxHold + ttl`): give them their own timeouts. Keep `heartbeatInterval` at `ttl / 3` or below.

## Docs

- No statement in `docs-site/src` becomes false (the cluster page shows `lock`/`tryToLock` only). The new parameters
  are undocumented there: DOCS follow-up, the API looks settled.
- For the DOCS follow-up: `maxHold` applies to every lock of the provider, including `tryToLockReloadAndSave`; the
  window of death is `maxHold + ttl - heartbeatInterval` to `maxHold + ttl`; handlers past it pile up without their
  own timeouts.

## History

- 2026-10-21: numbered ULTRA-00224 (was `docs/tasks/20261019-global-locks-max-hold.md`).
- 2026-12-10: IN PROGRESS. IN REVIEW: maxHold, plus ttl, heartbeatInterval and maxHold on useKarango/useMonko
- 2026-12-10: implementation, tests and mutants MH1 to MH5 done; suites green; waiting for the review gate.
- 2026-12-10: review round 1 (rung 1) not clean, 1 MAJOR (heartbeatInterval rule untested); fix batch done with MINORs (1) to (5) and NITs; waiting for round 2.
