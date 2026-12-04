# ULTRA-00254: Epic: Persistence (vault, Karango, Monko)

> **Status (2026-12-04): DONE.** All 14 children closed; ULTRA-00120 (an idea) moved to ULTRA-00255. Closed at the maintainer's request (2026-11-29). An epic: its progress is its children's (`ticket.py list --epic ULTRA-00254`).

## Why this exists

Storage: `ultra/vault` and its two backends, Karango (ArangoDB) and Monko (MongoDB).

## What belongs here

The vault scan and its findings, hooks (re-entrancy, consistency checks, mutation tracking), soft-delete unique indexes, id handling and the query printers.

New tickets in this area: `ticket.py new "Title" --part-of ULTRA-00254`.

## History

- 2026-10-27: created; 9 open tickets filed under it.
- 2026-11-29: the maintainer asked to close this epic. ULTRA-00101 moved to ULTRA-00370; ULTRA-00103 to be
  designed and built in this round.
- 2026-12-04: last children ULTRA-00375 (28505025) and ULTRA-00377 (c63b8737) merged; ULTRA-00120 (an idea, the vault
  test-gap sweep) moved to ULTRA-00255 (maintainer: "Move to ULTRA-00255"). Epic closed. New storage work files a new
  ticket (or a new epic).
- 2026-12-04: DONE.
- 2026-12-04: DONE.
