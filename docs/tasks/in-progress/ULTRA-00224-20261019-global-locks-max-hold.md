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
- The cap is checked at beat time, so a lock dies between `maxHold + ttl` and `maxHold + heartbeatInterval + ttl`.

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

## QUESTIONs

- The parameters on `useKarango`/`useMonko` are named `ttl`, `heartbeatInterval` and `maxHold`, as the decision words
  them, although those builders configure every cluster subsystem, not only the locks. `lockTtl` and so on would read
  clearer at the call site; renaming later is a breaking change.
- A lock past `maxHold` dies only when its handler still runs; one released normally is unaffected. Should the warning
  also go to insights or the start findings? Not done.

## Proposed CHANGELOG

- Features: global locks take an opt-in `maxHold`: a lock held longer stops its heartbeat with one warning and dies
  after `ttl`, so a stuck handler no longer blocks its key forever (the handler is not cancelled, so its work may run
  twice). `useKarango`/`useMonko` in `funktorCluster` take `ttl`, `heartbeatInterval` and `maxHold`, checked while the
  kontainer blueprint is built (ULTRA-00224).

## Docs

- No statement in `docs-site/src` becomes false (the cluster page shows `lock`/`tryToLock` only). The new parameters
  are undocumented there: DOCS follow-up, the API looks settled.

## History

- 2026-10-21: numbered ULTRA-00224 (was `docs/tasks/20261019-global-locks-max-hold.md`).
- 2026-12-10: IN PROGRESS. IN REVIEW: maxHold, plus ttl, heartbeatInterval and maxHold on useKarango/useMonko
- 2026-12-10: implementation, tests and mutants MH1 to MH5 done; suites green; waiting for the review gate.
