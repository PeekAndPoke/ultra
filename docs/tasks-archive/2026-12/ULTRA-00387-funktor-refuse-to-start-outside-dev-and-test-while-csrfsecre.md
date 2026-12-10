# ULTRA-00387: funktor: refuse to start outside dev and test while csrfSecret is the CHANGE_ME placeholder

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator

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
  `funktor.security.csrfSecret`, trimmed, is "CHANGE_ME", blank or the `UltraSecurityConfig.testOnly` value. The message names the key, says placeholder or blank, names
  the environment and how to set it; it never prints the value (it is one of two known non-secrets anyway).
- The placeholder is `FunktorConfig.CSRF_SECRET_PLACEHOLDER` (review round 1 put it on the check; round 2 moved it to
  the config side, so `config.funktor` no longer imports `lifecycle`). `HOW_TO_SET` is private.
- Review round 1 (MAJOR): `UltraSecurityConfig` has no default for `csrfTtlMillis`, so a `funktor.security` block
  with only `csrfSecret` awakes to nothing and `FunktorConfig` falls back to its default, the placeholder. The
  message for the placeholder now says so (missing, incomplete: it needs csrfSecret and csrfTtlMillis, or its env
  var is unset), and its example shows both keys (`CsrfSecretStartCheck.HOW_TO_SET`). `csrfTtlMillis` gets no default
  (maintainer's call; the coordinator collects it as a QUESTION). Add to that QUESTION: with `FunktorConfig`'s default
  of 0 every token is already expired when validated (`StatelessCsrfProtection.kt:28,50`: the token carries
  `now + csrfTtlMillis`, validation refuses it below `now`), so `{csrf}` routes never validate with the default.
- Known gap (review round 1): the check reads `AppConfig.funktor.security`, not the bound `CsrfProtection`. An app that
  binds `ultraSecurity(UltraSecurityConfig.testOnly)` in prod passes; an app with its own `CsrfProtection` and no
  `funktor.security` block is refused.
- Merge order: this commit needs ULTRA-00124 (the dev e2e imports `MessagingStartCheck`).
- qa: refused like prod. The decision says "outside dev/test" and the ticket "outside `isLocalDev` and `isTest`"; qa
  servers are deployed and reachable, so a forgeable token matters there. QUESTION: should qa (and qa-<name>,
  qa<digits>, which `isDevelopment` counts as development) keep starting with the placeholder, as dev does?
- Coordinator decision (2026-12-10, reversible, independent of the minimum-length QUESTION): the secret is compared
  TRIMMED ("CHANGE_ME " is the placeholder, whitespace alone is blank), and the `UltraSecurityConfig.testOnly` value
  ("test-only-csrf-secret") is refused outside dev and test ("is the test-only secret").
- Still passing: case variants ("change_me", stay with the QUESTION), any other well-known value and short secrets.
  QUESTION: should the check require a minimum length, like the 64-byte floor of the JWT keys?
- Known gap (review round 2): a `--cli` start runs no start check (`app.kt:108-113`: the CLI path never starts the
  server, so no `OnAppStarting` hook runs); true for every ULTRA-00379 check, not only this one.
- Known gap (review round 2, pre-existing, follow-up candidate): `app.kt:93` and `app.kt:117` print the full command
  line, so `-P:funktor.security.csrfSecret=...` lands on stdout.
- `funktor/all/src/jvmTest/resources/config/application.test.conf` now sets a test-only `funktor.security` (secret and
  a ttl of 5 minutes): its `prod` start-check specs (insights, messaging) would otherwise gain a second error. The
  rest of the suite runs as `test` and is unaffected by the check. funktor-demo runs only as dev and test (its
  `application.dev.conf` and `application.test.conf`), so its configs need no change.

### Proposed CHANGELOG entry

- **Breaking (behaviour):** funktor apps refuse to start outside the environments `dev` and `test` (exactly these,
  any case; `development`, `local`, `ci` and every qa environment refuse) while `funktor.security.csrfSecret` is the
  default "CHANGE_ME" (compared trimmed), blank or the `UltraSecurityConfig.testOnly` secret: a start-check error (`AppStartFindings`, source `CsrfSecret`) names the key. Tokens
  signed with the default could be forged. Set both keys in the deployed config, e.g.
  `funktor { security { csrfSecret = ${?CSRF_SECRET}, csrfTtlMillis = 300000 } }`: without `csrfTtlMillis` the block
  falls back to the default and the app still refuses (ULTRA-00387).

### Docs

`grep` of `docs-site/src` for `csrfSecret` and `CHANGE_ME`: no statement there. The start checks page of ULTRA-00388 (DOCS) can list this one.

## Test evidence

- [x] Unit: `funktor/core/src/jvmTest/kotlin/lifecycle/CsrfSecretStartCheckSpec.kt`, 10 tests (after round 2): a
      `funktor.security` block with only csrfSecret falls back to "CHANGE_ME" and the error names the ttl; the same
      block with csrfTtlMillis starts in prod; prod, live, staging, qa, qa-eu, development, local, ci and a blank
      environment each give one error naming the key and the environment; a blank secret (empty, space, tab) is an
      error; `executionOrder` is `StartChecks`; the literal "CHANGE_ME" is the placeholder error; the secret is
      trimmed; the test-only secret is an error in prod and qa and starts in dev and test; dev and test (any case)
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

- [x] Review round 1: the unit spec now has 6 tests. The pin test is gone (`FunktorConfig` uses the constant); new:
      "a config whose security block holds only csrfSecret falls back to the placeholder, and the error names the
      ttl" (awoken from HOCON in prod: refuses, the message names csrfTtlMillis) and "the same block with
      csrfTtlMillis starts in prod"; `development`, `local` and `ci` join the refusing environments. The e2e helpers
      `failedStartMessage` and `shouldNameOneErrorFrom` moved out of `StartChecksE2eSpec` into the internal
      `funktor/all/src/jvmTest/kotlin/StartCheckE2eHelpers.kt`, used by both specs.
- [x] Round 1 mutants on `CsrfSecretStartCheck.kt`, backup and `cmp` restore under `.build-claude/`, `:funktor:core:jvmTest`
      795 tests each, all killed:
  | Mutant | Failures | Killed by |
  |---|---|---|
  | M1 the check removed (`return`) | 3 | the HOCON test, default secret outside dev and test, blank secret |
  | M2 `ktor.isLocalDev ||` dropped | 1 | dev and test start with the default secret |
  | M3 `ktor.isTest` dropped | 1 | dev and test start with the default secret |
  | M4 `if (false) return` on the set-secret line | 2 | the same block with csrfTtlMillis starts in prod; a set secret starts anywhere |
- [x] Suites after round 1, counts from the XML: `:funktor:core:jvmTest` 795 tests, 0 failures, 2 skipped;
      `:funktor:all:jvmTest` 713 tests, 0 failures (under the heavy-build lock).

- [x] Round 2 MINOR batch: e2e uses the literals "CHANGE_ME" and `'funktor.security.csrfSecret'`. Mutants on
      `CsrfSecretStartCheck.kt`, backup and `cmp` restore under `.build-claude/`, `:funktor:core:jvmTest` 799 tests
      each, all killed (failing cases from the console):
  | Mutant | Failures | Killed by |
  |---|---|---|
  | M5 the `executionOrder` line removed | 1 | the check runs with the start checks |
  | M6 `.trim()` removed | 2 | the secret is trimmed; a blank secret is an error too |
  | M7 the test-only arm removed | 1 | the test-only secret of UltraSecurityConfig is an error |
- [x] Suites after the round 2 batch, counts from the XML: `:funktor:core:jvmTest` 799 tests, 0 failures, 2 skipped;
      `:funktor:all:jvmTest` 713 tests, 0 failures, the six `CsrfSecret*E2eSpec` 6/0 (under the heavy-build lock; a
      `kotest_filter_specs` env filter was ignored, so the whole module ran, with implementer 2's uncommitted
      ULTRA-00224 changes in the tree).

## Review record: the LEDGER

Round 1: rung 1 (reviewer-opus-high), three charters.

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR (all three) | `CsrfSecretStartCheck.kt:39-41`, CHANGELOG | The advice `csrfSecret = ${?CSRF_SECRET}` alone leaves `csrfTtlMillis` out; `UltraSecurityConfig.csrfTtlMillis` has no default, so the block awakes to null, `FunktorConfig.security` falls back to the CHANGE_ME default and the operator gets the same refusal | fix | the example shows both keys; the placeholder message says the value resolves to the default when `funktor.security` is missing, incomplete (needs csrfSecret and csrfTtlMillis) or its env var is unset; a HOCON test with only csrfSecret in prod. No default for csrfTtlMillis (maintainer's call, collected as a QUESTION by the coordinator) |
| 1 | MINOR | CHANGELOG | Exempt are exactly `dev` and `test`, any case; `development`, `local`, `ci` refuse | fix (text) | |
| 1 | MINOR | ticket | The check reads `AppConfig.funktor.security`, not the bound `CsrfProtection` | record (known gap) | |
| 1 | MINOR | spec | Mutants on the permissive arms: drop `ktor.isLocalDev ||`, drop `ktor.isTest`, `if (false) return` on the set-secret line | fix (mutants) | |
| 1 | MINOR | ticket | Only the exact placeholder is refused (case and whitespace variants, the testOnly value, short secrets pass) | record as QUESTION | a minimum length like the 64-byte JWT key floor is the maintainer's call |
| 1 | NIT | `FunktorConfig.kt`, spec | One PLACEHOLDER constant used by FunktorConfig too; drop the pin test if redundant | fix | |
| 1 | NIT | `CsrfSecretStartCheckE2eSpec.kt` | Helpers copied from `StartChecksE2eSpec` | fix | one internal test helper for both |
| 1 | NIT | ticket | Merge order: this commit needs ULTRA-00124 (`MessagingStartCheck` import) | record | |

Round 2: rung 2 (Fable), three charters: CLEAN. Its MINORs and NITs, fixed without a new gate (the coordinator checks
the diff):

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 2 | MINOR (impl) | `CsrfSecretStartCheck.kt:30` | Nothing pins `executionOrder = StartChecks` | fix | unit test as `MessagingStartCheckSpec:44`; mutant M5 RED |
| 2 | MINOR (security) | specs | No test uses the literal "CHANGE_ME" | fix | unit case with the literal; the e2e uses it too |
| 2 | MINOR (domain) | `CsrfSecretStartCheckE2eSpec.kt:52-53` | The e2e takes the key from `CONFIG_KEY` | fix | the literal `'funktor.security.csrfSecret'` |
| 2 | MINOR | `CsrfSecretStartCheck.kt` | "CHANGE_ME " and the testOnly value pass | fix (coordinator decision) | trimmed compare and the testOnly value refused; mutants M6, M7 RED. Case variants stay with the QUESTION |
| 2 | MINOR | `app.kt:108-113` | A `--cli` start runs no start check | record (known gap) | every ULTRA-00379 check |
| 2 | MINOR | `app.kt:93,117` | The full command line is printed, a `-P:` secret included | record (known gap, follow-up candidate) | pre-existing |
| 2 | MINOR | `StatelessCsrfProtection.kt:28,50` | With the default ttl 0 every token is expired at validation | record (added to the csrfTtlMillis QUESTION) | |
| 2 | NIT | `CsrfSecretStartCheck.kt` | `HOW_TO_SET` public | fix | private |
| 2 | NIT | `FunktorConfig.kt` | `PLACEHOLDER` on the check makes a package cycle | fix | `FunktorConfig.CSRF_SECRET_PLACEHOLDER` |
| 2 | NIT | ticket | Stale test list | fix | |

## Acceptance

- [x] Outside dev and test, the placeholder (or a blank secret) is a start error naming the key.
- [x] dev and test unchanged.
- [x] e2e and mutant evidence in the ticket.

## History

- 2026-12-10: created.
- 2026-12-10: implemented on wt/kraft-msg (track kraft-msg); IN REVIEW. `:funktor:core:jvmTest` 794/0, `:funktor:all:jvmTest` 713/0, mutant M1 killed.
- 2026-12-10: review round 1 (rung 1) not clean, 1 MAJOR: the advice and message now show both keys and say why the placeholder can come back; gap and QUESTION recorded; mutants M2 to M4; helpers shared. `:funktor:core:jvmTest` 795/0, `:funktor:all:jvmTest` 713/0.
- 2026-12-10: review round 2 (rung 2, Fable) CLEAN in all three charters. MINOR batch: `executionOrder` pinned, the
  "CHANGE_ME" literal, trimmed compare and the testOnly value refused (coordinator decision), gaps and the ttl-0 point
  recorded, NITs. Mutants M5 to M7 killed. `:funktor:core:jvmTest` 799/0, `:funktor:all:jvmTest` 713/0.
- 2026-12-10: DONE. merged into master 2026-12-10 (306887adf), gates clean, MINORs checked by the coordinator
