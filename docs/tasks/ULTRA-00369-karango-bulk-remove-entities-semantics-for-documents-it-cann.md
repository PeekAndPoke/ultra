# ULTRA-00369: Karango: bulk remove(entities) semantics for documents it cannot remove (after the release)

> **Status (2026-11-27): NOT STARTED.** 

## Why this exists

Raised by the ULTRA-00367 review (2026-11-27). Karango's bulk `remove(entities)`
(`karango/core/src/main/kotlin/vault/EntityRepository.kt:324-341`) runs one AQL REMOVE with `ignoreErrors: true`, so
a document it cannot remove is skipped silently, including one locked by another transaction (1200). Example:
`remove(listOf(a, b, c))` returns count 2, and the caller cannot tell whether `c` was already gone or is still there,
locked. ULTRA-00367 made the single `remove(idOrKey)` throw on everything but "not found" (1202); the bulk path is
documented as best-effort. The maintainer (2026-11-27): "Ticket after the release".

## Decide before implementing

- What the bulk remove should report: throw on anything but not-found (like the single remove), or return which ids
  were removed (and which were skipped, with why), or both. AQL `ignoreErrors` gives no per-document error codes, so
  each option needs a design (e.g. without `ignoreErrors` plus a check of what is gone, or per-document removes).
- Hooks: whether bulk removes should fire `OnAfterDelete` per removed document (today they fire none, ULTRA-00366).
- Monko parity (`deleteMany` reports a count only).

## The work

To be planned after the decisions; tests on Arango with real 1200 / 1202 cases (see ULTRA-00367's spec for how to
produce a real 1200), mutants, docs.

## History

- 2026-11-27: created.
