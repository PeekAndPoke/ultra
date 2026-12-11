# ULTRA-00394: DOCS: route start checks (URI param rule at start, RequiresRouteGuard and covers, body markers refused)

> **Status (2026-12-10): DONE.** docs in af83e697c, checked by the coordinator
>
> **Part of:** ULTRA-00260 (Docs backlog epic)

## Why this exists

ULTRA-00094 items 1 and 6 merged into master on 2026-12-10 (`e551ec134`) and made two docs statements false. Written
against settled code: both items passed their gate.

## The work

The ULTRA-00094 ticket (items 1 and 6, implemented sections and round fixes) and its CHANGELOG entries (Unreleased)
name what to state. Page and LLM mirror together, compact.

- False now: `docs-site/src/data/llms/funktor.md` (about lines 867-868) and the Aside of
  `docs-site/src/pages/ultra/funktor/saas.astro` (about lines 136-138) say a blueprint without saas gets the
  interfaces and no checks. Now an `OrgAwareParam` route refuses to start without a guard that covers it.
- Item 1: a non-optional param missing from the URI pattern fails the start (one error for every such route);
  codegen refuses such a route; direct `TypedRoute` and non-REST `Routes` are not checked.
- Item 6: `@RequiresRouteGuard`, `RouteParamsGuard.covers` (exact class), `RequiredGuardsBootCheck`; a custom guard
  must list its markers in `covers`; a body implementing a marker refuses the start (declared type and its type
  arguments only); `RouteBootCheck.validateAll`.

## Done (2026-12-10, against master)

- False statements fixed: the `saas.astro` Aside and the `llms/funktor.md` Org isolation line now say a hand-composed
  blueprint without saas refuses to start on `OrgAwareParam` routes; an `OrgAware` entity without `OrgAwareParam` is
  caught only by saas's boot check; body entities are never covered, and a body implementing the marker refuses the
  start (checked: `OrgIsolation.kt` KDoc, `OrgIsolationGuard.covers`).
- Item 1: `rest.astro` "Params loaded from the URI" and the mirror: a non-optional param outside the pattern fails the
  start (an error per route, with the fix), codegen refuses it, only `ApiFeature` routes are checked (checked:
  `UriParamsBootCheck`, `ValidateRoutesOnAppStarting`, CHANGELOG).
- Item 6: `rest.astro` "Two-phase evaluation" and the mirror: `@RequiresRouteGuard`, `RouteParamsGuard.covers`
  (exact class), a custom guard lists its markers, a body marker fails the start (declared type and type arguments),
  `RouteBootCheck.validateAll`; a small guard example (checked: `RequiresRouteGuard.kt`, `RouteParamsGuard.kt`,
  `RequiredGuardsBootCheck.kt`, `RouteBootCheck.kt`).
- docs-site build green; no em or en dashes added. DONE-ready.

## Acceptance

- Every statement on the page and in the mirror, checked against master's code; docs-site build green; no em or en
  dashes added.

## History

- 2026-12-10: created at the merge of ULTRA-00094 items 1 and 6.
- 2026-12-10: written against master; DONE-ready.
- 2026-12-10: DONE. docs in af83e697c, checked by the coordinator
