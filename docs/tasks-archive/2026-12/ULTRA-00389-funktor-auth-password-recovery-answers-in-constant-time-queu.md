# ULTRA-00389: funktor-auth: password recovery answers in constant time (queue the recovery mail)

> **Status (2026-12-10): DONE.** merged into ULTRA-00391 (maintainer, 2026-12-10)
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Split out of ULTRA-00051 by the maintainer's decision of 2026-12-09 ("Password-recovery timing (queue the mail)
becomes its own ticket"). Password recovery for a known address sends a mail inside the request, an unknown address
does not, so the response time tells an attacker whether an account exists. Queueing the mail makes both paths
answer in the same time.

## Decide before implementing

## The work

## Acceptance

## History

- 2026-12-10: created.
- 2026-12-10: DONE. merged into ULTRA-00391 (maintainer, 2026-12-10)
