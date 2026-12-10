# ULTRA-00395: DOCS: funktor saas operator access and guard(params, caller)

> **Status (2026-12-10): DONE.** DOCS follow-up of ULTRA-00044 (configurable operator access), merged `ca80bc96a`. Settled API (maintainer decisions D3 of 2026-12-10).

**Plan:** ULTRA-00250 (routes)

## Why this exists

ULTRA-00044 changed public API: `operatorAccess(userType)` in the saas config, `OrgsApi` served only when it is set,
`RouteParamsGuard.guard(params, caller: User)`, and a super-user crosses orgs only as an operator. The docs and the
LLM mirror still show the old state.

## Decide before implementing

Nothing; the API is maintainer-decided.

## The work

Page and LLM mirror together (`docs-site/src/pages/ultra/funktor/*.astro`, `docs-site/src/data/llms/funktor.md`):

- `rest.astro:189` and `funktor.md:213`: the `OrgsApi` example with the floor `isSuperUser()` only; use a floor that
  is not the SaaS operator one, or show `isSuperUser()` plus `forUserType(...)`.
- `rest.astro:299`, `:315-316` and `funktor.md:294`: `guard(params, permissions)`, now `guard(params, caller)`
  (`caller.permissions` has what it had).
- `saas.astro:19-26` and `funktor.md:883-887`: the wiring paragraph says `useKarango()` registers the `orgs` API; now
  only `operatorAccess(userType)` does.
- `saas.astro:70` and `funktor.md:923`: "so super-users pass"; only an operator (super-user AND the configured user
  type) passes another org's `OrgAwareParam` routes; others are bound to their selected org (404), and so is a
  super-user with no selected org.
- Document `operatorAccess(userType)`: what it enables (the orgs API, cross-org access), unconfigured = nobody
  crosses orgs, one type per saas config block, operator writes are not audited.

Line numbers are as of `ca80bc96a`; re-find them.

## Acceptance

- No page or mirror shows `guard(params, permissions)` or says `useKarango()` registers the orgs API.
- `operatorAccess` documented once, on the saas page and in the mirror.

## History

- 2026-12-10: created at the merge of ULTRA-00044.
- 2026-12-10: DONE-ready. Page and mirror together. rest: `OrgsApi` example shows the real floor (`isSuperUser()` +
  `forUserType(access.userType)`); `guard(params, caller)` in the prose, the mirror and the TeamGuard example. saas:
  wiring no longer says `useKarango()` registers the orgs API (example shows `operatorAccess`, marked optional);
  "so super-users pass" now says super-users pass the role rules but only an operator crosses orgs; the request-time
  bullet names the caller-binding; new "Operator access" section (page `#operator-access`, mirror `### Operator
  access`): operators, OrgsApi, cross-org writes not audited, unconfigured = nobody crosses (no selected org: 404),
  one type per block, hand-registered `OrgsApiFeature`. Also fixed in the mirror: "the marker interfaces below are
  inert" without saas (false since ULTRA-00394: an `OrgAwareParam` route refuses to start). Checked against
  `index_jvm.kt`, `SaasOperatorAccess.kt`, `OrgIsolationGuard.kt`, `OrgsApi.kt`, `RouteParamsGuard.kt`. No page or
  mirror shows `guard(params, permissions)`. `pnpm run build` green (119 pages); no dashes added.
- 2026-12-10: DONE.
