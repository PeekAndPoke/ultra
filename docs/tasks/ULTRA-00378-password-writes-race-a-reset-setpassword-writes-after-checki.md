# ULTRA-00378: Password writes race a reset: setPassword writes after checking without re-checking

> **Status (2026-12-02): DESIGNED.**
>
> **Part of:** ULTRA-00248 (Epic: Auth and sessions)

**Security-critical:** yes -> red-team scenario (to be filed with the ULTRA-00136 red-team ticket).

## Why this exists

Found by the ULTRA-00136 security review (round 2, 2026-12-02), pre-existing on master. The authenticated password
change (`funktor/auth/src/jvmMain/kotlin/provider/EmailAndPasswordAuth.kt` setPassword, ~:692-701) validates the
current password (reads the newest record, hashes), then hashes the new one and writes a new record, with nothing
re-checked in between (about two hash times). Sign-in validates only the newest record. A password reset (~:827-851)
writes its record the same way.

Scenario: an attacker who knows the old password and holds a live session loops `setPassword`. The victim's reset
writes its password, stamps the session cut-off and revokes. The attacker's in-flight request then writes ITS record
(now the newest) and ends sessions keeping its own (already deleted) one, which stamps a new cut-off and ends the
victim's fresh post-reset sessions. The attacker signs in with their password: the reset recovered nothing.

The maintainer (2026-12-02): "Separate ticket (Recommended)".

## Decide before implementing

- Conditional write ("only if the newest password record is still the one that was checked": compare-and-swap on a
  per-user password version or the record's key / revision) versus per-user serialisation of password writes (a lock).
  Prefer the conditional write if both backends support it cleanly (ULTRA-00300 / ULTRA-00111 rules apply).

## Decided (maintainer, 2026-12-02)

The maintainer asked whether locks or a lock-free design fits the auth timing races better ("I tend to lock-free").
Decided: "Counter in ULTRA-00378 (Recommended)": lock-free, ordered by the database, not by wall clocks:
- a per-user auth generation counter in the database, incremented atomically (Karango AQL UPDATE, Monko `$inc`) by
  password change, reset and retirement;
- a session row stores the generation read BEFORE the credential check; a session whose generation is below the
  current one is Ended (this replaces ULTRA-00136's wall-clock `SessionCutoff` and removes its clock-sync caveat);
- a password write is a conditional write on the generation it read (compare-and-swap); the loser of a race gets a
  clean error;
- no locks on the sign-in / refresh path; a lock stays acceptable only for multi-document invariants a single
  conditional write cannot express (e.g. the B2B last-owner check's per-org lock).
ULTRA-00136 lands first with the timestamp cut-off; this ticket replaces it.

## The work

- setPassword and reset (and any other password-writing path) write only when the record they checked is still the
  newest; a lost race answers a clear error (the caller retries with the current password, or the reset token is
  re-issued: decide); the session cut-off / revocation follow the winning write only.

## Acceptance

- [ ] An e2e on both backends that races a reset against a setPassword (deterministic: a gate between check and write)
      and shows the reset wins (the attacker's password is not usable, the victim's sessions survive). RED first.
- [ ] Mutation-checked.

## History

- 2026-12-02: created.
- 2026-12-02: filed at the maintainer's request (from the ULTRA-00136 security review).
- 2026-12-02: approach decided by the maintainer (per-user auth generation, conditional writes, no locks).
- 2026-12-02: DESIGNED.
