# ULTRA-00391: funktor-auth: send every auth mail off the request path

> **Status (2026-12-10): DESIGNED.** 
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Auth mails (activation, re-send, the sign-up attempt notice of ULTRA-00051, password recovery, password changed) are
sent inline, inside the request. A mail round trip costs far more than the jitter of `letTheBotsWait`, so the answer
time tells "a mail was sent" from "no mail was sent". On the public routes that is an account enumeration channel:

- Sign-up: active, pending and fresh addresses mail on different schedules (ULTRA-00051 gate round 2, security M1);
  the first call for each kind of address differs anyway.
- Password recovery: a known address mails, an unknown one does not (ULTRA-00389 covers recovery's timing only).

Throttle tweaks only narrow the channel; taking the send off the request path closes it.

## Maintainer decisions (2026-12-10)

- "Reset + queue ticket": ULTRA-00051 makes the notice schedule restart with the pending-account lifetime, and this
  ticket queues every auth mail so the timing channel closes for good.

## Decide before implementing

- Mechanism: a background job per mail (funktor-cluster background jobs) or an in-process queue; what survives a
  restart, and the delivery guarantee (at least once, at most once).
- Relation to ULTRA-00389: one design for both, or 00389 first.
- How a failed send is reported (EmailResult today goes back to the caller; with a queue only to logs and storage).

## The work

## Acceptance

- Every public auth route answers in the same time whether or not it sends a mail (measured, both backends).
- No auth mail is lost on a send failure without a log entry and a stored failed record.

## History

- 2026-12-10: created after the ULTRA-00051 gate round 2 and the maintainer decision "Reset + queue ticket".
