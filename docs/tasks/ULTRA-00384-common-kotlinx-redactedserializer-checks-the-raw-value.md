# ULTRA-00384: common: kotlinx RedactedSerializer checks the raw value

> **Status (2026-12-08): DESIGNED.** 
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

kotlinx's `RedactedSerializer` compares the DECODED inner value with the placeholder, Slumber the raw node; for a `Redacted<T>` with a string-backed `T` (e.g. a value class) kotlinx accepts the placeholder. Confirmed in ULTRA-00340 (P2B-15, run D5). No in-repo `Redacted` other than `Redacted<String>` today.

## Decide before implementing

Decided by the maintainer in ULTRA-00340 "Step E decisions" (numbers below). Independent; can run any time.

## The work

- Compare the raw token before delegating to the inner serializer (e.g. `JsonDecoder.decodeJsonElement()` on JSON; a sensible equivalent for other formats), or narrow the KDoc claim "deliberately equivalent".
- Remove the `knownDefect` marker for P2B-15 in the Slumber adjudication specs once green.

## Acceptance

- [ ] Each item fixed or recorded as not done with a reason; a failing-then-green test per item (mutation-checked).
- [ ] Module suites green via `console/wt-gradle.sh`; review gate per ULTRA-00340 section 5.
- [ ] CHANGELOG entry proposed for behaviour changes.

## History

- 2026-12-08: created.
