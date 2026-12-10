# ULTRA-00135: Docs/code sync — remaining items from the 2026-07-28 audit

> **Status (2026-07-28): NOT STARTED.** the BROKEN class is fixed; these are the GAPs and DRIFT left over
>
> **Part of:** ULTRA-00260 (Docs backlog epic)

**Plan:** none (follow-up to the docs sync audit)
**Security-critical:** no

## Where this came from

A six-agent audit compared every documented library's code, docs pages and LLM mirror. Everything in
the **BROKEN** class (documented API that does not exist or would not compile) is fixed and committed.
What follows is the **GAP** class (real API with no docs) and **DRIFT** (page and mirror disagree).

Two findings are worth remembering as evidence, not just history:

- **The mirrors reproduced errors rather than catching them.** Every Monko defect appeared identically
  in page and mirror, because the mirror was copied from the page instead of checked against code.
- **Name-level checking would not have caught the defects.** `Redirect(Nav.login())` and the `stream()`
  lambda-binding bug both use only real identifiers; they are type errors. Compiling the examples is
  the only check that would have found them.

## Remaining — ranked

### 1. Undocumented behaviour that can crash a user at runtime

- **Monko value-class support is scalar-only.** `unwrapValueClass()`
  (`monko/core/src/main/kotlin/lang/dsl/value_class.kt`) handles String/Number/Boolean-backed value
  classes and throws `IllegalArgumentException` for anything else. A user wrapping an id around a date,
  enum or `Ref` compiles fine and crashes on the first filter. Karango has no such limit (it routes
  through slumber). Both libraries' docs are silent on value classes entirely, and Monko's own
  comparison table frames the two as parallel APIs.

### 2. Shipped API with no documentation

- **Funktor REST:** `ConsistentParam` / caller-binding, two-phase auth evaluation (`AuthPhase`,
  `phase1Denials`), `RouteBootCheck`, `RouteParamsGuard`. The `authFloor` and `forAny/forAll` half is
  now documented; these are not.
- **Funktor auth endpoint table** omits `POST /auth/{realm}/select-org` and
  `POST /auth/{realm}/activate/resend`. The activation prose describes resend without giving its URI.
  `auth.astro` has no endpoint table at all, only the mirror does.
- **Kraft:** form-validation i18n and `suspend`/async rules (`Rule.check`/`getMessage` are suspend and
  built-ins carry `i18nFn`); `kraftApp { i18n(...) }` and the whole `I18nController` / `by Translations`
  surface; `urlParam` / `urlParams` (a fourth state mechanism alongside value/stream/subscribingTo).
- **Slumber:** `@JvmInline value class` support (`ValueClassAwaker`/`ValueClassSlumberer`);
  kotlinx.serialization JSON interop codecs.
- **Kontainer:** `KontainerTracker` (leak/instance tracking) and `KontainerAware`.
- **Vault:** `BatchInsertRepository`, `QueryProfiler`, and the four `vault*` CLI commands.
- **funktor/inspect** — a published module with no doc footprint. Lower priority (admin tooling).

### 3. Page ↔ mirror drift

- **Mutator mirror collapses all six pages into one `Overview` block** — the Gradle/KSP setup and the
  entire "Real-World Examples" page are absent. Worst mirror in the set; wants regeneration.
- **Kontainer mirror** is missing the introspection page (Service Types table, `tools.factory`,
  override-chain walking).
- **Streams mirror** is missing `permanent()` / `permanent(handler)`.
- **Kraft:** the mirror has `threejs` and `ScriptLoader` sections the human page lacks; the human page
  has FormController detail (`formObserver`, `ifValidate`, `numErrors`, programmatic field access) the
  mirror lacks. Both directions.
- **Kraft addons table** omits the real `datetime` addon in both page and mirror.
- **llms.txt** sub-page lists under Karango and Monko omit `aql-functions` and `kontainer-integration`.

### 4. Stale numbers

- Karango claims "131 test files" (`karango/index.astro`, `llms/karango.md`); actual is ~150. Prefer
  deleting the count over updating it — it will rot again.

## Re-audit against master (2026-12-10)

Status per item: DONE (already fixed), FIXED (fixed now), STALE (moot), OPEN (with reason), TODO (not yet re-audited).

| Item | Status | Where / why |
|---|---|---|
| 1 Monko value classes scalar-only | DONE | `monko/query-dsl.astro:87`, `llms/monko.md:333` state the scalar-only rule and the error |
| 2 Funktor REST `ConsistentParam`, `AuthPhase`, `RouteBootCheck`, `RouteParamsGuard` | DONE | written by ULTRA-00091 (`rest.astro` and mirror: "Params loaded from the URI", "Two-phase evaluation") after the routes merge; the saas side by ULTRA-00393 |
| 2 Funktor auth endpoint table (`select-org`, `activate/resend`) | DONE / STALE | the mirror's table lists `select-org` and matches every route and verb of `AuthApiClient` on master (checked); `activate/resend` does not exist (a re-send is a repeated sign-up, as the pages say): STALE. `auth.astro` keeps its endpoint paragraph, no table (compact) |
| 2 Kraft form-validation i18n, `I18nController` / `Translations`, `urlParam` | FIXED | controller, `by Translations` and language switch were already in `i18n/kraft.astro` and `llms/i18n.md`; `kraft/forms.astro` and `llms/kraft.md` now say messages translate (call-site ones do not), rules are `suspend`, `GenericRule(i18nFn)`, and link there; new "Query parameters as state" (`urlParam`, `urlParams`) in `kraft/routing.astro` and `llms/kraft.md` |
| 2 Slumber value classes, kotlinx JSON interop codecs | OPEN | Slumber is still in review on a worktree |
| 2 Kontainer `KontainerTracker` | STALE | tracking cannot be switched on from outside `ultra:kontainer` (`KontainerBuilder.build(config)` is internal; see `KontainerCollector` KDoc); nothing a user can use |
| 2 Kontainer `KontainerAware` | FIXED | one paragraph in `kontainer/advanced.astro` and `llms/kontainer.md` (Injecting the container) |
| 2 Vault `BatchInsertRepository`, `QueryProfiler`, `vault*` CLI | FIXED | new "Batch insert, profiling and CLI" in `vault/repository.astro` and `llms/vault.md`: the three batch methods, `VaultConfig(profile, explain)`, `driver.withholdingQueryValues()`, the four `vault:*` commands |
| 2 funktor/inspect | FIXED | new "Admin UI (inspect)" in `funktor/core.astro` and `llms/funktor.md`: what the pages show, `FunktorInspectUi` + `mountFunktorInspect`, the `/_/funktor/inspect` prefix, superuser-only APIs. Existing statements checked: `insights.astro` (path, overview card, constructor) holds; `logging.astro` "Web UI" said the pages were Kraft components of the logging module, they live in inspect: fixed |
| 3 Mutator mirror collapsed | FIXED | `llms/mutator.md` gained Setup (Gradle/KSP, multiplatform `kspJvm`) and a pointer to the Examples page patterns; `mutator/index.astro` and the mirror now say "Status: experimental" (not proven in production) |
| 3 Kontainer mirror lacks introspection | FIXED | the mirror's Debug tools already had types/kinds, debug info and override chains; the `tools.factory` example added |
| 3 Streams mirror lacks `permanent()` | DONE | `llms/streams.md:692` |
| 3 Kraft page/mirror drift (threejs, ScriptLoader, FormController detail) | FIXED | threejs was already on the page (STALE); "Script Loader" added to `kraft/addons.astro`; `llms/kraft.md` gained `formObserver`, `isNotValid`, `numErrors`, `fields`, `resetAllFields`, `statusStream` and the field messages. `ifValidate` does not exist in the code (STALE) |
| 3 Kraft addons table lacks `datetime` | FIXED | row in `kraft/addons.astro` and `llms/kraft.md`; the addon count ("13") dropped from the mirror and `llms.txt` |
| 3 `llms.txt` sub-pages for Karango and Monko | FIXED | Karango `aql-functions`, `kontainer-integration`; Monko `kontainer-integration` added (Monko has no `aql-functions` page) |
| 4 Karango "131 test files" | DONE | no count left in `karango/index.astro` or `llms/karango.md` |

## Explicitly NOT doing

- A CI structural check — the user declined it for now.
- Compiling doc examples repo-wide. If it happens it should cover only the libraries where a snippet
  compiles standalone (kraft, kontainer, slumber, streams, mutator, datetime, maths, i18n) and skip
  funktor (needs app scaffolding) and karango/monko (need a driver). See
  `buildSrc/src/main/kotlin/ExtractExampleCodePlugin.kt` — it already extracts `<CodeBlock>` regions
  from real compiled Kotlin, but only for the `kraft/examples/*` apps to display their own source, and
  docs-site cannot consume its Kotlin-object output. A JSON emit would be needed to bridge it.

## History

- 2026-10-21: numbered ULTRA-00135 (was `docs/tasks/20260728-docs-sync-remaining.md`).
- 2026-11-25: the ULTRA-00356 truth audit (merged 9636ac3a) fixed the false spots this ticket lists where the code is
  settled; the new documentation it asks for is still open.
- 2026-12-10: re-audit against master, first batch (see the table); docs-site build green.
- 2026-12-10: second batch: Kraft i18n and `urlParam`, Kraft drift, Vault batch insert / profiling / CLI, Mutator
  mirror (marked experimental) FIXED; funktor/inspect OPEN. Left OPEN: REST, auth, Slumber, inspect (unmerged work).
  docs-site build green.
- 2026-12-10: inspect re-audit: funktor/inspect FIXED (see the table). Left OPEN: REST, auth, Slumber (in review on
  worktrees, ULTRA-00051/53, ULTRA-00340). docs-site build green.
- 2026-12-10: re-audit of the auth, REST, messaging, cluster and core items after the routes and kraft-msg merges:
  REST DONE (ULTRA-00091), auth endpoint table DONE (`activate/resend` STALE). Left OPEN: Slumber (in review).
  No other item of the table is in these areas.
