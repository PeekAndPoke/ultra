# ULTRA-00390: funktor-rest: insights head server and url only for superusers

> **Status (2026-12-10): DESIGNED.** 
>
> **Part of:** ULTRA-00250 (Epic: Route auth and error disclosure)

## Why this exists

Every API answer, anonymous error answers included, carries an insights head with the server's hostname
(`InetAddress.getLocalHost().hostName`, `NetworkUtils.kt`) and the full request URL with port
(`funktor/rest/src/jvmMain/kotlin/respond.kt`, `enrichApiResponseWithInsights`). A pod or host name helps an attacker
map the cluster. Red-team scenario 35 in ULTRA-00161; confirmed by the ULTRA-00053 gate (security S5).

## Maintainer decisions (2026-12-10)

- "Superuser only": the insights head's `server` and `url` fields go only to a superuser caller, by the same check
  as the stack trace (`ApiStatusPages.exposesDiagnostics`, disclosure model C of ULTRA-00055). Every other caller
  gets neither.

## Decide before implementing

## The work

## Acceptance

## History

- 2026-12-10: created.
