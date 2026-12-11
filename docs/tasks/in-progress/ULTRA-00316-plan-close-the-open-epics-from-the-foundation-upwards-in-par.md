# ULTRA-00316: Plan: close the open epics from the foundation upwards, in parallel tracks

> **Status (2026-11-13): IN PROGRESS.**

## Why this exists

The maintainer (2026-11-13): "I would like to close open topics by epic starting from the components at the root of
all dependencies ... finish open epics from the foundation upwards ... with multiple agents in parallel working on
different epics where they would not interfere." Decisions of 2026-11-13: triage first ("yes"), three tracks
("three tracks"), the triage proposes do / drop / park for ideas ("yes lets review the tickets after triage"),
red-team sessions are run as each area closes ("run it"), this plan is stored ("store the plan"). And: "Once the
three tracks are done i would like to do a deep review on slumber: correctness, performance, bugfixes, eventually
missing features."

## The rules that keep tracks apart

- **A track owns a set of module directories and nothing else.** Two tracks never share a module.
- **At most three tracks**, each in a worktree made with `console/worktree-new.sh <track>` and built only through
  `console/wt-gradle.sh` (its own Arango and Mongo databases). One full suite at a time, machine-wide.
- **Only the coordinator, on master, touches** `CHANGELOG.md`, `CLAUDE.md`, skills, the roadmap (ULTRA-00028),
  `settings.gradle`, `buildSrc`, and ticket numbers (`docs/tasks/_next-ticket.txt`). A track writes its changelog
  text into its ticket; a track that needs a new ticket asks the coordinator for the number.
- **A ticket that changes a public API of a lower layer runs first** and is merged before a track above it starts.
  After every merge the other tracks rebase.
- **Every ticket passes the usual gate** (tests, mutation checks, the three-charter review; standard tier, strict
  for a ticket marked security-critical). The coordinator merges after a clean gate.
- **An epic closes** when every child is done, or the maintainer parked it (ideas go to a post-v1 list).
- **Budget:** cheap work only from 85 % of the week, stop at 90 %; a new wave starts only below 60 %.

## Step 0: triage (read-only, running since 2026-11-13)

One agent per epic group checks every open ticket against today's code: done already, ready, needs a decision,
drop or park. Reports: one decision list per epic for the maintainer. Results are recorded below as they arrive.

## The waves (by the module dependency graph)

| Wave | Track | Owns | Epic and tickets |
|---|---|---|---|
| 0 | coordinator | build, tooling | ULTRA-00230 Karma ports (browser tests of two worktrees collide without it) |
| 1 | A: datetime | `ultra/datetime` | ULTRA-00210 first (API change), then 00211, 00215, 00217 |
| 1 | B: common, reflection, log, cache | those four modules | ULTRA-00143, 00148, 00149, 00158, 00159, 00071 |
| 1 | C: mutator | `mutator/*` | ULTRA-00144, 00234 |
| 2 | A: slumber, a deep review | `ultra/slumber` | correctness, performance, bugfixes, missing features (maintainer), with ULTRA-00147, 00154, 00163, 00180 |
| 2 | B: persistence | `ultra/vault`, `karango`, `monko` | ULTRA-00060, 00140, 00141, 00142, 00173, 00313, 00300 |
| 2 | C: Kraft | `kraft/*` | ULTRA-00165, 00203, 00239, and the ideas the maintainer keeps |
| 3 | A: rest and core | `funktor/core`, `funktor/rest` | epic ULTRA-00250, ULTRA-00299, 00092, 00151 |
| 3 | B: messaging, cluster, depot | those modules | ULTRA-00124, 00224, 00164 |
| 3 | C: codegen | `ultra/codegen`, `funktor/codegen` | epic ULTRA-00252, the parts that need no auth |
| 4 | A: auth | `funktor/auth` | epic ULTRA-00248; the value-class ids (ULTRA-00109, 00110) first and alone |
| 4 | B: i18n | `ultra/i18n`, tooling | epic ULTRA-00256 |
| 5 | A: saas | `funktor/saas` | epic ULTRA-00249, after auth is merged |
| 5 | B: insights and SDK auth | `funktor/insights`, `funktor/inspect`, codegen | ULTRA-00190, 00166, 00168, 00186 |

Across the waves:
- **Docs backlog (ULTRA-00260):** a docs ticket runs when its area's wave is merged, by a track that owns only
  `docs-site`.
- **Red team (ULTRA-00259):** each session is run, read-only, when its area closes; findings become tickets in
  that area's epic.
- **Build and tooling (ULTRA-00261):** ULTRA-00238 (Gradle version catalog) touches every build file: alone,
  between two waves.

## Progress

- 2026-11-13: plan stored; triage started (nine agents); ULTRA-00230 started on master.
- 2026-11-13, wave 1:
  - **Track A (datetime), batch 1 MERGED** (`87ad3489`): ULTRA-00215, ULTRA-00217, ULTRA-00317 DONE, the `recurse`
    item of ULTRA-00143 done. **Batch 2 MERGED** (`14376f44`, 2026-11-14): ULTRA-00211 and ULTRA-00210 DONE. Gate:
    round 1 CLEAN, then four delta rounds on the maintainer's decisions of the day (equality by instant and zone,
    `isSameInstant`, the `compareTo` tie-break, the Apia loop, converters at millisecond precision); delta 3 found a
    MAJOR (range predicates depended on the zones), delta 4 CLEAN on the top level. Docs: ULTRA-00339. Next on the
    track: the 24:00 value of `MpLocalTime` and the `MpLocalDateRange` cap, plan to the maintainer first.
  - **Track B (cache and log), ULTRA-00159: cache batch MERGED** (`8545866a`, 2026-11-14). Gate: 4 rounds, round 4
    CLEAN on the top level. Hot-key expiry fixed, the real defects fixed, TTLs on a monotonic clock, `maxEntries` and
    `maxMemoryUsage` documented as soft bounds (maintainer). **Not green on master under load:** 3 of 200 JVM tests
    failed in the run after the merge (one hung for 10 minutes); track B finds out whether test or cache. Next on the
    track: the size estimator batch (maintainer approved the full plan), then common, reflection, log.
  - **Track C (mutator): DONE and closed.** Batch 1 MERGED (`ae0a23cc`, ULTRA-00144 DONE); ULTRA-00234 MERGED
    (`d2a19b0c`), round 3 CLEAN on the top level, master green (JVM 241, JS 241). The maintainer (2026-11-14):
    Mutator is an experiment with no user; open points go to the future mutator epic ULTRA-00322 (ULTRA-00318,
    ULTRA-00320, ULTRA-00323 design for element tracking, ULTRA-00324, ULTRA-00325). No further mutator work in this
    plan.
  - **On master:** ULTRA-00230 (Karma ports), and the MAJOR of ULTRA-00158 (database log lost stack traces) fixed
    (`c218d1a6`); its gate continues after the open log decisions.

- 2026-11-14, the maintainer's order after wave 1 ("my idea is to harden everything we have here, starting from the
  foundational libs"): (1) finish tracks A and B, including the five real defects left open in the cache; (2) the
  **Slumber deep review** next, planned and shown to him before it starts; (3) then **red-team the modules just
  touched** (datetime, cache, log; not Mutator, which is parked in ULTRA-00322). A repo-wide **module review table**
  (which module was reviewed when, which charters, which model) is kept from now on: "we need to review things
  frequently, ideally always with the sharpest models we have available."
- 2026-11-14, **track D (kontainer), ULTRA-00319: MERGED** (`b57e9e1d`). Step 1: 143 characterization tests on the
  old code, 21 mutants. Step 2: `ServiceType` and `ServiceKind` replace the injection type, `dynamicPrototype()`.
  Strict gate, top level from round 1 (maintainer: "ideally always with the sharpest models"): round 1 NOT CLEAN
  (`Log` as `dynamicPrototype` changed sharing on redefinition; listing order), round 2 CLEAN. `Log` stays a plain
  prototype. Eleven behaviours of today's Kontainer pinned and ticketed: ULTRA-00327 to ULTRA-00337. Docs:
  ULTRA-00338.
- 2026-11-14, **track D (kontainer), batch K1: MERGED** (`f575dd29`). ULTRA-00330, 00331, 00332, 00333, 00336 and
  00337: the redefinition rule, `extend` applying it, `clone` checking like `create`, lazy overrides, built-ins
  neither registered nor overridden, the checker keying its cache with a copy. Strict gate round 1 CLEAN, delta
  round 2 CLEAN. On master: kontainer 546, log 74, vault 287, insights 118, cluster 162, funktor:all 289, all green.
  Next: K2 (ULTRA-00327, 00328, 00334, 00335), then K3 (ULTRA-00329).
- 2026-11-14, **track D (kontainer), batch K2: MERGED** (`8778c4a9`). ULTRA-00327, 00328, 00334 and 00335: the
  remembered validation result, the cycle check and dependency graph reading the announced injections, ambiguous
  injections reported as ambiguous, an ambiguous nullable injection as an error. Strict gate round 1 CLEAN. No
  blueprint in the repo changed outcome. Next: K3 (ULTRA-00329), after the plan is re-confirmed.
- 2026-11-14, **track D (kontainer), ULTRA-00344: MERGED** (`eb25d8d0`). The maintainer took the lazy overrides of
  ULTRA-00333 back: overrides run eagerly at `create` again, once per kontainer; laziness is built in place by the
  caller. Every refusal comes before any lambda. Gate round 1 CLEAN, delta round 2 CLEAN; fourteen suites green on
  master (kontainer 565).
- 2026-11-14, **track D (kontainer), ULTRA-00345 and ULTRA-00346: MERGED** (`f750497f`). An override naming a
  registered dynamic exactly replaces that service; the `ServiceProviderFactory` constructor is internal. Gate round
  1 CLEAN. Next on the track: K3 (ULTRA-00329), after its plan is re-confirmed.
- 2026-11-15, **track A (datetime), ULTRA-00343 batch A: MERGED** (`ebd62a3d`). Time slots are finite; `toRange`
  of a slot is always two-ended. Gate round 1 CLEAN, delta round 2 CLEAN. Next: batch B (queries on `Partial`),
  batch C (Genesis and Doomsday removed, the factories return `Partial`), then ULTRA-00347 (dates BC as text).
- 2026-11-14, **track A (datetime), ULTRA-00341 batches 3b-1 and 3b-2: MERGED** (`e7c882a9`), with master's sentinel
  values restored. `ComputedList`, lazy `asListOfDates()`, `numDaysInMonth` from the calendar; `MpLocalTimeSlot` as
  a start plus a duration. ULTRA-00341 is done. Next: ULTRA-00343 as decided by the maintainer: Genesis and
  Doomsday dropped, open ranges are `Partial` with queries, slots are finite.

- 2026-12-09, the maintainer: two days of spare budget; run tracks in parallel to Slumber: **route auth and
  errors** (ULTRA-00250 on funktor/core + funktor/rest, later also ULTRA-00381), **Kraft bugs then messaging**
  (ULTRA-00165, 00203, then 00124, 00164, 00224), and the **docs backlog** (ULTRA-00260, docs-site only). First a
  decision harvest, so the tracks can run unattended ("find open decisions, take and note them down").

- 2026-12-10, state of the three tracks and the docs backlog (nothing pushed; three machine crashes, heavy Gradle runs
  now one at a time under `flock /tmp/ultra-heavy-build.lock`):
  - **Routes:** items 1 to 3 MERGED (`6f293441d`: ULTRA-00052, 00056, 00229, 00299 DONE). ULTRA-00053/00055 (disclosure
    model C) at `19a1584a9`, two unclean rounds, the maintainer chose "Fix, round 3"; round 3 on Fable after
    2026-12-11 12:00. ULTRA-00051 in progress. New: ULTRA-00387 (kraft-msg), 00389, 00390.
  - **Kraft then messaging:** ULTRA-00165, 00164 F4 and 00203 DONE on the branch (00203 needs a rung-2 rerun, incident
    2026-12-10); ULTRA-00387 round 1 fixed, round 2 on Fable; ULTRA-00224 and the ULTRA-00124 batch in progress.
    The branch merges as a whole once all its items have a clean gate.
  - **Slumber (ULTRA-00340):** F1, F2, F3, F4, F5 committed on wt/slumber-fixes; strict Fable gate after 2026-12-11
    12:00; F8 in progress.
  - **Docs backlog:** ULTRA-00388, 00137, 00100 DONE; ULTRA-00179 partly (the `@Slumber.As` part waits on
    ULTRA-00180); ULTRA-00135 re-audit two batches, the rest OPEN until auth, REST, Slumber and inspect merge. Auth
    docs (00091, 00177, 00189) wait for ULTRA-00051.

- 2026-12-10, later the same day:
  - **Kraft then messaging MERGED** (`306887adf`): ULTRA-00165, 00164 F4, 00203, 00124, 00224, 00387 DONE; docs
    ULTRA-00392 DONE. The track goes on with ULTRA-00391 (every auth mail off the request path as a background job;
    ULTRA-00389 merged into it), step 1 on the branch, step 2 running.
  - **Routes MERGED** (`0390aaf88`): ULTRA-00051, 00053, 00055 DONE, ULTRA-00094 item 2 done; docs ULTRA-00393 DONE.
    The track goes on with ULTRA-00094 items 1 and 6 (maintainer: move the URI rule to a start check; refuse the
    start for an `OrgAwareParam` route without its guard); round 1 not clean (coverage by supertype), fixes running.
  - **Slumber (ULTRA-00340):** strict gate round 3 not clean; the maintainer decided (decisions 58 to 60), fixes
    running, then round 4 at rung 3.
  - **Docs backlog:** ULTRA-00189, 00091, 00223, 00122, 00177 running on master.
  - **The maintainer: SaaS is in scope for the first app built on funktor.** Epics needed for it: Slumber, routes
    (ULTRA-00250), auth (ULTRA-00248, sign-up throttle ULTRA-00128 first), framework (ULTRA-00251, nearly closed),
    SaaS (ULTRA-00249); the red-team sessions of those areas before production. Triage of ULTRA-00249 against
    today's code running (read-only); its track starts after the routes track, which also edits `funktor/saas`.

## History

- 2026-11-13: created on the maintainer's word.
