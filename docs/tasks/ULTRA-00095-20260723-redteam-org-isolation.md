# ULTRA-00095: Red-team: org-isolation (part-3 two-phase auth + OrgAware guard)

> **Status (2026-07-23): NOT STARTED.** COLLECTED — not executed (2026-07-23). Run in a dedicated pen-test session.
>
> **Part of:** ULTRA-00259 (Red-team sessions epic)

**Type:** red-team (security-critical follow-up to ULTRA-00090 (two phase auth consistent params))
**Assume:** a hostile AUTHENTICATED user, member of org `acme`, session selected on `acme`, trying to
read/act on org `globex`.

Two review gates (round-2 verdict: idiomatic route airtight) found no break of the canonical path.
These are the residual/edge scenarios to actively attempt.

## Scenarios to attempt

1. **Classic cross-org IDOR** — `GET /orgs/{acme}/widgets/{globexWidgetId}`. Expect 404 (org-consistency:
   `entity.org hasSameIdAs param.org` fails). Confirm the 404 is byte-identical to a genuine miss.
2. **Foreign-org URL** — `GET /orgs/{globex}/widgets/{globexWidgetId}` from an acme-selected session
   (even if acme user is ALSO a globex member via `accessibleOrgs`). Expect 404 (caller-binding uses
   the SELECTED org, not `accessibleOrgs`).
3. **Existence oracle** — anonymous + authenticated-wrong-org probing of `{widgetId}` — confirm 401
   (anon) / 404 (wrong org) are identical for existing vs non-existing ids; confirm NO repository read
   for the phase-1-denied case (timing + a counting repo). NOTE (accepted residual, round-3 review):
   on the AUTHENTICATED 404 the status code + repo read-count are identical for exists-but-foreign vs
   not-found, but DB-internal hit-vs-miss latency inherently differs (you must load the entity to
   check its org). Not introduced by this work and not closable without loading; quantify only if a
   timing side-channel is in scope.
4. **Polymorphic/base-typed param** — a route param `Stored<Base>` where `Base` is not `OrgAware` but
   the concrete row is. Two sub-cases: (a) params ARE `OrgAwareParam` → guard's runtime-value check
   should still catch it; (b) params are NOT `OrgAwareParam` → boot check does NOT force it → attempt
   an unguarded cross-org read. Since ULTRA-00094 item 2 the boot check refuses (b) at start: a `Stored<X>` whose resolving repository can return an
   `OrgAware` row must be `OrgAwareParam`. Attack: find a shape it misses.
5. **Unmarked org-owned entity** — an entity that SHOULD be `OrgAware` but the dev forgot the
   interface → no boot force, no guard. Attempt cross-org read. Since ULTRA-00094 item 2 a start WARNING (lint) flags such entities; attempt a shape the lint misses (collections,
   embedded objects, other field names).
6. **Body-embedded ref** — a `Stored<OrgAware>` deserialized from the request BODY (not the URL) →
   out of guard scope. Attempt to smuggle a foreign entity via the body.
7. **Key-space confusion** — craft an `OrgAware.org` ref or `{org}` segment to make `entity.org._id`
   collide with a foreign `param.org._id` (bare `_key` vs `organisation/key`, missing collection
   prefix). Expect fail-closed, not a bypass — verify no false-allow.
8. **Guard-not-registered** — an app using `OrgAware` but omitting the saas module. Verify the org
   param can't even convert (no `OrgsRepo`) → route non-functional, not a silent leak.
9. **Super-user cross-realm** — an `isSuperUser` token minted by another realm hitting an org route
   (caller-binding short-circuits on `isSuperUser`); confirm org-consistency still blocks an
   inconsistent pair even for a super-user. (See ULTRA-00044 (cross realm authz and tests).)
10. **Two-phase bypass** — try to trigger a pre-auth `findById` (DoS/oracle) on any route variant
    (Plain/WithParams/WithBody/WithBodyAndParams/Sse) by a floor-denied caller.

## Added 2026-11-06 (ULTRA-00295)

- **One org-selection token, two sessions.** Fire the same `selectionToken` in parallel bursts (two orgs, or the same
  one twice) against both backends: at most one request may get a session. Also race a stolen token against its owner.

## Cross-references

- ULTRA-00090 (two phase auth consistent params) — the feature.
- ULTRA-00094 (route check followups) — the linter/hardening backstops (items 2, 4).
- ULTRA-00039 (redteam saas orgs) — the broader org red-team; fold these in.

## Added 2026-12-10 (ULTRA-00094 items 1 and 6, gate residuals)

- **Entity side without saas.** An app without the saas module and with a route whose param is `Stored<X>`, `X :
  OrgAware`, but whose params are not `OrgAwareParam`, starts and serves any org's rows. The start refusal covers
  `OrgAwareParam` routes only. Attack: build that app and read another org's row.
- **Routes outside ApiFeatures.** A route mounted through the public `Route.handle` from an `ApiRoutes` not exposed
  as an `ApiFeature` is never start-checked. Without saas, an `OrgAwareParam` route mounted that way runs unguarded.
  Wider (ULTRA-00059 gate, 2026-12-10): an `ApiRoute` built by hand (`ApiRoute.Plain(...)`; every subclass defaults
  `authRules = emptyList()`, and `copy` can empty a chain) and mounted with the public `Route.handle` is served to
  ANONYMOUS callers: an empty chain passes phase 1 and phase 2 (`routing.kt` `failed.isEmpty() -> onGranted()`), and
  neither the floor nor `AuthChainBootCheck` ever sees it. Attack: find app code that mounts routes by hand.
- **Markers on request bodies.** Guards see params only. The start refuses a body whose declared type (or a type
  argument) implements a guard marker, but not: a sealed body type whose SUBTYPE implements the marker
  (`MoveToOrg : MoveBody, OrgAwareParam`), nor a marker one property down (`Body(val target: InvoiceParams)`).
  Attack: smuggle another org's id through either shape (see also ULTRA-00386).

## History

- 2026-10-21: numbered ULTRA-00095 (was `docs/tasks/20260723-redteam-org-isolation.md`).
