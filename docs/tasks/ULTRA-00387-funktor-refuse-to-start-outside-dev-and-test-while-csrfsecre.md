# ULTRA-00387: funktor: refuse to start outside dev and test while csrfSecret is the CHANGE_ME placeholder

> **Status (2026-12-10): DESIGNED.** Security-critical: yes (red-team scenario belongs to ULTRA-00058 or a new red-team ticket).

## Why this exists

`FunktorConfig` defaults `csrfSecret` to "CHANGE_ME" and `csrfTtlMillis` to 0
(`funktor/core/src/jvmMain/kotlin/config/funktor/FunktorConfig.kt:14`). An app that never sets the secret signs its
`{csrf}` tokens (ULTRA-00165) with a key anyone can read in this repository, so the tokens can be forged. Found by
the ULTRA-00165 review gate.

## Maintainer decisions (2026-12-10)

- "Refuse outside dev/test": a start outside the dev and test environments refuses while `csrfSecret` is the
  placeholder, as a start-check error (`AppStartFindings`, `ExecutionOrder.StartChecks`) that names the config key.
  dev and test keep working with the default.

## Decide before implementing

## The work

- A start check in funktor/core (where `FunktorConfig` and `AppStartFindings` live): error outside `isLocalDev` and
  `isTest` while the secret equals the placeholder (also blank). Decide while implementing whether qa counts as dev
  here (KtorConfig.isDevelopment includes qa); record the reading as a QUESTION.
- The message names the key (`funktor.security.csrfSecret` or the actual path) and how to set it.
- Tests: AppSpec e2e, prod start with the default secret fails with exactly that error; dev and test start; a set
  secret starts. Mutant: the check removed, RED.
- CHANGELOG (Breaking, behaviour change): apps that start outside dev and test without a csrf secret now refuse to
  start. funktor/all and demo test configs must set one where they run outside test.

## Acceptance

- [ ] Outside dev and test, the placeholder (or a blank secret) is a start error naming the key.
- [ ] dev and test unchanged.
- [ ] e2e and mutant evidence in the ticket.

## History

- 2026-12-10: created.
