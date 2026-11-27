# ULTRA-00368: Karango KSP: an incremental test run drops the generated paths of classpath types

> **Status (2026-11-27): NOT STARTED.** 

## Why this exists

Found by the ULTRA-00343 batch C implementer (2026-11-26) while adding karango test entities with datetime fields.
On an INCREMENTAL test run, karango's KSP drops the generated property paths of types that come from the classpath
(e.g. `MpInstant$$karango.kt`, `MpInstantRange.Partial$$karango.kt`). The test compile then fails with
"Unresolved reference" until `:karango:core:kspTestKotlin --rerun`. A clean build is not affected, so CI and the full
suite stay green; local edit-and-test loops break. The maintainer asked for this ticket (2026-11-27).

## The work

- Reproduce: a karango test entity with a field of a classpath type, build once, touch the entity file, run
  `console/wt-gradle.sh :karango:core:test`; record the exact error and which generated files disappear.
- Find why: KSP incremental processing only regenerates outputs for changed sources; files generated for classpath
  types (no source file of their own) are likely attributed to no input, or to an input that is not dirty, and then
  removed as stale. Check how the processor declares `Dependencies` / originating files for them
  (`aggregating` vs isolating, the file each output is associated with).
- Fix: associate each generated file of a classpath type with the source files that use it (or declare those outputs
  aggregating), so an incremental run keeps or regenerates them. Check mutator's and monko's KSP processors for the
  same pattern.
- Test: an incremental-build check (a Gradle TestKit test, or a scripted touch-and-rebuild check documented in the
  ticket if TestKit is out of proportion).

## Acceptance

- [ ] Reproduced, cause named with path:line.
- [ ] An incremental test run after touching an entity compiles; the same check fails on the old processor.
- [ ] Same check for monko and mutator, or the ticket says why they are not affected.

## History

- 2026-11-27: created.
