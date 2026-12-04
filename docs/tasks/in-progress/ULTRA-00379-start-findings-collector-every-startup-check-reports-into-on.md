# ULTRA-00379: Start-findings collector: every startup check reports into one service, one gate stops the start

> **Status (2026-12-04): IN PROGRESS.**
>
> **Part of:** ULTRA-00251 (Epic: Funktor framework (boot, requests, messaging, cluster))

## Why this exists

A Funktor app start hook stops the start only when it throws `AppStartException`
(`funktor/core/src/jvmMain/kotlin/lifecycle/AppLifeCycleBuilder.kt`); anything else is logged and the app starts. Found
twice on 2026-12-02: ULTRA-00136's session start check never stopped an app until it was wrapped, and the duplicate-realm
check (`AuthSystemAppHooks.validateRealms`, an `AuthError`) still does not (ULTRA-00136 delta review, D2). Each check
also stops at its first problem, so an operator fixes one, redeploys and meets the next.

The maintainer (2026-12-02): "It would be nice if the startup checks could all contribute to a set shared findings.
Probably a stateful service. And after all hooks are run this service checks if there is anything preventing the app to
start. Why? So the user can see all issues at once and we would have a single place coupled to the App start
exception." Then "New ticket after merges (Recommended)": build it after ULTRA-00136, 00373 and 00376 merge.

## Design (agreed in principle, 2026-12-02)

- A stateful start-findings service (kontainer singleton for the app's life): `error(source, message)`,
  `warning(source, message)`; messages carry names, never stored values (ULTRA-00300).
- Checks only report; they never throw for a finding.
- One gate runs after all `OnAppStarting` hooks and before anything serves or works (servers, workers,
  `OnAppStarted`): it throws ONE `AppStartException` listing every error; warnings are logged once in a summary.
- A hook with side effects (e.g. ensuring repositories) may ask whether blocking findings exist so far and skip its work.

## Re-confirmed (maintainer, 2026-12-04)

Build as described:

1. A start-findings service in funktor core (kontainer singleton): `error(source, message)`, `warning(source, message)`;
   messages carry names, never stored values.
2. One gate after all `OnAppStarting` hooks, before servers, workers and `OnAppStarted`: one `AppStartException`
   listing every error; warnings logged once in a summary.
3. A hook that throws `AppStartException` itself still stops the start (apps' own hooks keep working).
4. Moved onto it: repository hook check (ULTRA-00103), session store check (ULTRA-00136), duplicate realm
   (ULTRA-00136 D2), repository ensure failures (ULTRA-00373), and the checks that throw today:
   `InsightsEnvironmentCheck`, `CollectorKeyUniquenessCheck`, route validation (`ValidateRoutesOnAppStarting`,
   `RouteBootCheck`). Every other start hook is audited: reports a finding or is documented as log-only on purpose.
5. Ensuring repositories skips its writes when errors already exist.
6. Standard review gate.

## The work

- The service and the gate in funktor core; lifecycle ordering pinned.
- Move onto it: the repository hook check (ULTRA-00103), the session start check (ULTRA-00136), the duplicate-realm check
  (ULTRA-00136 D2, moved here), repository ensure failures (ULTRA-00373), and an audit of every other app start hook in
  the repo (each either reports a finding or is documented as log-only on purpose).

## Acceptance

- [ ] An e2e app with several problems at once (duplicate realm, no session store, a repo missing its hook, an
      unreachable repository) fails to start with one AppStartException naming all of them. RED first.
- [ ] Each moved check has its own e2e (the app does not start; a warning-only finding starts).
- [ ] Docs: the start-up checks and how an app adds its own.

## History

- 2026-12-03: created.
- 2026-12-04: plan re-confirmed by the maintainer; IN PROGRESS on wt/start-findings.
- 2026-12-04: IN PROGRESS.
