# ULTRA-00394: DOCS: route start checks (URI param rule at start, RequiresRouteGuard and covers, body markers refused)

> **Status (2026-12-10): DESIGNED.**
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

## Acceptance

- Every statement on the page and in the mirror, checked against master's code; docs-site build green; no em or en
  dashes added.

## History

- 2026-12-10: created at the merge of ULTRA-00094 items 1 and 6.
