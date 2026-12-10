# ULTRA-00188: CSP + Trusted Types, and a shorter token TTL

> **Status (2026-08-02): NOT STARTED.** created 2026-08-02 on archiving
> ULTRA-00050 (token storage hardening), which declared both of these out of
> its own scope (§"Framing") and would otherwise have taken them into the archive with it.
>
> **Part of:** ULTRA-00248 (Auth and sessions epic)

**Plan:** none.
**Security-critical:** yes → red-team follow-up required if it lands.

## Why this exists

The token-storage task concluded that **storage choice only bounds the blast radius; the root cause is
XSS**. Bearer + `localStorage` won on product grounds (see that task for the three cookie designs that
failed), which means the exfiltration exposure is accepted deliberately — and the mitigations that
actually address it are these two, neither of which is transport-dependent.

So this is not leftover work from a dropped design. It is the part that was always owed regardless of
which design won, and it is currently unowned.

## Spec

- [ ] **CSP with nonces** on each SPA. Smoke-test that inline `<script>` execution is blocked — a header
      that is present but unenforced is worse than none, because it reads as done.
- [ ] **Trusted Types enforced.** This is the one that closes DOM-sink injection; CSP alone does not.
      Expect friction with any library that assigns to `innerHTML` — find out which, before committing.
- [ ] **Shorter access-token TTL.** 1h in the demo realms today (`funktor-demo/server/.../*Realm.kt`,
      `withExpiresAt(... plus(1.hours))`). Narrows the replay window for a stolen token. Trade-off is
      refresh frequency, and `AuthState` already refreshes 2 min before expiry — so the practical floor is
      set by how long a user may be offline mid-session, not by machinery.

## Not a substitute for

ULTRA-00136 (session revocation wiring). A shorter TTL narrows the window; revocation is
what actually ends a session. Neither replaces the other, and only revocation makes `logout()` real.

## Test evidence

- [ ] Browser smoke test per SPA: inline script blocked, app still functions.
- [ ] Nothing regresses in the four demo frontends (ops / b2b / b2b2c / admin).

## Triage and plan summary for the maintainer (2026-12-10, routes track)

### Against master (a17b0c955)

| Item | State | Evidence |
|---|---|---|
| CSP with nonces | OPEN | no `Content-Security-Policy` anywhere in the code; the demo server serves no SPA HTML (`funktor-demo/server/src/main/kotlin/server.kt:111` serves `assets` only), the SPAs come from their own dev servers or hosts |
| Trusted Types | OPEN | one known DOM sink in Kraft itself: `ScriptLoader` writes an inline module script through `innerHTML` (`kraft/core/src/jsMain/kotlin/utils/ScriptLoader.kt:191`), which a nonce CSP blocks and Trusted Types refuses |
| Shorter access-token TTL | OPEN, premise weakened | the JWT lifetime is set per realm in app code (demo `withExpiresAt(... plus(1.hours))`, e.g. `B2bRealm.kt:147`); the framework has no access-token lifetime setting (`RealmTokenConfig.kt` has session lifetimes only) |
| "Not a substitute for ULTRA-00136" | DONE there | ULTRA-00136 (archived): server sessions, checked on every request (cached 30 s), revocable |

Since ULTRA-00136 the TTL item is worth less: a stolen token dies with its session (revocation, sign-out,
`sessionMaxLifetime`) within the 30 s cache; and while the session lives, the thief can call `refreshToken` with
the stolen token and get a new one, so a short TTL does not end the theft by itself.

### Decisions, the expensive-to-reverse first

**D1. Who sets the CSP (expensive: where the SPA's HTML comes from decides what is possible).**
Example: an app's SPA is served as static files from a CDN; a nonce needs a fresh value per response, which a static
host cannot write.
- A: funktor serves SPA HTML (a small Ktor helper that writes the nonce into `index.html` and the header).
- B: the host that serves the SPA sets a hash- or `'strict-dynamic'`-based CSP; Kraft is made CSP-clean (no inline
  scripts) and the docs give the header per hosting style.
- C: docs only.
- Recommendation: B. It works on static hosting, which is how SPAs usually ship; A ties apps to serving HTML from
  Ktor. The first app's hosting decides; if it serves HTML from Ktor, A can follow.

**D2. Trusted Types rollout (expensive: enforcing breaks any library writing `innerHTML`).**
- A: Kraft ships CSP- and Trusted-Types-clean (the `ScriptLoader` inline module replaced by a policy or a dynamic
  `import()`), apps start with `Content-Security-Policy-Report-Only` and enforce when the reports are empty.
- B: enforce at once.
- Recommendation: A. Which third-party libraries of the first app write to sinks is unknown until reports come in.

**D3. Access-token TTL (cheap to change later, but it touches every realm).**
- A: a framework setting (`RealmTokenConfig`, e.g. 15 minutes) that `generateJwt` uses by default.
- B: leave it to each realm (today), document a recommendation.
- C: drop the item: revocation (ULTRA-00136) is what ends a session, and refresh extends a stolen token anyway.
- Recommendation: B, with a short note in the docs. Spend the effort on D1 and D2, which address the cause (XSS).

What breaks: nothing in the framework for B/B/B; an app turning on an enforced CSP finds its own inline scripts and
sinks, which is the point of Report-Only first.

## History

- 2026-10-21: numbered ULTRA-00188 (was `docs/tasks/20260802-csp-and-token-ttl.md`).
- 2026-12-10: triage (CSP and Trusted Types open, one Kraft sink at `ScriptLoader.kt:191`; TTL weakened by ULTRA-00136)
  and plan summary (D1 CSP by the SPA host, D2 Report-Only first, D3 TTL left to realms).
