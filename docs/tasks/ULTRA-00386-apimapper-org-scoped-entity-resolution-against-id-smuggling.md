# ULTRA-00386: ApiMapper: org-scoped entity resolution against id smuggling (design)

> **Status (2026-12-09): DESIGNED.** 
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Entity ids carried in a request BODY bypass the URL-parameter org guard (ULTRA-00097 item 2, ULTRA-00095 scenario 6). The maintainer's approach, proven in another project: an **ApiMapper**. Every entity an API handler touches is resolved through it. It is created per call with the org of the calling user, provided through kontainer, and consumes the provider of the current user record. Every lookup is "filter by org and id":

```kotlin
fun ApiMapper.getSomeEntity(id: String) = someEntityRepo.findByOrgAndId(org = org, id = id)
```

An id from another org, smuggled in a body, then finds nothing.

## Decide before implementing

The maintainer (2026-12-09): a DESIGN first, written by the routes track; no code until the maintainer approves it. The design settles: where it lives (funktor/core or funktor/saas, since org is a saas concept); how repositories expose `findByOrgAndId` (vault, Karango, Monko); how handlers are kept from bypassing it (a boot check like the route checks?); how cross-org operator actions are expressed; how it relates to the URL-parameter guard and the OrgAware linter (ULTRA-00094).

## Plan summary for the maintainer (2026-12-10, routes track; to agree before any code)

What today's code does with an id in a body (master e551ec134), which the plan must close:
- `Ref<X>` in a body: resolved lazily through `findById` of any org (`ultra/vault/.../slumber/RefCodec.kt:56-74`). A
  foreign id loads the foreign row.
- `Stored<X>` in a body: not loaded at all; built from the client's JSON (`StoredAwaker.kt:23-33`), so `_id`, `org`
  and every field are what the client sent.
- A plain `String` id in a body: the handler calls `repo.findById(id)` itself; nothing checks the org.
- URL params are covered (`OrgIsolationGuard`, `OrgIsolationBootCheck`); since 2026-12-10 a body that implements a
  guard marker refuses the start (`RequiredGuardsBootCheck.kt:43`).

Decisions, the expensive-to-reverse first:

**D1. What a request body may carry for an org-owned entity (expensive: it breaks apps that do it today).**
Example: `data class MoveInvoice(val invoice: Ref<Invoice>, val target: Ref<Project>)` posted to
`/orgs/{org}/invoices/move`.
- A: the start refuses a body type that holds `Ref<X>` or `Stored<X>` with `X : OrgAware`, walking the body's
  properties (unlike the marker check, which reads only the declared type); bodies carry ids (`String` or typed ids)
  that the handler resolves through the ApiMapper.
- B: make `RefCodec` org-aware: during a request it resolves through the caller's org and returns nothing for a
  foreign id; `Stored<X>` in bodies stays as it is.
- C: no structural rule; docs and the review skill only.
- Recommendation: A. It turns the leak into a start error with a fix text, keeps the vault codec free of request
  state, and removes the client-built `Stored` trap. B hides a request-scoped org inside a general codec and does
  not fix `Stored`. C leaves the hole open by default.

**D2. Where the org comes from, and what a superuser gets (expensive: every handler inherits it).**
Example: a superuser with no selected org calls `POST /orgs/acme/invoices/move`.
- A: the session's selected org (`UserPermissions.org`), the same source as `OrgIsolationGuard`; a caller without a
  selected org gets an ApiMapper that finds nothing. A superuser gets no implicit bypass; cross-org operator work uses
  an explicitly named operator mapper (ties to ULTRA-00094 item 5, parked).
- B: the route's `{org}` param (already caller-bound by the guard), so a superuser acts within the org in the URL.
- C: superusers bypass the org filter everywhere.
- Recommendation: B where the route is `OrgAwareParam` (the org is then bound and consistent with the URL), else A.
  C makes every superuser token a cross-org skeleton key.

**D3. Where it lives and its shape (medium: public API).**
- funktor/saas (org, `OrgAware`, `Organisation` live there): `class ApiMapper(org, database)`, created per call by
  kontainer from the current user (a `dynamic` service, like `RestCodec`), with one generic loader
  `suspend fun <X : OrgAware> load(repo: Repository<X>, id: String?): Stored<X>?` and app-side named extensions:

```kotlin
// before: any org's invoice
val invoice = invoiceRepo.findById(body.invoiceId) ?: return notFound()
// after: a foreign id finds nothing, answered like a missing row
val invoice = mapper.load(invoiceRepo, body.invoiceId) ?: return notFound()
fun ApiMapper.getInvoice(id: String) = load(invoiceRepo, id)
```

**D4. How the org filter runs in storage (medium: per backend).**
- A: `findById`, then `entity.org hasSameIdAs org` in memory, a foreign row returns null. One code path for Karango
  and Monko; same comparison as `OrgIsolationGuard`.
- B: a `findByOrgAndId` query per backend (Karango AQL, Monko filter).
- Recommendation: A for single ids (identical result, no per-backend code; the row is loaded but never returned);
  B only later, for list queries, where in-memory filtering would page wrongly.

**D5. Bypass (cheap to change later).** Handlers can still call `repo.findById`. Options: convention, docs and a
review-skill rule; or hiding repositories of `OrgAware` types from handlers (large change). Recommendation:
convention plus D1's start check; hiding repositories is out of proportion.

**D6. Foreign vs missing (cheap).** Both return null; the handler answers 404, identical to a genuine miss, as the
URL guard does.

Tests the work will need: e2e on both backends (`MatrixTest2d`): a body carrying another org's id finds nothing;
the D1 start refusal with its exact message; mutants on the org comparison and the start check.

## The work

- A design section in this ticket, with an example API handler before and after, for the maintainer's review.

## Acceptance

- [ ] Design approved by the maintainer (then implementation tickets).

## History

- 2026-12-09: created.
- 2026-12-10: plan summary written for the maintainer (D1 body shape, D2 org source and superusers, D3 home and API,
  D4 storage filter, D5 bypass, D6 404); still DESIGNED, no code until agreed.
- 2026-12-10, maintainer: "A: refuse + ApiMapper (Rec.)": the start refuses `Ref`/`Stored` of `OrgAware` types
  anywhere in a request body; bodies carry plain ids, resolved per call by an `ApiMapper` in funktor/saas that loads
  by id and checks the org (the route's `{org}`, else the session's selected org); a foreign id answers 404 like a
  missing one; superusers only through an explicit operator mapper. (D1 to D6 as recommended in the plan summary.)
