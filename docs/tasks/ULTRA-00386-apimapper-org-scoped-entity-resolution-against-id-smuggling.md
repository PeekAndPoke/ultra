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

## The work

- A design section in this ticket, with an example API handler before and after, for the maintainer's review.

## Acceptance

- [ ] Design approved by the maintainer (then implementation tickets).

## History

- 2026-12-09: created.
