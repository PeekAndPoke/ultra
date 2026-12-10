# ULTRA-00388: DOCS: environment classes, fixtures gate, forCall estimate, Content-Type rule (routes items 1 to 3)

> **Status (2026-12-10): DONE.**

## Why this exists

DOCS follow-up for routes items 1 to 3 (maintainer, 2026-12-10: "One DOCS ticket", done by the coordinator). Each
changed public behaviour that docs-site and the LLM mirrors do not describe yet:

- ULTRA-00052: environment classification fails closed (only dev, test, qa, qa-<name>, qa<digits> are development;
  `isProduction` is `!isDevelopment`; a blank or unresolved environment refuses to start).
- ULTRA-00056: fixtures install only on development environments; `installFixturesBeforeSpec` fails elsewhere.
- ULTRA-00229: `forCall` estimates Partial unless given `estimateFn`.
- ULTRA-00299: every request except GET, HEAD and OPTIONS must declare `Content-Type: application/json` (415);
  deploy order for regenerated TS SDKs; CORS `allowHeader(ContentType)`.

## Decide before implementing

## The work

Pages: the funktor config/environment, fixtures, auth/ACL and funktor-rest pages under `docs-site/src/pages/` plus
their mirrors in `docs-site/src/data/llms/` (never `docs-site/public/`). Compact beats comprehensive. Read the archived
tickets for the exact behaviour.

## Implementation notes

Written against master (code of ULTRA-00052, 00056, 00229, 00299 merged in 6f293441d), on master.

- ULTRA-00052, `docs-site/src/pages/ultra/funktor/core.astro` Configuration: the allow-list (`dev`, `test`, `qa`,
  `qa-<name>`, `qa<digits>`, any case), `isProduction` is `!isDevelopment`, side effects gated on it, the refusal of a
  blank or unresolved environment (`ConfigError` when the config is loaded; a `KtorConfig` built in code is not
  checked). Deliberately NOT stated: what production changes beyond that (stack traces, failed auth rules in 401s),
  which ULTRA-00053 changes.
- ULTRA-00056: `core.astro` CLI paragraph (`fixtures:*` only on development environments) and the fixtures Aside
  (`dev`, `test`, `qa*`; elsewhere a no-op installer and no commands); `testing.astro` Fixtures in tests (the spec
  fails elsewhere).
- ULTRA-00229: `auth.astro` API access matrix: `forCall` estimates `Partial` unless given an `estimateFn`; a
  caller-only rule passes `estimateFn = { ApiAccessLevel.Granted }`. The two sentences that said the opposite are
  rewritten, not amended.
- ULTRA-00299: `rest.astro` new section "Request content type" (the rule, why, no opt-out for form posts, which
  clients send it) and an Aside (TS SDK deploy order, CORS `allowHeader(HttpHeaders.ContentType)`).
- Mirror `docs-site/src/data/llms/funktor.md`: "Environments and fixtures" after App start, "Request content type" in
  the REST Module, the two ACL paragraphs rewritten. No new page, so `llms.txt` is unchanged.

## Acceptance

- [x] Each of the four behaviours is stated on its page and in the mirror, matching the code (`KtorConfig.kt`,
      `fixtures_module.kt`, `SimpleFixtureInstaller.kt`, `AppSpec.kt` `requireFixturesInstallable`,
      `AuthRuleBuilder.kt` `forCall`, the CHANGELOG Unreleased entries).
- [x] The docs-site build passes: `pnpm run build` in `docs-site/`, 119 pages, no errors; the rendered pages and
      `dist/llms/funktor.md` carry the new text.

## History

- 2026-12-10: created.
- 2026-12-10: written on master (track kraft-msg implementer); DONE-ready, for the coordinator to move.
- 2026-12-10: DONE.
