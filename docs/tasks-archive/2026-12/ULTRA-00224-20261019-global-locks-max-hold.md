# ULTRA-00224: Global locks: an opt-in maximum hold

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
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
- The cap is checked at beat time, so the lock dies about one heartbeatInterval (plus the last beat's duration)
  before `maxHold + ttl`, never later; earlier when that last beat failed.

## Round-2 fix batch (2026-12-10)

- r2-1 (coordinator decision, reversible): after a beat that TIMED OUT, the next attempt goes at once instead of
  after another interval; a beat that failed at once still waits one interval. Cancellation (`ensureActive`) and the
  maxHold check before each beat are unchanged. So one failed or hung beat leaves the lock silent for about two
  intervals, not three. Provider KDoc ("ttl must exceed two heartbeatIntervals plus the worst stall plus the skew")
  and both builder KDocs say so. Test: "A hung beat is retried at once, without waiting another interval" (the
  retry starts less than 1.5 intervals after the hung attempt; with the old delay it is two).
- r2-2: the SpecBase maxHold test records the `heartbeatAt` of every beat that landed and asserts no beat later than
  maxHold (+ one interval) after the acquisition and a takeover no earlier than ttl after the last beat; `waited`
  stays `> maxHold`, plus an upper bound `< maxHold + ttl + 600 ms`. The e2e cannot intercept the app's repository:
  `waited > maxHold` and `< maxHold + ttl + 1.5 s` there.
- r2-3: the window text above. NITs: MH5 re-run against the moved builder spec; the 1 ms note in the QUESTION.
- Mutants (all restored, `cmp` clean): MH8 the delay back after a hung beat: KILLED (1 per backend, 3); MH9 early
  cap `maxHold / 2`: KILLED (3); MH10 late cap `maxHold * 3`: KILLED (3), and on funktor/all (MH10A) by the e2e
  upper bound on Karango and Monko (2); MH11 takeover after `ttl / 4`: KILLED (7); MH5 re-run, the builders' validate
  call removed: KILLED by `GlobalLocksBuilderValidationSpec` (2 of 2).
- Suites (XML counts): `:funktor:cluster:jvmTest` 188/0, `:funktor:all:jvmTest` 713/0 (heavy-build lock). A crash at
  10:20 killed the first run of this batch; the backup directory was empty and every original line was in place, so
  no mutant was left; everything above is from the rerun.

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

| 2 (rung 2) | MINOR (all three) | `VaultGlobalLocksProvider.kt` keepAlive | A hung beat costs the timeout plus another interval: the lock is silent for three intervals, and at the default `ttl / 3` one stall just over an interval lets a contender take a live lock | FIX (r2-1) | Coordinator decision (reversible): after a beat that timed out, retry at once |
| 2 | MINOR (all three) | `VaultGlobalLocksProviderSpecBase.kt:195`, `GlobalLocksMaxHoldE2eSpec.kt:129` | The lower bounds flake when the last beat before the cap is slow or times out; no upper bound, so a `maxHold * 3` mutant survives | FIX (r2-2) | Coordinator-approved |
| 2 | MINOR | ticket | The window text | FIX (r2-3) | "about one heartbeatInterval (plus the last beat's duration) before maxHold + ttl, never later" |
| 2 | NIT | `GlobalLocksMaxHoldE2eSpec.kt` | MH5 not re-run against the moved builder spec; `validate` accepts an interval of 1 ms | FIX, RECORD | MH5 re-run; noted in the QUESTION |

Round 1: impl and domain charters clean apart from the shared MINORs. Round 2: clean in all three charters.

## QUESTIONs

- (Round 1, coordinator asks the maintainer:) should `validate` require `heartbeatInterval <= ttl / 2` (or `/ 3`)?
  Today only the KDoc advises it. Round 2: with the old loop a hung beat left the lock silent for three intervals,
  so the real safe bound was below `ttl / 3` (the default sat exactly on it: one stall just over an interval lost a
  live lock). Since r2-1 one failed or hung beat costs about two intervals plus the beat's duration, so the bound is
  below `ttl / 2`, and the default `ttl / 3` keeps one interval of margin. Also: `validate` accepts an interval of
  1 ms (about 1000 writes per second per lock); a floor could come with the answer.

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
  `maxHold + ttl`): give them their own timeouts. Keep `heartbeatInterval` at `ttl / 3` or below. A heartbeat that
  hangs is cut off after one interval and retried at once, so one stall no longer costs three intervals.

## Docs

- No statement in `docs-site/src` becomes false (the cluster page shows `lock`/`tryToLock` only). The new parameters
  are undocumented there: DOCS follow-up, the API looks settled.
- For the DOCS follow-up: `maxHold` applies to every lock of the provider, including `tryToLockReloadAndSave`; the
  lock dies about one heartbeatInterval (plus the last beat's duration) before `maxHold + ttl`, never later; handlers past it pile up without their
  own timeouts.

## History

- 2026-10-21: numbered ULTRA-00224 (was `docs/tasks/20261019-global-locks-max-hold.md`).
- 2026-12-10: IN PROGRESS. IN REVIEW: maxHold, plus ttl, heartbeatInterval and maxHold on useKarango/useMonko
- 2026-12-10: implementation, tests and mutants MH1 to MH5 done; suites green; waiting for the review gate.
- 2026-12-10: review round 1 (rung 1) not clean, 1 MAJOR (heartbeatInterval rule untested); fix batch done with MINORs (1) to (5) and NITs; waiting for round 2.
- 2026-12-10: review round 2 (rung 2) clean; MINOR batch r2-1 to r2-3 and NITs done.
- 2026-12-10: DONE. merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
