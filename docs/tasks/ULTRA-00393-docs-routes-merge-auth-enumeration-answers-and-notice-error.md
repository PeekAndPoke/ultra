# ULTRA-00393: DOCS: routes merge (auth enumeration answers and notice, error ids and HasClientMessage, org isolation boot check and lint)

> **Status (2026-12-10): DESIGNED.**

## Why this exists

The routes track merged into master on 2026-12-10 (`0390aaf88`) and changed public behaviour and API. The docs site
and the LLM mirrors (`docs-site/src/pages/ultra/*`, `docs-site/src/data/llms/*.md`, moved together) must say what the
code now does. Written against settled code: every ticket below passed its review gate.

## The work

Each ticket's Docs section (in `docs/tasks-archive/2026-12/`) and its CHANGELOG entry (CHANGELOG.md, Unreleased) name
the statements to add or fix.

- ULTRA-00051: public auth routes answer fixed texts; sign-up answers 200 for every address, an active account's owner
  gets a throttled notice (`sendSignUpAttemptEmail`, `signUpAttempt` template); `AuthError` codes; `createForSignup`
  should refuse only with `notSupported()`; mails never fail the request. Known window: an owner's cancel between two
  probes (closed by ULTRA-00391).
- ULTRA-00053/55: error ids on 400/404/500 (`Error-Id:` in the log), `HasClientMessage`, stack traces and failed auth
  rules for superusers only, parameter 400 texts, body 400 texts, `ApiResponse.errorId` and the client deploy order.
- ULTRA-00094 item 2: the boot check forces `OrgAwareParam` when the resolving repository can return an `OrgAware`
  row; routes from biggest to finest (`/org/{org}/invoice/{invoice}`) with `ConsistentParam`; the start warning for
  entities that look org-owned; without the saas module nothing is checked. Under `OrgAwareParam` an own-org row of
  another type passes the guard (the handler's `ConsistentParam` must check types fit).

## Acceptance

- Every statement above is on the page and in the mirror, checked against the code on master; compact.
- docs-site build green; no em or en dashes added.

## History

- 2026-12-10: created at the routes merge (maintainer: one DOCS ticket per merge).
