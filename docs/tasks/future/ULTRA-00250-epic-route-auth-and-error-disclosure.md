# ULTRA-00250: Epic: Route auth and error disclosure

> **Status (2026-10-27): NOT SCHEDULED.** An epic: its progress is its children's (`ticket.py list --epic ULTRA-00250`). The maintainer (2026-10-27): "go through all open tasks and group them into epics".

## Why this exists

Secure defaults on the request path: a route without rules is never public, and an error never tells a client more than it should.

## What belongs here

The error-disclosure audit and its tasks, environment classification, fixture gating, route-check extension points, route ownership questions and `forCall` estimates.

New tickets in this area: `ticket.py new "Title" --part-of ULTRA-00250`.

## Maintainer decisions (2026-12-09)

- Decisions of 2026-12-09 are recorded in ULTRA-00051, 00052, 00053, 00055, 00056, 00094, 00097, 00381. Close ULTRA-00059 (done by the auth floor).

## History

- 2026-10-27: created; 10 open tickets filed under it.
