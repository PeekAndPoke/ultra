# ULTRA-00300: Database driver exception messages carry query input into logs and insights

> **Status (2026-11-29): DONE.** Strict gate CLEAN in round 1 and round 2 (reviewer-fable-medium, two charters); merged into master (6600e25d); full suite on the branch 20 153 tests, 0 failures. `wt/driver-errors`, tests first and mutation-checked. Next: the review gate.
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

- [x] Which paths carry a driver exception message: the app log, the insights `log` slice, the error answer, the
      logging module's persisted log (`funktor/logging`, Karango or Monko backed), and anything else. Production and
      development separately: in production insights is off (ULTRA-00225), but the app log is not.
- [x] Which inputs reach a driver message in practice: Mongo's `unknown operator`, a duplicate-key error (it quotes
      the key value, so a unique index on a token hash or an email would print it), AQL parse and bind errors.
- [x] Who can trigger it: an anonymous caller who controls the input (a lookup by a hash it supplies) is worse than a
      superuser.
- [x] Then pick: catch-and-rewrap at the repository boundary, a redacting log formatter for known driver exceptions,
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

### Implementation notes

- **Codec.** `ultra/slumber/src/jvmMain/kotlin/Awaker.kt:63-73`: the `Input value:` line is gone; the message keeps the
  path, `Root Type`, `Input type` and the tracking log. `AwakerException.input` keeps the value
  (`ultra/slumber/src/jvmMain/kotlin/exceptions.kt:22`). Slumberer side confirmed CLEAN (`Slumberer.kt:43-46`: path
  only). The tracking log lines (`DataClassAwaker.kt:137`) carry type and parameter names and the path, no values.
  Residual, kept by the decision ("keeps path"): a MAP KEY is part of the path (`MapAwaker.kt:64-65`, also
  `MapSlumberer.kt:21-22`), so a map keyed by a secret still prints that key; the TODO there is corrected.
  `SlumberRestCodec.kt:107-140` comments and `SlumberRestCodecSpec` updated: the non-production trace of a rejected
  body no longer carries the input either (the spec asserted it did).
- **Karango.** `karango/core/src/main/kotlin/exceptions.kt:20-53`: `KarangoQueryException(query, errorNum,
  responseCode, message)`, no cause; `KarangoQueryException.of(query, error)` builds it. Message: `Error while querying
  (errorNum N, responseCode R):` + the AQL + `with params [names]`. The AQL is shown only when the DSL printed it
  (`queryLanguage == aql`, the rule `VaultCollector` already trusts); raw AQL (`aql-raw`, `AqlTypedQuery.of`) is
  replaced by `<raw AQL, not shown: it may hold literal values>`. No errorNum (connection failure): the root cause's
  class name. Raised at `KarangoDriver.kt:144` and at the lock heartbeat, which bypasses the driver
  (`KarangoGlobalLocksRepo.kt:66-72`). Callers moved to the field: `EntityRepository.kt:360` (1202),
  `KarangoAuthRecordsRepo.kt:242` (1200), `KarangoBackgroundJobsQueueRepo.kt:142-146` (1210, now catches
  `KarangoQueryException` instead of `Throwable`), `KarangoGlobalLocksRepo.kt:117-119` (1200, not in the review's
  list), tests `E2E-Crud-RemoveErrors-Spec`, `E2E-Crud-Insert-Spec` (asserted the server text, now asserts it is gone).
- **Monko.** New `monko/core/src/main/kotlin/exceptions.kt`: `MonkoException : RuntimeException` (as the Mongo errors it
  stands in for, so a `catch (e: Exception)` such as `OrgsStorage.kt:52` behaves as before) and
  `MonkoQueryException(collection, operation, code)` with `category` (`ErrorCategory.fromErrorCode`). Message: `MongoDB
  failed <op> on '<collection>' (<driver exception class>, code N, CATEGORY)`, no cause. `MonkoDriver.sanitisingErrors`
  (`MonkoDriver.kt:333`) wraps insertOne, replaceOne, deleteOne, deleteMany, updateMany, removeAll and the whole find
  (query, count, explain; `:459`). Index management (createIndex, dropIndex, listIndexes) is not wrapped:
  `MonkoIndexBuilder.kt:117` catches `MongoCommandException` from it. The direct `driver.database` uses are WRAPPED in
  `driver.sanitisingErrors`, not routed through new driver methods (routing would need a driver method per Mongo call:
  findOneAndUpdate, updateOne, a projected find): `MonkoAuthRecordsRepo.kt:164,179,216,225`,
  `MonkoBackgroundJobsQueueRepo.kt:102`, and beyond the review's list `MonkoRandomCacheRepository.kt:96` and
  `MonkoGlobalLocksRepo.kt:61,75,91`. `MonkoRepository.getStats` (`collStats`) left as is: no value in its errors.
  Dedupe catch moved: `MonkoBackgroundJobsQueueRepo.kt:138-141` catches `MonkoQueryException`, `e.code == 11000`. No
  other `11000` / `DUPLICATE_KEY` / `MongoWriteException` catch exists repo-wide (funktor and funktor-demo included).
- **MINORs.** `MonkoRepository.kt:71-76` logs the index-build error's class and code, not its text (A6 below).
  `EmailAndPasswordAuth.kt:415` logs `${e.message}`: CLEAN now, every store error it can see is one of the sanitised
  types. Karango's index logs: see the round 1 MINOR batch below.
- **Docs.** `docs-site/src/pages/ultra/slumber/error-handling.astro`, `karango/repositories.astro` ("Query errors"),
  `monko/repositories.astro` ("Errors") and the mirrors `docs-site/src/data/llms/{slumber,karango,monko}.md`. The
  slumber example no longer prints `e.input`. Site built clean (119 pages).

### Round 1 MINOR batch (gate round 1 CLEAN, 0 CRITICAL / 0 MAJOR; applied 2026-11-29)

- **Karango index logs.** `EntityRepository.kt:203-213` logs `ErrNum` and `ResponseCode` only, no `errorMessage`;
  `:244-247` (index delete) logs the exception class, `ErrNum` and `ResponseCode` instead of `e.message`. Pinned by B4.
- **Later cursor batches.** `cursor.kt:71-78` wraps `nextBatch()` in `KarangoQueryException.of(query, e)`. Arango
  does defer the work of a streaming query: B5 (`stream(true)`, batch size 1, a `FOR ... INSERT` whose third document
  hits a unique index) returned its first batch, and batch three failed with the raw text quoting the `_key`.
- **Monko client-side errors** (experiments, unchanged code): the BSON encoder and the replace validator reach the
  caller raw and quote the input, so `sanitisingErrors` (`MonkoDriver.kt:339-358`) now also catches
  `org.bson.BSONException`, and an `IllegalArgumentException` only with `fieldNameChecks = true`, set where the block
  is the driver call alone: `MonkoDriver.replaceOne` (`:426-432`) and `MonkoAuthRecordsRepo.replaceIfClaimedBy`
  (`:216-222`; filter and options built before the block). `MonkoQueryException.of` takes any `RuntimeException`;
  `code` is `MonkoQueryException.NO_CODE` (-1) when the error has none. Observed texts:
  - A7 find, regex with a NUL: `org.bson.BsonSerializationException: BSON cstring '<secret>?' is not valid because it
    contains a null character at index 61`.
  - A8 insert, field name with a NUL: the same text.
  - A11 replace, a value keyed by a hash at the top level: `java.lang.IllegalArgumentException: Field names in a
    replacement document can not start with '$' but '$2b$10$<hash>' does`.
  - Insert of a document with a top-level `$2b$10$...` key: **accepted**, no error (Mongo 8.2.1, driver 5.13.0). Case
    dropped.
  - Update document keyed by a hash, no operator (A10): reaches the server, `MongoWriteException` code 9, already
    sanitised; the driver's update validator did not fire.
  - After: `MonkoQueryException: MongoDB failed find on '...' (BsonSerializationException, code -1, UNCATEGORIZED)`,
    `... replaceOne ... (IllegalArgumentException, code -1, UNCATEGORIZED)`.
- **E2e persisted log.** `DriverErrorsLeakE2eSpec` now reads both persisted stores (Karango `driver_errors_ka_logs`
  via `useKarango(repoName)`, Monko `driver_errors_mo_logs` via a `MonkoLogAppender` and `MonkoLogRepository` in the
  blueprint), takes the ids of the entries about the path before the request, and asserts on the new entries only,
  per store. Shown it can fail: with both appenders' `repo.tryInsert(entry)` removed (P1), 6 of 6 cases RED ("an entry
  of THIS request" empty on both stores); with the same mutant and the before-filter removed (P2, the old check), 6 of
  6 GREEN on the stale entries of earlier runs, which is the vacuity the gate found.
- **Tests.** `E2E-Crud-ErrorMessages-Spec` B1 compares with the literal message (the DSL text INSERT @v_1 INTO
  test-persons RETURN NEW, then `with params [v_1]`). `MonkoDriverErrorMessagesSpec` A4 and A5 assert `operation` and `code`. New: B4, B5, A7, A8,
  A10, A11, and "an argument check of our own inside a wrapped block is not swallowed".
- **RED before the batch's fixes:** B4 and B5 (karango, 2 of 5 in the spec), A7, A8, A11 (monko).
- **Mutants** (cp backup, restored, cmp identical): N1 cursor batch unwrapped: karango 1 (B5). N2 `errorMessage` back
  in the index warning: karango 1 (B4). N3 BSONException not caught: monko 2 (A7, A8). N4 validator IAE not caught:
  monko 1 (A11). N5 IAE always caught: monko 1 (own argument check). Not mutation-checked: the index-delete log
  (`EntityRepository.kt:244-247`; a failing index delete cannot be provoked) and `fieldNameChecks` in
  `MonkoAuthRecordsRepo` (an `AuthRecord`'s top-level fields are property names, never a `$` key).
- **Docs.** Karango "Query errors" names the streaming case; Monko "Errors" names `NO_CODE`. Pages and mirrors, site
  built clean (119 pages).
- **Suites:** see the one table under Test evidence.
- **Notes, not changed:**
  - The explain failure string (`ArangoDbRequestUtils.kt:40-42`, `"ERROR: ${e.stackTraceToString()}"`) still lands raw
    in the insights vault slice for a parse-time failure. The vault slice carries values by decision (ULTRA-00171);
    repositories that withhold values never explain.
  - `RefCodec.kt:48` (`Referenced entity not found: $data`) and `Database.kt:135` (`No repository with name ...`, a
    collection taken from an id) quote a stored id string: the same class as the `_key` residual.
  - `MonkoQueryException` drops the driver's error labels (e.g. `TransientTransactionError`) and the driver exception
    object (only its class name stays in the message). A `labels` or `driverError` field would carry no value;
    deferred, nothing in the repo retries on labels.
  - Pre-existing in `cursor.kt:101-111`: a first collection of `asFlow()` that fails leaves a partial buffer and
    `loaded = false`, so a second `asFlow()` re-reads into the same buffer. No ticket unless asked.
  - **Open question for the maintainer:** the map key in the awaker path (`MapAwaker.kt:61-65`, also `MapSlumberer`):
    the decision keeps the path, so a stored map keyed by a secret prints that key. Keep, or drop map keys from the
    path?

### Experiments (RED evidence, unchanged code, 2026-11-29, worktree databases)

Run as specs, since mongosh and arangosh are not reachable from this account; the specs stay as regression tests.
Values are per-JVM UUIDs.
- **A (Mongo 8.2.1)**, `MonkoDriverErrorMessagesSpec`:
  - A1 insert E11000: `com.mongodb.MongoWriteException: Write operation error on MongoDB server localhost:27017. Write
    error: WriteError{code=11000, message='E11000 duplicate key error collection: <db>.monko_driver_error_messages_spec
    index: unique-email dup key: { email: "monko-secret-<uuid>@example.com" }', details={}}.`
  - A2 save (replaceOne) E11000: the same, prefixed `Plan executor error during update :: caused by ::`.
  - A3 find, hash as operator: `com.mongodb.MongoQueryException: Command execution failed on MongoDB server with error 2
    (BadValue): 'unknown operator: $2b$10$<hash>' on server localhost:27017. The full response is {"ok": 0.0,
    "errmsg": "unknown operator: $2b$10$<hash>", "code": 2, "codeName": "BadValue"}`.
  - A4 deleteMany, A5 updateMany: `MongoWriteException ... WriteError{code=2, message='unknown operator:
    $2b$10$<hash>'}`.
  - A6 unique index build over stored duplicates, the `MonkoRepository` warning: `Failed to create index unique-email on
    monko_driver_error_messages_spec: Write failed with error code 11000 and error message 'Index build failed: ... ::
    caused by :: E11000 duplicate key error collection: ... dup key: { email: "monko-secret-<uuid>@example.com" }'`.
- **B (ArangoDB, Java driver 7.28.0)**, `E2E-Crud-ErrorMessages-Spec`:
  - B1 duplicate `_key`: `KarangoQueryException: Error while querying 'Response: 409, Error: 1210 - AQL: unique
    constraint violated - in index primary of type primary over '_key'; conflicting key: karango-secret-<uuid> [node #3:
    InsertNode] ...'` plus `Caused by: com.arangodb.ArangoDBException:` the same text, twice. **1210 quotes the
    `_key`**, so a key that is a secret leaks.
  - B2 duplicate VALUE under a unique persistent index: `... in index unique-name of type persistent over 'name';
    conflicting key: 90660185 ...`: **the `_key` of the existing document, not the value**. This case did not leak.
  - B3 parse error in raw AQL: `Error while querying 'Response: 400, Error: 1501 - syntax error, unexpected end of query
    string near 'RETURN' at position 1:96':` followed by the raw query text, the literal included.
- **C (Slumber)**, `AwakerErrorReportingSpec`: C1 missing field: `Value at path 'root' must not be null / Root Type:
  ...Simple / Input type: java.util.Collections.SingletonMap / Input value: {token=awaker-secret-$2b$10$...}`; C2 a
  sealed record with `_type` removed: `... Input value: {ownerId=users/1, token=awaker-secret-...}`. The same through a
  real endpoint on both backends: the e2e below.
- Side finding, out of scope: without a logback config (tests) the Mongo and Arango drivers log every command at DEBUG,
  values included. `funktor-demo/server/src/main/resources/logback.xml` runs root at INFO and `com.arangodb` at INFO.

### After the fix

`AwakerException: Value at path 'root' must not be null / Root Type: ... / Input type: java.util.LinkedHashMap`;
`KarangoQueryException: Error while querying (errorNum 1210, responseCode 409):` then the DSL text (`INSERT @v_1 INTO
test-persons RETURN NEW`) and `with params [v_1]`; raw: `(errorNum 1501, responseCode 400): <raw AQL, not shown: it may hold literal values>`;
`MonkoQueryException: MongoDB failed insertOne on 'monko_driver_error_messages_spec' (MongoWriteException, code 11000,
DUPLICATE_KEY)`, find: `(MongoQueryException, code 2, UNCATEGORIZED)`; index log: `Failed to create index unique-email
on monko_driver_error_messages_spec: DuplicateKeyException, code 11000`.

### Test evidence

- E2e `funktor/all/src/jvmTest/kotlin/DriverErrorsLeakE2eSpec.kt`: its own app (insights recording on the `insights.*`
  host, persisted log on both stores, Karango and Monko, new entries only since the round 1 batch; its own depot), `matrixTest2d` over {KARANGO, MONKO} x {DUPLICATE_KEY, MISSING_TYPE,
  MISSING_FIELD}. DUPLICATE_KEY: Karango a second insert under a secret `_key` (1210), Monko the secret email twice
  under a unique index (E11000). MISSING_*: a raw auth record (`AuthRecord.Password`, token = the secret) with `_type`
  or `ownerId` removed, read through `findById` in a handler. Per case, softly: the error answer (non-production, with
  the trace), the app log (a capturing `LogAppender`, formatted as an appender writes it), the insights record (the
  served record, log slice included) and the persisted log carry no trace of the secret; then that the error reached
  each of them (exception class present), so the checks cannot pass vacuously.
- **RED before the fix** (every main source put back to master for one run, restored from a cp backup, cmp clean):
  6 of 6 cases failed, each with `MultiAssertionError: The following 4 assertions failed` (all four sinks leaked).
  Green after: 6 of 6.
- Driver and codec specs, RED on the unchanged code: `AwakerErrorReportingSpec` 2 of 7 failed (C1, C2),
  `E2E-Crud-ErrorMessages-Spec` 2 of 3 (B1, B3; B2 green, see above), `MonkoDriverErrorMessagesSpec` 4 of 4 (A1 to
  A4; A5 and A6 were added with the field assertions, A6 RED through mutant M5).

### Suites on the final tree (counts from the test-results XML, 2026-11-29, after the round 2 batch)

| Module | Specs | Tests | Failures | Errors |
|---|---|---|---|---|
| `:ultra:slumber:jvmTest` | 84 | 1281 | 0 | 0 |
| `:ultra:vault:jvmTest` | 25 | 287 | 0 | 0 |
| `:karango:core:test` | 148 | 1681 | 0 | 0 |
| `:monko:core:test` | 30 | 302 | 0 | 0 |
| `:funktor:auth:jvmTest` | 27 | 322 | 0 | 0 |
| `:funktor:cluster:jvmTest` | 11 | 162 | 0 | 0 |
| `:funktor:insights:jvmTest` | 17 | 119 | 0 | 0 |
| `:funktor:logging:jvmTest` | 2 | 14 | 0 | 0 |
| `:funktor:rest:jvmTest` | 16 | 126 | 0 | 0 |
| `:funktor:all:jvmTest` | 30 | 295 | 0 | 0 |
| `:funktor-demo:server:test` | 9 | 52 | 0 | 0 |

slumber and vault are from the first run (nothing they compile changed since); monko from the round 2 rerun; the rest
from the round 1 batch run. `:karango:core:test` runs with fresh KSP output (the trap below).

### Mutants (each alone on the final tree, cp backup, restored and cmp identical)

| Mutant | RED in |
|---|---|
| M1 `Input value:` back in `Awaker.kt` | slumber 2 failures (C1, C2); e2e 4 of 6 (all MISSING_*) |
| M2 cause chained again in `KarangoQueryException` | karango 3 (B1, B2, B3: `cause` not null); e2e 1 (KARANGO / DUPLICATE_KEY) |
| M3 `sanitisingErrors` body without the catch (Monko wrap removed) | monko 5 (A1 to A5); e2e 1 (MONKO / DUPLICATE_KEY) |
| M4 raw AQL text shown in the message | karango 1 (B3) |
| M5 index-build log with the error text | monko 1 (A6) |
| M6 remove's 1202 read from `e.cause` | karango 5 (RemoveErrors, Remove, RemoveHook specs) |
| M7 Karango dedupe 1210 read from `e.cause` | cluster 2 (`BackgroundJobWithKarangoSpec` dedupe cases) |
| M8 Monko dedupe catching `MongoWriteException` | cluster 2 (`BackgroundJobWithMonkoSpec` dedupe cases) |
| M9 auth 1200 read from `e.cause` | auth 4 (`AuthRecordStorageKarangoSpec` burst cases) |
| M10 lock 1200 via `ArangoDBException` | cluster 2 (`KarangoGlobalLockProviderSpec` contention cases) |

Not mutation-checked: the wraps on the direct Mongo uses (`MonkoAuthRecordsRepo`, `MonkoBackgroundJobsQueueRepo
.claimNextDue`, `MonkoRandomCacheRepository`, `MonkoGlobalLocksRepo`) and the Karango heartbeat wrap. Their filters are
built from typed values and none of their collections has a unique index over a value, so no test can make the server
quote a value there; removing one of these wraps survives every suite.

Trap met on the way, for the testing skill: after an edit to a karango test file, `:karango:core:kspTestKotlin` produced
an incomplete output (9 of 14 generated files) and the build cache stored it; deleting the output restored it from the
cache (`FROM-CACHE`, same compile errors). Fixed by deleting `generated/ksp/test` and `kspCaches/test` and running once
with `--no-build-cache`. The bad entry may still sit in the shared build cache. It came back after the mutant runs
(a change and restore of a karango main file), so it looks like KSP incremental processing, not a one-off.

### Changelog text

```
Breaking
- Karango: KarangoQueryException(query, errorNum, responseCode, message) replaces (query, message, cause). It no longer
  chains the ArangoDBException: read e.errorNum and e.responseCode instead of e.cause. Its message no longer carries
  the server's error text, and raw AQL (AqlTypedQuery.of) is left out of it. Build one with
  KarangoQueryException.of(query, arangoDbException).
- Monko: MonkoDriver's writes and finds throw MonkoQueryException (collection, operation, code, category) instead of
  MongoWriteException, MongoCommandException or MongoQueryException. A catch on a Mongo exception type, e.g. for
  E11000, catches MonkoQueryException and tests e.code == 11000 or e.category == ErrorCategory.DUPLICATE_KEY. Code
  that uses driver.database directly wraps the call in driver.sanitisingErrors(collection, operation) { ... };
  fieldNameChecks = true for a replace call alone. BSON encoding errors (org.bson.BSONException) are thrown as
  MonkoQueryException too, with code MonkoQueryException.NO_CODE.
- Slumber: the AwakerException message no longer contains "Input value: ...". Read e.input for the value.

Security
- A driver or codec error no longer carries a stored or queried value into the app log, the persisted log, the
  insights record or a non-production error answer (ULTRA-00300). Before: a stored record that failed to decode was
  quoted whole (a password hash included), Mongo's E11000 quoted the duplicate value, "unknown operator" quoted a hash
  used as a key, Arango's 1210 quoted a conflicting _key, and a raw AQL parse error quoted the query with its literals.
- Monko: a unique index that cannot be built logs the error class and code, not the duplicate value. Karango: an index
  that cannot be built or deleted logs errorNum and responseCode, not the server text (which quotes a conflicting _key).
- Karango: a later batch of a streaming cursor that fails throws KarangoQueryException too, not the raw
  ArangoDBException with the server text.
- Monko: BSON encoding errors (e.g. a NUL in a regex or a field name) and the driver's refusal of a "$" field name in a
  replacement document no longer quote the input: they are thrown as MonkoQueryException (code NO_CODE).
```

### Proposed red-team scenarios (for ULTRA-00161 or a new ticket; to file)

- An anonymous sign-in against an account whose stored password record fails to decode (field removed by a model
  change, `_type` lost in a migration): does any sink (app log, persisted log, insights, the error answer on a host
  that is not on the production deny-list) show the hash? (E1, `EmailAndPasswordAuth.kt:360-363`.)
- A caller-controlled value that reaches a Mongo filter as a KEY (`$`-prefixed: a hash, `$where`): the error text, the
  insights query text and the explain plan.
- A duplicate-key race on a unique index over a value (email, slug, dedupe key) on either backend: the error and the
  index-build log at boot.
- A map keyed by a secret that fails to decode: the path (kept by the decision) prints the key.
- A raw AQL query (`AqlTypedQuery.of`) with an inlined literal that fails: message, profiler, insights.
- The persisted log as a store of secrets: who reads `LoggingApi` and how long entries live (Monko TTL, out of scope
  here).
- A Mongo or Arango call that bypasses the sanitising wrap (a new direct `driver.database` or `arangoDb` use).

### Out of scope (noted)

- A redacting log formatter (not chosen).
- ULTRA-00052 (`isProduction` deny-list): still decides whether an error answer carries a trace.
- The Monko persisted-log TTL (`expiresAt` is a Long): to be asked.
- Driver DEBUG logging of commands with values (see Experiments).
- Monko index management (createIndex, dropIndex, listIndexes) still throws the raw driver exceptions: index options
  and names, no stored value; the index-build E11000 is logged by its code only. Karango later cursor batches: fixed in
  the round 1 MINOR batch.

## Acceptance

- [x] E2e: a query that the driver rejects with the input in its message leaves no trace of that input in the app
      log capture, the insights record, or the error answer, on both backends where both apply.
      (`DriverErrorsLeakE2eSpec`, plus the persisted log.)
- [x] Mutation-checked (M1 to M10 above).

## History

- 2026-11-10: created.
- 2026-11-29: security review done (read-only); fix decided by the maintainer: sanitise at the boundary.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: implemented on `wt/driver-errors` (codec, Karango, Monko, the MINORs, docs); experiments A, B, C recorded;
  e2e RED before and green after; ten mutants killed. Review gate next.
- 2026-11-29: gate round 1 CLEAN (0 CRITICAL, 0 MAJOR); MINOR batch applied: Karango index logs, later cursor batches,
  Monko BSON and validator errors, the persisted-log check on new entries of both stores, test literals; five more
  mutants killed.
- 2026-11-29: gate round 2 CLEAN (0 CRITICAL, 0 MAJOR); last batch: the Monko docs name `fieldNameChecks`, A8 asserts
  `NO_CODE`, the ticket states the final suites once.
- 2026-11-29: merged into master (6600e25d) after a full suite on the branch (20 153 tests, 0 failures, 4 skipped).
  CHANGELOG written; red-team scenarios filed as ULTRA-00161 49-55. Docs changed in the same branch: no DOCS
  follow-up. Open for the maintainer: the map key in the awaker path; the Monko persisted-log TTL. DONE.
- 2026-11-29: DONE.
