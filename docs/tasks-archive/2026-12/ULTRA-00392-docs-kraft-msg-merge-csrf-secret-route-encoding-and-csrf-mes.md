# ULTRA-00392: DOCS: kraft-msg merge (csrf secret, route encoding and csrf, messaging, locks maxHold, depot order, BackNavigationTrap)

> **Status (2026-12-10): DONE.** docs in 1c900310b, spot-checked by the coordinator

## Why this exists

The kraft-msg track merged into master on 2026-12-10 (`306887adf`) and changed public behaviour and API. The docs
site and the LLM mirrors (`docs-site/src/pages/ultra/*`, `docs-site/src/data/llms/*.md`, moved together) must say
what the code now does. Written against settled code: every ticket below passed its review gate.

## The work

Each ticket's "Docs" section and its CHANGELOG entry (CHANGELOG.md, Unreleased) name the statements to add or fix.

- ULTRA-00387: the start refusal outside dev and test for the placeholder, blank or test-only csrf secret; set both
  `csrfSecret` and `csrfTtlMillis`.
- ULTRA-00165: route and query values decoded once; `{csrf}` checked on every route that has it, token from the path
  segment only; 404 on an invalid token.
- ULTRA-00124: messaging start checks (`useSender`, `MailingDevConfig`, `allowDevWithoutDevConfig()`), `Email.sourceName`,
  `EmailStoring.WithContent.redacting`, `MailingOverride.None` gone. The mirror's "sent-messages inspector" line
  (`llms/funktor.md`) was left for this ticket by ULTRA-00135.
- ULTRA-00224: global locks `maxHold`, and `ttl`, `heartbeatInterval`, `maxHold` on `useKarango`/`useMonko`; the death
  window "about one heartbeatInterval (plus the last beat's duration) before maxHold + ttl, never later"; maxHold
  applies to every lock of the provider, `tryToLockReloadAndSave` included.
- ULTRA-00164: depot `listItems` ordered by name on every backend; S3 reads every page.
- ULTRA-00203: `BackNavigationTrap` and in-page anchors; the known gaps worth a line.

## Done (2026-12-10)

Each statement checked against master's code (CsrfSecretStartCheck, TypedRouteRenderer, IncomingConverter, broker
`route.kt`, StatelessCsrfProtection, MessagingStartCheck, EmailStoring, Email, the SES and SendGrid senders,
VaultGlobalLocksProvider, FunktorClusterBuilder, DepotRepository, AwsS3Repository, BackNavigationTrap, FadingModal).

| Ticket | Page | Mirror |
|---|---|---|
| 00387 | `funktor/core.astro` Configuration (csrf secret, both keys); start checks list | `llms/funktor.md` Environments and fixtures; checks list |
| 00165 | `funktor/core.astro` Type-safe routing (encoded once, `{csrf}` token, 404, path segment only) | `llms/funktor.md` "Typed route links: encoding and `{csrf}`" |
| 00124 | `funktor/messaging.astro`: start check, `sourceName`, the dev-config Aside (was false), storage (links only, `redacting`) | `llms/funktor.md` Messaging; the "sent-messages inspector" line fixed (was "never holds a live token") |
| 00224 | `funktor/cluster.astro` Distributed locks: heartbeat, `maxHold`, death window, `useKarango`/`useMonko` params | `llms/funktor.md` new "Cluster Module" |
| 00164 | `funktor/cluster.astro` depot listing order | same section |
| 00203 | `kraft/routing.astro` "Back closes an overlay" (`trapBackNavigation`, anchors, stacked traps, reload) | `llms/kraft.md` same |

`MailingOverride` had no statement in the docs. docs-site build green; no em or en dashes added.

## Acceptance

- Every statement above is on the page and in the mirror, checked against the code on master; compact.
- docs-site build green; no em or en dashes added.

## History

- 2026-12-10: created at the kraft-msg merge (maintainer: one DOCS ticket per merge).
- 2026-12-10: written; DONE-ready.
- 2026-12-10: DONE. docs in 1c900310b, spot-checked by the coordinator
