# ULTRA-00177: DOCS — JWT key configuration and rotation

> **Status (2026-12-10): DONE.** docs on master 2026-12-10, spot-checked by the coordinator
>
> **Part of:** ULTRA-00260 (Docs backlog epic)

**Plan:** ULTRA-00041 (jwt lib consolidation options)
**Security-critical:** no (documentation), but it documents the authentication path, and one section
is a runbook someone will follow during an incident. Accuracy matters more than usual.

## Why this task exists

`kid`-based key rotation changed public API **breakingly**: `JwtConfig.signingKey: Redacted<String>`
became `JwtConfig.keys: List<JwtSigningKey>`, plus two new published types (`JwtSigningKey`,
`JwtAlgorithm`). Every application has to edit its config file. Nothing on the docs site describes
the old shape, so there is nothing stale to correct — but there is now something important that is
undocumented.

It is settled: it survived a three-agent review gate, two rounds of fixes and the maintainer's own
review (which found the sharpest defect of all, see below). No further change is expected.

## Where it goes — no scoping decision needed

Unlike ULTRA-00174 (docs redacted), which is blocked on "where does `ultra:common` get
documented at all", this one has an obvious home. The config is consumed through funktor:

- `docs-site/src/pages/ultra/funktor/auth.astro`
- the `## Auth Module` section of `docs-site/src/data/llms/funktor.md`

Both already exist and both already discuss the auth pipeline and token refresh.

## What to write

Keep it compact — per CLAUDE.md, precise beats comprehensive, and this is a page that will be read
under time pressure.

- [x] **The config shape.** A HOCON example of `funktor.auth.jwt.keys`, with `id`, `secret`, `alg`
      and `issued` explained in a sentence each. Say plainly: **the first key signs, all of them
      verify.** Point at `keys.env.conf` / `${JWT_SIGNING_KEY}` as the way to keep the secret out of
      the repo — that is the pattern `funktor-demo` now uses (`2397c0a6`).
- [x] **Generating a key.** `openssl rand -base64 64`, and why 64 bytes is a floor and not a
      suggestion (RFC 7518 §3.2; the server refuses to start below it, with an actionable message).
- [x] **Graceful rotation, single node:** prepend, deploy, drop the old one a token-lifetime later.
- [x] **Graceful rotation, a fleet:** the two-phase procedure — append first so every node can verify,
      then reorder to promote. One phase bounces users to anonymous mid-rollout.
- [x] **The trap:** appending instead of prepending is a silent no-op. Fresh key, fresh `issued`
      date, clean boot, still signing with the old one. Nothing warns. Check `kid` on a freshly minted
      token; that is the only proof.
- [x] **A compromised key is NOT a rotation.** This is the one the maintainer found and none of the
      three reviewers did, and it is the most important sentence on the page: refresh launders a
      forged token onto the new key, so any grace period hands containment away entirely. **Remove the
      key at once and accept that everyone is logged out.** Say why a `verifyOnly` flag would not
      help. Link ULTRA-00136 (session revocation wiring) as the real fix.

The source of truth for all of the above is the KDoc on `JwtConfig.keys`
(`ultra/security/src/commonMain/kotlin/jwt/JwtConfig.kt`), which is already written and reviewed.
This is largely a matter of moving it to where an application developer will find it.

## Done (2026-12-10, against master)

- `auth.astro` "Signing keys and rotation" (under JWT generation) and `llms/funktor.md` "JWT signing keys and
  rotation": HOCON shape, first signs / all verify, secrets out of the repo, `openssl rand -base64 64` and the 64-byte
  floor (refused at start), single-node and fleet rotation, the append trap, the compromised key. Checked against
  `JwtConfig.keys` and `JwtSigningKey` KDoc, `JwtAlgorithm.HS512.minKeyBytes`, `JwtBootValidationSpec`, funktor-demo's
  `application.dev.conf` (`${JWT_SIGNING_KEY}`; `keys.env.conf` not read).
- ULTRA-00178 (paused) blocks nothing here: its built part, the start log of the signing `kid`
  (`JwtSigningKeyOnAppStarting`), is documented; its open parts (insights slice, key aging, whether `exp` is required)
  are not.
- QUESTION for the maintainer: the `JwtConfig.keys` KDoc still says session revocation "already exists and is
  unwired; see ULTRA-00136". ULTRA-00136 has landed: a JWT names its session and every request checks it, so a forged
  token also needs the id of a live session. Should the compromised-key paragraph (KDoc and docs) be reworded? The docs
  keep the safe instruction (remove the key at once) and link the sessions section.
- docs-site build green; no em or en dashes added. DONE-ready.

## What NOT to write

Per the docs-vs-skills split in CLAUDE.md, the internals stay out: the pre-MAC header parse, the
`alg`-compare-not-select rule, `MAX_HEADER_LENGTH`, canonical base64url, the `kid` timing oracle.
Those are "what will bite me if I change this code", not "how do I use this", and they live in the
KDoc and in ULTRA-00172 (redteam jwt own verifier).

Also skip the migration note — this repo requires no backward compatibility, and the release notes
already carry the breaking-change marker.

## History

- 2026-10-21: numbered ULTRA-00177 (was `docs/tasks/20260801-docs-jwt-key-rotation.md`).
- 2026-12-10: written against master; one QUESTION recorded; DONE-ready.
- 2026-12-10: DONE. docs on master 2026-12-10, spot-checked by the coordinator
