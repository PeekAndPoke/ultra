# ULTRA-00396: DOCS: funktor saas ApiMapper and the request-body refusal

> **Status (2026-12-10): DONE.** DOCS follow-up of ULTRA-00386 (org-owned entities refused in request bodies; `ApiMapper`), merged `29a395e6a`. Settled API (maintainer decision "A: refuse + ApiMapper", coordinator decision (a) for every `Ref` in a body; a later typed `RefCodec` may relax it).

**Plan:** ULTRA-00250 (routes)

## Why this exists

ULTRA-00386 added public API (`ApiMapper`, `apiMapper` accessors, `OrgAwareBodyBootCheck`) and a start refusal that
breaks apps: with a saas storage backend no request body may carry a `Ref`, and no body may carry `Stored`, `New` or
`Storable` of an org-owned type. Nothing in the docs mentions either yet.

## Decide before implementing

Nothing.

## The work

Page and LLM mirror together (`docs-site/src/pages/ultra/funktor/saas.astro`, `docs-site/src/data/llms/funktor.md`;
check `rest.astro` for body examples that carry entities):

- A section "Loading ids from a request body": carry ids (Strings), load with `apiMapper.load(repo, id)` (row only
  when `OrgAware` and in the caller's selected org; missing and foreign alike null, answer 404); for a `New`, carry
  the fields and build the entity in the handler with `apiMapper.org`; operators: `apiMapper.operatorIn(org)`.
- The start refusal: what is refused (`Ref` always with a saas storage backend, `Stored`/`New`/`Storable` of
  org-owned types and their values walked, unlistable body types) and why (a `Ref` id names its own collection;
  `Stored`/`New` are built from the client's JSON).
- The saas module needs a `UserProvider` (`ultraSecurity`), installed by `funktor(...)`.
- On an `OrgAwareParam` route: the plain mapper loads in the selected org; operators reach the route's org through
  `operatorIn(params.org)`.

Source of truth: the archived ULTRA-00386 ticket, the CHANGELOG lines, `funktor/saas/.../isolation/ApiMapper.kt`
and `OrgAwareBodyBootCheck.kt`.

## Acceptance

- `ApiMapper` documented once on the saas page and in the mirror, with one handler example.
- No docs example posts a `Ref`, `Stored` or `New` of an org-owned type in a body.

## History

- 2026-12-10: created at the merge of ULTRA-00386.
- 2026-12-10: DONE-ready. saas page (`#request-body`) and mirror (`### Loading ids from a request body`), one handler
  example (`MoveInvoiceBody` with String ids, `apiMapper.load`, 404 for missing and foreign alike): `load` semantics
  (OrgAware and in the selected org; missing, foreign, not OrgAware, null id give null), the plain mapper on an
  `OrgAwareParam` route, `operatorIn(params.org)` for operators, `New` built in the handler with `apiMapper.org`, the
  three accessors. The start refusal (Stored/New/Storable of org-owned types with values walked; every Ref and
  Storable once a repository returns OrgAware, always with a saas backend, or without a Database; unlistable types)
  and its reason. `UserProvider` requirement added to the wiring text on both. The guard-coverage note on body
  entities links the new section. Checked against `ApiMapper.kt`, `OrgAwareBodyBootCheck.kt` (generic `Stored<T>`:
  a type parameter classifier lands in `unknown`), `index_jvm.kt`, `ApiRoutes.kt` (`mount(params)` with
  `handle { params, body -> }`) and `ApiMapperE2eSpec`. No docs example posts a Ref, Stored or New of an org-owned
  type in a body (grepped rest/saas/auth pages and the mirror). `pnpm run build` green; no dashes added.
- 2026-12-10: DONE.
