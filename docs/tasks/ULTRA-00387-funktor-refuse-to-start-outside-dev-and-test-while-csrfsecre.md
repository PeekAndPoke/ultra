# ULTRA-00387: funktor: refuse to start outside dev and test while csrfSecret is the CHANGE_ME placeholder

> **Status (2026-12-10): IN REVIEW.** Security-critical: yes (red-team scenario belongs to ULTRA-00058 or a new red-team ticket).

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

## Implementation notes

- `funktor/core/src/jvmMain/kotlin/lifecycle/CsrfSecretStartCheck.kt`: an `OnAppStarting` hook at
  `ExecutionOrder.StartChecks`, registered as a singleton in `Funktor_Core` (`core_module.kt`), so every funktor app
  has it. Outside `isLocalDev` and `isTest` it reports one error (source `CsrfSecret`) when
  `funktor.security.csrfSecret` is "CHANGE_ME" or blank. The message names the key, says placeholder or blank, names
  the environment and how to set it; it never prints the value (it is one of two known non-secrets anyway).
- The placeholder is `CsrfSecretStartCheck.PLACEHOLDER`; `FunktorConfig` keeps its literal default, and a unit test
  pins that the two are equal.
- qa: refused like prod. The decision says "outside dev/test" and the ticket "outside `isLocalDev` and `isTest`"; qa
  servers are deployed and reachable, so a forgeable token matters there. QUESTION: should qa (and qa-<name>,
  qa<digits>, which `isDevelopment` counts as development) keep starting with the placeholder, as dev does?
- Only the exact placeholder and blank are refused. `UltraSecurityConfig.testOnly` ("test-only-csrf-secret") and
  any other well-known value are not; a weak or short secret is not checked. Recorded, not decided here.
- `funktor/all/src/jvmTest/resources/config/application.test.conf` now sets a test-only `funktor.security` (secret and
  a ttl of 5 minutes): its `prod` start-check specs (insights, messaging) would otherwise gain a second error. The
  rest of the suite runs as `test` and is unaffected by the check. funktor-demo runs only as dev and test (its
  `application.dev.conf` and `application.test.conf`), so its configs need no change.

### Proposed CHANGELOG entry

- **Breaking (behaviour):** funktor apps refuse to start outside the dev and test environments while
  `funktor.security.csrfSecret` is the default "CHANGE_ME" or blank: a start-check error (`AppStartFindings`, source
  `CsrfSecret`) names the key. Tokens signed with the default could be forged. This includes qa environments. Set
  the secret in the deployed config, e.g. `csrfSecret = ${?CSRF_SECRET}` (ULTRA-00387).

### Docs

`grep` of `docs-site/src` for `csrfSecret` and `CHANGE_ME`: no statement there. The start checks page of ULTRA-00388 (DOCS) can list this one.

## Test evidence

- [x] Unit: `funktor/core/src/jvmTest/kotlin/lifecycle/CsrfSecretStartCheckSpec.kt`, 5 tests: the `FunktorConfig`
      default equals the placeholder; prod, live, staging, qa, qa-eu and a blank environment each give one error
      naming the key and the environment; a blank secret (empty, space, tab) is an error; dev and test (any case)
      start with the default; a set secret starts anywhere.
- [x] e2e (`AppSpec`, the funktor/all app): `funktor/all/src/jvmTest/kotlin/CsrfSecretStartCheckE2eSpec.kt`, 6 specs:
      prod with the placeholder, prod blank and qa with the placeholder do not start, with exactly one error from
      `CsrfSecret` naming `'funktor.security.csrfSecret'` and the environment; test with the placeholder and prod
      with a set secret start with no error. dev: the suite's app cannot start as dev at all (the messaging check of
      ULTRA-00124 wants a `MailingDevConfig`), so that spec asserts the start error holds no `CsrfSecret` finding
      (and the `Messaging` one); the unit spec covers dev starting.
- [x] RED: before the check existed the refusing tests fail by construction (nothing reports); shown by mutant M1.
- [x] Mutant M1, the check removed (`if (ktor.isLocalDev || ktor.isTest) return` replaced by `return`), backup and
      `cmp` restore, counts from the XML: `:funktor:core:jvmTest` 794 tests, 2 failures (the two refusing unit
      tests); `:funktor:all:jvmTest` 713 tests, 3 failures (prod default, prod blank, qa default). Killed.
- [x] Suites, counts from the XML: `:funktor:core:jvmTest` 794 tests, 0 failures, 2 skipped; `:funktor:all:jvmTest`
      713 tests, 0 failures (under `flock /tmp/ultra-heavy-build.lock`; the worktree held implementer 2's
      uncommitted ULTRA-00124 and ULTRA-00224 changes at the time).

## Acceptance

- [x] Outside dev and test, the placeholder (or a blank secret) is a start error naming the key.
- [x] dev and test unchanged.
- [x] e2e and mutant evidence in the ticket.

## History

- 2026-12-10: created.
- 2026-12-10: implemented on wt/kraft-msg (track kraft-msg); IN REVIEW. `:funktor:core:jvmTest` 794/0, `:funktor:all:jvmTest` 713/0, mutant M1 killed.
