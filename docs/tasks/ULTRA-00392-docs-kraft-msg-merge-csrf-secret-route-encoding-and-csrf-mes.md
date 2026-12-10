# ULTRA-00392: DOCS: kraft-msg merge (csrf secret, route encoding and csrf, messaging, locks maxHold, depot order, BackNavigationTrap)

> **Status (2026-12-10): DESIGNED.** 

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

## Acceptance

- Every statement above is on the page and in the mirror, checked against the code on master; compact.
- docs-site build green; no em or en dashes added.

## History

- 2026-12-10: created at the kraft-msg merge (maintainer: one DOCS ticket per merge).
