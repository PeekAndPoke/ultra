# ULTRA-00249: Epic: SaaS organisations

> **Status (2026-10-27): NOT SCHEDULED.** An epic: its progress is its children's (`ticket.py list --epic ULTRA-00249`). The maintainer (2026-10-27): "go through all open tasks and group them into epics".

## Why this exists

Organisations, memberships and multi-tenancy (`funktor/saas`), and the demo apps that show them.

## What belongs here

The O0-O3 phases, org storage and sign-in, cross-realm authorization, slugs, membership management, the full-SaaS backlog and the three-apps demo.

New tickets in this area: `ticket.py new "Title" --part-of ULTRA-00249`.

## History

- 2026-10-27: created; 11 open tickets filed under it.
- 2026-12-10: the maintainer: SaaS is in scope for the first app built on funktor. Triage against today's code: most
  of the epic is built; ULTRA-00037, 00038, 00040, 00042, 00045 archived (leftovers in ULTRA-00043). Real gaps:
  self-service sign-up never creates an org; the org hooks and member rules live only in demo code (a copy in the
  e2e test realm already skips "active only"); no invitations; no org deletion or membership cleanup; no way to add
  a first owner; a super-user of any realm passes `OrgsApi` and unpinned org routes. Decisions D1 to D6 (sign-up
  org, hooks into saas, cross-realm super-users, roles vs permissions, deletion, reserved slugs) go to the
  maintainer. Proposed order: auth API changes (typo rename, memberships passed to `generateJwt`), D3, D2 (with
  owner seeding, cascade, Monko e2e), ULTRA-00386, D1, invitations, ULTRA-00048, then the red-team sessions.
- 2026-12-10, maintainer decisions: onboarding "Invite-only" (invitations first; sign-up creating an org (D1)
  parked); D2 "B: service in saas (Rec.)": the org hooks and a membership service move into funktor/saas (seed the
  first owner on org creation, clean up memberships when a user or org goes), routes stay in the app (ULTRA-00099);
  D3 "B: configurable (Rec.)": configurable `OrgsApi` floor (or no auto-mount), the org guard lets cross-org access
  through only for a configured operator user type, per-realm signing keys later (ULTRA-00044); ULTRA-00386 "A:
  refuse + ApiMapper (Rec.)". Order: ULTRA-00044 (D3), ULTRA-00099 (D2) after ULTRA-00391 merges (both touch auth
  hooks), ULTRA-00386, invitations (ticket to be created), ULTRA-00048, red teams.
