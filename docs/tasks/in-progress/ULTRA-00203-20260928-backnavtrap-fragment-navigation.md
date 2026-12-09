# ULTRA-00203: BackNavigationTrap fires on in-page fragment navigation

> **Status (2026-12-09): IN PROGRESS.** IN REVIEW: implemented on wt/kraft-msg, waiting for the review gate.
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
2. The location differs from that address in more than the fragment: not a fragment navigation.
3. Otherwise ask the router: the route stays (path and query of `strategy.getUriFromWindowLocation()` equal
   those of `router.current()`). Under hash routing the fragment IS the route, and at popstate time the router
   has not followed the new hash yet (it listens to `hashchange`), so a route change through the hash still
   reaches the block as before. Without a router (the trap outside a routed tree) step 2 decides alone.

The ticket's idea ("hash at activation vs now") is step 1 and 2, with the address the trap pushed instead of
the hash alone.

Known and left as is: after an anchor, the trap's entry is no longer the current one, so closing the trap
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

QUESTION: the switch is a change to the browser the module's tests run in. The alternative is fewer history
calls per spec, which only moves the edge. Keep the switch?

### Proposed CHANGELOG entry

- **Fixes:** kraft `BackNavigationTrap` no longer fires on an in-page anchor (`href="#section"`) under path
  routing: an active trap kept the user on the page (`Stop`) or silently switched itself off (`Continue`)
  (ULTRA-00203).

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
- [x] Mutant (not required, the change is neither security nor persistence): dropping the `href == pushed`
      check kills 3 of the 4 (both Back-out tests and the after-anchor test).
- [x] Suites via wt-gradle, counts from the XML: `:kraft:core-tests:jsTest` 622 tests, 0 failures;
      `:kraft:semanticui:jsTest` (FadingModal uses the trap) 31 tests, 0 failures.

## Review record — the LEDGER (filled by /feature-review)

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|

**Verdict:**

## History

- 2026-10-21: numbered ULTRA-00203 (was `docs/tasks/20260928-backnavtrap-fragment-navigation.md`).
- 2026-12-09: IN PROGRESS.
- 2026-12-09: implemented on wt/kraft-msg (track kraft-msg); IN REVIEW.
