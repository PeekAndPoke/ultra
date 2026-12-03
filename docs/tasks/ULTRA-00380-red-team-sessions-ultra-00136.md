# ULTRA-00380: Red team: sessions (ULTRA-00136)

> **Status (2026-12-03): DESIGNED.** 
>
> **Part of:** ULTRA-00248 (Epic: Auth and sessions)

## Why this exists

ULTRA-00136 made sessions revocable (session rows, `funktor:sid` / `funktor:sv` / `funktor:realm` claims, a per-request
check with a per-instance cache, permission version bumps, the sessions-valid-after cut-off, the cap with LRU eviction,
bounded non-cancellable writes). It is security-critical, so per CLAUDE.md its attack scenarios are collected here.
Collected, never executed in normal feature work.

## Scenarios

1. Forge with a stolen signing key: a token without `funktor:sid`, with a guessed sid, with a sid of another realm.
2. Take Alice's sid claims into a token for Bob (owner check), or into a token for another realm.
3. Launder: refresh a token whose session was revoked, expired, capped, or belongs to another user; refresh via
   another realm's URL.
4. Race a bump: change membership between sign-in's row creation and minting, and between refresh's row read and
   minting; the token must end stale.
5. Cache window: revoke on instance A, use the token on instance B inside and after `sessionCacheTtl`.
6. Stale abuse: use a stale token on every route type (SSE, plain ktor routes using `call.user`, public routes).
7. End-session IDOR: end another user's session by `_key`, by `_id`, by a foreign collection id.
8. Touch and extend writes racing a bump or a revoke (lost update, resurrected row).
9. Session list disclosure: does the list ever leak the id or hash, or other users' rows.
10. Client loops: a server answering stale to refresh; concurrent stale storms; a refresh landing after sign-out.
11. Password write races (ULTRA-00378): a reset and a password change at once; a sign-in with the old password between
    the cut-off stamp and a write that lands late (after `sessionWriteTimeout`); clock skew between instances against
    the wall-clock cut-off. Re-run after ULTRA-00378 replaces the cut-off with the auth generation.
12. Timeouts as a weapon: a slow database pushing password changes past `sessionWriteTimeout`; does every failure path
    end the sessions or log the SECURITY line, and can an attacker make "may NOT have been ended" the normal case?
13. The cap: two sign-ins at the cap at once (both evict? one over the cap?); evicting the session making the request;
    using the cap to sign a victim out by signing in 50 times with a stolen password.
14. Duplicate realms (until ULTRA-00379 makes it stop the start): two realms with one id, tokens of one accepted by
    the other.

## History

- 2026-12-03: created.
