# ULTRA-00388: DOCS: environment classes, fixtures gate, forCall estimate, Content-Type rule (routes items 1 to 3)

> **Status (2026-12-10): DESIGNED.** 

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

## Acceptance

- [ ] Each of the four behaviours is stated on its page and in the mirror, matching the code.
- [ ] The docs-site build passes.

## History

- 2026-12-10: created.
