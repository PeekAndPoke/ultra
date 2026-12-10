# ULTRA-00137: DOCS: Database.ensureIndexes / recreateIndexes now return the index report

> **Status (2026-12-10): DONE.**
>
> **Part of:** ULTRA-00260 (Docs backlog epic)

**Plan:** follow-up from ULTRA-00139 (index ops return info)
**Security-critical:** no

## Spec

`Database.ensureIndexes()` and `Database.recreateIndexes()` changed from `Unit` to
`List<VaultModels.IndexesInfo>` — the same value `Database.validateIndexes()` returns. The docs still
present ensure and validate as mutually exclusive alternatives, so the new capability is
undiscoverable and a reader who wants both the mutation and the report will call both methods,
paying for the validation pass twice.

Pages to update (docs page and its LLM mirror must move together):

- [x] `docs-site/src/pages/ultra/karango/kontainer-integration.astro:119-122` — the
      `database.ensureIndexes()` / `// Or validate without creating` / `database.validateIndexes()`
      snippet, and line 150
- [x] `docs-site/src/data/llms/karango.md:900-903` and `:933` — same snippet in the mirror
- [x] `docs-site/src/pages/ultra/vault/repository.astro:193-202` — repository-level index section;
      check it does not imply the `Database`-level methods return `Unit`
- [x] `docs-site/src/pages/ultra/monko/indexes-and-hooks.astro:96-102` +
      `docs-site/src/data/llms/monko.md:545-551` — these are `repo.`-level, which did NOT change.
      Verify only that nothing there contradicts the new `Database`-level behaviour.

## Content notes

Two things worth stating once, in the reference rather than in prose:

- `ensureIndexes()` is **not purely additive** — both drivers drop and re-create an index whose
  definition changed (`karango/core/src/main/kotlin/vault/KarangoIndexBuilder.kt:155`,
  `monko/core/src/main/kotlin/MonkoIndexBuilder.kt:127-131`). Operators assume "ensure" is safe on a
  live database; it briefly removes an index during a rebuild.
- `excessIndexes` in an `ensureIndexes()` result is informational — ensure never removes an
  undefined index. Only `recreateIndexes()` clears those.

Keep it compact per the docs rules: this is one signature change plus two gotchas, not a new page.

## Premise check (2026-12-10, against master)

- `ultra/vault/src/commonMain/kotlin/Database.kt`: `ensureIndexes()` and `recreateIndexes()` return
  `List<VaultModels.IndexesInfo>`; the KDoc says what the ticket asked (fields changed: dropped and re-created; type or
  options changed: kept with a warning, since ULTRA-00141/00142; undefined indexes untouched, `excessIndexes`
  informational).
- Already in the docs (the ULTRA-00356 truth audit and the index work since): `karango/kontainer-integration.astro`
  and `llms/karango.md` show `val report: List<VaultModels.IndexesInfo> = database.ensureIndexes()`, "Or only report"
  for `validateIndexes()`, the drop-and-recreate gotcha and `excessIndexes` left by ensure. `vault/repository.astro`
  and the Monko pages are repository-level and say nothing that contradicts this.
- Missing, added: `database.recreateIndexes()` returns the same report (one sentence on the page and in the mirror).

## Test evidence

Docs only: `pnpm run build` in `docs-site/` passes (see History).

## History

- 2026-10-21: numbered ULTRA-00137 (was `docs/tasks/20260728-docs-index-ops-return-info.md`).
- 2026-11-25: the ULTRA-00356 truth audit (merged 9636ac3a) fixed the false spots this ticket lists where the code is
  settled; the new documentation it asks for is still open.
- 2026-12-10: premise checked against master: mostly done already; the one missing sentence (`recreateIndexes()` returns the report) added to the page and the mirror. Build green. DONE-ready, for the coordinator to move.
- 2026-12-10: DONE.
