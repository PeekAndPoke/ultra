# ULTRA-00203: BackNavigationTrap fires on in-page fragment navigation

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
>
> **Part of:** ULTRA-00257 (Kraft forms and components epic)

**Plan:** — follow-up of ULTRA-00204 (router click interception) (review round 1, MAJOR)
**Security-critical:** no

## Spec

Since the path router leaves `href="#section"` to the browser, a fragment navigation pushes a history
entry and fires `popstate` with `state == null`. An active `BackNavigationTrap`
(`kraft/core/src/jsMain/kotlin/routing/BackNavigationTrap.kt:56`) treats that as "navigating away":
`Continue` silently deactivates the trap, `Stop` pushes a new entry.

Before the router change the same click pushed `/#section` and left the page for the root route
without the trap noticing, so this is not a regression — but it is wrong.

Hard part: the trap's own entry has the same URL as the page, so URL comparison alone cannot tell
"back out of the trap" from "fragment navigation". The hash at activation vs now may be enough.

- [x] In-page anchor click with an active trap does not invoke the trap's block
- [x] Back button out of the trap still does
- [x] Browser test in `kraft/core-tests` (real fragment navigation is safe in Karma)

## Implementation notes

`kraft/core/src/jsMain/kotlin/routing/BackNavigationTrap.kt`: `onPopState` now also ignores a fragment
navigation (`isFragmentNavigation()`). The test, in order:

1. The location equals the address the trap pushed: not a fragment navigation. Back out of the trap lands on
   the entry before it, which has that very address (the trap pushes the current address), so this is what
   tells "Back" from "anchor".
2. The location differs in more than the fragment from the address the trap's entry has NOW: not a fragment
   navigation. (Review round 1: this compared with the address at activation, so after a query-only
   `replaceUri`, e.g. a FadingModal urlParam, an anchor click ran the block. The trap now follows its entry's
   address in `entryHref`, refreshed from `router.current` emissions while the history state is its marker;
   both strategies' `replaceUri` keep the state and then emit. `pushedHref` stays the activation address, for
   step 1 and for `doGoBack`, ULTRA-00266.)
3. Otherwise ask the router: the route stays (path and query of `strategy.getUriFromWindowLocation()` equal
   those of `router.current()`). Under hash routing the fragment IS the route, and at popstate time the router
   has not followed the new hash yet (it listens to `hashchange`), so a route change through the hash still
   reaches the block as before. Without a router (the trap outside a routed tree) step 2 decides alone.

The ticket's idea ("hash at activation vs now") is step 1 and 2, with the address the trap pushed instead of
the hash alone.

**Stacked traps (review round 1):** a trap's marker now carries the number of its activation
(`--navigation-trap-<n>--`, one counter for all traps). A trap ignores a popstate whose state is the marker of a
trap activated after it: Back from an anchor inside an upper trap lands on the upper trap's entry, and the lower
trap no longer takes that for a Back past itself.

**Load id (review round 2, maintainer decision 2026-12-10):** the counter restarts at 0 on every page load, while
markers of an earlier load stay in the history (F5, then a reopened modal ignored the first Back onto an old
marker with a higher number), and a separately compiled bundle has a counter of its own. The marker is now
`--navigation-trap-<loadId>-<n>--`, the load id made once per page load and bundle (`Date.now()` plus a random
part, base 36). `activationOf` returns null for any marker without this load's id, so a foreign or stale marker
reaches the block as on master.

**doGoBack (review round 2):** `deactivate()` now takes the marker and the pushed address when it queues the back;
a reactivation before the queue runs no longer changes what `doGoBack` compares with. Its logic is unchanged
(ULTRA-00266).

**Closed later traps (review round 3):** a companion set holds the activations of the traps active now (added on
activate, removed on deactivate). A trap ignores a later trap's marker only while that trap is active: the marker
a closed modal left behind (its page was left by a pushed navigation) no longer hides a Back from a layout trap.

Known and left as is:

- Round 3 rerun, recorded: Forward onto a closed upper trap's entry (same address) runs the lower trap's block, e.g.
  closes the lower FadingModal. The same as on master (per-instance markers); no test covers Forward.
- Round 3 rerun, recorded: a `replaceUri` while the current entry is an anchor entry above the trap is not followed
  (its state is null), so the next anchor click runs the block. Sibling of "an anchor after a pushed `navToUri`"
  below; a Stop trap heals on re-push.
- Round 3 rerun, recorded: a same-fragment anchor on the trap's own entry (activated at `#section`) replaces the
  entry and wipes the marker; a variant of the round-1 row "an anchor back to the activation-time fragment".

- Review round 3, recorded: after `deactivate()` then `activate()` in one tick, the earlier entry's marker stays as
  a dead duplicate entry below the new one (its `doGoBack` no longer acts on the new entry), so one extra Back is
  needed after a `Continue`.
- Review round 3, recorded: after F5 on a trap's entry the remounted trap pushes a new entry over the stale one
  (that marker is of another load), so one extra Back is needed after F5.

- An anchor back to the fragment the page had at activation (`/docs#intro`, then `#details`, then a link to
  `#intro`) lands on the address the trap pushed, so step 1 reads it as Back and runs the block.
- Review round 2, recorded by maintainer decision (2026-12-10): an anchor after a PUSHED same-page `navToUri`
  (or after a page change under a layout trap) still runs the block. The entry address is followed only for
  `replaceUri`, which keeps the trap's state; a pushed entry is not the trap's, so step 2 compares with the old
  entry's address.
- Review round 2, recorded: a multi-entry Back (long-press on Back, `history.go(-2)`) to an earlier fragment
  position of the same page is taken for an anchor (a popstate does not say how far it went), and the trap's
  entry stays ahead in the history.
- Not verified: a `replaceUri` to the very same address (no change) does not move `entryHref`, which is harmless.
- Found while writing the round-1 tests, the same on the pre-ticket code: under path routing a `history.go(-2)`
  to an earlier entry of ANOTHER page does not reach the trap's block at all (the router follows that
  popstate and the page with the trap goes away first, as observed). The test therefore goes back to an earlier
  address of the same page (`/list?f=0`), which is what step 2 decides. QUESTION: under path routing a Back that
  leaves the page does not reach a page-scoped trap (the page unmounts first); under hash routing, and for a
  trap that outlives the page (a layout trap), it does. Should a Back that leaves the page reach a page-scoped
  trap under path routing too? It never did.
- After an anchor, the trap's entry is no longer the current one, so closing the trap
does not go back (its `doGoBack` only acts on its own entry); the trap's entry and the fragment entry stay in
the history, as after a `replaceUri` while the trap is up (ULTRA-00266).

**Test infra, found on the way:** Chrome ignores `pushState` / `replaceState` past a rate limit (about 200
calls in 10 seconds), silently. The `kraft/core-tests` routing specs together sit right below it: adding the
new spec, even reduced to a bare open and close of a trap, made unrelated specs (`RouterDisposeSpec`,
`RouterReplaceUriSpec`) fail with a `pushState` that had no effect, a different one per run. A probe spec
proved it: 400 `replaceState` calls in a row, the 172nd was ignored. `kraft/core-tests/karma.config.d/
history-throttle.js` starts ChromeHeadless with `--disable-ipc-flooding-protection` (the switch Chrome's own
throttle message names); with it the probe passed all 400 and the suite is green. The new spec also goes back
to where each test began (`backTo`), so it leaves no entries behind.

The switch stays (coordinator decision, review round 1: all three reviewers found it sound).

### Proposed CHANGELOG entry

- **Fixes:** kraft `BackNavigationTrap` no longer fires on an in-page anchor (`href="#section"`) under path
  routing: an active trap kept the user on the page (`Stop`) or silently switched itself off (`Continue`)
  (ULTRA-00203). This holds for an anchor on the trap's entry, also after a `replaceUri` while the trap is up; after
  a pushed `navToUri` an anchor still runs the block.
- **Changed:** kraft `BackNavigationTrap` with stacked traps: a lower trap ignores Back/Forward onto a later
  trap's entry, if that is a later trap of the same page load and bundle that is still active; markers now carry a page-load id, so markers left by an earlier load or
  another bundle are no longer misread (ULTRA-00203).

### Docs

`grep` of `docs-site/src` for `BackNavigationTrap` and `trapBackNavigation`: no statement there.

## Test evidence

- [x] `kraft/core-tests/src/jsTest/kotlin/routing/BackNavigationTrapFragmentSpec.kt`, 4 browser tests (real
      routers through `TestBed.preact`, a real anchor click):
  - "Path: an in-page anchor click with an active trap does not invoke the trap": RED before (the block ran
    once).
  - "Path: after an anchor, Back returns to the trap's entry, and the next Back invokes the trap": RED before
    (the block ran on the anchor, and its `Stop` pushed a further entry, so Back stayed on `#section`).
  - "Path: Back out of the trap still invokes it" and "Hash: Back out of the trap still invokes it": green
    before and after (guards).
- [x] Review round 1 tests, the spec now has 8: "after a replaceUri while the trap is up, an anchor click does not
      invoke the trap" (B1), "history.go(-2) to an earlier address of the same page invokes the trap" (step 2),
      "Hash: a route link with the trap up invokes the trap" (step 3), "Back from an anchor inside an upper trap
      lands on its entry and runs neither trap" (B3). On the pre-ticket code the B1 and B3 tests fail too.
- [x] Mutants, one at a time (`cp` backup, `cmp` restore; counts from the XML, 8 tests each), all killed:
  | Mutant | Failures | Killed by |
  |---|---|---|
  | S1 step 1 dropped (`href == pushed`) | 3 | both Back-out tests, after-anchor |
  | S2 step 2 dropped | 1 | `go(-2)` to an earlier address of the same page |
  | S3 step 3 answers true | 1 | Hash: a route link |
  | B1 step 2 against the activation address again | 1 | replaceUri, then anchor |
  | B3 activation check dropped | 1 | anchor inside an upper trap |
- [x] Suites via wt-gradle, counts from the XML: `:kraft:core-tests:jsTest` 622 tests, 0 failures;
      `:kraft:semanticui:jsTest` (FadingModal uses the trap) 31 tests, 0 failures.
- [x] Review round 2 tests, the spec now has 11: "Back onto an entry with a trap marker of an earlier page load
      invokes the trap" (`--navigation-trap-999--` on the entry below: RED on a3bf4608, whose prefix is the mutant
      L1 below, the block ran 0 times), "Back onto an entry with a trap marker of another page load invokes the
      trap" (`--navigation-trap-otherload-999--`: a guard, green on a3bf4608 too, which could not parse it), "Back
      from the upper trap's entry invokes the upper trap and not the lower one".
- [x] Round 2 mutants, same protocol, 11 tests in the spec, both killed:
  | Mutant | Failures | Killed by |
  |---|---|---|
  | L1 load id check removed (prefix `--navigation-trap-` again) | 1 | marker of an earlier page load |
  | L2 ignore every trap marker (`activationOf(...) != null`) | 1 | Back from the upper trap's entry |
- [x] Review round 3 tests, the spec now has 13: "deactivate and activate in one tick leaves the new entry alone"
      (the queue dispatches on a later tick; after 100 ms the block ran 0 times and state and address are unchanged;
      RED on a3bf4608, see mutant G1), "Back onto the marker of a closed later trap reaches a layout trap" (a layout
      trap, a modal on a later page left by a pushed navigation, Back onto its entry runs the layout trap's block).
- [x] Round 3 mutants, same protocol, 631 tests in the suite, both killed:
  | Mutant | Failures | Killed by |
  |---|---|---|
  | S1 active-set check removed | 1 | marker of a closed later trap |
  | G1 `doGoBack(data, pushedHref)` again (a3bf4608's behaviour) | 1 | deactivate and activate in one tick |
- [x] Suites after round 3, counts from the XML: `:kraft:core-tests:jsTest` 631 tests, 0 failures;
      `:kraft:semanticui:jsTest` 31 tests, 0 failures.
- [x] Suites after round 2, counts from the XML: `:kraft:core-tests:jsTest` 629 tests, 0 failures;
      `:kraft:semanticui:jsTest` 31 tests, 0 failures.

## Review record — the LEDGER (filled by /feature-review)

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `BackNavigationTrap.kt` `isFragmentNavigation` step 2 | Step 2 compares with the address at activation; after a query-only `replaceUri` or a same-page `navToUri` while the trap is up, an anchor click runs the block (closes a FadingModal) | fix | the address of the trap's own entry moves with `replaceUri`; compare with that, keep `pushedHref` for step 1 and `doGoBack` |
| 1 | MAJOR (security) / MINOR (impl, domain) | `BackNavigationTrap.kt` step 3 | Step 3 (the router check) is untested; `return true` survives | fix | tests: hash route change with the trap up, Path `history.go(-2)` to another query of the same page (`/list?f=0`) |
| 1 | MINOR | `BackNavigationTrap.kt` `onPopState` | Stacked traps: Back from an anchor entry lands on the upper trap's entry and fires the lower trap's block | fix | an activation sequence number in the marker; a trap ignores markers of traps activated after it |
| 1 | MINOR | ticket | An anchor back to the activation-time fragment (`#intro` to `#details` to `#intro`) looks like Back | record | under "Known and left as is" unless the fix covers it |
| 1 | decision | `kraft/core-tests/karma.config.d/history-throttle.js` | `--disable-ipc-flooding-protection` | keep (coordinator decision, all three reviewers found it sound) | |
| 2 | MAJOR (all three) | `BackNavigationTrap.kt` `activationOf` | The activation counter restarts at 0 on reload while old markers survive in the history: after F5 a reopened modal ignores the first Back; two separately compiled bundles misread each other's markers | fix (maintainer decision 2026-12-10: load id) | a marker carries the page load's id; a marker of another load or format is no trap of this load |
| 2 | MAJOR / MINOR | `BackNavigationTrap.kt` steps 2 and 3 | An anchor after a pushed same-page `navToUri` (or after a page change under a layout trap) still runs the block | record (maintainer decision 2026-12-10: record gaps) | the entry address is followed only for `replaceUri`, which keeps the state; a pushed entry is not the trap's |
| 2 | MINOR | `BackNavigationTrap.kt` step 1/2 | A multi-entry Back (long-press, `go(-2)`) to an earlier fragment position of the same page is taken for an anchor, and the trap's entry stays ahead | record (maintainer decision 2026-12-10: record gaps) | a popstate does not say how far it went |
| 2 | MINOR | `BackNavigationTrap.kt` `doGoBack` | Deactivate then activate before the queued `doGoBack` runs: it reads the new marker and pushed address | fix if cheap | capture marker and address at deactivate time |
| 2 | MINOR | ticket | go(-2) QUESTION wording; CHANGELOG scope of the anchor fix and the stacked-traps change | fix (text) | |
| 3 | verdict | | CLEAN: all three charters, 0 CRITICAL, 0 MAJOR | | MINORs below, no new gate (the coordinator checks the diff) |
| 3 | MINOR (security) | `BackNavigationTrap.kt` `onPopState` | A stale marker of a CLOSED later trap makes an earlier long-lived (layout) trap ignore a Back to another page | fix | a companion set of the active activations; only a later trap that is still active is ignored |
| 3 | MINOR (domain) | ticket, spec | The `doGoBack` race is testable: `deactivate(); activate()` in one tick, the queue dispatches later | fix (test) | |
| 3 | MINOR (impl, domain) | ticket | Record: a dead duplicate entry after deactivate then activate; a new entry over the stale one after F5 on a trap's entry | record | |
| 3 | MINOR (impl) | class KDoc, CHANGELOG | "a later trap of the same page load and bundle that is still active" | fix (text) | |
| 3 | MINOR (domain) | `BackNavigationTrap.kt` imports | `kotlin.*` imports last, as in `Router.kt` | fix | |

Round 3 rerun at rung 2 (2026-12-10): clean.

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 3 rerun | verdict | | CLEAN: all three charters, rung 2 (Fable) | | |
| 3 rerun | MINOR | ticket | Forward onto a closed upper trap's entry; replaceUri on an anchor entry above the trap; same-fragment anchor on the trap's own entry | record | under "Known and left as is" |
| 3 rerun | MINOR | ticket | Round-1 step-3 Reason: the test goes to another query of the same page, not another path | fix (text) | |
| 3 rerun | NIT | `BackNavigationTrap.kt:126` | `entryHref ?: pushed` is dead: both are set together | fix | `?: return false` (the compiler needs a non-null `entry`) |

**Verdict:**

## Maintainer decisions (2026-12-10)

- After the second unclean round: "Load id + record gaps". A trap's marker carries an id of the page load, so
  markers from an earlier load or another bundle are not taken for a later trap of this load; the remaining
  gaps of round 2 are recorded, not fixed.

## History

- 2026-10-21: numbered ULTRA-00203 (was `docs/tasks/20260928-backnavtrap-fragment-navigation.md`).
- 2026-12-09: IN PROGRESS.
- 2026-12-09: implemented on wt/kraft-msg (track kraft-msg); IN REVIEW.
- 2026-12-09: review round 1 fixes (B1 to B4): entry address followed, activation numbers for stacked traps, steps 2 and 3 tested. Suites after round 2, counts from the XML: `:funktor:core:jvmTest` 789/0 (2 skipped), `:funktor:rest:jvmTest` 134/0, `:kraft:semanticui:jsTest` 31/0, `:kraft:core-tests:jsTest` 626/0; `:funktor:all:jvmTest` 701 tests, 34 failures, RouteEncodingE2eSpec 11/0: 31 of the failures are NoClassDefFoundError / ClassNotFoundException in funktor/auth and ultra/depot classes (another build in this worktree recompiled them during the run, twice), 2 follow from them (SessionRevocation `my-api-access` after a failed step), 1 is StartCheckInsightsEnvironmentE2eSpec failing on the uncommitted ULTRA-00124 `MessagingStartCheck` of the other implementer. A clean funktor-all run is still owed.
- 2026-12-10: review round 2 fixes by maintainer decision "Load id + record gaps": page-load id in the marker, `doGoBack` reads the marker and address of its deactivation, two gaps recorded, QUESTION and CHANGELOG reworded. `:kraft:core-tests:jsTest` 629/0, `:kraft:semanticui:jsTest` 31/0.
- 2026-12-10: review round 3 CLEAN; MINOR batch P1 to P5 (active-set check for later traps, one-tick test, two gaps recorded, KDoc and CHANGELOG wording, import order). `:kraft:core-tests:jsTest` 631/0, `:kraft:semanticui:jsTest` 31/0.
- 2026-12-10: round 3 clean, MINORs checked by the coordinator.
- 2026-12-10: round 3 rerun at rung 2 (Fable) clean; three gaps recorded, round-1 Reason cell fixed, dead `?: pushed`
  dropped (`?: return false`). `:kraft:core-tests:jsTest` 631/0.
- 2026-12-10: DONE. merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
