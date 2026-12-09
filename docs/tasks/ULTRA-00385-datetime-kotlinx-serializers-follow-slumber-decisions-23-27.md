# ULTRA-00385: datetime: kotlinx serializers follow Slumber decisions 23, 27, 28

> **Status (2026-12-09): DESIGNED.** 
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

Slumber (ULTRA-00340, batch F7) now ignores the stored `timezone` of local types (decision 23), validates zone ids (27) and refuses "SYSTEM" (28). ultra/datetime's kotlinx serializers still compute local types in the stored zone, accept any id and map "SYSTEM" to the server zone through `MpTimezone.of`. Server and kraft clients should read the same document the same way. Not reachable from funktor-rest today (bodies go through Slumber).

## Decide before implementing

Settled: ULTRA-00340 decisions 23, 27, 28 and 40(b) (maintainer, 2026-12-09). Open: whether the JS side validates zone ids against Intl (the JS zone list differs from the JVM's tzdata).

## The work

- `MpLocalDateSerializer`, `MpLocalDateTimeSerializer`: compute in UTC, ignore `timezone`.
- `MpZonedDateTimeSerializer`, `MpTimezoneSerializer`: refuse "SYSTEM" and unknown ids (length cap 64), on decode; decide encode with 39 (validated on write in Slumber).
- Tests in commonTest (JVM and JS).

## Acceptance

- [ ] Same document reads the same through Slumber and through the kotlinx serializers (a cross-check spec).
- [ ] Module suites green via `console/wt-gradle.sh`; standard review gate.
- [ ] CHANGELOG entry.

## History

- 2026-12-09: created.
