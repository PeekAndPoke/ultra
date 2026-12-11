# ULTRA-00097: Open security questions — route ownership / isolation (follow-ups)

> **Status (2026-07-23): NOT STARTED.** OPEN QUESTIONS — collected 2026-07-23, not yet designed/scheduled.
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Type:** security / design
**Context:** spun out of part-3 (ULTRA-00090 (two phase auth consistent params) +
ULTRA-00094 (route check followups)). The auth-hardening folder is the security-tasks home.

## 1. "Owner must be in the URI" — generalize the org rule to a structural rule (user, 2026-07-23)

**Rule:** when a route resolves an OWNED entity from the URI (`OrgAware` today, `UserAware` later),
the URI MUST also contain the owner, AND the params must bind it. So:

- `GET /orders/{order}` where `Order : OrgAware` → **rejected at boot** (no owner in the path).
- `GET /user/{user}/orders/{order}` (or `/orgs/{org}/orders/{order}`) → **allowed**.

Formalizes the pattern `/{ownerType}/{owner}/{resource}/{id}` and UNIFIES org + user ownership under
one check instead of an org-specific interface rule.

- **Boot:** the URI pattern must contain the owner segment `{org}`/`{user}` AND the params implement
  the matching `OrgAwareParam` / `UserAwareParam` (which resolves that segment). Today this is
  *emergent* (an `OrgAwareParam.org: Stored<Organisation>` is a non-optional param, so
  `validateUriPattern` already forces `{org}` into the uri) — this task makes it an EXPLICIT,
  generalized boot check (a `RouteBootCheck`), greppable and uniform across owner types.
- **Request:** the existing `OrgIsolationGuard` (and a future `UserIsolationGuard`) already do
  caller-binding + ownership — this rule guarantees they always have the owner to bind to.

Value: one clear structural law ("owned resource ⟹ owner in path"), covering org + user + future
owners, checked at BOTH boot and request time. Pairs with the entity-`OrgAware`/`UserAware` linter
(ULTRA-00094 (route check followups) item 2) and a shippable review skill.

## 2. Body-embedded id smuggling (user has a PROVEN approach — details pending)

Entity refs deserialized from a request BODY bypass the URL-param guard (org-isolation covers only
`findById`-loaded URL params; a body-carried `Stored<OrgAware>` is not checked — noted in
ULTRA-00095 (redteam org isolation) scenario 6). The user has a proven approach to close this;
capture the design when shared. Placeholder — do not design speculatively.

## 3. Related open items (linked for the security view)

- **Cross-org operations over-protected** (move A→B, both ids in uri) — the single-org model has no
  vocabulary for it. Direction: a `CrossOrgParam` opt-out, operator-scoped. See
  ULTRA-00094 (route check followups) item 5.
- **User-level isolation** (`UserAware`/`CallerOwnershipGuard`) — same mechanism as org isolation.
  See ULTRA-00094 (route check followups) item 4.
- **Cross-realm authorization boundary** — ULTRA-00044 (cross realm authz and tests).
- **Red-team scenarios** — ULTRA-00095 (redteam org isolation),
  ULTRA-00039 (redteam saas orgs).

## Maintainer decisions (2026-12-09)

- Item 2, body-embedded id smuggling, the maintainer's approach (2026-12-09, proven in another project): an **ApiMapper**. Every entity an API handler touches is resolved through it; it is created per call with the org of the calling user and provided through kontainer (it consumes the provider of the current user record). Every lookup is 'filter by org and id', e.g. `fun ApiMapper.getSomeEntity(id: String) = someEntityRepo.findByOrgAndId(org = org, id = id)`. So an id from another org, smuggled in a body, simply finds nothing. No ticket existed for it; design ticket to follow (asked).

## Triage against master (2026-12-10, routes track)

Read-only check against master e551ec134.

| Question | State | Evidence |
|---|---|---|
| 1, owner in the URI, for orgs | DONE with saas (by three start checks together) | `OrgIsolationBootCheck.kt:41` refuses a route whose resolving repository can return an `OrgAware` row unless its params are `OrgAwareParam`; `OrgAwareParam.org` is a non-optional `Stored<Organisation>` (`OrgIsolation.kt:68`), so `UriParamsBootCheck.kt:9` forces `{org}` into the pattern; `RequiredGuardsBootCheck.kt:27` refuses an `OrgAwareParam` route when no guard covers it (no saas). The request side is `OrgIsolationGuard`. |
| 1, the general rule (user owners, one structural law) | PARKED by decision | maintainer 2026-12-09 (ULTRA-00094): "the general owner-in-URI rule: parked until an app needs them" |
| 1, gap without saas | OPEN, red team | a `Stored<X : OrgAware>` param without `OrgAwareParam` starts in an app without saas (ULTRA-00095, "Entity side without saas") |
| 2, body-embedded id smuggling | OPEN, designed in ULTRA-00386 | Partial since 2026-12-10: `RequiredGuardsBootCheck.kt:43` refuses a body whose type implements a guard marker. Unchanged: a `Ref<X>` in a body resolves lazily through `findById` of any org (`RefCodec.kt:56-74`), and a `Stored<X>` in a body is built from the client's JSON, not loaded (`StoredAwaker.kt:23-33`), so its whole value, `org` included, is what the client sent. |
| 3, cross-org operations | PARKED | ULTRA-00094 item 5 |
| 3, user-level isolation | PARKED | ULTRA-00094 item 4 |
| 3, cross-realm authorization | PAUSED elsewhere | ULTRA-00044 |
| 3, red teams | COLLECTED | ULTRA-00095, ULTRA-00039 |

Result: every question here is answered in code, parked by decision, or owned by another ticket (ULTRA-00386 for
bodies). Recommendation: close this ticket as answered once ULTRA-00386's plan is agreed; nothing is designed here.

## History

- 2026-10-21: numbered ULTRA-00097 (was `docs/tasks/20260723-security-open-questions.md`).
- 2026-12-10: triage against master: question 1 done for orgs with saas, the general rule parked; question 2 open in
  ULTRA-00386 (body `Ref` resolves cross-org, body `Stored` is client-built); 3 owned elsewhere. Close once ULTRA-00386 is agreed.
