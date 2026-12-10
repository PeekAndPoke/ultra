# ULTRA-00381: funktor-rest: input limits and Slumber follow-ups

> **Status (2026-12-08): DESIGNED.** 
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

The Slumber deep review (ULTRA-00340) found defects and settled decisions whose fix lies in funktor-rest, which the Slumber track may not edit. Evidence per ID: ULTRA-00340 "Step D ledger".

## Decide before implementing

Decided by the maintainer in ULTRA-00340 "Step E decisions" (numbers below). Depends on Slumber batches F1 (cache removal) and F2 (depth limit, `JsonUtil`).

## The work

- Decision 4: request body size limit, default 10 MB, configurable per app; a nesting-depth check (256, as `SlumberConfig`) before parsing; both answered with 400. (P7C-2, P7C-F1)
- Decision 3: `SlumberRestCodec` refuses any non-finite number in a request body (400); fix the `render` KDoc that blames NaN on division by zero. (P7C-1)
  - Note (2026-12-11, ULTRA-00340 gate round 4): a body tree never holds a non-finite number (`JsonUtil` refuses the
    literal); it holds the TEXT `"NaN"`, `"Infinity"`, `"-Infinity"`, which `Double`/`Float` (and `Number`) targets
    read since decision 59. So the refusal must cover those texts reaching a `Double`, `Float` or `Number` target, or
    check the awoken value; a check on number literals catches nothing. Test through a real endpoint with the string
    spelling.
- Decision 17: drop the response `SlumberCache` from `index_jvm.kt` (Slumber removes `SlumberCache` in batch F1). (P7B-2, P7C-7)
- `String` request body not JSON-decoded (P7A-5, P7B-1).
- A `Ref` in a body with no `Database` bound reported as the client's 400 (P7A-7); the `// 128 MB` comment (P7A-8).
- `safeAwakerMessage` map-key newline bypass, if Slumber's structured path (batch F2) does not already close it (P1C-5, P7C-3).
- A regression test for C-1 through the real `AppConfig.of` (funktor/core): a dumped config with the placeholder fails with `ConfigError`.

## Acceptance

- [ ] Each item fixed or recorded as not done with a reason; a failing-then-green test per item (mutation-checked).
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5.
- [ ] CHANGELOG entry proposed for behaviour changes.

## Maintainer decisions (2026-12-09)

- A `String` request body is JSON-decoded like every other type.
- Body size limit: 10 MB app-wide default with a per-route override (e.g. uploads); 413 for too large, 400 for too deep.

## History

- 2026-12-08: created.
