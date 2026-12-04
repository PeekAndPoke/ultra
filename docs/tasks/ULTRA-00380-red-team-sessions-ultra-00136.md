# ULTRA-00380: Red team: sessions (ULTRA-00136)

> **Status (2026-12-03): DESIGNED.** 
>
> **Part of:** ULTRA-00259 (Red-team sessions epic)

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
15. The auth generation (ULTRA-00378). The attacker knows Alice's old password and holds a session; Alice resets.
    a. Pause the attacker's set-password between its generation read and its write (or between its record insert and
       its step) while the reset completes, then let it go: the attacker's password must not validate, the attacker's
       session must be ended, Alice's post-reset sessions must survive, and the attacker gets "Password changed
       meanwhile, try again".
    b. The reverse: the attacker's step lands between the reset's read and its write; the reset must re-read and win.
       Try to make it lose all 8 attempts (a storm of set-password calls with a stolen session): is the result an
       error with every session still ended, or a reset that silently did nothing?
    c. Sign in with the old password while a reset is between its record insert and its step: is a session created
       at the old generation, and is it ended by the reset's revoke or the next check?
    d. The kept session: make a second password change from the session the first one kept, while another instance
       still caches the older generation; can a session two steps behind stay live (it must not)?
    e. Retirement: re-register the same user id (or reuse a retired id) and check the generation never goes back,
       so a session or selection token from before cannot come back to life.
    f. Insert races on the first step of a user (no generation record yet): two steps at once on both backends,
       exactly one wins; a stored session without a `generation` field counts as 0.

## History

- 2026-12-03: created.
- 2026-12-04: scenario 15 (the auth generation, ULTRA-00378) added; not executed.
