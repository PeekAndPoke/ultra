# ULTRA-00052: Environment classification must fail closed on unknown environments

> **Status (2026-12-09): DONE.** IN REVIEW: implemented on wt/routes (ULTRA-00052 with ULTRA-00056), waiting for the review gate
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Plan:** none — from ULTRA-00054 (error response disclosure audit) (finding 3)
**Security-critical:** yes

## Spec

`funktor/core/src/jvmMain/kotlin/config/ktor/KtorConfig.kt:42-44` defines production as an
allow-list and derives everything else by negation:

```kotlin
val isProduction: Boolean get() = deployment.environment.lowercase() in listOf("live", "prod", "production")
val isNotProduction: Boolean get() = !isProduction
```

Any environment string outside that list — `staging`, `prd`, `production-eu`, `live-de`, a trailing
space, or an unresolved `${ENV}` from a templating bug — is classified non-production, so every
`isNotProduction` read takes the permissive branch. The permissive branches serve full stack traces
(`ApiStatusPages`) and failed-auth-rule descriptions (`respond.kt:57`), and — the worst instance —
register live fixture-installation machinery (`fixtures_module.kt:16`).

Make the *permissive* side the allow-list so an unrecognised environment is treated as production.

- [x] `isNotProduction` is derived from its own allow-list (`dev`, `test`, `qa*`), not from (done 2026-12-09: `isNotProduction = isDevelopment`)
      `!isProduction` — see item 4 below; recommended shape reuses the existing `isDevelopment`
      allow-list rather than inventing a second one (open question: the phrase "`local`" in an
      earlier draft of this checklist does not match any code — `isLocalDev` only recognises the
      literal string `"dev"`, there is no `"local"` value anywhere in the codebase; treat that as a
      stale reference, not a new requirement, unless a reviewer says otherwise)
- [x] An unrecognised environment string yields `isProduction == true` **and** (done 2026-12-09)
      `isNotProduction == false` (both restrictive — they need not be strict complements of a
      *second* allow-list, but they should both be derived from the one trusted allow-list,
      `isDevelopment`)
- [x] `staging`, `prd`, `preprod`, `production-eu`, `""`, `"${ENV}"` all classify as production (done 2026-12-09; `""` and `"${ENV}"` also refuse to load, see below)
- [x] Preferably: `environment` is parsed into a sealed type at config load and startup **fails** (SUPERSEDED 2026-12-09 by the maintainer decision: unknown names are production, only blank or `${...}` refuses to start; no sealed type)
      on an unrecognised value, so misconfiguration is loud rather than silently permissive
      (tracked as a stretch goal in item 4 below — larger behavior change, needs explicit sign-off
      before implementing, see Implementation notes)
- [x] Decide and document whether `staging` should be production-like (recommended: yes for (done: production, maintainer decision of 2026-12-09)
      disclosure purposes — see item 5 below; falls out for free under the recommended design,
      no special-case needed)

## Analysis

All line numbers below were read directly from the files cited; nothing here is inferred from the
audit doc alone. Where something could not be confirmed from source, it is marked **OPEN**.

### 1. Current classification helpers, exactly as written

`funktor/core/src/jvmMain/kotlin/config/ktor/KtorConfig.kt`:

- `deployment.environment` defaults to `"prod"` — `KtorConfig.kt:12` (`Deployment(val environment: String = "prod", ...)`).
- `isLocalDev` — `KtorConfig.kt:34` — `deployment.environment.lowercase() == "dev"` (exact match, only `"dev"`).
- `isTest` — `KtorConfig.kt:36` — `deployment.environment.lowercase() == "test"` (exact match, only `"test"`).
- `isQa` — `KtorConfig.kt:38` — `deployment.environment.lowercase().startsWith("qa")` (prefix match — this is the one helper already written as an allow-list rather than a negation).
- `isDevelopment` — `KtorConfig.kt:40` — `isLocalDev || isTest || isQa`. This is itself a sound
  allow-list: unknown strings fall through to `false`. It is the *only* one of the six helpers that
  already fails closed.
- `isProduction` — `KtorConfig.kt:42` — allow-list of exactly `"live"`, `"prod"`, `"production"`.
- `isNotProduction` — `KtorConfig.kt:44` — `!isProduction`, i.e. derived by negating the
  allow-list above, which is what makes it fail open.

Note the default value itself is currently safe by *coincidence*: `Deployment()` defaults to
`environment = "prod"` (`KtorConfig.kt:12`), and `AppConfig.empty` resolves to `NullAppConfig`
(`funktor/core/src/jvmMain/kotlin/config/AppConfig.kt:145-149`) which uses a bare `KtorConfig()` —
so the *no-config-at-all* case is `isProduction == true` today. The bug is specifically about an
**explicit but unrecognised** string, not about missing configuration.

### 2. Every read of the six flags, repo-wide (blast-radius table)

Searched `**/*.kt` across the whole repo (all modules — funktor, funktor-demo, karango, kraft,
ultra, monko, mutator — excluding `build/` output) for `isLocalDev|isTest|isQa|isDevelopment|isProduction|isNotProduction`. Complete list of non-test, non-definition call sites:

| Site | Flag read | What the permissive/negative branch does | Unknown-env outcome |
|---|---|---|---|
| `funktor/core/src/jvmMain/kotlin/fixtures/fixtures_module.kt:16` | `isProduction` | `else` branch (i.e. `isProduction == false`) registers `SimpleFixtureInstaller` plus `InstallFixturesCliCommand` and `ListFixturesCliCommand` (`fixtures_module.kt:18-25`) | **FAIL OPEN**, and the worst instance: an unrecognised environment gets live, CLI-triggerable fixture installation — potentially data-destructive, not just a disclosure. Already tracked separately in ULTRA-00056 (fixtures env gate), which depends on this task fixing the flags it consults. |
| `funktor/messaging/src/jvmMain/kotlin/senders/senders.kt:13` | `isTest` (exact-match allow-list, not negation) | `devConfig.disableEmails \|\| config.ktor.isTest` picks `NullEmailSender`; otherwise the real sender is used (`senders.kt:13-17`) | **FAIL OPEN** for real-send, but scoped: `applyDevConfig` is only invoked with a non-null `devConfig` from `config.devOverrides?.mailing` (`funktor-demo/server/src/main/kotlin/kontainer.kt:85`) — i.e. only when a config file explicitly opts into dev overrides. Risk case: a `staging` config cloned from `dev.conf` that keeps `devOverrides.mailing` but sets `environment = "staging"` would send real emails instead of nulling them, because `isTest` requires the literal string `"test"`. |
| `funktor-demo/server/src/main/kotlin/server.kt:25` | `isTest` | `if (!config.ktor.isTest) { launchWorkers { ... } }` (`server.kt:25-30`) | Inverted risk profile: unrecognised/misspelled env → `isTest == false` → workers **do** launch. Not a disclosure issue (production is supposed to run workers), but an operational one — a genuine test environment with a typo'd `environment` value silently gets a full worker fleet instead of being suppressed. Worth a defensive test but lower severity than the fixtures/disclosure findings. |
| `funktor/rest/src/jvmMain/kotlin/respond.kt:57` | `isNotProduction` (via non-null `appConfig`, which throws if no kontainer — `core_module.kt:55`) | `true` branch appends `"Failed auth rules: " + failedRules.joinToString(...)` to the 401 body (`respond.kt:57-65`) | **FAIL OPEN** (info disclosure): unrecognised env → `isProduction == false` → `isNotProduction == true` → auth-rule internals leak in every 401. |
| `funktor/rest/src/jvmMain/kotlin/ApiStatusPages.kt:32-34` (`exposesStackTraces`), consumed at `ApiStatusPages.kt:50` | `isNotProduction`, guarded by a **null-safe** chain: `config?.ktor?.isNotProduction == true` | `true` → `withCause` attaches `cause.stackTraceToString()` to the error response (`ApiStatusPages.kt:47-53`) | **FAIL OPEN** for a non-null config carrying an unrecognised string. The null-config path already fails closed today (`config == null` → `exposesStackTraces` returns `false`, confirmed by `ApiStatusPagesSpec.kt:17-21` "an unknown environment must be treated as production") — that part of the finding is already fixed. This task only needs to fix the case where `AppConfig` *is* present but `environment` is an unrecognised string. |
| `funktor/inspect/src/jvmMain/kotlin/introspection/api/IntrospectionApi.kt:74-75` | `isProduction`, `isDevelopment` | Both values are echoed verbatim as `ConfigInfoEntry` rows in a superuser-only introspection response (route guarded by `.authorize { isSuperUser() }`, `IntrospectionApi.kt:65-66`) | **N/A as a security gate** — this is read-only display to an already-privileged caller, not a permission/data gate. It will start reporting correctly (rather than misleadingly) once this task lands; no code change needed here beyond the shared flags being fixed. |

`isLocalDev` and `isQa` have **no other call sites** anywhere in the repo besides the definitions
above and the two test files. `isDevelopment` has no gating call site today — only the introspection
display above. (The `fixtures-env-gate` task proposes switching `fixtures_module.kt` to gate on
`isDevelopment` instead of `!isProduction`, but that switch hasn't landed yet — confirmed by reading
`fixtures_module.kt` above, it still reads `isProduction`.)

Two more `environment`-adjacent sites were checked and are **out of scope** — they read the raw
string, not the boolean flags, so they aren't part of this fail-open bug:
`funktor/cluster/src/jvmMain/kotlin/locks/GlobalServerId.kt:14` (folds the raw string into a server
ID) and `funktor/messaging/src/jvmMain/kotlin/overrides.kt:31` (puts the raw string in an email
subject/banner prefix for dev-mode mail).

### 3. Where `environment` comes from at runtime

- Boot path: `App.run()` (`funktor/core/src/jvmMain/kotlin/app.kt:90-119`) builds Ktor's own
  `CommandLineConfig(args)` (`app.kt:98`), converts it via `AppConfig.of(type, ktorConfig.environment.config.toMap())`
  (`app.kt:100`), then reads `config.ktor.deployment.environment` purely as a resolved string
  (`app.kt:102`, used only for log lines at `app.kt:111,117`). There is no validation or enum
  parsing anywhere on this path — whatever string ends up in the resolved HOCON tree at that key is
  used verbatim.
- `AppConfig.loadEnv(env)` (`funktor/core/src/jvmMain/kotlin/config/AppConfig.kt:46-51`) is a
  **different** notion of "env" — it's a filename selector (`config/application.{env}.conf`, built
  at `AppConfig.kt:114`), not the `ktor.deployment.environment` value inside the loaded file.
  `TestBed.createTestBed(env = "test")` (`funktor/testing/src/jvmMain/kotlin/setup.kt:20-22`) uses
  this to pick `application.test.conf`, and that file *also* happens to set
  `deployment.environment = "test"` inside itself
  (`funktor-demo/server/src/main/resources/config/application.test.conf:12` and
  `funktor/all/src/jvmTest/resources/config/application.test.conf:9`) — but nothing enforces the
  file-selector string and the in-file `environment` value agree. **OPEN QUESTION**: should
  `loadEnv`/config loading assert they match, so a copy-pasted config file can't silently carry the
  wrong `environment` value into a differently-named file? Not required by this task's scope, but
  worth raising with the domain-expert reviewer.
- No `${ENV}`-style HOCON substitution is used for the `environment` key in any committed `.conf`
  file — `grep -rn "environment" **/*.conf` across the whole repo returns exactly three hits, all
  literal strings: `application.dev.conf:8` (`environment = "dev"`), and
  `application.test.conf:12` / `funktor/all/.../application.test.conf:9` (both `environment = "test"`).
- **No committed config file uses `"prod"`, `"live"`, `"production"`, `"staging"`, or `"qa"` for
  `deployment.environment` anywhere in this repo.** Those names appear *only* inside
  `KtorConfigSpec.kt` and `ApiStatusPagesSpec.kt` as hypothetical test fixtures, and `"prod"`
  appears once more as the hardcoded default (`KtorConfig.kt:12`). There is no `Dockerfile`, no
  Kubernetes/deploy manifest, and no CI workflow in this repo that sets an environment variable
  feeding this value (checked: `find` for `Dockerfile*`, any `k8s`/`kubernetes`/`deploy` path, and
  `.github/` all came back empty or unrelated — the one `deploy-peekandpoke-io.sh` script is for the
  separate docs-site and doesn't touch funktor config). **OPEN QUESTION, unconfirmed from source:**
  the actual string(s) used for real prod/staging deployments live outside this repository (or
  don't exist yet for this still-in-development SaaS product). The recommended design in item 4
  makes this largely moot — since unrecognised strings default to production either way, it's safe
  to proceed without confirming the exact ops-side spelling, but it would still be good to check
  with whoever owns deployment before this ships.
- Real environment names actually observed in-repo: **`dev`, `test`** (plus the code default
  `prod`). `live`, `qa`, `staging`, `prd`, `production-eu` etc. are not used by any committed
  config — they exist only as hypotheticals in the two test specs.

### 4. Recommended fix design

**Option A (recommended, minimal diff) — anchor both flags to the one allow-list that already
fails closed, `isDevelopment`, instead of maintaining a second, independently-fallible allow-list
for production:**

```kotlin
val isLocalDev: Boolean get() = deployment.environment.lowercase() == "dev"
val isTest: Boolean get() = deployment.environment.lowercase() == "test"
val isQa: Boolean get() = deployment.environment.lowercase().startsWith("qa")
val isDevelopment: Boolean get() = isLocalDev || isTest || isQa   // unchanged — already fail-closed

val isProduction: Boolean get() = !isDevelopment      // was: environment in listOf("live", "prod", "production")
val isNotProduction: Boolean get() = isDevelopment    // was: !isProduction
```

For any unrecognised string (`staging`, `prd`, `production-eu`, `""`, `"${ENV}"`, trailing
whitespace, mixed case not covered above): `isDevelopment == false` ⇒ `isProduction == true` and
`isNotProduction == false`. This satisfies every Spec checkbox above with a two-line diff, and
removes the separate "list of production names" entirely — there is structurally only one allow-list
left in the type, and getting *that* one wrong now fails toward the restrictive side, not the
permissive one. `isProduction` and `isNotProduction` remain complements of each other, but that's
now safe because they're both complements of the trusted allow-list rather than of each other's
independently-maintained list.

**Option B (stretch goal, larger behavior change) — parse into a sealed type at config load and
fail startup on an unrecognised value**, per the "Preferably" checklist item:

```kotlin
sealed interface DeploymentEnv {
    val raw: String

    data class Dev(override val raw: String) : DeploymentEnv
    data class Test(override val raw: String) : DeploymentEnv
    data class Qa(override val raw: String) : DeploymentEnv
    data class Production(override val raw: String) : DeploymentEnv  // covers prod/live/production AND staging, see item 5

    companion object {
        fun parseOrFail(raw: String): DeploymentEnv {
            val lower = raw.trim().lowercase()
            return when {
                lower == "dev" -> Dev(raw)
                lower == "test" -> Test(raw)
                lower.startsWith("qa") -> Qa(raw)
                lower.isNotEmpty() -> Production(raw)  // default-safe, not "unknown" — never throws by default
                else -> error("Empty deployment environment — refusing to start")
            }
        }
    }
}
```

This is a **bigger** change than Option A: turning a bad/blank string into a boot failure is a
behavior change that needs explicit ops sign-off (it can turn a previously-"working" misconfigured
deploy into one that won't start at all). Recommend shipping Option A first — it closes the
disclosure and fixture-installation holes immediately with minimal risk — and tracking Option B as
a follow-up decision for the domain-expert review pass rather than deciding it unilaterally here.

### 5. Should `staging` be treated as production?

**Recommendation: yes**, for disclosure purposes — and under Option A this falls out for free with
no special-case entry needed: `staging` is not `"dev"`, not `"test"`, and does not start with
`"qa"`, so `isDevelopment == false` ⇒ `isProduction == true` automatically. Rationale: staging
environments typically hold production-shaped or copied data, are reachable by less-trusted testers
or partners, and the cost of over-classifying staging as production (slightly less verbose error
messages there) is far lower than the cost of under-classifying it (stack traces / auth-rule
internals leaking on a host that looks and often behaves like production). This matches the
recommendation already recorded in this file's original Spec section.

### 6. Tests that assert current (soon-to-be-wrong) behaviour and must be inverted

**`funktor/core/src/jvmTest/kotlin/config/ktor/KtorConfigSpec.kt`:**

- `"non-production environments must not be treated as production"` (`KtorConfigSpec.kt:30-36`) —
  currently asserts `isProduction shouldBe false` for `listOf("dev", "test", "qa", "qa-2", "staging", "")`.
  Split this: keep `dev`/`test`/`qa`/`qa-2` (still correctly non-production under Option A) in this
  test; **remove** `staging` and `""` from it and move them into a new test, e.g.
  `"unrecognised environments must be treated as production"`, asserting
  `isProduction shouldBe true` **and** `isNotProduction shouldBe false` for at least
  `staging, prd, preprod, production-eu, "", "${ENV}", " prod "` (trailing/leading whitespace).
- `"environments must not be classified as production by prefix or substring"`
  (`KtorConfigSpec.kt:38-44`) — currently asserts `isProduction shouldBe false` for
  `production-mirror, preprod, prod-clone, not-live`. **Fully inverts** under Option A: none of
  these are on the `isDevelopment` allow-list, so they all become `isProduction == true` — not
  because of substring matching (Option A has no substring logic for production at all), but
  because they're simply unrecognised. Rename the test (its current name/rationale — "must not
  match by substring" — no longer describes the invariant) to something like
  `"environments that merely look like production default to production anyway"` and flip every
  assertion to `shouldBe true`.
- `"production environments must be recognised, in any casing"` (`:15-22`),
  `"the default environment must be treated as production"` (`:24-28`),
  `"development environments must be recognised"` (`:46-52`), and
  `"production must never also count as development"` (`:54-65`) are **unaffected** — Option A
  preserves all of these invariants unchanged.

**`funktor/rest/src/jvmTest/kotlin/ApiStatusPagesSpec.kt`:**

- `"environments that merely look like production must not be treated as production"`
  (`ApiStatusPagesSpec.kt:48-54`) — currently asserts `exposesStackTraces shouldBe true` for
  `staging, preprod, prod-clone, production-mirror`. **Invert to `shouldBe false`.** Consider
  folding these four strings directly into the existing
  `"production environments must never expose stack traces"` list (`:23-29`) instead of keeping a
  separate test, since after the fix they behave identically to the real production names — a
  separate test now only makes sense if it exists to document *why* (unrecognised-defaults-to-prod),
  not to assert different behavior.
- `"an unknown environment must be treated as production"` (`:17-21`, null-config case),
  `"production environments must never expose stack traces"` (`:23-29`),
  `"the default configuration must not expose stack traces"` (`:31-34`),
  `"the empty configuration must not expose stack traces"` (`:36-38`), and
  `"non-production environments may expose stack traces"` (`:40-46`, `dev/test/qa/qa-eu`) are
  **unaffected**.

**No existing test coverage at all** for the two riskiest call sites in the blast-radius table —
confirmed by search: there is no `*fixtures*Spec*`/`*Fixtures*Test*` file and no
`*senders*Spec*`/`*EmailSender*Spec*` file anywhere in the repo. `fixtures_module.kt:16` is owned by
ULTRA-00056 (fixtures env gate) (should add kontainer-resolution tests there, per that
task's own Test evidence section). `senders.kt:13` and `server.kt:25` have no task tracking new
tests yet — recommend adding at least one regression test for `senders.kt`'s
`applyDevConfig`/`isTest` interaction as part of this task's Test evidence, since it will silently
change behavior (real sender vs. `NullEmailSender`) the moment `KtorConfig`'s flags change, with
nothing currently watching it.

## Implementation notes

Root cause shared with:
- ULTRA-00056 (fixtures env gate) (finding 4) — same inversion, different module;
  that task's gate should move from `isProduction` to `isDevelopment`, which only becomes trustworthy
  once this task lands (see item 2's table row for `fixtures_module.kt:16`)
- finding 5 in the audit doc (`funktor/rest/src/jvmMain/kotlin/respond.kt:57`), which is fixed for
  free by this change (no code change needed at that call site itself — it already reads
  `isNotProduction`, it just inherits a fixed flag)

**BREAKING CHANGE FOR EXISTING TESTS.** See item 6 above for the exhaustive, line-numbered list of
assertions in `KtorConfigSpec.kt` and `ApiStatusPagesSpec.kt` that encode today's permissive
semantics and must be inverted, split, or renamed as part of this task — they were written before
this finding existed and are not a desired invariant.

Also consider `respond.kt:57`: `appConfig` there throws when no kontainer is on the call, turning a
clean 401 into a 500 (confirmed: `core_module.kt:55` — `ApplicationCall.appConfig` is a non-nullable
getter over `kontainer.get(...)`, which throws if no kontainer is present, unlike
`ApiStatusPages.kt`'s `config?.ktor?.isNotProduction == true` pattern). Switching `respond.kt:57` to
`kontainerOrNull?.getOrNull(AppConfig::class)?.ktor?.isNotProduction == true` mirrors the
`ApiStatusPages` fix and removes that edge case. This is a small, separate, low-risk change bundled
into the same task since it touches the same call site and same flag.

Open questions surfaced during analysis, for the domain-expert/security review pass rather than
unilateral decisions here:
1. Should `loadEnv`'s file-selector string and the loaded file's internal `deployment.environment`
   value be asserted to match at load time? (item 3)
2. Ship Option B (fail-startup sealed type) now, or track it as a separate follow-up task after
   Option A lands and proves out? (item 4)
3. The stale `"local"` allow-list reference in an earlier draft of this task's Spec — confirm it's
   not an actual requirement before closing this out (item 1 / Spec first bullet).

## Test evidence

- [x] Unit tests for every classification helper against: the three production names, casing (done, `KtorConfigSpec`)
      variants, the dev/test/qa names, and a table of unknown strings (`staging`, `prd`,
      `production-eu`, `""`, `"${ENV}"`, whitespace) — see item 6 for exact test names to add/split
- [x] Inverted/split/renamed assertions in the two specs listed in item 6 (done)
- [x] New regression test for `funktor/messaging/src/jvmMain/kotlin/senders/senders.kt:13` (SUPERSEDED: `senders.kt` no longer reads `isTest`, see Implementation)
      (`applyDevConfig`) covering an unrecognised environment with `devOverrides.mailing` present —
      currently zero coverage on this call site
- [x] End-to-end: not required (pure config logic, no storage) (the refusal is tested through `App.run`, see Test evidence)
- [x] Full test command(s) run + green: `./gradlew :funktor:core:jvmTest :funktor:rest:jvmTest :funktor:messaging:jvmTest` (done via `console/wt-gradle.sh`; messaging untouched, `isTest` unchanged)

## Implementation (2026-12-09, wt/routes, together with ULTRA-00056)

Option A, plus the maintainer's refuse-to-start rule. No sealed type (Option B): the decision of 2026-12-09
settles what Option B was for.

- `funktor/core/src/jvmMain/kotlin/config/ktor/KtorConfig.kt`: `isProduction = !isDevelopment`,
  `isNotProduction = isDevelopment`. The `live`/`prod`/`production` list is gone; `isDevelopment` (`dev`, `test`,
  `isQa`) is the one allow-list. New `internal fun requireValidEnvironment()` throws `ConfigError` for a blank value
  or one that contains `${...}`.
- `funktor/core/src/jvmMain/kotlin/config/AppConfig.kt`: `AppConfig.of(type, map)`, the path of `App.run` and of
  `TestBed.createTestBed`, calls `requireValidEnvironment()` after Slumber built the config, outside the
  try/catch, so the message reaches the operator unwrapped.
- `respond.kt` and `ApiStatusPages.kt` need no code change: they read `isNotProduction` and inherit the fix.
- Not done here: the `respond.kt` switch to a null-safe `kontainerOrNull` lookup (Implementation notes above).
  ULTRA-00053 rewrites that 401 disclosure boundary under model C; it goes there.
- The `senders.kt` regression test (Test evidence) no longer applies: `senders.kt` does not read `isTest` any more.
  Test mode is decided in `Funktor_Messaging` (`funktor/messaging/src/jvmMain/kotlin/index_jvm.kt:82`) and guarded
  by `MailingTestModeGuardSpec`; `isTest` itself is unchanged. funktor/messaging is outside this track anyway.
- Open questions of the analysis: (1) file name vs. in-file environment: not done, `TestBed` already requires
  `environment = test` for `env = "test"`; (2) Option B: settled by the maintainer decision; (3) the stale `local`
  reference: not a requirement. `local` is now production like any unknown name.

### QUESTIONs

- QUESTION: the refusal sits at the loading boundary (`AppConfig.of(type, map)`), not in the `KtorConfig`
  constructor. So `KtorConfig(Deployment(environment = ""))` and `AppConfig.of(ktor = ...)` built in code still
  construct and classify as production; only a loaded config refuses to start. A constructor check would also
  break `InsightsEnvironmentSpec` (funktor/insights, another track's module), which builds `""` and `${ENV}`.
  Closest to "refuses to start" without reaching outside the track. Should the constructor refuse too?
- QUESTION: "unresolved `${...}`" is read as any `${` ... `}` inside the value (`prod-${REGION}` refuses too);
  `$ENV` without braces is a name and counts as production. An unquoted unresolved HOCON `${ENV}` already fails in
  `resolve()`, and `${?ENV}` drops the key so the default `prod` applies; the check catches the quoted or
  templated leftovers.

### Test evidence

- `KtorConfigSpec` (9): development names not production; unknown names (`staging`, `prd`, `preprod`,
  `production-eu`, `production-mirror`, `prod-clone`, `not-live`, ` prod `, `dev `, `testing`, `qatar`, `${ENV}`,
  `""`) are production and not `isNotProduction`; blank, whitespace, tab, `${ENV}`, `${?DEPLOY_ENV}`,
  `prod-${REGION}` refuse; named environments (also `$ENV`, `{ENV}`) are accepted. The two old tests that asserted
  `staging`, `""`, `preprod` etc. are NOT production were replaced (item 6).
- `AppConfigEnvironmentSpec` (2, new): loading HOCON through `AppConfig.of<T>(config)` refuses `""`, `"  "`,
  `"${ENV}"`, `"prod-${REGION}"` with `ConfigError`; `staging` loads as production.
- `ApiStatusPagesSpec` (7): "environments that merely look like production" inverted to "unknown environments must
  not expose stack traces" (`staging`, `preprod`, `prod-clone`, `production-mirror`, `prd`, ` dev`, `qatar`,
  `${ENV}`, `""`).
- RED before: the new specs do not compile against the old code (`requireValidEnvironment` is new), so the RED
  evidence is the mutants below, each putting one piece of the old behaviour back.
- Mutation check (cp backup, mutate, run, restore, cmp), all RED for the right test:
  - `isProduction` back to the `live/prod/production` list → red (`KtorConfigSpec` unknown environments,
    `AppConfigEnvironmentSpec` staging is production; core 798 tests, 2 failures)
  - `isNotProduction` back to "not in the prod list" → red (`ApiStatusPagesSpec` unknown environments; rest 134
    tests, 1 failure)
  - placeholder check dropped → red (`KtorConfigSpec` refuses, `AppConfigEnvironmentSpec` refuses; 2 failures)
  - blank check dropped → red (same two; 2 failures)
  - `AppConfig.of` does not call `requireValidEnvironment` → red (`AppConfigEnvironmentSpec` refuses; 1 failure)
- Green after restore, via `console/wt-gradle.sh`: `:funktor:core:jvmTest` 798 tests, 0 failures, 0 errors,
  2 skipped; `:funktor:rest:jvmTest` 134 / 0 / 0; `:funktor-demo:server:test` 57 / 0 / 0 (boots through
  `AppSpec` from `application.test.conf`, so the loading check runs on the real path).
- End to end: the demo suite above loads its config through `AppConfig.of(type, map)` with the check in place.
- Round-1 fixes (R1-3): `AppConfigEnvironmentSpec` (now 4) also refuses through the Map overload `App.run` uses,
  and through `funktorApp<...>(kontainers = { error("not reached") }).run(arrayOf("-port=0",
  "-P:ktor.deployment.environment=${ENV}"))`: `App.run` throws `ConfigError` before any kontainer is built
  (`-port=0` because Ktor's `CommandLineConfig` wants a port before the config is typed).
  - mutation-checked: check moved from `of(type, Map)` into `of(type, Config)` → red (core 800 tests, 2 failures:
    the Map overload and the `App.run` tests)
- Round-1 green: `:funktor:core:jvmTest` 800 / 0 / 0 (2 skipped); `:funktor:testing:jvmTest` 2 / 0 / 0.
  `:funktor-demo:server:test` NOT green: 23 tests, 22 failures, every one `ensureRepositories failed` for the
  Mongo-backed `funktorconf_*` repos or a follow-on Arango 1210 from the uncleared run; the local MongoDB is down
  (connection refused on 27017) and this session cannot start it. Needs a rerun with Mongo up; the earlier run
  (57 / 0 / 0) predates only the `AppSpec` check and the `internal` change.

### Proposed CHANGELOG

- Breaking: funktor-core: environment classification fails closed. Only `dev`, `test`, `qa`, `qa-<name>` and
  `qa<digits>` are development; every other name (`staging`, `prd`, `local`, `ci`, a typo) is production: no stack
  traces in error answers, no failed auth rules in 401s, no fixtures. (ULTRA-00052)
- Breaking: funktor-core: `KtorConfig.isProduction` is now `!isDevelopment` and `isNotProduction` equals
  `isDevelopment`: app code that turns on real side effects (payments, mail, push, webhooks) with `isProduction`, or
  sandboxes them with `isNotProduction`, now does the production thing on `staging`, `local`, `ci` and any unknown
  name. Audit those reads. (ULTRA-00052)
- Breaking: funktor-core: a blank `ktor.deployment.environment`, or one holding an unresolved `${...}`, refuses to
  start when the config is loaded (`App.run`, `TestBed`, `AppConfig.of(type, config)`) with a `ConfigError`. A
  `KtorConfig` built in code is not checked and counts as production. (ULTRA-00052)

### Docs statements

- Missing on the docs pages, to add in the docs follow-up: the environment allow-list (`dev`, `test`, `qa`,
  `qa-<name>`, `qa<digits>`, any case; every other name is production) and the refuse-to-start rule (a blank
  `ktor.deployment.environment` or an unresolved `${...}` stops `App.run` with a `ConfigError`).
- `docs-site/src/pages/ultra/funktor/core.astro:84-86` lists `fixtures:install` and `fixtures:list` as built-in
  commands without saying they exist only on `dev`, `test` and `qa*` (from ULTRA-00056).
- `docs-site/src/pages/ultra/funktor/core.astro:129-130`, the fixtures Aside: "never in production" stays true but
  should name the allow-list, `qa` included ("Fixtures are for dev/test" leaves out `qa`).
- No page or LLM mirror names `isProduction`, `isNotProduction` or `isDevelopment`.

### Review ledger

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | ULTRA-00052 Proposed CHANGELOG; `KtorConfig.kt:45-47` | The CHANGELOG names only the restrictive effects; app code that turns real side effects on with `isProduction` (or sandboxes them with `isNotProduction`) now does the production thing on `staging`, `local`, `ci` and any unknown name | FIXED | Breaking entry added to the Proposed CHANGELOG, in the reviewer's words |
| 1 | MINOR | ULTRA-00052 Proposed CHANGELOG | The refusal line should say where it applies: when the config is loaded (`App.run`, `TestBed`, `AppConfig.of(type, config)`); a `KtorConfig` built in code is not checked and counts as production | FIXED | Refusal line reworded |
| 1 | MINOR | `AppConfigEnvironmentSpec.kt` | Mutant "move the check from `of(type, Map)` into `of(type, Config)`" survives: no test goes through the Map overload `App.run` uses | FIXED | Map-overload test and an `App.run` test added; that mutant now RED (2 failures) |
| 1 | MINOR | `KtorConfig.kt` `requireValidEnvironment` | Should be `internal` | FIXED | `internal fun requireValidEnvironment()` |
| 1 | MINOR | `funktor/testing/src/jvmMain/kotlin/AppSpec.kt` | `installAllFixturesBeforeSpec` / `installFixturesBeforeSpec` silently do nothing when the installer is the `NullFixtureInstaller`; they should fail the spec loudly | FIXED | `requireFixturesInstallable` in `AppSpec.kt`, `RequireFixturesInstallableSpec`; no-op mutant RED (see ULTRA-00056) |
| 1 | MINOR | `AppConfig.kt` `of(type, Map)`; both tickets' checklists; Docs statements | KDoc line about the `ConfigError`; tick or supersede the Spec and Test-evidence checklists; docs statements gain the allow-list, the refuse-to-start rule, `qa` in the fixtures Aside | FIXED | KDoc added; both tickets' checklists ticked or marked SUPERSEDED; Docs statements extended |
| 2 | none | | Clean round: 0 CRITICAL, 0 MAJOR from all three reviewers | | |
| 2 | MINOR | ULTRA-00056 Proposed CHANGELOG | No line for the `AppSpec` behaviour change | FIXED | Breaking line added (funktor-testing) |
| 2 | MINOR | `funktor/testing/src/jvmMain/kotlin/AppSpec.kt` `requireFixturesInstallable` | The message keys on the installer but blames the environment | FIXED | Reworded: "the bound FixtureInstaller is the NullFixtureInstaller (environment 'X'; ...)" |
| 2 | MINOR | `AppSpec.kt` both fixture listeners | Deleting the `requireFixturesInstallable(...)` call in either listener survives | FIXED | `AppSpecFixtureListenersSpec` runs each listener on an AppSpec bound to the Null installer; both deletions RED |

## Review record (filled by /feature-review)

| Reviewer | Verdict | Confirmed findings |
|---|---|---|
| 1. Implementation & code style | | |
| 2. Domain expert | | |
| 3. Security | | |

Fixes applied: ...

**Red-team follow-up**: ULTRA-00058 (redteam error disclosure)

## Maintainer decisions (2026-12-09)

- An unknown environment name counts as production (fails closed, like staging since ULTRA-00225). A blank value or an unresolved `${...}` refuses to start.

## History

- 2026-10-21: numbered ULTRA-00052 (was `docs/tasks/20260720-env-classification-allowlist.md`).
- 2026-11-10: `isQa` tightened to `qa(-[a-z0-9-]+|[0-9]+)?`, any case (maintainer decision in ULTRA-00225).
- 2026-12-09: implemented on wt/routes with ULTRA-00056 (fail-closed classification, refuse-to-start check in `AppConfig.of`); IN REVIEW.
- 2026-12-09: gate round 1 (1 MAJOR, 5 MINOR) fixed on wt/routes; see Review ledger.
- 2026-12-09: gate round 2 clean; MINOR batch done (ledger above).
- 2026-12-09: full runs with MongoDB up (items 1 to 3): funktor-all 701 / 0 / 0, funktor-demo server 57 / 0 / 0 (fixtures through `AppSpec` on the real path), core 800 / 0 / 0, rest 138 / 0 / 0, testing 4 / 0 / 0, codegen 331 / 0 / 0.
- 2026-12-09: DONE.
- 2026-12-09: merged to master (6f293441d), CHANGELOG entry written, archived. DOCS follow-up: proposed to the maintainer (a new ticket only after asking).
