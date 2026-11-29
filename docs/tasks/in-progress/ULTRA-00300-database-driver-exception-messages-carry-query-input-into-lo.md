# ULTRA-00300: Database driver exception messages carry query input into logs and insights

> **Status (2026-11-29): IN PROGRESS.** The maintainer, 2026-11-10: "keep a ticket for that, we need to review the security implications". Step one is that review; the fix is decided after it.
>
> **Part of:** ULTRA-00253 (Epic: Insights)

**Plan:** none. Found in ULTRA-00228 (insights minors and follow-ups), where it was the one open question.
**Security-critical:** yes (secret disclosure). Red team: a scenario in ULTRA-00161 once the review names the paths.

## Why this exists

ULTRA-00228 made Monko's query printer bind a document keyed by a password hash as one value, so the query text in an
insights record no longer shows the hash. The driver does not do the same for its own errors. When Mongo rejects a
query, for example `unknown operator: $2b$10$…` for a hash used as a key, the exception message quotes that input.
If the app lets the exception escape:
- the app's error log writes the message, and the stack trace outside production;
- the insights `log` slice records the formatted log line (`collectors/LogCollector.kt`, `LogAppender.format`);
- outside production the error answer carries the stack trace (`ApiStatusPages.errorDetail`, `funktor/rest`).

The same may hold for ArangoDB (an AQL error quoting a bind value) and for other drivers.

## Decide before implementing (the security review)

- [ ] Which paths carry a driver exception message: the app log, the insights `log` slice, the error answer, the
      logging module's persisted log (`funktor/logging`, Karango or Monko backed), and anything else. Production and
      development separately: in production insights is off (ULTRA-00225), but the app log is not.
- [ ] Which inputs reach a driver message in practice: Mongo's `unknown operator`, a duplicate-key error (it quotes
      the key value, so a unique index on a token hash or an email would print it), AQL parse and bind errors.
- [ ] Who can trigger it: an anonymous caller who controls the input (a lookup by a hash it supplies) is worse than a
      superuser.
- [ ] Then pick: catch-and-rewrap at the repository boundary, a redacting log formatter for known driver exceptions,
      or treat the log as sensitive and keep it out of insights. Record the reason.

## The review (2026-11-29, reviewer-opus-high, read-only, master e7f297d7)

Findings, verified by the coordinator against the code where marked (v):
- **E1, MAJOR (v):** `ultra/slumber/src/jvmMain/kotlin/Awaker.kt:65` puts `Input value: <input.toString(), up to 8192
  chars>` into every `AwakerException` message. A stored document that fails to decode (a removed `_type`, a required
  field missing after a model change) is quoted whole: on `system_auth_records` a password, token or session hash.
  DB reads decode at `karango/core/src/main/kotlin/cursor.kt:60` and `MonkoDriver.kt:494`; nothing catches it;
  `SlumberException` extends `Throwable`. Anonymous trigger: sign-in loads the victim's records before the password
  check (`EmailAndPasswordAuth.kt:360-363`). Exact message depth unconfirmed (experiment C below).
- **Where it goes:** `call.logInternalError(cause)` (`funktor/core/src/jvmMain/kotlin/error_logging.kt:58-75`) in every
  environment: the app log with trace (SLF4J, logback adds `%ex`), the persisted log (`KarangoLogAppender.kt:25`,
  `MonkoLogAppender.kt:26`, superuser-readable via `LoggingApi.kt:13`, Monko TTL ineffective: `expiresAt` is a Long),
  the insights `log` slice outside production (off in production, ULTRA-00225), and the error answer:
  `ApiStatusPages.kt:43-47` (v) gives the full trace on every non-production host; `isProduction` is a deny-list
  `live/prod/production` (`KtorConfig.kt:42`, v), tracked as ULTRA-00052.
- **Driver texts, MINOR:** `KarangoQueryException` (`KarangoDriver.kt:143-150`, v) carries the server message and the
  query text (placeholders under the DSL, bind NAMES only) and chains the `ArangoDBException`. Monko lets
  `MongoWriteException` / `MongoCommandException` through raw (`MonkoDriver.kt:360-435`, `:489-516`); E11000 quotes the
  key value (an email on a Mongo app with a unique email index). Direct `driver.database` uses bypass MonkoDriver:
  `MonkoAuthRecordsRepo.kt:147,169,216,223`, `MonkoBackgroundJobsQueueRepo.kt:84-102`. Also MINOR:
  `EmailAndPasswordAuth.kt:415` logs `${e.message}`; `MonkoRepository.kt:70-71` logs an index-build E11000 (a stored
  value, at boot).
- **CLEAN:** vault and response slices (no error, no body), production 500 answers carry no detail, sign-up race drops
  the cause, slumberer errors carry no value, no unique index over a token or password hash exists in the repo.
- **Experiments:** A (mongosh: E11000 and `unknown operator` text), B (arangosh: does 1210 quote the value or the
  `_key`?), C (a karango spec: awake a raw auth record with `_type` removed, print the message).

## Decided (maintainer, 2026-11-29)

**"Sanitise at the boundary (Recommended)":**
- Codec: the `AwakerException` message keeps path, root type and input type, but no input value; the value stays on
  the exception as a property (`input`) for code that wants it.
- Karango: `KarangoQueryException` keeps `errorNum` / `responseCode` as fields, drops the server text from its message
  and no longer chains the `ArangoDBException` as `cause`; the callers reading `e.cause` move to the fields
  (`KarangoAuthRecordsRepo.kt:243`, `KarangoBackgroundJobsQueueRepo.kt:142-151`, `EntityRepository.kt:365`).
- Monko: MonkoDriver's write and find methods wrap driver errors the same way (keep the error `code`, e.g. for
  `MonkoBackgroundJobsQueueRepo.kt:141`); the direct `driver.database` uses go through the driver.
- E2e: an E11000 on Mongo and a decode failure on both backends leave no trace of the input in the app log capture,
  the insights record and the error answer. Mutation-checked.
- Not in scope: a redacting formatter; ULTRA-00052 (its own ticket); the Monko persisted-log TTL (to be asked).

## The work

Built on `wt/driver-errors`.

## Acceptance

- [ ] E2e: a query that the driver rejects with the input in its message leaves no trace of that input in the app
      log capture, the insights record, or the error answer, on both backends where both apply.
- [ ] Mutation-checked.

## History

- 2026-11-10: created.
- 2026-11-29: security review done (read-only); fix decided by the maintainer: sanitise at the boundary.
- 2026-11-29: IN PROGRESS.
