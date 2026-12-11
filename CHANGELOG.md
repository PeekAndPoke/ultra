# Changelog

## Unreleased

### Breaking changes

- `ultra/slumber`, behaviour change (no compile signal): reading `Redacted.PLACEHOLDER` into a `Redacted` now fails
  also where that field, or any field above it, is optional. Before, the optional-parameter fallback absorbed the
  rejection: a config rebuilt from a dump booted with `FunktorConfig`'s defaults (`csrfSecret` "CHANGE_ME",
  `csrfTtlMillis` 0) or an empty `ArangoDbConfig.password`, and a nullable optional `Redacted` became null. Now config
  loading throws `ConfigError`, a REST body is a 400, and a stored document holding the placeholder there can no
  longer be read. Since strict reading (below) no awake failure falls back to a default. `AwakerException` has a new
  constructor parameter `recoverable` (default `true`); code compiled against the old constructor must be recompiled
  (ULTRA-00340).
- `karango/core`: `KarangoQueryException(query, errorNum, responseCode, message)` replaces `(query, message, cause)`.
  It no longer chains the `ArangoDBException`: read `e.errorNum` and `e.responseCode` instead of `e.cause`. Its message
  no longer carries the server's error text, and raw AQL (`AqlTypedQuery.of`) is left out of it. Build one with
  `KarangoQueryException.of(query, arangoDbException)` (ULTRA-00300).
- `monko/core`: `MonkoDriver`'s writes and finds throw `MonkoQueryException` (`collection`, `operation`, `code`,
  `category`) instead of `MongoWriteException`, `MongoCommandException` or `MongoQueryException`. A catch on a Mongo
  exception type, e.g. for E11000, catches `MonkoQueryException` and tests `e.code == 11000` or
  `e.category == ErrorCategory.DUPLICATE_KEY`. Code that uses `driver.database` directly wraps the call in
  `driver.sanitisingErrors(collection, operation) { ... }`, with `fieldNameChecks = true` for a replace call alone.
  BSON encoding errors (`org.bson.BSONException`) are thrown as `MonkoQueryException` too, with code
  `MonkoQueryException.NO_CODE` (ULTRA-00300).
- `ultra/slumber`: the `AwakerException` message no longer contains "Input value: ...". Read `e.input` for the value
  (ULTRA-00300).
- `funktor/saas`, behaviour change (no compile signal): `OrgMembersStorage.add()` reactivates a removed
  (soft-deleted) membership: the retained row, same `_id`, comes back live with the given roles and branchIds, and
  the record of the removal is overwritten. It used to fail on the unique (org, userId) index. Adding a member that is
  already live throws `OrgMembersStorage.AlreadyMemberException` instead of the backend's unique-index error; under
  concurrent adds of the same pair the backend's unique error (or Arango 1200, write-write conflict) can still come
  (ULTRA-00141, ULTRA-00142).
- `monko/core`, behaviour change (no compile signal): `ensureIndexes()` keeps an index whose unique, sparse, partial
  filter, TTL or key direction differ from its definition and logs a warning naming them; a tightened unique, sparse
  or partial filter is no longer applied at start (it used to be dropped and rebuilt). `validateIndexes()` reports it,
  `recreateIndexes()` rebuilds it. Only other key NAMES are still rebuilt by `ensureIndexes()` (ULTRA-00142).
- `karango/core`, `monko/core`: `EnsureResult.Kept` has `differences`; `EnsureResult.Error` has `restoredIdx`
  (Karango) / `restoredIndex` (Monko), `restoreError`, and on Karango `retryable` and `reason`. This changes their
  `copy` / `componentN` (ULTRA-00141, ULTRA-00142).
- `monko/core`, `funktor/logging`, `funktor/auth`, `funktor/cluster`, stored shape (no compile signal): the Monko TTL
  indexes of the log, the auth records, the random cache and the background jobs archive now cover `_ttl`, a BSON Date
  copy of `expiresAt` that every insert and save writes beside it. At the next start `ensureIndexes()` rebuilds each
  `ttl-expiresAt` index on `_ttl` (same name, other keys), over the whole collection; the start waits for it. Documents
  written before carry no `_ttl` and are not expired. Delete them by hand BEFORE upgrading, while the old index on
  `expiresAt` still serves the query (afterwards it is a full collection scan):
  `db.<collection>.deleteMany({ _ttl: { $exists: false }, expiresAt: { $lt: <now in epoch SECONDS> - <expireAfter
  seconds> } })`; expireAfter is 0 for `system_auth_records`, `system_random_cache` and
  `system_background_jobs_archive`, 2592000 for `system_logs`. Do not run instances of the previous release beside
  upgraded ones, nor roll back: an old instance rebuilds `ttl-expiresAt` on `expiresAt`, the next new one back on
  `_ttl`, so the TTL index flaps (ULTRA-00371).
- `funktor/logging`, behaviour change: on MongoDB a log line now expires 30 days after it was written, as on ArangoDB
  (`expireAfterSecs`; it was `expireAfter(0)` on an index that expired nothing) (ULTRA-00371).
- `funktor/cluster`: an app whose repository stores a `Timestamped` or `TimestampedMillis` entity without mounting
  the built-in hook (`TimestampedHook` / `TimestampedMillisHook`) no longer starts; it fails with an
  `AppStartException` naming the repository, the stored type and the missing hook. This holds also when the app stamps
  the fields another way or on purpose not at all. There is no opt-out: mount the hook, or roll your own mechanism (a
  repository whose `getHooks()` returns null is not checked, only warned about) (ULTRA-00103).
- `ultra/vault`: the `Database` constructor takes a third parameter, `hookMarkers: Lazy<List<HookMarkers>>`; the
  kontainer module supplies it. `Database.of` has a new first parameter `hookMarkers` (defaulting to the built-in
  pairs), so `Database.of(x)` with the repositories lambda as a positional, non-trailing argument no longer compiles;
  use the trailing lambda or `Database.of(repos = x)` (ULTRA-00103).
- `ultra/vault`, `karango/core`, `monko/core`, on both backends: an id or key names a document of its own repository
  only. Lookups (`findById`, Karango `findByIds`) with an id of another collection (`"other/key"`) find nothing, and
  `remove(idOrKey)` removes nothing (count 0); before, both backends stripped the prefix and used the key in their own
  collection. Writes (`insert`, `insert(key, value)`, `batchInsert`, `batchInsertPairs`) given an id or key of another
  collection throw `IllegalArgumentException`. `save` and `remove(entity)` take a `Stored` whose `_id` is exactly
  `"<repository name>/<_key>"` and throw `IllegalArgumentException` for any other (another collection, halves that do
  not match, a bare `_id`). The Karango query builders `DOCUMENT(repo, id)` and `DOCUMENT(type, collection, ids)` throw
  the same when the query is built; `REMOVE(entity) IN`, `INSERT(entity) INTO` and `UPSERT_*(entity) INTO` apply the
  Stored rule and also refuse a stored entity with an empty key or a slash in it. Karango `remove(entity)` of a stored
  entity with a slash in its key gives count 0 (ULTRA-00111).
- `ultra/vault`, `karango/core`, `monko/core`: a document key never contains a slash. An id with more than one slash
  finds nothing on a lookup; writes and removes given one, or a key with a slash, throw `IllegalArgumentException` on
  both backends (Karango threw `KarangoQueryException`, Monko wrote the key). `insert(key = "collection/")` throws
  instead of generating a key. `ensureKey` throws for such an id; new helpers `keyIn`, `keyInForRemove`, `requireKeyIn`
  and `requireValidIds`. A `Stored` awoken from an `_id` with several slashes and no `_key` is null; `Ref._key` of such
  an id is `""` (ULTRA-00111).
- `monko/core`, legacy data: documents written before keys were checked may have a slash in `_id` (detect with
  `db.<coll>.find({_id: /\//})`). They load through queries and can be saved and removed through the `Stored` the
  repository returned, but are not found by id: a `Ref` to one no longer resolves (`resolve()` throws
  `VaultException`), `modifyById(stored._id)` returns null and `tryToLockReloadAndSave` fails for it. A legacy document
  with `_id ""` can be removed but not saved. Re-keying them is advised (ULTRA-00111).
- `funktor/auth`: the auth record stores' `removeIfClaimedBy` with an id of another collection removes nothing (it
  removed this collection's record of the same key), `replaceIfClaimedBy` of such an entity throws, and Monko's
  `removeAllByOwner` excepts nothing for such an `exceptId`, as Karango; Karango's `removeAllByOwner` accepts a bare key
  as `exceptId`, as Monko (ULTRA-00111).
- `ultra/vault`, `karango/core`, `monko/core`: `EntityCache` has two new abstract members, `writeMark()` and
  `putIfUnwritten(id, mark, value)`; a custom entity cache must implement them (`DefaultEntityCache` and
  `NullEntityCache` do). `Cursor` has a new abstract member `writeMark`; a custom cursor must provide it (0 when it has
  no entity cache). `KarangoCursor.create` takes a required `writeMark`, and so does the `MonkoCursor` constructor
  (ULTRA-00372).
- `funktor/cluster`: an app no longer starts when its repositories cannot be ensured (an unreachable database, a
  collection that cannot be created, an index build interrupted by a primary election): `EnsureRepositoriesOnAppStarting`
  logs each failing repository, tries all, and reports each as a start error (ULTRA-00379). A refused index (a
  conflict, duplicate values, a bad option, missing rights) is still only logged (ULTRA-00373).
- `funktor/auth`: sessions are revocable. Every sign-in creates a session row, and the JWT carries `funktor:sid`,
  `funktor:sv` and `funktor:realm`. A token without a session id is refused (401 `session_ended`): every user signs in
  once after the upgrade, and tokens an app mints itself with `createJwt` are refused (use a sign-in, or
  `withoutSessions()`) (ULTRA-00136).
- `funktor/auth`: an app with funktor auth and no session store (no `useKarango()` / `useMonko()`, or a custom
  `AuthSystem.Deps` without one) does not start; `withoutSessions()` opts out (ULTRA-00136).
- `funktor/auth`: `AuthRecord.Session` stores `tokenHash` only and has no `deviceFingerprint`. The `SessionStore` API
  is reshaped (`create` returns `Created`, `touch(session, now, interval)`, `extend`, `revokeOwned`,
  `bumpPermissionVersion`, `getFresh`). `AuthSystem.Deps` gains `sessions` and `sessionCache` (with defaults);
  `refreshToken` takes the session id; `issueSignIn` requires the user's auth generation (ULTRA-00378). A new index
  on the auth records (`ownerId`, `_type`) is created at start (ULTRA-00136).
- `funktor/core`: start-up checks report into `AppStartFindings` instead of throwing; after the checks one
  `AppStartException` lists every error as `The app cannot start, N error(s) found at start:` then
  `  - [<source>] <message>` (every check's message text changed: tests or alerts matching the old texts break).
  The repository hook, auth, insights environment, insights collector key and route checks run at the new
  `ExecutionOrder.StartChecks`. Any hook at `StartChecks` or above (also an app hook at a custom order of 50000 or
  more) that throws is a finding and the other checks still run. Below it, once an error exists, no hook runs
  (repairs, lock clean-up, `ensureOrganisation`, ensuring repositories, an app's own migrations); an
  `AppStartException` there is recorded, the first one thrown is the gate's cause and later ones are suppressed in it;
  any other throwable is only logged (ULTRA-00379).
- Funktor start checks, renamed: `ValidateRepositoryHooksOnAppStarting.validateOrThrow` and
  `ValidateRoutesOnAppStarting.validateOrThrow` to `validate` (routes: returns the messages),
  `EnsureRepositoriesOnAppStarting.ensureOrThrow` to `ensure`; the checks' constructors take `AppStartFindings`;
  `AppLifeCycleBuilder.register(hooks, findings)` requires `findings`. A kontainer built without `funktorCore` must
  register `singleton(AppStartFindings::class)`. `AuthSystem.validateRealms()` is deprecated (ULTRA-00379).
- `funktor/core`: `PermissionsChangedListener.permissionsChanged` takes a set of user ids (ULTRA-00136).
- `funktor/auth`, stored shape (no compile signal): the current password is the `AuthRecord.Password` the user's
  `AuthRecord.AuthGeneration` names, no longer the newest record. Set a password with
  `AuthRealm.setPasswordOf(userId, password)`; a `Password` record created directly stays inert once the user has a
  generation record (a user stored before is adopted on the first password write, naming the newest record). A custom
  password provider overrides `AuthProvider.signInChecked` (read `AuthRealm.authGenerationOf` before its check) and
  validates against `AuthRecordStorage.findCurrentPassword` (ULTRA-00378).
- `funktor/auth`: no rolling deploy and no rollback across this release: an older instance validates the newest
  password record and ignores the generation. Stop every instance, then start the new one (ULTRA-00378).
- `funktor/auth`, custom storage: `AuthRecordStorage.Adapter` and `Adapter.Vault.Repo` gain abstract
  `adoptGeneration`, `advanceGeneration`, `removeSessionsBelow`, `raiseSessionGeneration` (one conditional write each)
  and `findByKey`; a custom `removeAllOfOwner` must spare the `AuthGeneration` record
  (`removeById(AuthGeneration.keyOf(...))` removes it). A custom `EmailAndPasswordAuth.Services` answers the named
  record from `findLatestPasswordRecord` and implements `findPasswordRecordIds` and `removePasswordRecordsAmong`. A
  custom `SessionStore.generationOf` reads from the auth record storage; answering null switches the check off
  (ULTRA-00378).
- `funktor/auth` (unreleased API of ULTRA-00136): `endSessionsOf(userId, keep, generation)`; `AuthRealm.endSession`
  and `AuthSystem.endSession` take a required `callerSessionId`; `SessionStore.create(..., generation)` and
  `restamp(realm, ownerId, sessionId, generation)`; `cutoffOf` / `cutOff` removed;
  `OrgSelectionToken.credentialCheckedAt` replaced by `generation`. `AuthRealm.setPasswordOf` refuses a blank or
  over-long password (ULTRA-00378).
- `monko/core`: a given key of 24 hex characters (either case) is stored as its ObjectId, by insert, batch insert
  and a save that finds no document; it reads back as the lower-case hex. Documents written before keep their String
  `_id` and read back exactly as stored. Raw queries by the String form (`{_id: "5f2b..."}`) find only those older
  documents; use `ObjectId("5f2b...")` or `MonkoDriver.idFilter(key)`. Upgrade all instances together: during a
  rolling deploy an old instance still writes String hex ids next to the new ObjectIds (ULTRA-00376).
- `monko/core`: inserting a 24-hex key that exists as an ObjectId or as a legacy String fails as a duplicate
  (`MonkoQueryException`, code 11000); a remove by key removes the document in every `_id` form, so the count can be 2
  for a duplicate (ULTRA-00376).
- `monko/core`: a remove by key used to delete only the ObjectId form, so String copies of removed documents may
  exist and are found again by their key after the upgrade. Before upgrading, review them with
  `db.<collection>.find({_id: /^[0-9a-fA-F]{24}$/})` and delete the ones whose record was removed (ULTRA-00376).
- `monko/core`: on a sharded collection, a save of a 24-hex key that is not stored as an ObjectId (a legacy String
  document, or a key that does not exist yet) needs MongoDB 7.1 or later; a save of an ObjectId document is a plain
  `_id` equality, as before (ULTRA-00376).
- `ultra/vault`: `Repository.canonicalId(id): String?` is new (identity by default; null means no shared cache
  entry); a repository whose ids have several spellings overrides it. `MonkoDriver.toBsonId` (internal) is replaced by
  the public `idFilter`, `idSort`, `idNotIn`, `keyOf` and `objectIdOrNull` (ULTRA-00376).
- `ultra/datetime`: the kotlinx serializers of `MpInstant`, `MpZonedDateTime`, `MpLocalDateTime` and `MpLocalDate`
  declare a structured descriptor (the shape of `MpDateTimeRawData`) instead of a STRING. A single value or a property
  is written byte for byte as before. Maps keyed by these types change: plain `Json` used to write the object as the
  key, `{{"ts":1649116800000,"timezone":"UTC","human":"2022-04-05T00:00:00.000Z"}:1}`, which is not valid JSON; it now
  throws a `SerializationException` on encode and on decode of that old text. Migrate by setting
  `allowStructuredMapKeys = true` (written as `[{"ts":...},1]`, key and value in an array; old text must be
  rewritten), or by keying the map by a String (for example the ISO date). A value class wrapping one of the four
  types, used as a map key, breaks the same way (ULTRA-00364).
- `ultra/datetime`, behaviour change (no compile signal): `asDateRange` on `MpInstantRange.Partial`,
  `MpZonedDateTimeRange` and `MpZonedDateTimeRange.Partial` no longer counts the end's date when the end is the first
  instant of that day: `[2024-01-01T00:00Z, 2024-01-03T00:00Z)` gives `[2024-01-01..2024-01-02]`, was `..2024-01-03`.
  The last date is that of the last instant before `to`, in the zone of the conversion (the zoned range: the zone of
  `to`). An empty or reversed range (both ends set, `from` not before `to`) now gives an invalid closed range, 0 days,
  ending the day before `from`'s date; it was a one-day range when both ends fell on the same date, and an already
  invalid range ending on `to`'s date otherwise. Such a range with `from` on the platform's first date
  (-999999999-01-01) now throws `DateTimeArithmeticException`: there is no day before (ULTRA-00363).
- `ultra/datetime`, behaviour change (no compile signal): `MpLocalTime.jvm` keeps the milliseconds;
  `MpLocalTime.Max.jvm` is 23:59:59.999, was 23:59:59. `MpLocalTime.EndOfDay.jvm` stays `LocalTime.MAX`.
  `java.time.LocalTime.mp` keeps the milliseconds and truncates below them (not rounded); `LocalTime.MAX.mp` is
  `MpLocalTime.Max`, was 23:59:59; `t.jvm.mp == t` for every `MpLocalTime` but `EndOfDay` (ULTRA-00342).

- `funktor/core`, behaviour change (no compile signal): environment classification fails closed. Only `dev`,
  `test`, `qa`, `qa-<name>` and `qa<digits>` are development; every other name (`staging`, `prd`, `local`, `ci`, a
  typo) is production: no fixtures. (Error answers no longer depend on the environment: stack traces and failed auth
  rules go to superuser callers only, ULTRA-00053.) `KtorConfig.isProduction`
  is now `!isDevelopment` and `isNotProduction` equals `isDevelopment`: app code that turns on real side effects
  (payments, mail, push, webhooks) with `isProduction`, or sandboxes them with `isNotProduction`, now does the
  production thing on `staging`, `local`, `ci` and any unknown name. Audit those reads. A blank
  `ktor.deployment.environment`, or one holding an unresolved `${...}`, refuses to start when the config is loaded
  (`App.run`, `TestBed`, `AppConfig.of(type, config)`) with a `ConfigError`; a `KtorConfig` built in code is not
  checked and counts as production (ULTRA-00052).
- `funktor/core`: fixtures install only on development environments (`dev`, `test`, `qa*`); elsewhere the
  `NullFixtureInstaller` and no `fixtures:*` CLI commands. `SimpleFixtureInstaller` takes `config: AppConfig` and
  refuses `clear`, `install` and `installSelected` outside development. In `funktor/testing`,
  `installAllFixturesBeforeSpec` / `installFixturesBeforeSpec` fail the spec when the environment is not development,
  instead of running without fixtures (ULTRA-00056).
- `funktor/rest`, behaviour change (no compile signal): `forCall` estimates `Partial` unless given an `estimateFn`. A
  route guarded by it now reads `canFullyAccess == false` and `canPartiallyAccess == true` in the access matrix
  (`canAccess` is unchanged); a caller-only `forCall` ("is admin") passes `estimateFn` to say `Granted` (ULTRA-00229).
- `funktor/rest`, behaviour change (no compile signal): every request that is not GET, HEAD or OPTIONS must declare
  `Content-Type: application/json`, with a body or without; otherwise 415. Hand-written clients that send a bodiless
  POST, PUT, PATCH or DELETE without the header must add it; the Kotlin `ApiClient`, the generated TS SDK and
  `AppUnderTest` send it. Regenerate the TS SDK and deploy frontends before or with the server: old bundles get 415
  on bodiless unsafe requests, sign-out included, which then fails silently and leaves the server session alive. A
  bodiless unsafe request now lists `content-type` in its CORS preflight, so a cross-origin server needs
  `allowHeader(HttpHeaders.ContentType)`. `multipart/form-data` and `application/x-www-form-urlencoded` POSTs to API
  routes, third-party form callbacks included, are refused with 415, with no opt-out (ULTRA-00299).
- `funktor/core`, behaviour change (no compile signal): apps refuse to start outside the environments `dev` and `test`
  (exactly these, any case; `development`, `local`, `ci` and every qa environment refuse) while
  `funktor.security.csrfSecret` is the default "CHANGE_ME" (compared trimmed), blank or the
  `UltraSecurityConfig.testOnly` secret: a start-check error (source `CsrfSecret`) names the key. Tokens signed with
  the default could be forged. Set both keys in the deployed config, the secret through the override idiom
  `csrfSecret = "CHANGE_ME"` then `csrfSecret = ${?CSRF_SECRET}` (an unset variable keeps the placeholder, which is
  refused), or `${CSRF_SECRET}` to require it. A bare `csrfSecret = ${?CSRF_SECRET}` with the variable unset, or a
  block without `csrfTtlMillis`, fails at config load with a `ConfigError` (ULTRA-00387, ULTRA-00340).
- `funktor/core`, `funktor/rest`: route and query values are decoded once. Links the old `TypedRouteRenderer` already
  issued (mails, bookmarks, stored URLs) carry query values double-encoded for every character but letters and digits
  (`-` as `%252D`); they now arrive as the literal `%XX`: lookups fail, optional params fall back to their defaults,
  and `{csrf}` routes with such query params answer 404. Re-render such links. A `+` in a path segment is no longer
  read as a space: clients that form-encode path segments must send a space as `%20` (ULTRA-00165).
- `funktor/core`, `funktor/rest`: every `{csrf}` route whose params type is `Unit` or `Any` now checks its token
  (`ApiRoute.Plain`, `ApiRoute.WithBody`, `Sse<Unit>`, `WithParams<Unit>` and the `TypedRoute` handlers). They
  accepted any token before, so such links now answer 404 when the app runs on the default `funktor.security` (ttl 0,
  secret `CHANGE_ME`), when the link was rendered for another user or IP (e.g. a mail sent from a background job),
  when it is older than the csrf ttl, or when a `TypedRoute<Any>` was rendered with an object that is not `Unit`. An
  SSE route closes the stream instead. The token is read from the `{csrf}` path segment only, and only on routes whose
  pattern has `{csrf}`; a `csrf` query parameter is ignored (ULTRA-00165).
- `funktor/messaging`: the start stops outside test and dev without `useSender` (opt-out
  `useSender { NullEmailSender() }`), and in dev without a `MailingDevConfig` (opt-out `allowDevWithoutDevConfig()`);
  test mode logs one warning. Hand-built kontainers with `funktorMessaging` need `AppStartFindings`.
  `MailingOverride.None` is removed. `EmailStoring.withContent()` and `withAnonymizedContent()` return
  `EmailStoring.WithContent` (source compatible; recompile) (ULTRA-00124).
- `ultra/depot`: the order of `listItems` (folders and files mixed, by name) is part of `DepotRepository`; a
  third-party implementation must sort with `DepotItem.nameOrder`. S3 `listItems(path, limit)` reads the whole folder
  (about n/1000 LIST calls, all in memory) before taking the first by name; S3-compatible stores must support
  ListObjectsV2 (ULTRA-00164).
- `funktor/auth`: public auth routes no longer echo error messages. Sign-in and org selection answer "Sign-in
  failed", sign-up "Sign-up failed", the password reset routes "Password reset failed", whatever the reason; no realm
  or provider name appears. A refused `setPassword` or `refreshToken` answers the code's text as an info message and
  its wire name (e.g. `invalid_credentials`) as an error message (ULTRA-00051).
- `funktor/auth`: `AuthError(message, cause)` is gone; `AuthError(code: AuthError.Code, message, cause)` takes a fixed
  code and implements `HasClientMessage`. Subclasses and direct constructions must pick a code; the factories are
  unchanged (plus `realmNotFound`, `userAlreadyExists`) (ULTRA-00051).
- `funktor/auth`, behaviour change: email sign-up with the address of an ACTIVE account answers 200 like a fresh
  sign-up (was 400 "User already exists") and mails the owner a notice, at most once per `activationResendDelays`
  step per account, the cycle restarting after `pendingAccountLifetime` as a pending account's does; an activation (by
  link, reset or SSO) continues the pending account's schedule (stored in the new auth record
  `sign-up-attempt-notice`). `AuthRealm.Messaging` gains `sendSignUpAttemptEmail(user)` with no default: an app's own
  `Messaging` must implement it. `AuthEmailTemplates` gains `signUpAttempt` (default en/de) (ULTRA-00051).
- `funktor/auth`: `EmailAndPasswordAuth.Services` gains `dummyPasswordHash()` (no default) and three methods for the
  notice record; `AuthRecordStorage.Adapter` gains `insertRecordUnderKey`, `Adapter.Vault.Repo` `insertUnderKey`
  (ULTRA-00051).
- `funktor/rest`: a 500 shows "An internal error occurred. Please quote the error id when reporting it." (or the
  cause's `HasClientMessage.clientMessage`), never the exception's message. The stack trace, and the 401's "Failed auth
  rules" line, are in an error answer only for a superuser caller, in every environment (dev and test callers no
  longer see them). `ApiStatusPages.exposesStackTraces` and `ApiStatusPages.errorDetail` are removed; use
  `exposesDiagnostics(call)` and `clientMessageOf(cause)` (ULTRA-00053).
- `funktor/rest`, binary: JVM signatures changed for `logNotFound`, `logBadRequest`, `logInternalError`,
  `ApiStatusPages.logNotFoundWithHint` (new `errorId`), the `ApiResponse` constructor (new `errorId`) and the
  `CouldNotConvertException` constructor; recompile (ULTRA-00053).
- `funktor/core`: a 400 for a URL parameter names the parameter and, where the converter declares one, the expected
  format ("Parameter 'at' must be a time like '13:45' or '13:45:00'"), never the value. A `CouldNotConvertException`
  shows its `clientMessage` (default "A request parameter could not be parsed"), not its message (ULTRA-00053).
- `funktor/rest`: a request body refused by a type's `require`/`check` answers "Could not convert request body to
  '<SimpleName>': a value does not satisfy its type's constraints"; the `require` text is shown only in a superuser's
  trace and logged. Every body 400 names the simple type name, not the fully qualified one (ULTRA-00053).
- `ultra/remote`, wire: every answer, 200s included, carries `"errorId"` (null unless a status-page error answer). A
  Kotlin client on an older ultra whose `Json` does not ignore unknown keys fails to decode every call: deploy clients
  first. New: `ApiResponse.errorId`, `withErrorId`, `EmptyApiResponse.errorId`; the TS runtime's `ApiResponse` has
  `errorId` (ULTRA-00053).
- `funktor/saas`, behaviour change: `OrgIsolationBootCheck` refuses the start when a route's `Stored<X>` or
  `Storable<X>` param is not `OrgAwareParam` and the repository resolving X (without a repository: X's polymorphic
  hierarchy, default types included) can return an `OrgAware` row. Before, only an `OrgAware` X was forced. Mixed
  hierarchies (`Doc` over `Invoice : OrgAware` and a global `Memo`) now need `{org}` on every such route, `Memo`
  routes included: lay routes out from biggest to finest (`/org/{org}/invoice/{invoice}`) (ULTRA-00094).
- `funktor/core`, `funktor/rest`, behaviour change: a route whose non-optional param is missing from its URI pattern
  no longer throws when the route object is built; the start fails instead, with an error per such route (all shown
  together) and the fix ("add {id} to the pattern or give it a default"). `funktor/codegen` refuses to generate for such a
  route. A `TypedRoute` built directly, and routes of the `Routes` DSL outside the REST `ApiFeature`s, are no longer
  checked at all (ULTRA-00094).
- `funktor/rest`, `funktor/saas`, behaviour change: an app composed by hand without `funktorSaas` no longer starts
  when a route's params implement `OrgAwareParam`; before, the route ran without the org check. An app with its own
  guard for `OrgAwareParam` is refused too until that guard lists the marker in `RouteParamsGuard.covers` (the start
  message says how). `funktor(...)` always installs saas and is unaffected (ULTRA-00094).
- `funktor/rest`, behaviour change: a route whose body type (or a type argument of it) implements a
  `@RequiresRouteGuard` marker no longer starts, whatever the guards: guards never see bodies; move the marker to the
  params (ULTRA-00094).
- `funktor/saas`, behaviour change: the organisations API (`OrgsApi`) is served only when `operatorAccess(userType)`
  is configured in the saas config, and then only to super-users of that user type. Fix: add
  `operatorAccess(userType = ...)` (ULTRA-00044).
- `funktor/saas`, behaviour change: a super-user no longer passes `OrgAwareParam` routes of other orgs unless it is a
  super-user of the configured operator user type; others are bound to their selected org (404 elsewhere), and a
  super-user with no selected org gets 404 on every such route (ULTRA-00044).
- `funktor/rest`: `RouteParamsGuard.guard` receives the caller (`User`) instead of `UserPermissions`;
  `caller.permissions` has what it had (ULTRA-00044).
- `funktor/saas`: `OrgsApi` and `OrgsApiFeature` take a `SaasOperatorAccess`; a hand-registered `OrgsApiFeature`
  needs `operatorAccess(userType)` or fails kontainer validation (ULTRA-00044).
- `funktor/saas`, behaviour change: a route whose request body holds a `Ref`, `Stored`, `New` or `Storable` of an
  org-owned type refuses the start (X is `OrgAware`, or the repository storing X, or X's own hierarchy, can return an
  `OrgAware` row); the value of a `Stored`, `New` or `Storable` is walked too. Fix: carry the id and load it with
  `ApiMapper.load(repo, id)`; for a `New`, carry the fields and build the entity in the handler (ULTRA-00386).
- `funktor/saas`, behaviour change: EVERY `Ref` in a request body (and every `Storable`, treated like a `Ref`) refuses
  the start once any repository can return an `OrgAware` row, which is always the case with a saas storage backend
  (`OrgMember`), and when there is no `Database`: a `Ref` id names its own collection, whatever its declared type.
  A body whose types cannot be listed (`Ref<*>` or another star projection, a `childTypes` cycle, a generic
  `Stored<T>`) refuses the start too (ULTRA-00386).
- `funktor/saas`: the saas module needs a `UserProvider` (`ultraSecurity(...)`; `funktor(...)` installs it); a
  kontainer with `funktorSaas` but without it fails kontainer validation (ULTRA-00386).
- `ultra/slumber`, behaviour change (no compile signal), strict reading:
  - A present value that cannot be read is an `AwakerException` naming its path. This holds under a nullable type and under a parameter with a default too, at any depth and in every position (list elements, map keys and values, `Any?`, a custom module's awaker returning null).
  - Stored documents with such values no longer load, and REST bodies get a 400. Only a null or an absent key gives null or the default. There is no opt out.
  - Example: a funktor config Boolean set through an environment variable as `"TRUE"`, `"True"` or `"1"`, or a numeric one with whitespace (`" 8080"`), now fails at startup instead of taking the default.
  - (ULTRA-00340)
- `ultra/slumber`, stored data:
  - An absent key on a nullable parameter with a default now takes the default (was null).
  - A null for `val x: N?` (a value class over a nullable inner) reads null (was `N(null)`).
  - An explicit null for a non-null parameter with a default takes the default.
  - (ULTRA-00340)
- `ultra/slumber`: errors are one line.
  - A failure reads `Cannot read <path>: <reason>` (`Cannot write <path>: <reason>` on slumber), with `path`, `expectedType` and `reason` on the exception. The logs are no longer in the message.
  - Code that parses the old "Value at path '...' must not be null" text must use the properties.
  - (ULTRA-00340)
- `ultra/slumber`: `SlumberConfig.maxDepth` (default 256) counts JSON containers only, and a null field takes no step on write.
  - Deeper input or object graphs, and cycles, are refused with an `AwakerException` or a `SlumbererException` instead of a `StackOverflowError`.
  - A free-form field (`Any`, `Map`, `JsonElement`) reads whatever the engine wrote at the limit.
  - (ULTRA-00340)
- `ultra/slumber`: a constructor that throws gives an `AwakerException` with the failure as `cause`; `SlumberException` takes a `cause`. A JVM `Error` from a constructor passes unchanged (ULTRA-00340).
- `ultra/slumber`: `SlumberException` is a `RuntimeException`, so `catch (e: Exception)` now catches Slumber errors (ULTRA-00340).
- `ultra/slumber`, integer, Boolean and Char awakers convert losslessly only. Refused:
  - fractions into integers (`1.9`);
  - out-of-range values (2^63, a big `BigInteger` or `BigDecimal`);
  - NaN into integers;
  - lenient or non-ASCII text into integers (`" 7 "`, `"1e3"`, `"0x1p4"`, `"12d"`).

  Boolean reads only `true`/`false` and the exact strings `"true"`/`"false"` (no numbers, case-sensitive). Char reads only a one-character String. `Number` reads digit text as a `Long`, and beyond the Long range as the nearest `Double`, no longer always a `Double` (ULTRA-00340).
- `ultra/slumber`, Double and Float awakers take the nearest value of any number or plain decimal text, as kotlinx does.
  - Exactly `"NaN"`, `"Infinity"` and `"-Infinity"` still read as the non-finite value (the text ArangoDB's driver stores). A stored NaN or Infinity still reads.
  - Refused:
    - other text for a non-finite value;
    - overflow (`"1e999"`, `1e39` into Float);
    - a non-zero value that would become 0 (`"1e-400"`, `1e-50` into Float);
    - lenient text (`" 1.5"`, `"0x1p4"`, `"1.5d"`).
  - (ULTRA-00340)
- `ultra/slumber`, integers beyond the `Long` range:
  - A `Double`, `Float` or `Number` target reads one as the nearest `Double`.
  - Any other target refuses it at its path (`AwakerException`, a 400 on REST): `Any`, `Map` values, `JsonElement`s and `String` included. It was a `BigInteger`.
  - A free-form position (`Any`, `Serializable`, `Comparable`, and elements and values of those types) reads the text `"NaN"` or `"Infinity"` as the String.
  - (ULTRA-00340)
- `ultra/slumber`: text over 2,000 characters for a Double, Float or Number, and a `BigDecimal` of more than about 2,000 digits for any numeric target, are refused (ULTRA-00340).
- `ultra/slumber`: primitive slumberers no longer coerce; a value of another type is refused (ULTRA-00340).
- `ultra/slumber`, stored dates: every date codec reads and writes `ts` only within +/-8.64e15 ms (the JavaScript `Date` range).
  - Stored documents with a `ts` beyond it no longer load. Examples are `Long.MAX_VALUE` written for `MpLocalDate.of(999999999, 12, 31)`, or kotlinx far-future dates, which saturated.
  - Slumbering such a value (also `Instant.MAX`, `LocalDate.MAX`) is a `SlumbererException` instead of a raw `ArithmeticException` or a silently saturated `ts`.
  - Before upgrading, find them per date field (`<field>` is its path):
    - AQL: `FOR d IN <collection> FILTER d.<field>.ts > 8640000000000000 OR d.<field>.ts < -8640000000000000 RETURN d._key`
    - Mongo: `db.<collection>.find({ $or: [ { "<field>.ts": { $gt: 8640000000000000 } }, { "<field>.ts": { $lt: -8640000000000000 } } ] }, { _id: 1 })`
  - (ULTRA-00340)
- `ultra/slumber`, stored dates: `ts` must be a whole number.
  - A stored fractional `ts`, NaN or Infinity no longer loads. Before, a NaN read as 1970-01-01, a fraction was truncated and a huge `BigInteger` wrapped.
  - java.time `LocalTime` (seconds) and `MpLocalTime` (millis, also the `from`/`to` of `MpLocalTimeSlot`) likewise refuse fractions and NaN. `MpLocalTime` still wraps a whole number into the day.
  - (ULTRA-00340)
- `ultra/slumber`, stored dates: the local types (`MpLocalDate`, `MpLocalDateTime`, kotlinx and java.time `LocalDate`/`LocalDateTime`) ignore the stored `timezone` and read `ts` in UTC.
  - Slumber writes `"UTC"` for them (kotlinx `LocalDateTime` records written before kotlinx-datetime 0.7 hold `"Z"`, also UTC), so only documents with another zone read differently.
  - Example: an `MpLocalDate` stored as `{ts: 2023-12-31T23:00Z, timezone: "Europe/Berlin"}` was 2024-01-01 and is now 2023-12-31.
  - A missing, non-string or unknown zone no longer makes them unreadable.
  - (ULTRA-00340)
- `ultra/slumber`, stored dates: `MpTimezone` reads only zones kotlinx knows (ids over 64 characters refused), and a stored unknown zone makes its document fail to load.
  - Which ids read depends on the JDK's tzdata, so a zone newer than the server's JDK fails there.
  - The zone `"SYSTEM"` is refused: `MpZonedDateTime` read it as the server's zone and `MpTimezone` accepted it.
  - Slumbering an `MpTimezone` whose id this JVM does not know (or one over 64 characters) is a `SlumbererException`; it was written and could not be read back.
  - (ULTRA-00340)
- `ultra/slumber`, stored shape of one field: `java.util.Date`'s `human` is ISO-8601 in UTC (`2022-04-05T00:00:00Z`) instead of `Date.toString()` in the JVM zone. No reader uses `human` (ULTRA-00340).
- `ultra/slumber`: `MpLocalTimeSlot`'s `duration` is lossless only.
  - A stored fractional, NaN, Infinity or beyond-Long duration no longer loads; before, it was truncated or saturated to the longest or an empty slot.
  - Slumber writes whole millis, so only documents written elsewhere are affected.
  - (ULTRA-00340)
- `ultra/slumber`: Slumber no longer caches slumbered values. `withSlumberCache` returns the config unchanged and `SlumberCache` is unused: both are deprecated. `getSlumberCache` is removed (ULTRA-00340).
- `ultra/slumber`: `SlumberConfig` equality ignores its `Lookup`; `Lookup.awakers` and `Lookup.slumberers` are internal (ULTRA-00340).
- `ultra/slumber`, deprecation, no compile change: `SlumberModule.getAwaker` / `getSlumberer` must not depend on their `attributes` parameter; read request-scoped values from the context (ULTRA-00340).
- `ultra/slumber`: `JsonUtil.unwrap` follows the JSON grammar.
  - Non-JSON literals, non-finite numbers and underflowing numbers are a `SerializationException`. Integers beyond `Long` are a `BigInteger` (JVM).
  - `JsonUtil.unwrap` and `toJsonElement` count depth as the codec does: a container enclosed by more than `maxDepth` containers is refused, one level more than before.
  - A NaN inside a `JsonElement` read on MongoDB is refused when written back (JSON has no NaN).
  - (ULTRA-00340)
- `ultra/slumber`: `toJsonElement` throws for a type it cannot convert instead of writing `toString()`. A nullable `JsonElement?` reads null as `null`, and a `JsonNull` field reads only a null; anything else is an `AwakerException` (ULTRA-00340).
- `ultra/slumber`: the `Awaker.Context` / `Slumberer.Context` API changed (`stepInto*`, `reject`).
  - `Awaker.Context.reportNullError(input)` takes no context.
  - `Codec.firstPassAwakerContext` and the other pass contexts are deprecated.
  - (ULTRA-00340)
- `ultra/slumber`: `Codec.slumber(KType, data)` has no contract (the result may be null for non-null data), and `Codec.slumber(KClass, data)` returns `Any?`. The `KClass` and `TypeRef` `awake` overloads throw `ClassCastException` when a module returns another class, as the reified one did (ULTRA-00340).
- `ultra/slumber`, polymorphism: a polymorphic field (nullable too) is an `AwakerException` naming the discriminator (it was null) when it has:
  - a missing or unknown identifier;
  - a non-String discriminator;
  - a value that is not an object.

  (ULTRA-00340)
- `ultra/slumber`, polymorphism: misconfigured hierarchies fail when their codec is built:
  - duplicate identifiers or aliases;
  - parents with different discriminators;
  - a property named like the discriminator;
  - a `defaultType` that is not a concrete subclass among its parent's children;
  - `childTypes` listing the parent or a non-subclass;
  - a generic child whose type parameter the parent cannot bind.

  (ULTRA-00340)
- `ultra/slumber`, polymorphism, refused on write:
  - an enum or value class under a sealed parent;
  - a child its parent cannot reach (unregistered, or behind an abstract non-sealed class);
  - an instance of a `Polymorphic.Parent` class itself.

  (ULTRA-00340)
- `ultra/slumber`: `indexedSubClasses()` is deprecated and no longer swallows failures. `PolymorphicAwaker`, `PolymorphicParentSlumberer` and `PolymorphicChildSlumberer` have new constructors (ULTRA-00340).
- `ultra/slumber`, written shape: the discriminator is written as the first key.
  - MongoDB compares embedded documents field by field in order, so an equality filter or a unique index on an embedded polymorphic value no longer matches documents written before this release.
  - Re-save them, or query by fields.
  - (ULTRA-00340)
- `ultra/slumber`, written shape: a plain `object` writes its `@Slumber.Field` properties (was `{}`) (ULTRA-00340).
- `ultra/slumber`: `NonNullAwaker` and `NonNullSlumberer` are final (they expose `inner` and `type`). `DataClassAwaker(type)` and `EnumCodec(type)` throw `IllegalArgumentException` for a type they cannot handle (ULTRA-00340).
- `ultra/slumber`, written shape: map keys are written as JSON object keys, a number, Boolean or Char key as its text.
  - A `SlumbererException` is thrown for a key that writes as an object, a list or null, for a null key, and for two keys with the same text.
  - On read, two keys that read as the same key are an `AwakerException`, and an `object` singleton reads only from a map.
  - (ULTRA-00340)
- `ultra/slumber`, dispatch: a data class that implements `Iterable`, `Collection` or `Map` is written and read as a data class. Only a `Collection` or an array is written as a list, so a range or a `Path` is an error naming the type (ULTRA-00340).
- `ultra/slumber`: `CollectionAwaker` and `MapAwaker` constructors are private (use `forList`, `forSet`, `forArray`, `forMap`) (ULTRA-00340).
- `ultra/slumber`: `PolymorphicChildrenToSerializers.equals` / `hashCode` are the Set's on the child types. `base` and the serializers take no part, and it equals any Set of the same types, both ways (ULTRA-00340).
- `ultra/slumber`, types no module handles: they no longer fail at resolution; `SlumberConfig.getAwaker` and `Codec.getAwaker` return a fallback.
  - A stored null reads as null in a nullable field. In a non-null field it takes the default, else it is an `AwakerException` (REST 400 instead of 500).
  - A present value still throws `IllegalStateException`.
  - (ULTRA-00383)
- `ultra/slumber`, stored data: a value under a star-projected parameter whose bound is an interface or abstract class without a codec now throws `IllegalStateException`.
  - Before, it loaded raw as `Any` inside a List, Map or nested generic, and threw `IllegalArgumentException` from the constructor in a field typed `T`.
  - A value not of a scalar bound now fails with an `AwakerException`. Written shapes do not change.
  - (ULTRA-00383)
- `ultra/reflection`: callers of `ReifiedKType` see `Any?` (or the bound) where they saw `Any` for an unresolved parameter (ULTRA-00383).
- `ultra/common`: errors from the inner value of a kotlinx `Redacted` lose their subtype and detail.
  - Code catching `JsonDecodingException` or another subtype gets a plain `SerializationException`.
  - The exception is `MissingFieldException`, which keeps its subtype and the field names.
  - (ULTRA-00384)
- `ultra/common`: on formats other than JSON, a `T` inside a `Redacted` is read through a wrapper decoder.
  - A serializer that needs the format's own decoder type fails there, even at the top level. Examples: kotlinx-hocon `HoconDecoder` serializers such as `JavaDurationSerializer`, `ConfigMemorySizeSerializer` or a nested `Config`; kaml `YamlInput`; `CborDecoder`.
  - A format's special reading of a value reached through a value class or a contextual serializer is lost (HOCON duration syntax and polymorphism, cbor/protobuf `ByteArray`).
  - The error is masked.
  - (ULTRA-00384)
- `funktor/auth`, behaviour change: auth mails (sign-up activation, sign-up attempt notice, password reset, password
  changed) are sent by the background-job worker after the call returns, not in the request. Tokens are made on the
  worker. The background-job workers must run (`launchWorkers { }`); without them auth mails wait in the queue and
  nothing says so. `AuthMailJobsStartCheck` (`funktor/all`) refuses a jobs queue that is not stored, and
  `AuthMailQueueStartCheck` an app wired by hand without an `AuthMailQueue`, both only when a realm has an
  email-and-password provider (ULTRA-00391).
- `funktor/auth`: `EmailAndPasswordAuth.Services(deps, mailQueue)` and `EmailAndPasswordAuth.Factory(deps, log,
  mailQueue)` take the `AuthMailQueue`; `Services` gains `queueAuthMail(job)`, so an app's own `Services`
  implementation no longer compiles until it adds it. `AuthMailPerformer.perform` answers `EmailResult?` (null:
  nothing to send) (ULTRA-00391).
- `funktor/auth`, behaviour change: a failed auth mail is retried (3 tries, 30 s apart), so a user may get it twice.
  Each failed or throwing try revokes the tokens it issued: a mail that reported failure but arrived holds a dead
  link, the retry's mail a live one. Repeated requests collapse: while a reset, notice or password-changed mail for
  the same data waits, another request queues nothing (ULTRA-00391).
- `funktor/auth`, behaviour change: `Messaging`, the email templates and the app's `AuthUserAdapter` (`loadById`,
  `loadByEmail`) run on the worker, in a background job: a template that reads request state (the call, the session)
  no longer finds it (ULTRA-00391).
- `funktor/auth`, stored data: a reset job holds the address it was asked for, and its archived copy keeps it for 7
  days (the job archive's expiry) (ULTRA-00391).
- `funktor/auth`, operations: the jobs queue is shared state. During a rolling deploy, or with several apps on one
  jobs queue, an auth mail job may be claimed by a node whose code does not know it; when all 3 tries land on such
  nodes the job is archived and the mail is lost. Keep auth apps on their own jobs queue (ULTRA-00391).
- `funktor/cluster`: a custom `BackgroundJobs.Queue` must honour `BackgroundJobQueued.dedupeKey` in
  `queueIfNotPresent`; auth mails rely on it to collapse repeated requests (ULTRA-00391).
- `funktor/testing`: depends on `funktor/cluster`. App tests that read `CapturedEmails` after a sign-up, re-send,
  reset or password change call `kontainer.runQueuedJobs()` first, and do not launch the workers (they claim the jobs
  in a race with it) (ULTRA-00391).

### New

- `funktor/saas`: `ApiMapper`, per call, loads ids from request bodies scoped to the caller's selected org:
  `load(repo, id)` returns a row only when it is `OrgAware` and in that org (missing and foreign rows alike give
  null; also for a base-type repository); `operatorIn(org)` gives operators a loader for another org. Accessors
  `apiMapper` on `KontainerAware`, `ApplicationCall` and `RoutingContext`; `OrgAwareBodyBootCheck` (ULTRA-00386).
- `funktor/saas`: `operatorAccess(userType)` in the saas config names the user type that operates the SaaS: its
  super-users get the organisations API and cross-org access. Unconfigured, nobody crosses orgs (ULTRA-00044).
- `kraft/addons/pixijs`: `Application.renderer` (after `init`) with `resize(width, height, resolution?)`, to size the
  canvas to a given size in place, and `background` with the live `color` (`toNumber()`, `toHex()`), `setColor(Int)` /
  `setColor(String)` and `alpha`. Set the alpha after `setColor`: a number, or a colour without alpha, resets it to
  1.0; it shows only on an app initialized with `backgroundAlpha` below 1 (ULTRA-00286).
- `ultra/vault`: `Database.validateHooks()` checks every repository's stored type against marker-to-hook pairs
  (`Timestamped` -> `TimestampedHook`, `TimestampedMillis` -> `TimestampedMillisHook`) and reports errors (marker
  without its hook), warnings (hook without its marker, or a marker on a repository that does not expose its hooks)
  and skipped repositories. Register your own pairs with a `HookMarkers` singleton in the kontainer.
  `Repository.getHooks()` exposes a repository's hooks; Karango and Monko repositories implement it. Apps with the
  funktor cluster module run the check at start, before the repositories are ensured; a check that cannot run stops
  the start as well (ULTRA-00103).
- `monko/core`: `MonkoDriver.insertMany()` and protected `MonkoRepository.insertMany()` insert a batch in one round
  trip, ordered; a write error stops the batch, and the entities written before it are cached and get their after-save
  hooks. On any other failure what was written is unknown (ULTRA-00373).
- `monko/core`: protected `MonkoRepository.modifyCollectionCreationOptions()` sets the options of a collection Monko
  creates (capped, time-series, validator, collation); an existing collection is never changed (ULTRA-00373).
- `ultra/security`: `JwtGenerator.addClaims(token, claims)` (ULTRA-00136).
- `funktor/rest`: `JwtSessionCheck` runs in `jwtCaller` after `validate`; a 401 names `session_ended` or
  `session_stale` in the envelope and in `WWW-Authenticate` (ULTRA-00136).
- `funktor/auth`: `AuthSystem.permissionsChanged(realm, userIds)`: a token minted before a permission change is
  stale. Saas membership changes and org saves call it (ULTRA-00136).
- `funktor/auth`: a password change ends the user's other sessions, a reset all of them, and retirement all of them;
  a sign-in whose credential was checked before that creates no session. Endpoints to sign out, sign out everywhere
  else, list one's own sessions and end one of them (ULTRA-00136).
- `funktor/auth`: a per-user auth generation (`AuthRecord.AuthGeneration`), stepped by one atomic conditional write per
  backend on a password change, reset, activation and retirement. A session row carries the generation read before
  its credential check; one behind is ended. `AuthRealm.setPasswordOf`, `authGenerationOf`, `advanceAuthGeneration`,
  `bumpAuthGeneration`, `GENERATION_ATTEMPTS`; `AuthProvider.signInChecked`, `activateAccountChecked`, `CheckedSignIn`;
  `AuthRecordStorage.findCurrentPassword`, `adoptGeneration`, `generationOf`, `advanceGeneration`,
  `removeSessionsBelow`, `restampSession`; `SessionStore.revokeBelow`, `restamp`, `generationOf`, `generationOfFresh`.
  Kraft: `ChangePasswordWidget` shows the server's message on a refused change (`AuthState.requestSetPasswordResult`)
  (ULTRA-00378).
- `funktor/auth`: `RealmTokenConfig.maxSessionsPerUser` (default 50; a sign-in beyond it ends the least recently used
  session), `sessionMaxLifetime` (off by default), `sessionWriteTimeout` (30 s) (ULTRA-00136).
- Kraft: the `FunktorAuthSession` ktor client plugin; `AuthState.signOut()` ends the server session. TypeScript SDK:
  `authTransport(inner, session, { refresh, onSessionEnded })` and `sessionRefusal` (ULTRA-00136).
- `monko/core`: `MonkoRepository.findIdFormDuplicates()` lists keys stored in more than one `_id` form, for a clean-up
  by hand; the Monko docs show the same query for mongosh (ULTRA-00376).
- `funktor/core`: `AppStartFindings` (`error`, `warning`, `hasErrors`) and `ExecutionOrder.StartChecks`: an app adds
  its own start check as an `OnAppStarting` hook at `StartChecks` and sees every start-up problem at once; warnings are
  logged once in a summary (ULTRA-00379).

- `funktor/testing`: `AppUnderTest.client` is public. `AppUnderTest` requests (typed and the raw
  `request(method, url)`) declare `application/json` on every method but GET, HEAD and OPTIONS, and bodiless requests
  send `{}`, before `setup`, which can override with `contentType(...)` (ULTRA-00299).
- `funktor/cluster`: global locks take an opt-in `maxHold`: a lock held longer stops its heartbeat with one warning
  and dies after `ttl`, so a stuck handler no longer blocks its key forever. The handler is not cancelled, so its work
  may run twice, and handlers past `maxHold` can pile up (one more every `maxHold + ttl`): give them their own
  timeouts. `useKarango`/`useMonko` in `funktorCluster` take `ttl`, `heartbeatInterval` and `maxHold`, checked while
  the kontainer blueprint is built; keep `heartbeatInterval` at `ttl / 3` or below (ULTRA-00224).
- `funktor/messaging`: `Email.sourceName`, the display name of the `From` header, for SES and SendGrid, stored with
  the sent message; auth mails carry the realm's `senderName` there. `Email` refuses a `sourceName` with control
  characters, so an auth realm whose `senderName` holds one now fails its auth mails. On SES a `source` that carries
  its own name (`Acme <noreply@acme.com>`) takes the `sourceName` instead. `EmailStoring.WithContent.redacting(secrets)`
  blanks given secrets in the stored subject and body (ULTRA-00124).
- `funktor/messaging`: start warnings for a dev config that neither disables nor redirects mail (with a provider; its
  own text outside dev), and for a dev config outside dev, test and qa (ULTRA-00124).
- `funktor/rest`: every 400, 404 and 500 of the status pages carries `errorId` and logs it as `Error-Id: <id>` (the 400
  and the 500 with the full trace, the 404 with its message only) (ULTRA-00053).
- `ultra/common`: `HasClientMessage`, the one way an exception's own text reaches a client through the funktor-rest
  status pages (400, 500) (ULTRA-00053).
- `funktor/saas`: a start warning for stored entity types that look org-owned (a field typed `Organisation` or
  `OrgId`, a `Ref` or `Storable` of one, or named `org`, `orgId`, `orgRef`, `organisation`, `organisationId`,
  `organization`, `organizationId`) but are not `OrgAware`. A warning only; collections of org references do not
  count (ULTRA-00094).
- `funktor/rest`: `@RequiresRouteGuard` for marker interfaces of route params, `RouteParamsGuard.covers` (default:
  nothing) and `RequiredGuardsBootCheck`: the start fails when a route's params implement a marked interface that no
  registered guard lists in `covers` (exact class). `UriParamsBootCheck`, and `RouteBootCheck.validateAll` (default:
  `validate` per route) for a check that reports one error over several routes (ULTRA-00094).
- `ultra/slumber`: `AwakerException.constructorFailure` is true when a constructor threw the failure (its `cause`);
  `funktor/rest` answers a 500 for one that is no `IllegalArgumentException`/`IllegalStateException`, so a server bug
  in a body type stays a 500. Inside a `Redacted` the marker is lost (no cause, by design), so a constructor bug
  there is a 400 (ULTRA-00340).
- `ultra/slumber`: `AwakerException.unknownDiscriminator` is true when a polymorphic discriminator is missing or
  unknown; `funktor/rest` answers fixed words for it and logs the known identifiers only (ULTRA-00340).
- `funktor/auth`: `AuthMailQueue` (`funktor/all` wires `AuthMailJobQueue` on the background jobs), `AuthEscapes` (what
  escapes an auth mail on the request path and on the worker), `AuthMailRealmUnknownException`; a failed
  `SentMessage` for an auth mail that never reached a provider (ULTRA-00391).
- `funktor/cluster`: `Handler.queueIfNotWaiting(data, key)`, one waiting job per caller key, for data whose 32-bit
  hash is not a safe identity; it inserts once and throws on a storage failure, as `queue()` does (ULTRA-00391).
- `funktor/testing`: `runQueuedJobs()` answers what ran (`QueuedJobsRun`); it pulls forward only never-tried jobs due
  within `QueuedJobsRun.pullForward` (5 s), later jobs and retries wait. `runQueuedJobsStrictly()` fails on a failed
  try or a job not run; `makeQueuedJobsDue()`, `backgroundJobsContaining()` (ULTRA-00391).
- `funktor/messaging`: `CapturedEmails.parkSends()` / `releaseSends()`, `failSendsTo(..., throwing)` /
  `stopFailingSends()`, `storeFailedBeforeSend()` (ULTRA-00391).

### Changed

- `ultra/vault`: after-save and after-delete hooks that trigger further hooks (a hook that saves into its own
  repository, or two repositories whose hooks save into each other) are bounded in depth, in both
  `VaultHookScope.Inline` and `DeferredVaultHookScope`. Past the limit the hook is skipped and an ERROR is logged; the
  write that fired it still succeeds. The limit defaults to 5 and is set with `VaultConfig(maxHookDepth = ...)`, in a
  Funktor app config as `funktor.vault.maxHookDepth`. Before, a deferred hook loop ran without end. Work a hook hands
  off outside its own coroutine (another scope, a background job, `runBlocking`) starts again at depth 1 and is not
  bounded. Binary change: `VaultHookScope.Inline` gains a constructor parameter (`maxHookDepth`), so code calling its
  constructor must be recompiled (ULTRA-00060).
- `karango/core`: `ensureIndexes()` keeps an index whose type or options differ from its definition and logs a
  warning naming them (it used to keep it silently); `validateIndexes()` reports it, `recreateIndexes()` rebuilds it.
  An index whose fields changed is still dropped and re-created. A TTL index of our name with other fields is kept
  with a warning (it was an error at every start), and an index of our name with other fields whose type cannot be
  put back (geo, inverted, ...) is no longer dropped. `ensureIndexes()` retries only the definitions that failed for a
  retryable reason (ULTRA-00141).
- `funktor-demo`: `B2bMembersApi` decides list, add, change roles and remove on the caller's STORED membership: a
  removed or demoted caller with a still-valid token gets 403 Forbidden where it used to succeed (list: a removed
  member can no longer read the members' names and emails until its token expires) (ULTRA-00141).
- `ultra/vault`: resolving a `Ref` whose id is malformed fails with a `VaultException` that says which part is wrong:
  "A ref id has no collection prefix", "A ref id names the collection '<name>', which has no repository", "A ref id of
  the collection '<name>' has an empty key" or "A ref id of the collection '<name>' has a slash in its key". Before, a
  missing prefix or an unknown collection gave "No repository with name ...", and an empty key or a key with a slash
  was looked up and reported as "Referenced entity not found: <id>", quoting the key. These messages never contain the
  key; a well-formed id without a document still gives "Referenced entity not found: <id>" (ULTRA-00374).
- `ultra/vault`: `TimestampedHook` and `TimestampedMillisHook` refuse a `withTimestamps()` that returns another class
  with an `IllegalStateException`. `QueryProfiler.StopWatch.Impl.entriesNs` is a `List` copy, no longer a
  `MutableList` (ULTRA-00373).
- `monko/core`: `ensureRepository()` creates a missing collection (an existing one is left alone, so a read-only user
  starts on existing collections) and fails when the database cannot be reached; a timeout, socket, authentication,
  not-primary or client-side error during an index build is thrown instead of logged (ULTRA-00373).
- `funktor/auth`: a refresh needs a live session, slides it by `sessionLifetime` and mints the session's current
  permission version. A session row is checked per request, cached per instance for `sessionCacheTtl` (a revoke
  reaches other instances within that window) (ULTRA-00136).
- `ultra/vault`, `karango/core`, `monko/core`, `funktor/inspect`, `funktor/codegen`, behaviour change (no compile
  signal): `Cursor.timeMs` and the profiler's `totalNs` are the work done in sequence for the caller, each part once;
  the EXPLAIN is no longer in them. Karango's `timeMs` now also includes the bind-variable serialization and the
  fetching of later batches. Monko's `timeMs` is filled when profiling is on (0.0 otherwise; it was always 0.0), and a
  filtered Monko find records two query timings (the find and its count). Monko finds read ahead (bounded) while the
  caller deserializes; Monko's Iterator time counts only waits that block, so fetching hidden behind deserialization
  is not counted. Insights records written before this store totals that include the EXPLAIN, and an older Monko
  record's Query time includes its deserialization; both insights UIs now sum each query's total from its parts,
  which repairs the first but not the second (ULTRA-00375).
- `kraft/core`: `BackNavigationTrap` with stacked traps: a lower trap ignores Back or Forward onto the entry of a later
  trap of the same page load and bundle that is still active. Markers carry a page-load id, so markers left by an
  earlier load or another bundle are no longer misread (ULTRA-00203).
- `funktor/auth`: `AuthUserAdapter.createForSignup` should refuse with `AuthError.notSupported()` or not at all: any
  other refusal that depends on the address answers that sign-up unlike every other. A refused auth call is logged
  with its cause, control characters escaped (ULTRA-00051).
- `funktor/rest`: the response cache is off; Slumber no longer caches slumbered values (ULTRA-00340).
- `ultra/common`: depends on `kotlinx-serialization-json` at runtime (was test-only) (ULTRA-00384).
- `funktor/auth`: on the worker only the worker's own stop and a `VirtualMachineError` escape an auth mail; an
  `AssertionError` (a template's, say) or a foreign cancellation is a failed try: tokens revoked, a failed
  `SentMessage`, a WARNING naming the class only, retried. On the request path a timeout is a failure, not an escape
  (ULTRA-00391).
- `funktor/auth`: a failed render or send is logged with the exception's class only, never its message, which may
  quote the link (ULTRA-00391).
- `funktor/auth`: an activation mail cuts the older links (cap, remove, trim) only after it was delivered; a failure
  of that cut is logged and does not fail the try (ULTRA-00391).
- `funktor/auth`: an auth mail job for a realm that has no email-and-password provider (yet) fails its try instead of
  archiving as done (ULTRA-00391).

### Fixes

- `karango/core`, `monko/core`, `ultra/slumber`, security: a driver or codec error no longer carries a stored or
  queried value into the app log, the persisted log, the insights record or a non-production error answer. Before, a
  stored record that failed to decode was quoted whole (a password hash included), Mongo's E11000 quoted the duplicate
  value, "unknown operator" quoted a hash used as a key, Arango's 1210 quoted a conflicting `_key`, and a raw AQL
  parse error quoted the query with its literals. Index builds that fail log the error class and code (Monko) or
  `errorNum` and `responseCode` (Karango), not the server text. A later batch of a streaming Karango cursor that fails
  throws `KarangoQueryException` too. Monko BSON encoding errors (a NUL in a regex or a field name) and the driver's
  refusal of a `$` field name in a replacement no longer quote the input (ULTRA-00300).
- `funktor/codegen` (Vue insights): a 404 says what it means, worded like the Kraft GUI. The detail page says "This
  record does not exist, or insights are not active on this server.", the list page and the graphs say "Insights are
  not active on this server: it answers 404 to every insights call.", each followed by the refusal itself. Before, a
  missing record showed the bare refusal (the "This record no longer exists." branch was dead: `okOrNotFound(null)`
  answers 404). Other refusals read `<status> <description> -- <messages>` on the list and detail pages too, as the
  graphs already did; a 2xx without data says "The server sent no record." / "...no records." / "...no graph.", as
  Kraft does. The SDK exports `insightsRefusal` and `INSIGHTS_OFF` (ULTRA-00190).
- `ultra/codegen` (TS runtime): the `unwrap()` and `ApiResponse` comments no longer claim `okOrNotFound()` sends null
  (ULTRA-00190).
- `karango/core`: `validateIndexes()` compares an index by its full shape (type, fields, unique, sparse,
  deduplicate, estimates, cacheEnabled, storedValues, TTL expireAfter), not by name and fields only; a changed
  definition was reported healthy. An option a definition leaves unset counts as the ArangoDB default; estimates is
  not compared for a unique index, which ArangoDB keeps estimated. Its log names the differing options. A fields
  rebuild the server refuses (a unique index over duplicate values, say) puts the old index back and logs an error
  instead of leaving the collection without it; a refusal is not retried within the same start; an index already
  dropped by another instance no longer fails the rebuild or `recreateIndexes()`. Logs carry codes only
  (ULTRA-00141).
- `monko/core`: `validateIndexes()` compares an index by name and shape (keys with direction, unique, sparse,
  partial filter, TTL); it compared the name only. `ensureIndexes()` no longer throws `CodecConfigurationException`
  when an index with a partial filter clashes by name with an existing one. A keys rebuild MongoDB refuses puts the
  old index back; an index already dropped by another instance no longer fails the rebuild, and
  `recreateIndexes()` logs a failed drop and goes on. Logs carry the class and code only (ULTRA-00142).
- `monko/core`: Monko TTL indexes expired nothing: MongoDB expires only BSON Date fields, and Slumber stores
  `expiresAt` as a Long of epoch seconds. New `ttlIndex { fromEpochSeconds { it.expiresAt } }`: insert and save write
  the Date copy `_ttl` (none while the field is null), the index covers it, its default name stays `ttl-<field>`. One
  per repository. Code that writes whole documents itself calls the repository's `withTtlDate(document)`.
  `MonkoDriver.insertOne(collection, value, key)` and `replaceOne(collection, stored)` take an optional `beforeWrite`.
  Expired auth records, cache entries, archived jobs and log lines on MongoDB are deleted by the server again, as on
  ArangoDB (ULTRA-00371).
- `ultra/vault`: `Ref.eager(null, ...)` of a nullable type, and a lazy `Ref` resolved to a null value, hold that null;
  `asStored` and `asRef` threw "Ref(...) not yet resolved" (ULTRA-00374).
- `ultra/vault`, `karango/core`, `monko/core`: the request's entity cache follows the request's own writes on both
  backends. A `Ref` resolved after a remove fails "not found" instead of returning the deleted entity; a bulk remove
  and `removeAll` clear the cache, also when they fail. On Monko, insert, save and finds put what they return into the
  cache, as Karango's cursor does: a later `Ref` sees a save, and an id that was missing before an insert is found
  after it. A read that raced a remove or save (a Karango cursor collected later included) no longer puts its older
  result over the write, nor over a newer read (a `Ref` that found nothing included); `Cursor.cache()` no longer puts
  back an entity removed after the cursor's query was sent (ULTRA-00372).
- `ultra/vault`: a throwing after-save / after-delete hook no longer stops the later hooks of the same write; the log
  names the failing hook's class. A hook failure followed by cancellation of the caller is carried by the cancellation
  warning instead of being lost (ULTRA-00373).
- `ultra/vault`: `saveIfModified()` inserts a `New` even when `modify` changes nothing; it returned an unsaved
  `Stored` with an empty id (ULTRA-00373).
- `ultra/vault`: a deferred hook whose application scope is cancelled just as it is launched is logged instead of
  dropped silently; the query profiler can be read while a deferred hook still records into it (ULTRA-00373).
- `ultra/vault`: `Database.ensureRepositories()`, `ensureIndexes()` and `recreateIndexes()` go through every
  repository when one fails, then throw a `VaultException` naming those that failed; an optional `onFailure` callback
  hears of each, and the `vault:repositories:ensure` / `vault:indexes:*` commands print them (ULTRA-00373).
- `karango/core`: two instances creating the same new collection at once both succeed (1207 tolerated)
  (ULTRA-00373).
- `monko/core`: a `MonkoQueryException` from a bulk write carries the code of the failed write (11000 for a duplicate
  key) or of the write concern error; an index that was dropped and could not be put back is named in the error,
  without driver text (ULTRA-00373).
- `funktor/core`: fixtures fail when a batch insert answers with another number of results instead of inserting the
  rest a second time; the Monko worker history writes a batch in one round trip (ULTRA-00373).
- `monko/core`: a key of 24 hex characters names one document. `findById`, save, remove, `modifyById` and Refs match
  its `_id` as the ObjectId or as a legacy String (as given, lower or upper case); saving a `Stored` that a query
  returned no longer writes a second document. Where several copies exist, lookups and saves reach the ObjectId one,
  else the lower-case String; queries never cache a legacy String copy (ULTRA-00376).
- `ultra/vault`: a Ref spelled differently from the id its repository caches under (Monko: an upper-case hex key)
  sees a write of the same request and keeps its own spelling; an id without a shared entry (Monko: a mixed-case hex
  key) is looked up on every resolve (ULTRA-00376).
- `funktor/cluster`: the Monko worker history kept none of the newest successful runs in
  `removeAllButLastSuccessful` (it compared ObjectId `_id`s with hex Strings); it keeps them now (ULTRA-00376).
- `ultra/vault`, security: `SharedRepoClassLookup` no longer caches repository names that resolve to nothing. A Ref's
  collection prefix comes from stored or client-sent data, so Refs with many distinct unknown prefixes grew this
  process-wide cache without bound. Only registered names are cached now; the answer and message for an unknown name
  are unchanged (ULTRA-00377).
- `funktor/auth`, security: a password reset can no longer be undone by a password change in flight. Before, an
  attacker with the old password and a live session could loop `setPassword`: a change that checked before the reset
  wrote its password after it, became the newest, and ended the victim's fresh sessions. Password writes are now
  compare-and-swap on the auth generation read before the check: a reset always wins, a losing change answers 400
  "Password changed meanwhile, try again" (`AuthError.passwordChangedMeanwhile`), and a late or failed write never ends
  sessions of a newer generation. This replaces ULTRA-00136's wall-clock cut-off and its clock-sync caveat.
  Self-service `signOutOthers`, `listSessions` and `endSession` refuse a caller behind the generation (403) and leave a
  newer generation's sessions alone. `AuthRecord.SessionCutoff` and
  `EmailAndPasswordAuth.Services.removePasswordRecords` are deprecated: no longer written or called; stored cut-offs
  still decode and expire (ULTRA-00378).
- `funktor/auth`, security: a duplicate auth realm id now stops the start (the `AuthError` was only logged). The
  session store, realm, collector key and route checks fail closed: a check that throws is logged and is a start
  error. `EnsureRepositoriesOnAppStarting` writes nothing when a start-up check found an error (ULTRA-00379).
- `ultra/datetime`: `MpLocalTimeSerializer` declares `PrimitiveKind.LONG`, matching the milliseconds of the day it
  writes. JSON unchanged (ULTRA-00364).

- `funktor/rest`, security: a plain (bodiless) POST route was reachable by a cross-site simple request with no CORS
  preflight; it now needs `Content-Type: application/json` (ULTRA-00299).
- `funktor/core`: `TypedRouteRenderer` encodes query values once (`?at=2026-07-30T10:15:30Z` renders as
  `?at=2026-07-30T10%3A15%3A30Z`). A `+` or `%` in a route or query value sent by a once-encoding client (browser,
  `ultra/remote`, the TypeScript SDK) arrives unchanged. The `{csrf}` placeholder is path-encoded, and an invalid csrf
  token answers 404 instead of 500 (ULTRA-00165).
- `kraft/core`: `BackNavigationTrap` no longer fires on an in-page anchor (`href="#section"`) under path routing, where
  an active trap kept the user on the page (`Stop`) or silently switched itself off (`Continue`). This holds for an
  anchor on the trap's entry, also after a `replaceUri` while the trap is up; after a pushed `navToUri` an anchor still
  runs the block (ULTRA-00203).
- `funktor/messaging`: SES fails the send instead of throwing when the source does not parse. The dev config's
  overriding sender no longer copies the subject into the send result's attributes. SendGrid attachments kept their
  file name and MIME type swapped. The debug log line no longer shows a subject the storing policy does not store
  (ULTRA-00124).
- `ultra/depot`: `listItems` is ordered by name on every backend. The S3 `listItems(path)` reads every page (it stopped
  at 1000 entries), and S3 `listItems("docs")` lists the folder `docs/`, as the file system does (ULTRA-00164).
- `funktor/auth`: sign-in with an unknown address, or for an account without a password, runs one check against a
  dummy hash made once by the configured hasher, so the timing is closer (not equal) to a wrong password. The losers
  of concurrent sign-ups of one fresh address answer 200 like the winner (were 400). Through the email-and-password
  provider, a realm whose user adapter refuses sign-up answers 200 with no session (was 400), logged as an error; SSO
  keeps the 400. The mails of sign-up, recovery, a reset and `setPassword` never fail the request: a failing or
  throwing send is logged (a `NotImplementedError` at ERROR); only a `VirtualMachineError` or an `AssertionError`
  escapes (ULTRA-00051).
- `ultra/slumber`, numbers:
  - `Long` from text is exact above 2^53 (snowflake IDs and `Map<Long, *>` keys no longer collide).
  - NaN no longer reads as 0, and `BigInteger`/`BigDecimal` no longer wrap into Int or Long.
  - A Double beyond Float no longer becomes Infinity, and `"1e999"` text no longer makes an Infinity.
  - No stored or wire shape changes.
  - (ULTRA-00340)
- `ultra/slumber`, dates: a `ZoneId` holding an offset (`Z`, `+02:00`, `UTC+02:00`, `UT`) reads back (it was refused, or became null under `ZoneId?`). A field declared `ZoneOffset` can be awoken (it threw `IllegalStateException`). Mp date writes build each zoned value once (ULTRA-00340).
- `ultra/slumber`, caching: equal but different values no longer get another value's output (for example `HttpStatusCode` descriptions). This also ends:
  - shared caches serving another config's shape;
  - a mutated result changing later results;
  - quadratic hashing of deep graphs;
  - the retention of every response object.

  (ULTRA-00340)
- `ultra/slumber`: `SlumberConfig`'s resolution caches and the per-class type cache are safe for concurrent use; a burst of first resolutions on several threads could corrupt the shared map. The type cache no longer pins ClassLoaders (ULTRA-00340).
- `ultra/slumber`: `appendModules` and `prependModules` keep the config's attributes. A type no module can slumber is resolved once per `Lookup`, not on every call (ULTRA-00340).
- `ultra/slumber`, errors:
  - Messages are bounded (no quadratic time on a wide rejected body).
  - Map keys are escaped and cut, never inside a surrogate pair; C1 and bidi control characters in a reason or a key become `?`.
  - Reflection's own argument mismatch no longer leaks JVM type names into the reason.
  - `Redacted` failures carry no secret.
  - (ULTRA-00340)
- `ultra/slumber`: a one-shot `Iterable` is read once, and constructors run once per value (ULTRA-00340).
- `ultra/slumber`: `JsonUtil.unwrap` is about 100 times faster on decimal numbers. `toJsonElement` handles sets, arrays and `Char`. A `JsonPrimitive` field holding `JsonNull` round-trips. `maxDepth = Int.MAX_VALUE` works for `JsonElement`s (ULTRA-00340).
- `ultra/slumber`: a kotlinx-bridged polymorphic child whose `serialName` differs from Slumber's identifier is refused when the codec is built (ULTRA-00340).
- `ultra/slumber`, polymorphism:
  - Generic sealed children are awoken with the parent's type arguments.
  - A field typed as an intermediate sealed class reads the root's custom discriminator and default.
  - A non-data child class can be read back.
  - A declared open or abstract child writes the runtime class.
  - No stack overflow for self-referencing parents or defaults.
  - (ULTRA-00340)
- `ultra/slumber`: a generic `T` whose argument is nullable reads a null (`Box<String?>`, `Box<*>`, `Pair<A, B?>`). Data-class reads make fewer allocations (ULTRA-00340).
- `ultra/slumber`, collections now read:
  - star projections (`List<*>`, `Map<*, V>`, `Map<K, *>`);
  - declared `Collection`, `ArrayList`, `HashSet`, `SortedSet`, `HashMap`, `SortedMap`;
  - enum entries with a body, `Unit` fields, `java.sql` dates and a bare `Any()`;
  - `awake(Array<String>::class, ...)`;
  - `NaN` and infinite `Double`/`Float` keys.

  Collections make fewer allocations (ULTRA-00340).
- `karango/core`: a double that ArangoDB prints as an integer beyond the Long range (2^64 and up) reads as the `Double` it is (ULTRA-00340).
- `funktor/cluster`: `RandomCacheStorage.put` and `getOrPut` work for a data-class category on MongoDB; they threw after the write since strict mode (ULTRA-00340).
- `ultra/reflection`: `ReifiedKType` reifies a star-projected or unresolved type parameter to its upper bound instead of non-null `Any`.
  - The result is nullable when the bound is, or at a `T?` use site.
  - A parameter of an enclosing class (inner classes) reifies to the outer type's argument.
  - With several bounds it takes the class bound.
  - (ULTRA-00383)
- `ultra/slumber`: a value under a star-projected type parameter is checked against its bound instead of read raw. For example, `data class NL<T : Number>(val v: List<T>)` read as `NL<*>` with `["x"]` now fails with an `AwakerException` (ULTRA-00383).
- `ultra/slumber`: a declared `Comparable`, `CharSequence` or `Constable` (also as the bound of a star projection, e.g. `T : Comparable<T>`) is read with an instance check instead of throwing `IllegalStateException` "no known way to awake".
  - A present value that is not an instance fails with an `AwakerException`, also in a nullable or optional field.
  - Type arguments are not checked (`Comparable<String>` accepts an Int).
  - A stored scalar is returned as is, so an enum, Char or value class written into such a field comes back as its String or number.
  - (ULTRA-00383)
- `ultra/common`: the kotlinx `RedactedSerializer` refuses `Redacted.PLACEHOLDER` as Slumber does, on every kotlinx format.
  - On JSON it checks the raw token (quoted, or unquoted for a lenient `Json`).
  - On other formats the inner value is read through a guarding decoder that refuses the placeholder from `decodeString()`, through value classes and nested or contextual serializers.
  - A string-backed `T` (a value class, a custom or contextual string serializer) no longer reads the placeholder back as a real value. The decoded value is also compared.
  - Not covered: a String field inside a structured `T` (a nested `Redacted` field guards itself).
  - (ULTRA-00384)
- `ultra/common`, security: an error of the inner serializer of a `Redacted` (type or validation) no longer quotes the input.
  - It is a `SerializationException` with a fixed message and no cause.
  - A missing field stays a `MissingFieldException` that names the fields only.
  - Syntax errors are the format's own and may still quote the document (as before).
  - (ULTRA-00384)
- `funktor/auth`, security: the time an auth route takes no longer tells whether a mail went out (account
  enumeration by timing; ULTRA-00051's cancel window included) (ULTRA-00391).

### Docs

- `ultra/vault`: KDoc corrected for `StoredSlumberer` (a `Ref.eager` holds its value from the start), `RefCodec` (a
  null for a non-nullable `Ref` is an `AwakerException` with the path), `Cursor.timeMs` (0.0 unless profiling is on;
  ULTRA-00375 made it real for Monko), `Ref` equality (an empty `_id` equals only itself) and `VaultHookScope` (ordering of
  deferred hooks, and what a deferred hook captures). Docs pages and LLM mirror: `Ref` resolve errors, `Ref` equality,
  deferred hook ordering (ULTRA-00374).
- `ultra/cache`: the `Cache` KDoc says keys must keep `equals` and `hashCode` while cached; a key mutated in place is lost until `clear()` (ULTRA-00340).

## 0.120.0

### Breaking changes

- `ultra/kontainer`: `ServiceProviderFactory.newKontainer` is internal; a new kontainer comes from `create` or
  `Kontainer.clone`. Since 0.119.0 nothing outside the module could build the overrides it takes (ULTRA-00346).
- `ultra/kontainer`: no reference to a created instance is kept any more; each provider counts its creations instead.
  `ServiceProvider.instances`, `ServiceProvider.CreatedInstance`, `DebugInfo.InstanceDebugInfo` and
  `DebugInfo.ServiceDebugInfo.instances` are removed. Use `provider.created` (`count`, `firstAt`, `lastAt`) and
  `ServiceDebugInfo.created` (`CreatedDebugInfo`). The dump's fourth column is "Created" (`n, first <t>, last <t>`)
  (ULTRA-00329).
- `ultra/kontainer`, behaviour change (no compile signal):
  - A global (static) singleton is created, with all its parameters, in an internal blueprint-wide kontainer without
    overrides, not in the kontainer of the request that first needed it. It no longer keeps that request's kontainer,
    override values and every prototype its `Lookup`, `Lazy` or `List` created alive for the life of the process.
    Prototypes a global singleton creates show in no request's dump or insights record (ULTRA-00329).
  - Concurrent creations of one prototype are no longer serialized per provider; `ServiceProviderFactory` creates its
    providers lock-free. A prototype factory that is not thread-safe was only protected by accident, and only within
    one kontainer (ULTRA-00329).
- `funktor/insights`: the `kontainer` slice of a record (wire v3) writes each service as
  `{cls, type, count, firstCreatedAt, lastCreatedAt}` instead of an `instances` list, and only services created at
  least once. `KontainerCollector.Data.Instance` is removed. Records already stored are served as written. Both GUIs
  (Kraft inspect and the generated Vue SDK) read v3 only: a record of 0.119.0 shows its services without creations, a
  record written before 2026-10-19 (v1) is shown as the raw tree. The tab's "Instances" column is "Created" (the
  count, the first and the last creation), and a `DynamicOverride` names no created class: "handed in at create"
  (ULTRA-00329).
- `ultra/kontainer`: value types cannot be services. Registering `Boolean`, `Byte`, `Short`, `Int`, `Long`, `Float`,
  `Double`, `Char` (both JVM forms), `UByte`, `UShort`, `UInt`, `ULong`, `String` or `Unit` in any form (`singleton`,
  `prototype`, `dynamic`, `dynamicPrototype`, `instance`, either side of a two-type form, in a module or `extend`)
  throws `KontainerInconsistent` at the call. Overriding one with `with` throws at `create` or `clone`, so per request,
  with a hint to name the service class (`with(Number::class) { 5 }`). `Number`, `CharSequence` and arrays stay
  allowed; `get(Int::class)` and friends answer as before (not found, null, empty). This also ends the aliased
  `Int::class` / `java.lang.Integer` lookups (ULTRA-00354).
- `monko/core`: `MonkoRepository.remove(stored: Stored<T>)` (JVM name `removeStored`) is replaced by an override of
  `Repository.remove(entity)`. Kotlin sources compile unchanged; classes compiled against 0.119.0 that call it directly
  must be recompiled (ULTRA-00359).
- `ultra/maths`: `BucketedDistribution.createExponential(lambda, count)`: the density is `exp(-lambda * x)` on
  [0, 1] and `tailCut` is removed. `lambda` had no effect before (it cancelled out); the default `ln(1000)` keeps the
  default curve, but a caller that passed `lambda` now gets a different curve. NaN or infinite `lambda` throws
  `IllegalArgumentException` (ULTRA-00358).
- `monko/core`: repeated `filter()` calls in `find { }` combine with AND (one flat `$and`, in call order). Before, a
  second call replaced the first, so code that relied on that now gets fewer results. A single call is sent unchanged;
  `sort`, `limit` and `skip` still keep the last value (ULTRA-00361).
- `ultra/cache`: the default `ObjectSizeEstimator` estimates instead of walking everything, so estimates change for
  large values. A collection, map, array or JS object of more than 64 elements is sampled at up to 64 fixed positions
  (golden ratio by default; without index access over the first 1 024 elements) and the rest charged by the samples'
  average; at most 10 000 objects are visited, breadth first, any further one charged flat (32 bytes). Sampling errs
  either way and its errors multiply per nested level; with the default estimator `maxMemoryUsage` is not a memory
  bound for data an attacker shapes. The docs list which way each estimate errs and how to plug in your own.
  `EstimatorConfig` gains `sampleSize`, `sampleWindow`, `maxObjects` and `samplePick` (`SamplePick.GoldenRatio` /
  `EvenlySpaced`): source compatible, binary incompatible for its constructor and `copy` (ULTRA-00159).
- `ultra/cache`, behaviour change: an entry whose own size exceeds `maxMemorySize` is evicted alone at the next pass
  and never counted; the other entries stay (as in Caffeine). It used to evict every older entry first, then itself.
  A read does not spare it, only a newer pending write, which is sized anew. Such a value is never cached, also a small
  one whose estimate is inflated (ULTRA-00159).
- `ultra/cache`, behaviour change on JS: every number is charged 8 bytes (was 1); an `ArrayBuffer`, typed array or
  `DataView` an array header plus its byte length, a `Blob` an object header plus its size; a JS `Map` or `Set` an
  empty object (ULTRA-00159).
- `ultra/cache`, behaviour change: `refreshAfterWrite` is read-triggered, like Caffeine. Only a `get` or `getOrPut`
  that finds an entry older than the refresh TTL starts a reload: the read returns the stale value, the reload starts
  on the next loop pass. `has()` and the `keys` / `values` / `entries` snapshots start nothing, and an entry nobody
  reads is no longer reloaded; without a `hardTtl` it stays until another behaviour evicts it. A failed load is retried
  on the next read, no longer on every pass. The `hardTtl` still evicts by the age of the last write, read or not
  (ULTRA-00365).
- `ultra/cache`, behaviour change: a background refresh no longer counts as an access. Its result renews neither
  `expireAfterAccess` nor the LRU order of `maxEntries` and `maxMemoryUsage`, so a key not read again after its
  refresh expires and is evicted first. It is still a write: it renews `expireAfterWrite` and the refresh `hardTtl`,
  `maxMemoryUsage` sizes the new value, and the statistics count it as a put. An access is a `get`, `getOrPut`, `has`
  or `put` by a caller (ULTRA-00321).
- `ultra/datetime`: `Genesis` and `Doomsday` are removed from `MpInstant`, `MpLocalDate`, `MpLocalDateTime` and
  `MpZonedDateTime`, together with `GENESIS_TIMESTAMP`, `DOOMSDAY_TIMESTAMP` and the JVM helpers `GenesisInstant`,
  `DoomsdayInstant`, `GenesisLocalDateTime`, `DoomsdayLocalDateTime`, `GenesisLocalDate`, `DoomsdayLocalDate`
  (ULTRA-00343).
  - An open range is a `Partial` with a null end: `forever`, `beginningAt(x)` and `endingAt(x)` of the four range
    types return the `Partial` of their type (`from = null` is no start, `to = null` no end). `forever` equals
    `Partial.empty`.
  - `hasStart`, `hasEnd`, `isOpen` and `isNotOpen` are removed from the two-ended ranges; a two-ended range always
    has both ends. Code that stored `beginningAt(..)` in a field of a two-ended type changes the field to the Partial.
  - Dates BC and beyond year 9999 work in ranges with no edge.
- `ultra/datetime`: `MpLocalTimeSlot.Partial.asValidRange()` is renamed `asValidSlot()` (ULTRA-00343).
- `ultra/datetime`, behaviour change (no compile signal): `from` and `to` of the five Partials default to null.
  kotlinx `Json` (default settings) no longer writes a null end: `{}` instead of `{"from":null,"to":null}`, and
  `{"from":{...}}` instead of `{"from":{...},"to":null}`. A missing key reads as null (it was an error), so a reader
  built before this change (e.g. a cached old JS bundle) throws `MissingFieldException` on the missing key. Slumber
  still writes `to: null`. Generated TypeScript marks both ends optional (`from?: ... | null`); regenerate clients
  (ULTRA-00343).
- `ultra/datetime`, stored data: nothing translates the old values. A range stored with -10000-01-01 /
  +10000-01-01 (ts -377736739200000 / 253402300800000) reads as a two-ended range of those dates, also into a
  `Partial` field. Querying an open range needs the null case. For the half-open ranges (instant, zoned,
  `MpLocalDateRange`), "contains t": karango
  `(IS_NULL(r.p.from) OR r.p.from.ts LTE t) AND (IS_NULL(r.p.to) OR r.p.to.ts GT t)`, monko
  `and(or(Filters.eq(from, null), from.ts lte t), or(Filters.eq(to, null), to.ts gt t))`. The closed
  `MpClosedLocalDateRange.Partial` includes its `to`, stored as the `ts` of that day's start in UTC, so its end uses
  GTE / `gte` with `t` the `ts` of the day asked for; GT would drop the last day (ULTRA-00343).
- `ultra/datetime`, behaviour change: `numberOfDays` of `MpLocalDateRange` and `MpClosedLocalDateRange` counts
  calendar days: `to` minus `from`, plus 1 for the closed range, 0 when invalid, at most `Int.MAX_VALUE`.
  `numberOfNights` and `asListOfDates()` follow. Ordinary ranges count as before; 2024-01-01 to 12000-01-01 is
  3,643,659 days (was 2,913,175); -12000-03-15 to -12000-03-20 is 5 days (was -730,405 with an empty list); a span of
  `Int.MAX_VALUE` days or more gives `Int.MAX_VALUE` and a list cut there. Removing the clamp also removed its
  incidental bound: a crafted range can now ask `asListOfDates()` for up to `Int.MAX_VALUE` dates, so with user input
  check `size` before `map` or `toList()` (ULTRA-00343).
- `ultra/datetime`, behaviour change: `DateTimeRangeConverter` (`toZonedTimeRange`) no longer clamps to
  -10000-01-01 / +10000-01-01 (ULTRA-00343).
- `ultra/datetime`, behaviour change: the four range types answer the same edge cases alike (ULTRA-00343):
  - `isAdjacentTo` is false when either range is empty or reversed (`10:00-11:00` and `11:00-11:00` were adjacent;
    slots behave so since 0.119.0). `MpZonedDateTimeRange.isAdjacentTo` compares by instant: one instant in two zones
    is adjacent now.
  - `touches` is false when either range is reversed (`from` after `to`); an empty range still touches as a point.
    `mergeWith` follows: a reversed range is no longer swallowed, both ranges come back sorted.
  - `duration` of a reversed `MpInstantRange` or `MpZonedDateTimeRange` is `Duration.ZERO` (was negative).
  - `MpClosedLocalDateRange.asOpenRange` (and its Partial's) throws `DateTimeArithmeticException` on a `to` of
    999999999-12-31, `MpLocalDateRange.asClosedRange` (and its Partial's) on a `to` of -999999999-01-01: no day
    after / before exists.
- `karango/core`, `monko/core`, behaviour change: `remove(entity)` fires the `OnAfterDelete` hooks only when the
  delete removed something (`RemoveResult.count > 0`). Removing an entity that is already gone, for example the second
  of two concurrent deletes, returns count 0 and runs no hook; before, the hooks ran on every call. Hooks that relied
  on running for a missing document must now check before deleting (ULTRA-00366).
- `karango/core`, behaviour change: `remove(idOrKey)`, and so `remove(entity)`, return count 0 only when the document
  is already gone (Arango error 1202). Every other Arango error is now thrown as `KarangoQueryException`: a lock
  conflict with another transaction (1200), a timeout, a permission error or a connection failure, as Monko does; also
  a missing collection (1203), where Monko reports 0. An empty key (e.g. `"collection/"`) gives count 0 without a
  query, as on Monko. Before, every query error was reported as count 0. Callers that relied on a quiet 0 must catch
  the exception; a 1200 means the delete did not happen and may be retried. The bulk `remove(entities)` stays
  best-effort (ULTRA-00367; ULTRA-00369 follows).

### New

- `ultra/datetime`: the five `Partial`s (`MpInstantRange.Partial`, `MpZonedDateTimeRange.Partial`,
  `MpLocalDateRange.Partial`, `MpClosedLocalDateRange.Partial`, `MpLocalTimeSlot.Partial`) answer queries:
  `hasStart`, `hasEnd`, `isOpen`, `isNotOpen`, `contains(point)`, `contains(range)`, `contains(partial)`,
  `intersects(range)`, `intersects(partial)`. A null end is unbounded; ends in the wrong order contain nothing, no
  exception. The zoned Partial compares by instant and also has `contains(MpLocalDateTime, zone)`. On the slot Partial
  a null `from` is 00:00 and a null `to` is 24:00 (`Partial()` is the whole day, `Partial(from = 22:00)` is 22:00 to
  24:00), and `to` before `from` runs overnight (ULTRA-00343).
- `ultra/datetime`: conversions keep a null end null: `atZone` on the instant and zoned Partials, `toInstantRange` on
  the zoned one, `asOpenRange` / `asClosedRange` on the date Partials. No arithmetic on a Partial (ULTRA-00343).
- `ultra/datetime`: `MpLocalTimeSlot.beginningAt(time)` and `endingAt(time)` return the slot Partial;
  `completeDay` stays the whole day (ULTRA-00343).
- `kraft/testing`: pointer helpers (`pointerDown`, `pointerMove`, `pointerUp`, `pointerCancel`, enter / leave / over /
  out) dispatch a real `PointerEvent` with `x` / `y` (default: the element's centre), `pointerType`, `pointerId`,
  `isPrimary`, `button` and `buttons`; mouse helpers take `x` / `y`, `button`, `buttons`; both take `ctrlKey`,
  `shiftKey`, `altKey`, `metaKey`. `click(...)` with arguments dispatches a `MouseEvent`; `click()` stays
  `HTMLElement.click()` (ULTRA-00279).
- `kraft/testing`: `dragTo(target)` and `dragTo(x, y)` drive a pointer drag of the first matched element, such as a
  `DndManager` one: pointer capture modelled (`setPointerCapture`, and a touch captured by the pressed element), else
  the element under the pointer; the target measured again once the drag started; waiting for re-renders. It fails
  before any event when the source or the end lies outside the viewport or an element is detached or not rendered,
  and cancels the drag (`pointercancel`) when the end leaves the viewport midway (ULTRA-00279).
- `kraft/testing`: `keyDown`, `keyUp` and `dispatchKeyboard` take `ctrlKey`, `shiftKey`, `altKey`, `metaKey` and
  `altGraphKey` (ULTRA-00279).

### Changed

- `kraft/testing`: the pointer helpers dispatch a `PointerEvent` (was a plain `Event`) at the element's centre, of
  pointer 1 of the mouse, primary; `buttons` 1 on `pointerDown` only, `button` -1 on moves and enter / leave / over /
  out, `pressure` 0.5 while a button is held. Mouse helpers carry the element's centre as `clientX` / `clientY`, and
  `detail` (1 on click, mousedown, mouseup; 2 on dblclick). Mouse helpers and `keyDown` / `keyUp` are now
  cancelable; mouse, pointer and keyboard events are composed when they bubble. A bare `mouseMove()` or
  `pointerMove()` stays a hover (`buttons` 0): pass `buttons = 1` for a held move (ULTRA-00279).

### Performance

- `ultra/kontainer`: faster kontainer creation and service provision, no behaviour change (ULTRA-00351). Measured with
  the new JMH harness (`:ultra:kontainer-benchmarks:jmh`) on a 254-service blueprint: `create` without overrides from
  3.4 us and 12.7 KB to 15 ns and 264 B; a typical request mix (create, then ten typical gets) from 8.4 us and 20 KB to
  3.9 us and 5.5 KB; a hot `get` from 29 ns to 14 ns with no allocation. A kontainer shares the blueprint's provider map
  and keeps its overrides in a map of its own; the blueprint caches each type's single candidate.
- `ultra/kontainer`: an override at `create` or `clone` no longer captures a stack trace. Its code location in the debug
  info names the class where the override lambda was written (without the per-run `$$Lambda...` suffix) instead of the
  useless `ServiceProviderFactory.<init>`. `create` with one override from 1.3 us and 1.7 KB to 0.12 us and 1.0 KB
  (ULTRA-00353).
- `ultra/cache`: the default `ObjectSizeEstimator` has a bounded cost (an identity set instead of a linear scan, plus
  the sampling and the cap above). One estimate of 10 000 strings: JVM 17 ms to 0.03 ms, JS 450 ms to 0.2 ms, native
  3.7 s to 0.7 ms (ULTRA-00159).

### Fixes

- `ultra/kontainer`, behaviour change (no compile signal): `getAll`, `List<T>` and `Lazy<List<T>>` injections and
  `Lookup<T>.get` hand out each candidate's own service, in candidate order. A candidate that is a super type of another
  registered candidate made them throw `ServiceAmbiguous`. `get` and `getOrNull` are unchanged. Blueprints that inject a `List` or `Lookup` of the super type are unaffected. `getAll` of five from
  104 ns to 65 ns (ULTRA-00352).
- `ultra/kontainer`: `DynamicOverrides.Builder` hands out a copy of its overrides; a builder kept after `create` and
  used again no longer changes what later clones of that kontainer get (ULTRA-00353).
- `ultra/kontainer`, behaviour change (no compile signal): the override given last wins. A class given again with
  `with` moves to the end, and a clone's overrides take precedence over the parent's. Before, with two overrides for
  one service under different classes, `create { with(Base){A}; with(Derived){B} }.clone { with(Base){C} }` kept B.
  Override lambdas also run in the order given: at `clone` the parent's remaining lambdas first, then the clone's
  (ULTRA-00355).
- `kraft/core`: an addon registered with `lazy = true` loads on its first read or subscribe, as documented; it was
  loaded at app start like every other addon. A lazy addon read once in an event handler is `null` on that first read
  (ULTRA-00357).
- `funktor/rest`: the error for an empty `authorize {}` no longer advises `public()` inside it, which always fails in
  an `ApiRoutes` group; it points to a separate group with `authFloor = { public() }`. The `public()`/`forbidden()` and
  `validateChain` KDocs say the same (ULTRA-00360).
- `monko/core`, behaviour change (no compile signal): `remove(entity)` called through a `Repository<T>` reference
  (`Database.getRepository`, generic code) now runs `OnAfterDelete`, as Karango does; it deleted without the hook
  (ULTRA-00359).
- `ultra/maths`: `Ease.In.elastic` returns the standard curve (it was NaN for most inputs), and `Ease.In.bounce` runs
  from 0 to 1 (it ran from 1 to 0) (ULTRA-00358).
- `funktor-demo`: the sdkgen-app dev server moves from 36591 (b2b-app's port) to 36593 with `strictPort` (ULTRA-00360).
- `ultra/cache`: `ObjectSizeEstimator` is a `fun interface`, so a lambda works: `maxMemoryUsage(bytes) { obj -> ... }`.
  `ObjectSizeEstimator()` and `ObjectSizeEstimator(config)` still give the default estimator (ULTRA-00159).
- `ultra/cache`: a size estimator throwing for a new entry charges a fallback (new `maxMemoryUsage(maxMemorySize,
  estimator, fallbackSize)`, default 1 024 bytes; zero or below counts as the default) instead of 0; an existing entry
  keeps its previous size. Entry sizes and the total saturate at `Long.MAX_VALUE` and are never negative; a collection,
  map or array whose size is no count (negative, or on JS no number) is charged flat and counted as a failure. The
  default estimator never throws: a part it cannot walk is charged flat and counted in the loop's failure line
  ("size estimate (part charged flat)") (ULTRA-00159).
- `ultra/cache`: `maxMemoryUsage` estimates an entry when it is written; reads reuse that size (a value changed in
  place keeps its old size) and still count as an access (ULTRA-00159).
- `ultra/cache` on JS: a size estimator, behaviour, eviction listener or refresh loader throwing a value that is no
  Error (`throw 'x'`), or a Proxy whose type checks throw, no longer ends the processing loop; it is counted as a
  failure. A getter that throws, or a Proxy that refuses to be inspected, is charged flat and counted. An own property
  holding a function counts its reference. A forged `byteLength` or `Blob` size saturates (ULTRA-00159).
- `ultra/datetime`: `MpClosedLocalDateRange.intersects(MpClosedLocalDateRange)` is true for two ranges that share
  only a boundary day (2024-01-01..2024-01-05 and 2024-01-05..2024-01-09); it was false while the half-open overload
  said true (ULTRA-00343).
- `ultra/datetime`: `MpClosedLocalDateRange` no longer throws on a range ending on 999999999-12-31 in `isValid`,
  `contains`, `intersects` (both overloads), `touches`, `isAdjacentTo`, `numberOfDays`, `numberOfNights`,
  `asListOfDates`, `compareTo`, `mergeWith`, `cutAway` and `Partial.asValidRange()`; nor does
  `MpLocalDateRange.intersects(MpClosedLocalDateRange)` (ULTRA-00343).
- `ultra/datetime`: `MpZonedDateTimeRange.cutAway` with nothing to cut returns the range itself; it returned a copy
  with `to` moved into `from`'s zone (ULTRA-00343).
- `ultra/datetime`: `compareTo(MpDatePeriod)` of `MpLocalDateRange` and `MpClosedLocalDateRange` no longer throws
  when `from` plus the period lies past the platform's dates; it compares by calendar day (ULTRA-00343).
- `ultra/datetime`: `MpLocalDate.numDaysInMonth`, `atLastOfMonth()`, `toEnclosingMonthRange()` and
  `getDatesInMonth(..)` work in the last month the platform has (999999999-12); they threw (ULTRA-00343).
- `ultra/datetime`: `MpLocalTime.parse` fails with "Could not parse MpLocalTime" (it named MpLocalDate). The KDoc of
  `MpZonedDateTimeRange.compareTo(period)` says it throws when `from` plus the period lies past the platform's
  dates (ULTRA-00343).

### Docs

- Every library's docs pages, LLM files and READMEs checked against the code, except datetime (after ULTRA-00343):
  dozens of examples that did not compile or threw, wrong behaviour claims and dead links fixed. The streams artifact
  is `io.peekandpoke.ultra:stream`; the docs named `streams` (ULTRA-00338, ULTRA-00356).
- `ultra/cache`: the eviction and refresh pages and the LLM mirror describe the estimator (what it counts, which way
  it errs per platform, its cost, the over-budget rule), how to build and plug in your own, the monotonic clock, the
  TTL fallbacks and the refresh semantics (ULTRA-00326).
- `ultra/datetime`: every datetime page and the LLM mirror checked against the code (the last library of the
  ULTRA-00356 truth audit): `MpMonth` / `MpDayOfWeek`, `offsetSecondsAt`, a zoned value keeps its instant (and its
  ISO text loses the later of two equal wall times in a DST overlap: store the instant), `EndOfDay`, open ranges as
  `Partial`, the slot redesign, the open-range queries for karango and monko; examples that did not compile or
  showed wrong output fixed (ULTRA-00339).

### Build

- `karango/core`, `monko/core`: `ultra:vault` is an `api` dependency; a consumer with only `karango:core` or
  `monko:core` can name Vault types, Kontainer, Kronos and the logging module (ULTRA-00359).
- `ultra/kontainer`: the JMH harness lives in the unpublished module `ultra/kontainer-benchmarks` (`console/wt-gradle.sh
  :ultra:kontainer-benchmarks:jmh`); the published `ultra/kontainer` applies no JMH plugin (ULTRA-00353).

## 0.119.0

### Breaking changes

- `ultra/datetime`, behaviour change: a zone id not shaped like an IANA region id is refused with
  `IllegalTimeZoneException("Invalid zone id: '…'")` before any platform lookup: longer than 64 characters, a character
  outside `A-Z a-z 0-9 _ + - /`, or an empty path part (leading, trailing or doubled `/`). Native: `Europe/./Berlin`,
  `Europe//Berlin`, `Europe/Berlin/` and `./Europe/Berlin` resolved as Berlin, now they are refused. JVM and JS: they
  refused such ids already, only the message changes. The message echoes the id in single quotes
  (`Invalid zone id: ''` for an empty one), at most 64 characters with `...` after the quote when cut, anything but
  printable ASCII as `?`; the JS "Unknown time zone" messages quote and bound the id the same way. On every platform
  `MpTimezone.kotlinx` applies the same check to region ids, and on the JVM so does `MpTimezone.jvm` before
  `ZoneId.of`: a bad id there throws `IllegalTimeZoneException` with the bounded message instead of java.time's
  `DateTimeException` with the raw id. Fixed-offset ids (`UTC+01:00`) are unaffected, and `MpTimezone.of` does not
  check, so stored values still decode. Case variants on a case-insensitive file system (macOS, mingw) are not refused
  by this (ULTRA-00317).
- `ultra/datetime`, behaviour change: `splitWithGaps` no longer takes durations and gaps modulo 24 h. `08:00-20:00`
  by 25 h or by `Duration.INFINITE` now yields no slots (was twelve 1-hour slots, resp. one). A gap of 24 h was
  treated as a gap of 0 h, a gap of 20 h looped or wrapped to slots outside the slot; both now leave room for one slot
  only. (ULTRA-00215).
- `ultra/datetime`: `MpLocalTimeSlot` is a start and a duration. Create it with `MpLocalTimeSlot.of(from, duration)`
  or `of(from, to)`; the constructor `MpLocalTimeSlot(from, to)` is gone (private), and `copy` with it.
  - `to` is derived: the clock time of the end (24:00 for an end at midnight); `endDayOffset` / `crossesMidnight` say
    whether it is a later day. Overnight slots (22:00 to 02:00) and slots longer than a day exist now.
  - New: `isEmpty`, `MAX_DURATION_MILLIS` (2^53 - 1 ms, about 285,000 years). A slot is always finite:
    `of(from, duration)` cuts every longer length to it, `Duration.INFINITE` included (ULTRA-00343).
  - The start wraps into the day: `of(EndOfDay, d)` starts at 00:00 (ULTRA-00341).
- `ultra/datetime`, behaviour change (no compile signal):
  - `of(from, to)` and `ofSecondsOfDay(from, to)` with `to` before `from` are an overnight slot; they were an invalid
    one (`isValid` false, negative `duration`). Equal times are an empty slot, as before (also 24:00 to 24:00).
  - `of(from, duration)` keeps the whole duration: `of(10:00, 25.hours)` was the 1-hour slot 10:00 to 11:00 (the end
    wrapped), now it is 25 hours; `of(23:00, 2.hours)` was invalid, now it is overnight; a negative duration is an
    empty slot at `from`.
  - `Partial.asValidRange()` with `to` before `from` returned null (a form's "end before start" check) and now returns
    an overnight slot; only equal times give null.
  - A decoded slot is no longer bounded by one day: code that relied on `isValid` now accepts slots of up to about
    285,000 years.
  - `val (from, to) = slot`: `component2()` is the `duration` now.
  - Without a date a slot is a daily pattern on the 24-hour clock: `contains`, `intersects`, `touches`,
    `isAdjacentTo`, `mergeWith` and `cutAway` work across midnight; `contains(EndOfDay)` counts 24:00 as 00:00 (it was
    false); a slot of 24 hours or more covers the whole clock.
  - `MpLocalDate.toRange(slot, zone)` ends by the clock on the day `endDayOffset` later: a night slot lasts 7 or 9 real
    hours on DST nights. A start or end in a skipped hour moves to the first existing time (02:30 becomes 03:00; it
    moved by the gap length, to 03:30), a repeated hour takes its first occurrence, and a slot that starts and ends
    on a skipped date is empty at the next day's start (one that runs into the next day keeps that part); such cases
    gave inverted ranges before (ULTRA-00341).
  - `MpLocalDate.toRange(slot, zone)` always returns a two-ended range. An end the platform cannot represent stops at
    its last representable time (in the browser, in a region zone: +275760-09-11T00:00 local; at the far end of the
    date range: the last instant of 999 999 999-12-31; on native in a region zone 999 999 999-12-29T00:00 local). A
    start it cannot represent throws `IllegalArgumentException` naming the date, the zone and the accepted interval;
    an invalid zone id is an `IllegalTimeZoneException`, whatever the date (ULTRA-00343).
  - `isAdjacentTo` with an empty slot is always false; it was true when the empty slot's point sat on the other's
    end (`10:00-11:00` and `11:00-11:00`).
- `ultra/datetime` and `ultra/slumber`, stored format: a slot is stored as `{from, duration, to}` in milliseconds
  (`to` derived, ignored on read; a duration is at most 9007199254740991, a larger stored number reads back as
  that). Both decoders still read the old `{from, to}` (`to` before `from` as overnight; a stored `{0, 86399999}`
  reads as 23:59:59.999 long). A reader of an older version reads `{from, to}`: slumber ignores `duration`, a
  kotlinx `Json` without `ignoreUnknownKeys` fails on it. There an overnight slot comes out invalid, and a slot of
  24 hours or more as its clock times only. Update readers before writers (ULTRA-00341).
- `ultra/datetime`, breaking: `splitWithGaps` loses `maxSlots` and never throws; it returns a lazy view
  (`ComputedList`; read-only, not a `MutableList`) of at most `Int.MAX_VALUE` parts, and walks overnight and
  multi-day slots. With user input, check `size` before `map` / `toList()`: nothing else bounds the count
  (ULTRA-00341).
- `ultra/datetime`, behaviour change (no compile signal): `MpLocalDateRange.asListOfDates()` and
  `MpClosedLocalDateRange.asListOfDates()` return a lazy view (`ComputedList`) instead of a built list. Same type
  (`List<MpLocalDate>`), same elements; any length is cheap to create and to read (`forever.asListOfDates()` included).
  - Each read computes the date again: equal, not the same instance.
  - `toList()`, `map`, `filter`, `sorted` build a real list of every date: for an open range that is millions.
  - It is not a `MutableList`: a cast to `MutableList` or `ArrayList` that used to work now fails.
  - `toString()` no longer lists every date: `ComputedList(size=N, [d0, d1, d2, ...])` (ULTRA-00341).
- `mutator`, behaviour change (no compile signal): a write through a held element mutator of a `ListMutator` is
  dropped silently when its row is gone (removed, cleared, the whole list replaced or reset) or holds another instance
  than the mutator last saw (another element mutator, `set`, a reorder such as `sort`, `reverse` or `shuffle`, or a
  move such as `add(j, removeAt(i))`, as in drag and drop). Before, the write followed the element by identity. The
  element mutator keeps its value, so a later write that does land carries the dropped change. The check is identity:
  for strings, numbers and booleans an equal value written by someone else may or may not count as the same instance,
  depending on platform and interning (ULTRA-00234; design ticket ULTRA-00323).
- `mutator`, behaviour change (no compile signal): the `ListMutator` list iterator throws `NoSuchElementException`
  from `next()`/`previous()` past the ends (was `IndexOutOfBoundsException`), `IllegalStateException` from
  `remove()`/`set()` without a preceding `next()`/`previous()`, and `IndexOutOfBoundsException` from
  `listIterator(index)` outside `0..size` (was unchecked) (ULTRA-00234).
- `ultra/kontainer`: the injection type is split into what a service is and what it is bound to (ULTRA-00319).
  `InjectionType` and `ServiceProvider.Type` are gone. A service now has a `ServiceType` (`Singleton`, `Prototype`),
  a `ServiceKind` (`Static`, `Dynamic`, `SemiDynamic`) and an `overridden` flag. Only `Static` and `Dynamic` are
  declared; `SemiDynamic` is derived. A prototype that reaches something dynamic is now reported as
  (`Prototype`, `SemiDynamic`), where it was `Prototype`. What is created when, how often, and which instance is
  shared does not change. To migrate:
  - `provider.type == ServiceProvider.Type.Singleton` -> `type == ServiceType.Singleton && kind == ServiceKind.Static`
  - `Type.SemiDynamic` -> `ServiceType.Singleton` with `ServiceKind.SemiDynamic`
  - `Type.Dynamic` -> `ServiceType.Singleton` with `ServiceKind.Dynamic` and `overridden == false` (an overridden
    provider also reports Singleton and Dynamic; the old `Type.Dynamic` excluded overrides)
  - `Type.DynamicOverride` -> `ServiceType.Singleton`, `ServiceKind.Dynamic`, `overridden == true`
  - `Type.Prototype` -> `type == ServiceType.Prototype`; the kind is `Static`, or `SemiDynamic` when it reaches
    something dynamic
  - `ServiceDefinition.injectionType` -> `type` and `kind`, as declared: `InjectionType.Singleton` ->
    (`Singleton`, `Static`), `InjectionType.Dynamic` -> (`Singleton`, `Dynamic`), `InjectionType.Prototype` ->
    (`Prototype`, `Static`)
  - `ServiceDefinition.withType(t)` -> `withScope(type, kind)`
  - `KontainerBuilder.InjectionTypeUpgrade` -> `RedefinitionUpgrade`, same rule
  - `ServiceProvider.Provider.forInstance(type, definition, instance)` -> `forOverride(definition, instance)`;
    `forGlobalSingleton(definition)`; `forDynamicSingleton(kind, definition)`;
    `ServiceProvider.ForSingleton(kind, definition)`, `ForPrototype(kind, definition)`,
    `ForOverride(definition, instance)` (was `ForInstance`; always a dynamic singleton that is overridden).
    `forDynamicSingleton` refuses `ServiceKind.Static`. The public constructor
    `ServiceProvider.ForPrototype.Provider(definition)` is now `ForPrototype.Provider(kind, definition)`
  - `DebugInfo.ServiceDebugInfo.type` is a `ServiceType`, with new `kind`, `overridden` and `semiDynamicBecauseOf`;
    `DebugInfo.ServiceDefinitionInfo.injectionType` -> `type` and `kind`
  - `KontainerTools.dumpKontainer()` has a new `Kind` column; a semi dynamic service names what made it so
- `ultra/kontainer`, behaviour change (no compile signal): the redefinition rule. The first definition fixes whether
  a service is a singleton or a prototype; a plain static singleton can still be replaced by anything. If either
  definition is dynamic, the service is dynamic. `prototype(X)` then `dynamic(X)` or `dynamicPrototype(X)` now gives
  a dynamic prototype (was a static prototype), so singletons injecting `X` become one per kontainer. An override of
  `X` at create is still refused; the message now names it as a dynamic prototype (ULTRA-00331).
- `ultra/kontainer`, behaviour change (no compile signal): `KontainerBlueprint.extend` applies the redefinition rule
  against the base blueprint. Silent. Eight of the 16 pairs change, base then extension (all 16 are pinned in
  `ExtendRedefinitionCharacterizationSpec`):
  - `dynamic` then `singleton`: stays a dynamic singleton, and its users stay one per kontainer (it became a global
    singleton and its users global).
  - `dynamic` then `prototype` or `dynamicPrototype`: one instance per kontainer (was one per injection), and an
    override at create is now accepted where it was refused. For `dynamic` then `prototype`, a singleton injecting it
    goes from global to one per kontainer.
  - `prototype` then `singleton`: stays a prototype, one instance per injection (it became a global singleton).
  - `prototype` then `dynamic`: a dynamic prototype (was a dynamic singleton). One instance per injection, and
    `extended.create { with { X() } }` throws `KontainerInconsistent` where it was accepted.
  - `dynamicPrototype` then `singleton`: stays a dynamic prototype, its users stay one per kontainer (it became a
    global singleton).
  - `dynamicPrototype` then `prototype`: stays a dynamic prototype, its users stay one per kontainer (it became a
    static prototype and its users global).
  - `dynamicPrototype` then `dynamic`: a dynamic prototype (was a dynamic singleton). One instance per injection, and
    an override at create throws `KontainerInconsistent` where it was accepted (ULTRA-00330).
- `ultra/kontainer`: `Kontainer`, `InjectionContext` and `KontainerBlueprint` cannot be registered. Every form of
  `singleton`, `prototype`, `dynamic`, `dynamicPrototype` and `instance` is refused, in `kontainer { }`, a module and
  `extend`: `KontainerInconsistent("<class> is managed by the kontainer itself and cannot be registered")`, thrown at
  the defining call. Before, the registration was accepted silently and the built-in still provided its value, though
  the declared form could change its reported type and kind: `prototype(Kontainer::class)` made a singleton injecting
  only `Kontainer` a global singleton that held the first request's kontainer (ULTRA-00336).
- `ultra/kontainer`: the built-ins cannot be overridden at `create` or `clone`:
  `KontainerInconsistent("<class> is managed by the kontainer itself and cannot be overridden")`. Before, overrides
  of `Kontainer` and `InjectionContext` were accepted, and services injecting `Kontainer` got the foreign one
  (ULTRA-00336).
- `ultra/kontainer`: `Kontainer.clone { with { ... } }` runs the same checks as `create`. An override for a
  non-dynamic throws `KontainerInconsistent("Unexpected dynamics were provided: ...")` (was `ServiceNotFound`); an
  override of a built-in is refused as at `create`. No override lambda runs before a refusal, at `create` or at
  `clone`: in 0.118.0 a refused clone ran the parent's override lambdas first, and an override matching two dynamics
  was refused only after the lambdas listed before it had run (ULTRA-00332, ULTRA-00336, ULTRA-00344).
- `ultra/kontainer`, behaviour change (no compile signal): a blueprint remembers its validation result. Every
  `create` of an invalid blueprint throws `KontainerInconsistent` with the same message, before the override block
  runs. Before, only the first did: later creates succeeded, and `get` failed with `InvocationTargetException` or
  worse. A `create` arriving while another one validates now waits for the result; before, it skipped validation
  (ULTRA-00327).
- `ultra/kontainer`, behaviour change (no compile signal, can stop an app at boot): the cycle check and the
  dependency graph read what each parameter provider announces, so every injection form takes part.
  - A dependency cycle through `List<T>` is now a validation error at the first `create` ("Kontainer has circular
    dependencies!", with the hint to use `Lazy<T>`). Before, validation passed and `get` ended in
    `StackOverflowError`.
  - The likeliest hit is a service that injects a `List` of its own super type, which puts it in its own list:
    `CompositeHandler(all: List<Handler>) : Handler`. Before, it booted and `get` overflowed; now the first `create`
    fails. `Lazy<List<Handler>>` only defers this, because the list still contains the composite. The fix is to
    register the composite under a type outside the list.
  - The `Lazy<T>` hint helps only when `.value` is first read after construction.
  - `Lazy<T>`, `Lazy<List<T>>` and `Lookup<T>` still break cycles; promotion to SemiDynamic is unchanged
    (ULTRA-00328).
- `ultra/kontainer`, behaviour change (message): every single-service injection (`T`, `T?`, `Lazy<T>`) whose type has
  several candidates is reported as ambiguous ("Parameter 'i' is ambiguous. The following services collide: ..."),
  also when a dependency cycle went through it. A decorator, `CachingRepo(inner: Repo) : Repo`, was "Circular
  dependency detected: CachingRepo -> CachingRepo"; `A(i: I)`, `B(a: A) : I`, `C : I` was "Circular dependency
  detected: A -> B -> A". Other parameter errors that the cycle error used to hide now show as well. Both versions
  refuse the blueprint; only the message changes. A decorator names the concrete class (ULTRA-00334).
- `ultra/kontainer`, behaviour change (no compile signal, can stop an app at boot): a nullable injection, `T?` or
  `Lazy<T?>`, whose type has two or more candidate services is a validation error ("Parameter '...' is ambiguous. The
  following services collide: ..."). Before, it injected null silently, and still made the service SemiDynamic when a
  candidate was dynamic. With no candidate it is still null; with one it is injected (ULTRA-00335).
- `ultra/kontainer`: the `ServiceProviderFactory` constructor and `ServiceProviderFactory.dynamics` are internal;
  kontainers are made by `create` and `clone` only. The public constructor ran the override lambdas without the
  checks of `create` (ULTRA-00346).
- `ultra/kontainer`, behaviour change: an override whose class is itself a registered dynamic replaces exactly that
  service. Before, with `dynamic(UserProvider::class)` and `dynamic(AdminUserProvider::class)` both registered,
  `with { AdminUserProvider() }` failed with `ServiceAmbiguous`. Otherwise as before: the one registered dynamic the
  class fits is replaced, several is `ServiceAmbiguous`. Reads through the base type are unchanged: with both
  registered, `get(UserProvider::class)` stays `ServiceAmbiguous`. Injection is unchanged (ULTRA-00345).
- `funktor/insights`: `KontainerCollector.Data.Service.type` is a `String` (was `ServiceProvider.Type`). The wire is
  unchanged: records and the graph API keep the names `Singleton`, `SemiDynamic`, `Dynamic`, `Prototype`,
  `DynamicOverride`; every prototype is `Prototype`, whatever its kind (ULTRA-00319).
- `ultra/cache`: Dependency: ultra:cache no longer depends on ultra:datetime. A project that used datetime only
  through cache must now declare it itself (ULTRA-00159).
- `ultra/cache`: FastCache TTLs run on a monotonic clock (TimeSource.Monotonic) instead of the wall clock: a step of
  the system clock no longer expires entries early or keeps them past their TTL. Time the machine
  spends suspended may not count, so an entry can outlive its TTL in wall-clock terms by the length
  of a pause (as in Caffeine and Guava). New, for tests: FastCache.Builder.timeSource(TimeSource) (ULTRA-00159).
- `ultra/cache`: FastCache TTLs never throw; odd values fall back. A zero or negative TTL means "do not keep": the
  entry expires at the next processing pass. A positive TTL below 1 ms counts as 1 ms.
  Duration.INFINITE never expires. An entry can be served up to its TTL plus two loop periods (ULTRA-00159).
- `ultra/cache`: refreshAfterWrite with a zero or negative refresh TTL no longer reloads every key on every pass:
  entries expire at the next pass and are never refreshed. A hardTtl not above the refresh TTL
  expires entries at hardTtl, unrefreshed (as before) (ULTRA-00159).
- `ultra/cache`: A loop delay of zero or less runs as 1 ms instead of a loop that never suspends (ULTRA-00159).
- `ultra/cache`: maxEntries and maxMemoryUsage are soft bounds (documented): an entry read or written in every
  maintenance pass is not evicted by them, so under such load the cache holds up to the number of
  distinct keys touched within one pass (ULTRA-00159).
- `ultra/cache`: NullableCache: a put while getOrPutAsync runs wins over the provider's result; a provider reaching
  a key its own call chain is resolving fails with IllegalStateException instead of hanging (not
  detected: a cycle across two concurrent callers, or one reached through a coroutine that does not
  inherit the provider's context; a coroutine inheriting it that outlives the provider can get a
  false IllegalStateException); getOrPutAsync runs the provider in a child scope, so coroutines it
  launches into its own context are awaited before caching, an already cancelled caller does not
  start it, and a value computed while the caller was cancelled is discarded; clear() is no longer
  undone by a running provider; a cancelled caller waiting on another caller's provider no longer
  spins (ULTRA-00159).
- `ultra/datetime`, breaking: new `MpMonth` and `MpDayOfWeek` enums (`number` / `isoDayNumber`; `of(n)`, which throws
  for a bad number, `ofOrNull(n)`, `ofOrDefault(n, default)`; converters `kotlinx` / `mp`, on the JVM `jvm` / `mp`).
  `month` and `dayOfWeek` on `MpLocalDate`, `MpLocalDateTime` and `MpZonedDateTime` return them instead of
  kotlinx's `Month` / `DayOfWeek`. Every function that takes a month or a day of week accepts both (ULTRA-00210).
- `ultra/datetime`, behaviour change (no compile signal): a comparison of `month` / `dayOfWeek` with a kotlinx entry
  through an untyped API compiles and is now false: `date.month.equals(Month.APRIL)`, kotest's
  `date.month shouldBe Month.APRIL`, `assertEquals(Month.APRIL, date.month)`, a lookup in a `Set<Any>` or `Map<Any, …>`.
  `==` and `when` against kotlinx entries do not compile. `name`, `ordinal` and `toString()` are unchanged, so values
  stored by name keep their meaning (ULTRA-00210).
- **Before you update** (removed API): `MpTimezone.offsetAt(MpInstant)` and `TimeZone.offsetAt(MpInstant)`, which
  returned kotlinx's `UtcOffset`: use `offsetSecondsAt` / `offsetMillisAt`. Changed return types: `month` → `MpMonth`,
  `dayOfWeek` → `MpDayOfWeek` (use `.kotlinx` where a kotlinx value is needed) (ULTRA-00210).
- `ultra/datetime`, behaviour change: `MpZonedDateTime` keeps its instant (ULTRA-00211). Both sides of a DST overlap
  are now distinct values: `MpInstant.atZone`, the kotlinx serializer, the slumber codec, `ZonedDateTime.mp` and
  `MpZonedDateTime.jvm` used to move the second half one hour back (e.g. Berlin 2022-10-30T02:30+01:00 became +02:00),
  and a load + save wrote the wrong `ts`. The stored and wire format are unchanged.
- `ultra/datetime`, behaviour change (no compile signal): `MpZonedDateTime` equality compares instant and zone, no
  longer local time and zone, so the two sides of a DST overlap are no longer equal. To compare by point in time,
  whatever the zone, use `isSameInstant` (ULTRA-00211).
- `ultra/datetime`, behaviour change (no compile signal): `MpZonedDateTime.compareTo` orders by instant, then by local
  date-time, then by zone id (like java.time), so it is `0` exactly when `equals`. For two values at the same instant
  in different zones, `a <= b && a >= b` and `isEqualTo` no longer mean "same instant" (use `isSameInstant`), a
  `sortedSetOf` keeps both, and `minOf` / `maxOf` / sorting order them by local time and zone.
  `MpZonedDateTimeRange` compares its endpoints by instant in every ordering predicate, unchanged; `isAdjacentTo` and
  `equals` go by equality, as before. kraft's generic comparable form rules
  (`inRange`, `greaterThanOrEqual`, …) on `MpZonedDateTime` bounds in another zone now decide the exact boundary instant
  by local time and zone (ULTRA-00211).
- `ultra/datetime`, behaviour change (no compile signal): a time in a DST gap now reads back as the resolved time:
  `MpZonedDateTime.of(2022-03-27T02:30, Berlin).hour` is 3, not 2 (its instant was already 03:30). So a value built
  from a gap time now equals the value at its resolved instant (ULTRA-00211).
- `ultra/datetime`, behaviour change (no compile signal): `MpZonedDateTime.toString()` shows the offset, e.g.
  `MpZonedDateTime(2022-10-30T02:30:00.000+01:00[Europe/Berlin])`, so the two sides of an overlap print differently.
  `toIsoString()`, the stored `human` field and the wire format are unchanged (ULTRA-00211).
- `ultra/datetime` (JVM), behaviour change (no compile signal): `MpZonedDateTime.jvm` and `ZonedDateTime.mp` are exact
  over the whole range: beyond about ±292 million years `.jvm` clamped and `.mp` threw `ArithmeticException`. Both stay
  at millisecond precision (ULTRA-00211).
- `ultra/datetime`, behaviour change (no compile signal): `MpZonedDateTime.atStartOfDay()`, `atStartOfMonth()` and
  `atStartOfYear()` follow `MpLocalDate.atStartOfDay(zone)` (java.time): when midnight falls into a gap the day starts at
  the end of the gap (Toronto 1919-03-31: 00:30, was 01:00). `atStartOfHour/Minute/Second()` and `atTime()` keep the
  current offset in an overlap (ULTRA-00211).
- **Before you update** (removed API): the public constructor `MpZonedDateTime(datetime, timezone)` - use
  `MpZonedDateTime.of(datetime, timezone)` or `instant.atZone(timezone)`; `MpZonedDateTime.copy(...)` - e.g.
  `x.copy(timezone = tz)` becomes `MpZonedDateTime.of(x.datetime, tz)`; destructuring (`component1/2`)
  (ULTRA-00211).
- `ultra/datetime`: `MpLocalTimeSlot.completeDay` now ends at `MpLocalTime.EndOfDay` (24:00) instead of `Max`
  (23:59:59.999). An app that uses `completeDay` writes `86400000` after the upgrade without any code change.
  - A reader of an older version, including a browser tab left open across a deploy, reads the slot
    `{"from":0,"duration":86400000,"to":86400000}` by its `from` and `to`, as `[00:00, 00:00)`: an invalid slot, so
    "open all day" becomes "never open". Saving it there persists `{"from":0,"to":0}`. Update readers before writers.
  - Slots stored from the old `completeDay` hold `to = 86399999`: `MpLocalTimeSlot.of(Min, Max) == completeDay` is now
    false, and `completeDay.cutAway(MpLocalTimeSlot.of(Min, Max))` is `[MpLocalTimeSlot.of(Max, EndOfDay)]`, a 1 ms slot
    (it was empty).
  - `completeDay.splitWithGaps(1.hours)` gives 24 slots (23 before).
  - A kraft time field bound to `completeDay.to` renders empty (it showed 23:59:59): the browser's time input does
    not accept 24:00 (ULTRA-00341).
- `ultra/datetime`, behaviour change (no compile signal):
  - `hour` can be 24.
  - `MpLocalTime.of(t.hour, t.minute, …)` and `ofMilliSeconds(t.inWholeMilliSeconds())` turn `EndOfDay` into 00:00;
    `parse(toIsoString())`, the decoders and the unchecked constructor `MpLocalTime(t.inWholeMilliSeconds())`
    round-trip it.
  - A JSON client sending `86400000` used to be normalised to 00:00 and is now stored as 24:00.
  - `.kotlinx` and `.jvm` give the last instant of the day for it, which is lossy (`EndOfDay.kotlinx.mp == Max`);
    they threw before.
  - The value `MpLocalTime(86_400_000)` of the unchecked constructor now is `EndOfDay` (ULTRA-00341).
- `ultra/datetime`, behaviour change (no compile signal): `MpLocalTime.parse` refuses an hour of 24 with a non-zero
  rest ("24:00:01", "24:30"), which it used to wrap to 00:00:01 / 00:30; `tryParse` returns null for them.
  `of(24, 0)`, `ofMilliSeconds(86_400_000)` and `ofSecondOfDay(86_400)` still wrap to 00:00 (ULTRA-00341).
- `ultra/datetime`, behaviour change (no compile signal): `MpLocalTimeSlot.of(from, duration)` and
  `ofSecondsOfDay(from, to)` end a slot of exactly 24:00 at `EndOfDay`: `of(23:00, 1.hours)` is `[23:00, 24:00)`, it
  was the invalid `[23:00, 00:00)`. An end beyond 24:00 makes an overnight slot (see the
  slot redesign above). `splitWithGaps` ends a slot reaching 24:00 at
  `EndOfDay` instead of building an invalid last slot ending at 00:00 (ULTRA-00341).
- `ultra/datetime`, behaviour change (no compile signal): `DateTimeRangeConverter.fromHourToHour(_, 24)` (e.g.
  `toZonedTimeRange(zone).fromHourToHour(8, 24)`) ends at the start of the day after the last day; it ended at 00:00
  of the last day. A `fromHour` of 24 still wraps to 00:00 (ULTRA-00341).
- `ultra/datetime` and `ultra/slumber`, stored format: `EndOfDay` is stored as `86400000` milliseconds of day; exactly
  that number reads back as `EndOfDay` (slumber: only a number equal to one day, so `86400000.5` still wraps), and
  every other number wraps into the day as before. A reader of an older version reads `86400000` as 00:00 without an
  error, so update readers before writers (ULTRA-00341).

### New

- `ultra/common`, new: `ComputedList<T>(size) { index -> … }`, a read-only list view that computes each element on
  demand and stores nothing; `RandomAccess`; its `toString()` shows the size and the first three elements
  (ULTRA-00341).
- `ultra/datetime`: `MpLocalTimeSlotRawData`, `MpLocalTimeSlotSerializer`, `MpLocalTimeSlot.toRawData()`,
  `MpLocalTimeSlotRawData.toSlotOrNull()`; `@Slumber.As` on the slot, so karango and monko query paths are `from`,
  `duration`, `to` (ULTRA-00341).
- `ultra/codegen`: the TypeScript runtime has `MpLocalTimeSlot` (`{from, duration, to}`) (ULTRA-00341).
- `ultra/kontainer`: `dynamicPrototype()`, next to `singleton()`, `prototype()` and `dynamic()`, with the same
  overloads. A new instance on every injection like a prototype, bound to the kontainer like a dynamic: a singleton
  injecting one becomes `SemiDynamic`. It cannot be overridden at `create { with { } }`; such an override is refused
  with `KontainerInconsistent` like any other non-dynamic; the message adds that only dynamic singletons can be
  overridden (ULTRA-00319).
- `ultra/datetime`, new API: `MpAbsoluteDateTime.isSameInstant(other: MpAbsoluteDateTime)`, true when both are the
  same point in time, for `MpInstant` and `MpZonedDateTime` and across the two (ULTRA-00211).
- `ultra/datetime`, new: `MpLocalTime.EndOfDay`, the time 24:00, one millisecond after `Max`, for the end of a
  half-open time slot.
  - Its `hour` is 24 and it prints `24:00:00.000`; it counts as 00:00 of the next day in arithmetic, and adding less
    than a millisecond keeps it.
  - `MpLocalDate.atTime(EndOfDay)` is 00:00 of the next day; `atTime(EndOfDay, zone)` and
    `MpZonedDateTime.atTime(EndOfDay)` give the start of the next day.
  - It is produced by this constant, `parse("24:00")` (`"24:00:00"`, `"24:00:00.000"`), the decoders, `completeDay`,
    slot ends of exactly 24:00 (`MpLocalTimeSlot.of`, `ofSecondsOfDay`, `splitWithGaps`) and
    `DateTimeRangeConverter.fromHourToHour(_, 24)` (ULTRA-00341).

### Fixes

- `kraft/addons/pdfjs`: `PagedPdfViewer` and `ScrollingPdfViewer` destroy their document when they unmount, which
  ends its pdf.js worker, also when the document arrives after the viewer unmounted. Before, every visit to a page
  with a viewer left a worker running for the life of the tab. A load that fails destroys its loading task, whose
  worker pdf.js kept otherwise. A `State.doc` handed to `onChange` cannot be used after unmount.
  `PDFDocumentProxy.destroy()` is declared (ULTRA-00349).
- `kraft/addons/signaturepad` and `kraft/semanticui`: `SignaturePad` removes its window `resize` and `endStroke`
  listeners on unmount, and the old `SelectFieldComponent` its document `mousedown` listener. Each removal passed a new
  `::x` reference and so removed nothing: after unmount a resize still called the pad's `onChange` (ULTRA-00350).
- `kraft/addons/threejs`: `ThreeJsComponent` gives up its WebGL context when it unmounts (`renderer.dispose()`, then
  `renderer.forceContextLoss()`). Before, every visit to a page with a `ThreeJs` left a live context behind until the
  canvas was collected; after a handful, the browser dropped the oldest ("Too many active WebGL contexts"), or the
  current page's. `WebGLRenderer.forceContextLoss()` is declared. Requested by Klang (ULTRA-00348).
- `ultra/datetime`: `MpLocalDate.numDaysInMonth` and `getDatesInMonth` come from the calendar. They went through a
  date range clamped to Genesis / Doomsday and returned wrong counts (and lost dates) for months before -10000-01 and
  from 10000-01 on (ULTRA-00341).
- `ultra/kontainer`: the dynamics check no longer keeps the first request's override lambdas, and what they capture,
  alive for the life of the blueprint (ULTRA-00337).
- `ultra/datetime`: `MpLocalTimeSlot.splitWithGaps` no longer loops forever or returns wrapped slots when a step or a
  step plus gap crosses midnight. A duration of 24 h, a slot ending at 23:59:59.999 or a duration under one millisecond
  looped; `08:00-20:00` by 17 h returned four slots, three of them invalid (08:00-01:00, 18:00-11:00, 11:00-04:00),
  now none. Such steps now end the split (ULTRA-00215).
- `ultra/datetime` (native): the zone cache holds only the ids in `MpTimezone.supportedIds`. kotlinx/native resolves
  path variants such as `Europe/./Berlin`, and each spelling used to add a permanent entry, so user-supplied zone ids
  could grow it without bound. Other ids that resolve (zones newer than the list, legacy links such as `ROC`) are
  slower, including the system's own zone when it is not in the list: only the last of them is kept, in one memo slot
  (ULTRA-00217).
- `ultra/datetime` (JS): the zone cache holds only the ids in `MpTimezone.supportedIds`. Intl matches ids
  case-insensitively, so each case spelling of an unlisted id used to add permanent entries. Unlisted ids are slower
  now, including the browser's own zone when it is not in the list: only the last of them keeps its formatter and
  interval cache, in one memo slot. Case variants of the four ids added below are now refused on JS, as on the JVM
  (ULTRA-00217).
- `ultra/datetime`: `MpTimezone.supportedIds` adds `America/Ciudad_Juarez`, `America/Coyhaique`, `Europe/Kyiv` and
  `Pacific/Kanton`, and its KDoc states the contract (ids java.time, Intl and the native tz database all resolve, as
  of tzdb 2025b). `EST`, `HST`, `MST` and `ROC` stay out: java.time refuses them as region ids (ULTRA-00217).
- `ultra/datetime`: faster `Kronos.Mutable.set` on deep chains (ULTRA-00143).
- **funktor/logging: the database log stores stack traces again** (ULTRA-00158). `KarangoLogAppender` and
  `MonkoLogAppender` dropped the error of a log event since 0.109.0, so entries logged with a `Throwable` had no
  stack trace in the logs GUI. They also stamped an entry with the time it was written, not the time it was
  logged; `createdAt` is the event's time now. Funktor's own error logs (internal errors, workers, background
  jobs, repairs, email hooks) hand the exception to the logger: the message is one line, the trace is in the
  entry's `stackTrace`.
- `mutator`: `ListMutator.subList()` no longer throws, and so `slice(IntRange)` works. It returns a read-only snapshot
  of the element mutators in the range: changing an element through it updates the list and notifies its observers;
  adding, removing or replacing elements in the snapshot throws `UnsupportedOperationException`. Unlike
  `List.subList` it is not a view: later changes to the list do not show in it (ULTRA-00234).
- `mutator`: an element mutator of a `ListMutator` (from `list[i]`, `forEach`, an iterator or `subList`) writes to its
  own row, wherever later adds and removes move it. Before, it lost its second change, and with the same instance in
  several rows it could write to another row. A write from inside a list observer through the same element mutator
  now lands (ULTRA-00234).
- `mutator`: the `ListMutator` list iterator's `remove()` and `set()` after `previous()` hit the element before the
  one `previous()` returned, so `reverse()` on the JVM silently corrupted lists of 18 or more elements (ULTRA-00234).
- `mutator`: after `set()` back to a value equal to the baseline, a list, set or map mutator's next in-place change
  also changed the baseline: `isModified()` stayed false and `reset()` restored nothing (ULTRA-00234).
- `mutator`, known limits, documented and not fixed (ULTRA-00322): `remove(element)`, `indexOf` and `contains` take
  the first equal row; the value from `get()` is for reading, and a change made on it in place bypasses the row
  tracking; row tracking belongs to one list-mutator instance, and a generated list property builds a new one on each
  access (ULTRA-00320); the list iterator's own `remove()` and `set()` go by index after a structural change made
  around a live iterator (ULTRA-00324).
- `ultra/cache`: expireAfterWrite and the refresh hard TTL apply to a key read in every pass: only a pending write
  spares an entry from write-based expiry (ULTRA-00159).
- `ultra/cache`: A read or a miss in the same loop window no longer hides a put or a remove. A size bound counts
  what the cache really holds: an entry already gone no longer makes it evict a live one in its place (ULTRA-00159).
- `ultra/cache`: FastCache.clear() tells the expiry, size and refresh behaviours and the statistics. It is not an
  eviction: onEviction handlers and evictionCount do not fire (ULTRA-00159).
- `ultra/cache`: No throwable from a behaviour, eviction listener or refresh loader ends the processing loop or
  reaches the scope's handler (Errors included); a CancellationException thrown by user code is
  treated as a failure. Each eviction listener runs on its own: a throwing one no longer skips the
  others. A size estimator throwing for one entry no longer leaves the memory budget off: that
  entry counts as its previous size, 0 when new (ULTRA-00159).
- `ultra/cache`: Failures are counted and printed once per kind and processing pass, with the count and the
  exception's class only (no key, no message), outside the cache's lock (ULTRA-00159).
- `ultra/cache`: refreshAfterWrite: a refresh replaces only the value it started from (by identity; for booleans,
  enums, small numbers, interned strings and JS primitives any equal value), skips a key written
  after the pass decided to refresh it, drops a refused result without notice, frees its key on any
  failure (also when a pass is cut short before launching it), and keeps serving the stale value
  while it retries every pass. A refresh's result counts as an access and as a put (open:
  ULTRA-00321) (ULTRA-00159).
- `ultra/cache`: StatisticsBehaviour.snapshot() and MaxMemoryUsageBehaviour.totalSize are safe to read from any
  thread (ULTRA-00159).
- `ultra/cache`: JVM ObjectSizeEstimator: field lookup memoized per class; an inner class is no longer charged its
  outer instance. KDoc: the estimator's cost is quadratic in the objects of a value (measured) (ULTRA-00159).
- `ultra/cache`: KDoc: Cache.getOrPut is not atomic; Cache.get returns null for a key cached as null (ULTRA-00159).
- `ultra/datetime`, fix: `MpZonedDateTime.atStartOfPrevious` no longer loops forever when the previous day does not
  exist in the zone (Pacific/Apia and Pacific/Fakaofo skipped 2011-12-30). `atStartOfNext` and `atStartOfPrevious` step
  on the date; on a skipped date they return the start of the day after it, like `atStartOfDay` (from Apia 2011-12-29,
  the next FRIDAY is 2011-12-31T00:00+14:00, a Saturday; it was 2012-01-06; Pacific/Kiritimati skipped 1994-12-31 the
  same way). Second fixed case: where a DST gap ends at or crosses midnight the old loop skipped a whole week
  (America/Nuuk 2024-03-29T23:30, next SATURDAY: was 2024-04-06, now 2024-03-30T00:00-02:00). Ordinary results are
  unchanged (ULTRA-00211).
- `ultra/datetime`, fix: `DateTimeRangeConverter.fromMorningToEvening` ends at the start of the next day. Before:
  - where the last day's own midnight is in a DST gap it ended an hour late (America/Havana 2024-03-10,
    America/Santiago 2024-09-08);
  - on a last day the zone skipped it ended a day late (Pacific/Apia 2011-12-30: 2012-01-01T00:00+14:00, now
    2011-12-31T00:00+14:00);
  - where the next midnight is inside a gap that starts before midnight it ended at the wrong time
    (America/Toronto 1919-03-30: 01:00 EDT, now 00:30 EDT).
  - Ordinary days are unchanged (ULTRA-00341).

## 0.118.0

### Breaking changes

- **Funktor insights only runs in development, and its API answers 404 where it is not active** (ULTRA-00225).
  With the app's insights switch on (`funktor.insights.enabled`, ULTRA-00301) outside `dev`, `test` or QA the boot
  fails with an `AppStartException` naming the environment. Every other name counts as production, `staging` and a
  misspelt one too. The insights endpoints answer 404 to a superuser while the app's switch is off or the
  environment does not allow it; before, the graphs were served even where nothing was recorded. A caller below superuser still gets the 401. The `runtime` slice now redacts system
  properties whose name looks secret (the header rule's pattern, plus `key`, `pass`, `pwd`, and `sun.java.command`) or
  whose value carries a URL password or a `password=` parameter. Older depot records are not rewritten: those written
  before this keep their properties, and those written before 2026-10-19 may hold raw AQL with its values inlined,
  labelled `aql`, or a `$`-prefixed hash key in `mongo-bound` text (ULTRA-00228). Clear the depot (default
  `./tmp/depot/insights`) on upgrade.

- **Monko's query printer walks only known query operators** (ULTRA-00228). A document is printed as structure only
  when every `$` key is an operator Mongo allows there (`$eq`, `$in`, `$elemMatch`, … at a value position; `$and`,
  `$text`, `$expr`, … at a query position); any other document, also one keyed by a `$`-prefixed password hash or
  carrying an unknown operator, is one bound value (`@p1:object`). An insights record of a query with a misspelt
  operator therefore no longer shows the operator.

- **Karango: `AqlTypedQuery.LANGUAGE` and `LANGUAGE_RAW` are now `internal`** (ULTRA-00228).

- **Funktor insights: one switch for the whole app** (ULTRA-00301). `funktor.insights.enabled` in the app config
  (`FunktorConfig.insights`) replaces the per-mount `InsightsConfig`: `instrumentWithInsights(app)` takes the `App`
  and no config, and the kontainer no longer takes `with { InsightsConfig }`. Which route groups record is still
  decided by calling `instrumentWithInsights(app)` on them; while the switch is on, the insights API answers on every
  host it is routed on (a GUI on `admin.*` reads what `api.*` recorded), while it is off, 404 everywhere. The boot
  refusal outside a development environment is app-wide now (`InsightsEnvironmentCheck`, at start, whether or not a
  route is instrumented) and names the config key. Move `insights { enabled = … }` from wherever
  the app kept it into `funktor { }`.

- **Funktor insights Vue GUI: parity with the old GUI** (ULTRA-00190). An app that generates the TS SDK must now
  declare `@lucide/vue` 1.71.0, `prismjs` 1.30.0 and `@types/prismjs` 1.26.6; the generator refuses to run without
  them and prints the `pnpm add` line (a package without types of its own now also requires its `@types/` package).
  - Queries, their values and the explain plan are highlighted (Prism, loaded on first use). Rendered from Prism's
    token tree, never `v-html`; Prism is loaded in manual mode, and an app's own global `Prism` is put back.
  - Every known tab has an icon (Lucide).
  - The kontainer table sorts by any column on click, and shows each service's full class name.
  - The git version, application id and environment: the running server's on the list page, from the new
    superuser-only endpoint `GET /_/funktor/insights/server` (`InsightsApi.getServerInfo`, 404 where insights is
    not active); the record's own in the detail Overview.

- **Funktor insights shows query values again** (ULTRA-00171, maintainer decision 2026-11-09). The `vault` slice
  records each bind value as JSON text (`values`, each cut at 4000 characters), the raw query text (`aql-raw` too)
  and, with `VaultConfig.explain`, the EXPLAIN plan (`explain`). A repository that holds credentials withholds them:
  build it on `driver.withholdingQueryValues()` (Karango and Monko), and its entries keep only placeholder text and
  the count, marked `valuesWithheld`; no EXPLAIN runs for it. Funktor's auth records and sent messages do so on both
  backends. Ultra vault: `QueryProfiler.Entry.valuesWithheld`, `ValuesWithheldQueryProfiler`,
  `QueryProfiler.withholdingValues()`. An app's own repository that stores secrets needs the same one line. Monko
  asks the server for its version once per client instead of once per driver instance (that is, per request).

- **Funktor core: `KtorConfig.isQa` is `qa`, `qa-<name>` or `qa<digits>`, any case**, no longer any name starting with
  `qa`. `qatar` or `qaprod` now count as production for `isDevelopment`, and so for insights (ULTRA-00225, maintainer
  decision 2026-11-10).

- **Funktor auth, a security fix: SSO no longer signs in to an account through an address the provider did not
  verify** (ULTRA-00118). A Google or GitHub account that claimed someone's address without verifying it signed in to
  that person's active account, by sign-in or sign-up: an account takeover. `AuthRealm.resolveSsoAccount` now asks the
  provider for every existing account, not only a pending one, and an SSO sign-up creates a new account only for a
  verified address. Google needs `email_verified = true`. GitHub's identity stays the public profile address of
  `/user`, which must be a verified entry of `/user/emails`; it no longer has to be the primary, so a pending account is
  now also activated when that address is a verified secondary one.

  What changes with no compile signal:
  - Every GitHub sign-in now reads `/user/emails`. An app with its own authorize URL needs the `user:email` scope, a
    GitHub App needs the "Email addresses" permission. Without them every GitHub sign-in and sign-up is refused. (A
    custom `GithubSsoAuth.RemoteClient` does get a compile error: `getEmails` is abstract.) Funktor auth's
    `GithubSignInButton` asks for the scope, also under hash routing since ULTRA-00288.
  - A custom SSO provider that calls `resolveSsoAccount` is now asked `isEmailVerified` for active accounts too: a
    lambda answering `false` locks its users out, one answering `true` keeps the takeover. Its own `signUp` must check
    verification before `createForSignup`.
  - A user whose Google address is unverified can no longer sign in with Google, also to an account SSO created
    before the upgrade.
  - Sessions taken through the hole before the upgrade survive it: a refresh does not ask the provider again. A
    deployment that had Google or GitHub sign-up enabled can end every session by rotating the JWT signing key.

- **Funktor auth: email-first sign-up — the password is chosen when activating** (ULTRA-00231). A pending account no
  longer holds a password, so whoever signs up someone else's address holds nothing: the attacker's password that a
  victim's click on "Activate" used to bring to life no longer exists. `AuthSignUpRequest.EmailAndPassword` lost
  `password`; the mailed link opens "Choose your password", and `AuthActivateAccountRequest` carries it (the realm's
  password policy applies). A successful activation signs the user in: `AuthActivateAccountResponse.signIn`.
  Signing up again with a pending address re-sends the link under the growing delays, and answers exactly like a
  fresh sign-up. The password-reset completion now enforces the password policy on the server too.

  Removed: the resend flow — `AuthSignInResponse.ActivationRequired`, `AuthError.AccountNotActivated`,
  `AuthRecord.ActivationResendToken`, `POST /auth/{realm}/activate/resend` (`AuthApiClient.ResendActivation`,
  `AuthResendActivationRequest`/`Response`, `AuthProvider.resendActivation`, `AuthRealm`/`AuthSystem.resendActivation`),
  `RealmTokenConfig.activationResendTokenLifetime`, `AuthFrontendRoutes.resendActivation` and
  `AuthState.pendingActivation`. `AuthProvider.activateAccount` returns the activated user (or null) instead of a
  response, and `EmailAndPasswordAuth.Services` gained `removePasswordRecords`. The TypeScript SDK runtime's
  `LoginOutcome` lost `activation-required`.

  What changes with no compile signal:
  - Pending accounts from before the upgrade still hold their sign-up password. It no longer signs in (refused like
    a wrong one); their activation link opens "Choose your password", which replaces it, and SSO deletes it.
  - An app's own sign-up form that still asks for a password: the server ignores it and stores none, so the user
    chooses one again on the activation page. An app's own activation page that POSTs no password is refused. An
    app's own activation mail template: its link now leads to choosing the password, so its copy should say so.
  - A pending user who tries to sign in gets the plain "invalid credentials" answer, with no hint to activate; the
    way back is the mailed link, or signing up again.
  - Rows of type `activation-resend-token` may stay in the auth-record store (Mongo's TTL does not cull them). Nothing
    reads them any more; they can be deleted.
  - The activation link is now a credential: within `RealmTokenConfig.emailVerificationTokenLifetime` (24 h) it
    chooses the password and signs in. A deployment whose mail may be forwarded or scanned can shorten it. A provider
    without the `SignIn` capability still activates, but hands out no session.

- **Funktor auth: the display name is chosen at activation, older links overlap, refused input says why**
  (ULTRA-00289). Sign-up takes no profile fields any more, so whoever signs up someone else's address cannot
  choose what that account is called. A pre-registering attacker's "Call support at …" name used to survive into
  the victim's account. `AuthSignUpRequest.EmailAndPassword` lost `displayName`, and
  `AuthActivateAccountRequest.displayName` is new and required. `AuthDisplayName` (common) is the rule: 1 to 100
  UTF-16 chars after trimming, on one line, of characters that show. It refuses control characters, invisible ones
  (format controls in every plane, the tag block, default-ignorable code points, blank-rendering letters, a run of
  variation selectors, a joiner not between two visible characters), undisplayable ones (private use,
  noncharacters, broken UTF-16) and a leading combining mark. `AuthDisplayName.refusalOf` says why, naming the
  character and where it sits; the page shows that message. Names with the England, Scotland or Wales flag emoji are
  refused, as those are built from tag characters. `AuthUserAdapter.activate(user,
  ActivateUserParams)` is new and has no default: it writes the name once the activation has won, and a realm
  without sign-up throws `AuthError.notSupported()`.

  `AuthRealm.activate` now checks the password policy and the name before the provider touches the token, and
  answers a refusal with `AuthActivateAccountResponse.failure` (`WeakPassword`, `InvalidDisplayName`): a 200 with
  `success = false`, the same status as a dead link. The activation page keeps its form and says why. A refusal of
  the link itself still carries no reason. `RealmTokenConfig.activationLinkOverlap` (default 30 min) keeps the
  older links of a re-send usable for that long instead of killing them at once, so someone signing the address up
  again cannot kill the link a user is typing into; 0 restores the old rotation. In an org realm, an activation
  that needs an org choice hands `OrgSelectionRequired` to the login page, which opens on the picker, once
  (`AuthState.takeActivationOrgSelection()`). `AuthState.logout()` now also drops a pending org selection. A custom
  `EmailAndPasswordAuth.Services` must implement the new `capEmailVerificationTokens`.

  What changes with no compile signal:
  - An app's own activation page that POSTs no `displayName` is refused with a 400, and its link stays usable. An
    app's own sign-up form that still sends a name: the server ignores it.
  - An account activated through a password reset or SSO is never asked for a name and keeps the default from the
    address (its local part).
  - After a re-send, up to about three links can be live at once for the first half hour.

- **Funktor auth, a security fix: one-shot tokens are stored as their SHA-256 hash, never in clear text**
  (ULTRA-00291). Anyone who could read the auth records (a backup, a read-only leak, an admin tool) held a working
  activation link into every pending account, and a reset link into every account with a reset under way. The
  activation, cancel, reset, email-change and org-selection tokens now store `tokenHash: TokenHash` (base64url
  SHA-256 of the raw token) instead of `token`; the raw token exists only in the mail or the answer.
  `AuthRecordStorage.findByRawToken` hashes inside, and both auth-record repos index `tokenHash`. Password and Session
  records keep `token` (ULTRA-00136 decides sessions). Breaking: the five record types take `tokenHash`; the storage
  `Adapter` and the Vault `Repo` gain `findByTokenHash`; `EmailAndPasswordAuth.Services` loses
  `findSignUpCancelTokenOf` and gains `removeSignUpCancelTokens` and `trimSignUpCancelTokens`.

  A hashed cancel token cannot be read back to mail again, so **every activation mail carries its own cancel link**,
  each valid as long as the account. `RealmTokenConfig.maxSignUpCancelTokens` (default 12) caps them per account;
  past it the oldest goes. With the default delays the 7 days of `pendingAccountLifetime` hold the sign-up mail and 11
  re-sends, so by default every mailed link works until the account ends. Activation, cancel, retire, SSO activation and now
  a reset that activates remove them all.

  What changes with no compile signal:
  - **Links mailed before the upgrade stop working.** No migration: nothing is live. A database that still holds
    one-shot rows of the old shape (`token`, no `tokenHash`) cannot read them back, and listing an owner's tokens
    (signing up again) may fail on them; delete the auth records of such dev databases (on Mongo the TTL index
    culls nothing).
  - `RealmTokenConfig` refuses `randomTokenByteLength` below 32 (the hash is unsalted) and `maxSignUpCancelTokens`
    below 2.
  - A reset that activates a pending account now also removes its activation and cancel links.

- **Funktor auth: an SSO sign-up's profile name meets `AuthDisplayName`, else the address's local part is the name**
  (ULTRA-00293). The provider's name was only trimmed, so control, invisible and bidi characters reached the
  account, and a GitHub profile without a name (`"name": null`) became the literal name `"null"`.
  `AuthUserAdapter.CreateUserForSignupParams.of` now keeps a given name only when the rule accepts it.

  What changes with no compile signal:
  - A custom provider that passes its own `displayName` to `CreateUserForSignupParams.of` gets the local part for a
    name the rule refuses.
  - Email-and-password sign-up goes the same way: a local part over 100 chars now gives a name cut to 100.

- **Funktor rest, a security fix: a request body that does not fit its type is a 400, and no answer in production
  quotes it** (ULTRA-00292). A body missing a required field, with a wrong-typed field, or not JSON at all was a 500:
  logged as an internal error with the whole input, and answered with Slumber's message, which quotes it, also in
  production. A sign-in or activation body missing one field put the cleartext password into the log. Now
  `SlumberRestCodec` turns these into `CouldNotConvertException` (400) whose message names the type and the failing
  path only; the original stays its cause, so outside production the stack trace still shows the input. A 400 is not
  logged as an internal error.

  What changes with no compile signal:
  - A client that sent malformed bodies and handled the 500 now gets a 400.
  - **A 500 in production no longer carries the exception's message**, only "The request '…' cause an internal
    server error": an unknown exception's message may quote the input. Outside production it carries the stack
    trace, as before (`ApiStatusPages.errorDetail`).

- **Slumber: the date awakers return null for a zone they cannot read, instead of throwing** (ULTRA-00294). An
  `MpLocalDate`, `MpLocalDateTime` or `MpZonedDateTime` whose `timezone` was missing, not a string or unknown, a
  `java.time.ZonedDateTime` with an unknown zone, and a kotlinx `LocalDate` / `LocalDateTime` with an unknown zone threw
  an NPE, a `ClassCastException` or a zone exception, so a request body with such a date was a 500. Now Slumber
  refuses it like any value it cannot read (`AwakerException` naming the path), which funktor-rest answers with a 400.

  What changes with no compile signal:
  - Such a value now reads like any value Slumber cannot read, in a request and when reading the database alike: a
    NULLABLE field reads null and a field WITH A DEFAULT takes its default, instead of failing the whole object; any
    other field fails with `AwakerException`. A record read that way and saved again keeps the null or the default.
  - `MpTimezone` itself still accepts any string, unchanged.

- **Funktor auth, a security fix: an org-selection token signs in once, also under concurrent use** (ULTRA-00295).
  `AuthRealm.selectOrg` deleted the token without reading what the delete removed, so two requests with the same token
  could both get a session. Now only the one whose delete removed it goes on; the other is refused (403).

- **Funktor auth: a burst of sign-ups at a due re-send sends one mail** (ULTRA-00130). Concurrent sign-ups with a
  pending address all passed the delay check and each sent a mail, so the growing delays did not bound a burst. The
  marker's write is now conditional on the `resends` the request read: one slot, one mail.
  Also fixed on Karango: two overlapping writes of one auth record (a re-send, a retire or SSO claim, an activation's
  remove, removing an owner's records) made Arango abort the slower one with a write-write conflict, answered as a
  500. The auth repo now runs such a write again (up to 8 times, after a short random pause), so it decides against
  the committed record, as on Mongo.
  Breaking: `AuthRecordStorage.Adapter.replaceRecordIfClaimedBy` and the Vault `Repo.replaceIfClaimedBy` take
  `expectedResends`; `EmailAndPasswordAuth.Services.replacePendingActivation` takes `(read, next)`.

- **Funktor auth: a password is at most 256 characters** (ULTRA-00296). `PasswordPolicy.MAX_LENGTH` caps every realm's
  policy, whatever its regex: activation, reset and a password change refuse a longer password as a weak one, the
  forms say why, and sign-in refuses one before the user is loaded or anything hashed.

  What changes with no compile signal: a password longer than 256 that an older version stored can no longer sign
  in; its owner resets it.

- **ultra/security: `SecretGenerator`, random secrets from a CSPRNG** (ULTRA-00067). `token()` (URL-safe, 256 bits by
  default), `string(length, alphabet)` and `tempPassword(length, alphabet, accept)` for an invite or a temporary
  password a person can type: unambiguous characters, no modulo bias, redrawn until the realm's policy accepts it.
  `AuthRandom` now uses a plain `SecureRandom()` instead of `getInstanceStrong()`, which can block.

- **Funktor rest: the boot log names the key that signs new tokens** (ULTRA-00178). `funktorRest { jwt(...) }` logs
  `kid`, algorithm and `issued` of the first key once at app start, never any part of a secret, so a key appended
  instead of prepended is visible after a deploy.

- **Funktor auth, SSO fixes** (ULTRA-00288):
  - An SSO sign-in to an account WITHOUT a pending marker re-reads the user: one retired after the provider loaded
    it is refused (a stale row could get one session). The realm's `users.loadById` is now called on that path.
  - GitHub sign-in sends a random `state` and accepts the callback only with it, once (login CSRF), and builds the
    authorize URL with every value encoded and no fragment in the redirect URI. Under hash routing `scope=user:email`
    now reaches GitHub, and "Sign up with GitHub" signs up. The route and the action ride in the state
    (`widgets/GithubOAuth`); `LoginController.AUTH_ACTION_PARAM` is gone, `GithubSignInButton` takes an `action`.
  - Google token verification that fails with an `IOException` or `IllegalArgumentException`, and an SSO sign-up
    whose user cannot be created, are refused (`AuthError`), no longer a 500.

  What changes with no compile signal:
  - GitHub's redirect URI no longer carries the page's hash or `auth-action`; check it still sits under the GitHub
    app's registered callback URL. Under hash routing the callback lands on the root route, and `AuthState` puts the
    login route back before the router reads the URL.
  - A callback opened in another tab, or after the tab's sessionStorage is gone, is ignored: the user clicks again.
  - An app with its OWN GitHub authorize URL whose callback lands on funktor's login page is ignored now: no stored
    state. Build the URL through `GithubSignInButton` (which calls `GithubOAuth.begin`).
  - An adapter's own `AuthError` from `createForSignup` (a realm without sign-up: `AuthError.notSupported()`) keeps
    its message; any other failure there answers "User already exists".

- **Funktor auth: password hashes move to the current hasher as users sign in** (ULTRA-00066). Adding a stronger
  hasher in front of `CompoundPasswordHasher` used to protect only new passwords. Now a successful sign-in whose
  stored hash came from another hasher re-hashes the proven password with the primary, in place; a failure there is
  logged and never fails the sign-in. New: `PasswordHasher.needsRehash`. Breaking: `EmailAndPasswordAuth.Services`
  gains `passwordNeedsRehash` and `replacePasswordRecord`.

  What changes with no compile signal:
  - A sign-in with an outdated hash writes the password record once (slower by one hash and one write).
  - In `CompoundPasswordHasher` (the default), a stored hash its hasher cannot decode now checks `false` instead of
    throwing (was a 500). A leaf hasher bound directly still throws.
  - An email-and-password or SSO sign-up whose user cannot be created answers "User already exists" also when the
    user repository's failure is no `Exception` (Karango's are `Throwable`s); it was a 500.
  - `PasswordHasher.strongRandom` is `SecureRandom()`, no longer `SecureRandom.getInstanceStrong()`, which can block.

- **Streams: a value written during a publish wins; a handler unsubscribed during one is skipped** (ULTRA-00307).
  A handler that writes to the stream it is told about (a clamp) used to see the older value delivered after the
  newer one to the handlers behind it, which then ended on the older value; now the older publish stops. A
  `history` behind such a write records only the newer value. A handler removed during a publish was still called
  with its value; this also froze `sampled` and left `switchMap` stale when its last subscriber left mid-publish. An
  `onEach` block may write upstream the same way; the lambdas of `map`, `filter` and `fold` must not. Kraft's message
  bus (`MessagesHandler`) keeps delivering every message to every handler, also one sent during another's dispatch:
  it has its own delivery now.
- **Streams: a stored `null` comes back as `null`** (ULTRA-00309), no compile signal: `persistInLocalStorage` on a
  nullable stream brought a stored `null` back as the initial value, and now restores it. An app that wrote `null` to
  mean "back to the default" gets `null` after the upgrade. `StreamStorage.readStored()` tells "nothing stored" from
  "a stored `null`"; an own storage may override it for a nullable value.
- **Streams: `mapAsync` publishes the latest value's result only** (ULTRA-00308): a mapping that finishes after a
  newer value came is dropped, so `userId.mapAsync { fetchUser(it) }` no longer ends on an older user.
- **Streams: `debounce` and `asFlow`** (ULTRA-00309). `debounce` tells a new subscriber the current value once (it was
  published again after the delay), reads as the last value it passed on while listened to (it read the source), and
  drops a pending value when the last subscriber leaves. `asFlow()` is conflated: a slow collector gets the latest
  value; it lost every value beyond a buffer of 64, the latest included.

- **Funktor depot: one path check for every repository** (ULTRA-00304). A path with a `.` or `..` segment (between
  `/` or `\`) or a NUL throws `DepotInvalidPathException` in the file system and the S3 repository alike; the file
  system repository also refuses, and does not list, a symlink that leads out of its root, and refuses a dangling
  one. A name like `a..b` is allowed now (it was refused). `DepotApi.browse` answers 400 for such a path (it was a
  500). The file system repository's paths are `/`-separated on every platform. Files reached through a symlink that
  leads out of the root (a mounted volume linked into the depot) are no longer reachable: point the repository at
  the link's target, or make the root itself the link. A file name the JVM cannot encode is refused: run it with a
  UTF-8 locale (`LANG=C.UTF-8`), as under a C locale a non-ASCII name like `März.pdf` is refused (it was written
  with `?` in place of each such character before).
- **Funktor insights: the record endpoint and the list show records only** (ULTRA-00304):
  `records-<yyyy-mm-dd>/<name>.json`. Any other file of the insights depot is a 404 and left out of the list, and a
  path the depot refuses is a 404 too (it was a 500).

- **Funktor: the `staticweb` module is gone** (ULTRA-00305), with all webjars (jQuery, prismjs 1.29.0, which lacks
  the CVE-2024-53382 fix, Fomantic UI CSS, lazysizes, vis.js) and `ktor-server-webjars`. Its server-rendered page
  templates, `WebResources`, flash sessions and `funktorStaticWeb()` had no users left; the frontends bring their
  assets through npm. `funktor:all` no longer pulls it in, and `Deps.Ktor.Server.full` no longer adds webjars.
  Through staticweb, `funktor:all` also gave its users `ktor-server-html-builder`, `kotlin-css`, `ultra:html` and
  `ultra:semanticui`; an app that uses them declares them itself now.

- **Kraft prismjs and pdfjs: no CDN any more** (ULTRA-00306). Prism's theme and plugin CSS and pdf.js with its
  worker come from their npm packages: `new URL(<file>, import.meta.url)` lets the app's webpack copy the files into
  its build output, served from the app's own origin and still requested only when first needed; pdf.js is its own
  chunk. A strict CSP needs no CDN host, unless the bundle itself is served from one (then that host sends CORS
  headers for the worker, and the CSP allows `worker-src blob:`). `PdfJs.librarySource` and `PdfJs.LibrarySrc` are gone; pdf.js is
  `pdfjs-dist` 4.10.38 (was 4.7.76 from cdnjs): an app can no longer pick a pdf.js version, build or host through
  `librarySource`; the modern build is used, which needs a current browser (Safari 17.4 and later); an app that
  declares its own `pdfjs-dist` shares that one copy with the addon. The prism CSS moves from 1.28.0 to the package's 1.30.0. An app
  with its own `.css` loader rule excludes these files (`dependency: { not: ['url'] }`); its server serves `.mjs` as
  `text/javascript`. `PdfSource.Data` is copied before pdf.js gets it: pdf.js empties the array it is given, so a
  second load of the same source failed.

- **Funktor insights: `TemplateInsightsCollector` is gone**, with the "View" tab in the Kraft and Vue GUIs. Its only
  writer was the server-rendered GUI removed with ULTRA-00305, so every record carried an empty slice. Older records'
  `template` slices get no tab; an app's own collector keyed `template` would be hidden the same way.
- **Funktor core: `Routes.mountPoint` is gone.** `ApiRoutes` could not use it (an API route's endpoint is shared with
  the client), and its last user went with the server-rendered insights GUI.

- **Kraft: the message bus no longer replays the last message to a new handler** (ULTRA-00310). An `onMessage`
  registered after messages have flowed (a `FormController` created lazily, an observer added later) was called at
  once with the last old message, as if it had just happened; and the bus kept that message and its sender alive. A
  new handler now gets only the messages sent after it registered.

- **The depot moved out of `funktor:cluster` into `ultra:depot` and `ultra:depot-s3`** (ULTRA-00311, step 1).
  Packages: `io.peekandpoke.funktor.cluster.depot[.domain|.repos|.repos.fs]` is now `io.peekandpoke.ultra.depot[...]`,
  and `...depot.repos.aws` is `io.peekandpoke.ultra.depot.s3`. `funktor:cluster` exposes `ultra:depot` and no longer
  brings the AWS S3 SDK: an app using `AwsS3Repository` adds `ultra:depot-s3`. The API models are mapped by
  extension functions in `io.peekandpoke.funktor.cluster.depot.api` (`asApiModel()`). `DepotApi` and the kontainer
  wiring stay in `funktor:cluster`. No behaviour change.

- **Depot: every write names its data subject, and a file carries free metadata** (ULTRA-00311, step 2).
  - `DepotRepository` is generic over the kind of subject: `putFile(subject: DepotSubjectId<T>, path, content, meta)`.
    A repository for anything is a `DepotRepository<Any>`; system files pass `DepotSubjectId.system`. Looked up by
    name, a repository is a `DepotRepository<*>` and takes system files only. `FileSystemRepository` and
    `AwsS3Repository` take the same type parameter.
  - A subject id has no public constructor: `DepotSubjectId.of(Customer::class, "customers", "42")` names its kind
    and is stored as `customers/42`, so equal ids of two kinds stay apart. `funktor:cluster` adds
    `Storable<T>.asDepotSubject()` (the entity's `collection/key`) and `repo.putFile(storedEntity, path, content,
    meta)`; `funktor:cluster` now exposes `ultra:vault`.
  - Metadata is stored in clear and holds no personal data. It is a `Map<String, String>`: keys of `a-z`, `0-9` and `-` (1 to 64), keys starting with `depot-` reserved,
    2 KB in all. The subject's id is always stored as `depot-subject`, for system files too. `getMeta` returns the
    map: without `depot-subject` for a file written before this release or not by the depot (no subject recorded),
    null when there is no such file. `DepotMetadata.subjectOf(meta)` reads the subject.
  - `getContent` returns a sealed `DepotContent`: `Found(bytes)`, `NotFound` or `Shredded` (an erased subject's
    file, with step 3), with `bytesOrNull()`. `DepotFileContent` and its lazy `getContentBytes()` are gone; the S3
    repository now throws an S3 error other than "no such key" (before, it was printed and read as null).
  - Every write also stores the content's SHA-256 as `depot-sha256`, and `repo.verify(path)` re-reads the file and
    answers `Intact`, `Damaged` or `NoHash` (files from before this release have none). It finds damage and content paired with other metadata; it is no proof
    against tampering by someone who can write the metadata too.
  - `DepotPutFileOptions`, its unused `encryption` option, `DepotMeta` and `DepotItemModel.Meta`/`Visibility` are
    gone; `DepotBrowseModel.meta` is the map.
  - S3: metadata is the object's user metadata (`x-amz-meta-*`, values percent-encoded); **tags are no longer
    written or read**, so metadata of objects stored before is not seen. A `mime-type` entry sets the content type.
  - File system: metadata lives in `<root>/.meta/files/<path>`, a mirror of the files. `.meta` (in any case, also
    `.meta.`) is a reserved first path segment in every repository; the file system repository never lists it. **A
    depot that already holds a top-level `.meta` folder of its own files can no longer reach them.** Content and
    metadata are written through temporary files (`<root>/.meta/tmp`) and moved in place; writers of one file in
    one process take turns, and a write that fails leaves both as they were (except where a folder of the root is
    another mount and the move has to copy). A replaced file is a new file: its
    former owner, mode and hard links are not kept.
  - `DepotMetadata.withoutReserved(meta)` gives the caller's own entries of a `getMeta` result, for writing them
    back. `DepotException` is a `RuntimeException` now (it was a bare `Throwable`); `AwsHelper` (the tag mapping) is gone.

- **Depot: encrypted repositories with a key per data subject, and shredding** (ULTRA-00311, step 3).
  - `EncryptingDepotRepository<T>(inner, keys)` wraps a repository: every file is encrypted with a key of its own
    (AES-256-GCM), wrapped by the key of its data subject. `shred(subject)` erases the subject's key; its files then
    read as `DepotContent.Shredded`, from every copy and backup of the files. **A backup of the key store taken
    before the erasure still holds the key, until it expires.** `shred` throws when a key could not be erased;
    `false` only means there was none. It acts on the key store: the subject's files in every repository on that
    store are affected, and **an erased subject stays erased**: a later write for it throws
    `DepotSubjectErasedException`. The key record stays as a tombstone without the key and the subject id; it
    keeps a hash of the subject id, which is pseudonymous, not anonymous. An erased id is burnt: never give a
    subject id to someone else. System files are refused, and so is reading a file that is not encrypted.
  - A file is bound to its path, subject, key and method: copied to another path or relabelled to another subject, it
    throws `DepotCorruptedException` (a `DepotException`). The method's name is stored with each file (`depot-enc`,
    today `aes256gcm-v1`), so files stay readable when a later version writes with another method; a repository
    also reads the method it was given to write with, and those named in `alsoReads`. A file's key material is part of its stored bytes (88 bytes
    more than the content).
  - Metadata stays plain. `getMeta` leaves out the depot's internal entry (`depot-key`). `depot-sha256` of an
    encrypted file is the hash of the stored bytes. `verify` checks the hash and decrypts: only then `Intact`;
    a shredded file is `Unverifiable`.
  - `SignedDepotRepository<T>(inner, keys)` stores files as they are, each with a keyed hash (`depot-mac`,
    HMAC-SHA-256 with a key derived from the subject's key) over content, path, subject and metadata. **Only
    `Intact` proves a file:** a file without its keyed hash, or naming a key that never existed, is `Damaged`;
    `Unverifiable` says the key was erased. Signed files are not secret and
    are not erased by `shred`.
  - Keys: `DepotKeyStore` (`ultra:depot`), with `InMemoryDepotKeyStore` for tests. `funktor:cluster` stores them in
    the database with `useKarango()` / `useMonko()` (collection `system_depot_keys`, parameter `depotKeysRepoName`)
    and provides `DepotKeyStore` as a kontainer service. **The keys are stored as they are: who reads the database
    reads the keys.** Their queries are profiled without values.
  - **`DepotFacade` now refuses two repositories that hold their files in the same place, or one inside the
    other** (one folder, one bucket), **or share a name**, with a `DepotException` when it is created. Give an encrypting repository an
    inner repository that is no kontainer service of its own.
  - For middlewares: `DepotRepository.putRaw` (opt-in `@DepotRawWrite`), `storedPath`, `storageId`.
  - A metadata value must be valid Unicode (an unpaired surrogate was stored as `?`).
  - **`DepotUri` keeps a path as it is** (ULTRA-00314): it no longer trims it, drops a leading `/` or folds `\`
    and runs of `/` into one `/`, so two files never share a uri (`a.pdf` and `a.pdf ` did). A repository name
    with a `/`, a `\` or blanks around it is refused, by `DepotUri(...)` and by `DepotFacade`; before, it was
    rewritten (`docs/eu` became `docs-eu`). A stored uri that was tidied on its way in names the tidied path.

### New

- **Kraft: a vis-network addon, `addons-visnetwork`** (ULTRA-00198). `VisNetwork(data, options, height, onReady)`
  draws a network graph (vis-network 10.1.4), follows new `data` and `options`, and destroys the network on unmount.
  It uses the registered `visNetwork()` addon (eager unless `lazy = true`) or, when an app registered none, loads the
  library on first use.
- **Kraft prismjs: `PrismAql`**, and a `Prism` block given new code highlights the new code (it kept the first).
- **Funktor inspect: the insights GUI for Kraft** (ULTRA-00198), on par with the Vue one: the recorded requests
  with the running server's git version and environment, and a record's overview, Database and Runtime strips and
  ten tabs, with highlighted queries, values and plans and the kontainer and database graphs. Pass
  `insightsApi = InsightsApiClient(config)` to `FunktorInspectUi`; the pages mount under
  `/_/funktor/inspect/insights` and get a card on the inspect overview. Superuser only, on the server.
  - **Breaking:** `insightsApi` comes before `kronos` and `customInternals`; pass those by name.
  - A record page's path ends in `.json`: a webpack dev server needs `historyApiFallback = { disableDotRule: true }`
    for a reload of it to work.

- **Streams: configurable operators take their config as a stream** (ULTRA-00271), beside the constant forms:
  `quantize(size, offset)`, `fallbackTo(fallback)`, `history(capacity)` / `historyOfNonNull(capacity)`,
  `ticker(interval: Stream<Duration>)` (also `ticker(Duration, context)`), `debounce(delay: Stream<Duration>)` (also
  `debounce(Duration, context)`),
  and `smooth(smoothing: Stream, rest: Stream, near: Stream)`. Each KDoc says when a change takes effect.

### Fixes

- **Funktor depot: `FileSystemRepository.listItems(path, limit)` listed the root**, whatever the path; and one
  entry whose name held `..` failed the listing of its whole folder (ULTRA-00304).
- **Streams: reads without a subscriber** (ULTRA-00302, from Klang). `distinct()`, `cutoffWhen()`, `filter()` and
  `indexed()` returned what they held when last listened to (or built): now `distinct` reads the source, `cutoff` the
  source while not cut off (else the value it last saw), `filter` the source's value when it passes, and a read of
  `indexed` no longer counts up.
- **Streams: smaller fixes** (ULTRA-00309). `smooth` told a new subscriber its first value twice; `ticker(0)` and
  `FrameClock.ticker(0)` ran frames back to back (now at least 1 ms apart); `history` with a capacity below 0 threw.

- **Kraft prismjs: lazily loaded languages and plugins failed in strict bundles.** The addon imported
  `prismjs/components/prism-json` and the like without `.js`, which webpack refuses from an ES module unless the app
  relaxes `fullySpecified` (every app and example here does; the test bundles do not). There, every language beyond
  Prism's built-in ones rendered unhighlighted, and the line numbers, toolbar, copy-to-clipboard, show-language and
  inline-color plugins did nothing.
- **Kraft prismjs: Prism no longer highlights the whole page.** It loaded in automatic mode and highlighted every
  `language-*` block in the document, not only its own; it now loads in manual mode, unless the app already has a
  global `Prism`.

## 0.117.0

### New

- **Kraft testing: the test reaches the app (ULTRA-00243, from Klang).** The `TestBed` block runs in a
  `TestBedScope` with `app` and `router`, so a spec navigates the app's own router: `router.navToUri("/x")`, then
  `router.awaitUri("/x")`, which fails with where the router is. Existing `{ root -> }` blocks compile unchanged.
- **Kraft testing: `eventually` returns its block's value (ULTRA-00247, from Spross):**
  `val stage = eventually { findStage().shouldNotBeNull() }`.
- **Kraft: `Router.dispose()` and `KraftApp.dispose()` (ULTRA-00243).** The router's window listeners
  (`hashchange`, `popstate`, `click`) can now be removed; `KraftApp.dispose()` disposes the router and every app
  attribute that implements `KraftApp.Disposable`. TestBed disposes the app after each test: until now every TestBed
  render left its router listening to the window for the rest of the run. `RouterStrategy.dispose()` has an empty
  default, so custom strategies keep compiling.

- **Kraft: one `WindowController` for the page (ULTRA-00268).** `WindowController` is now an interface;
  `WindowController.default` is the browser-backed one, registered in every app and readable outside components
  (`WindowController.default.hasFocus`). New: `isVisible` (false while the tab is hidden). `TestWindowController` in
  kraft:testing is driven by hand (`blur()`, `focus()`, `visibility(false)`, `resize(size)`). Until now every app,
  so every TestBed render, created its own controller whose four listeners stayed on the window.

- **Streams: one `requestAnimationFrame` per frame (ULTRA-00269, from Klang).** `FrameClock.animationFrames` (the JS
  default clock of `smooth()` and `animTicker()`) batches its callers: one browser frame request runs them all, in
  order, with the same time. Klang measured about 9 rAF callbacks per frame before. A callback that throws is reported
  as uncaught on its own task, and the others still run.

- **Streams: `smooth()`'s law as a stream (ULTRA-00264, from Klang).** `smooth(smoothing: Stream<out Smoothing?>)`: a new
  law takes the next step from the current position and velocity, so the motion is not restarted; `null` passes
  values at once and lands a moving stream. The constant overloads delegate to it.

- **Streams: `sampled(every)` (ULTRA-00267, from Klang; named by the maintainer).** The latest value at every tick,
  also unchanged and `null`, so a graph's time axis is the clock's: `level.sampled(every = 250.milliseconds)
  .history(capacity = 480)`. `every` may be a `Stream<Duration>` that changes while listening (a new interval applies
  from the next tick) and `context` sets the coroutine context the ticks run in (JVM/native); `everyMs` and
  `sampled(clock: FrameClock)` too. `history()`'s KDoc names its copy per value.

- **Kraft three.js: pause the render loop (ULTRA-00270, from Klang).** `ThreeJs(paused = ...)` takes a
  `Stream<Boolean>`: while true no frame is asked for, and the scene, camera and WebGL context stay
  (`paused = windowCtrl.hasFocus.map { !it }`). After a resume the first `deltaMs` is 0 and `elapsedMs` counts
  running time only. The loop runs on `clock` (default `FrameClock.animationFrames`, shared with the streams); a new
  clock restarts it. The scene is drawn once after `onReady`, also when mounted paused.

- **Kraft three.js: the members the projects filled in themselves (ULTRA-00246, from Spross and Klang).** Constructors
  `createObject3D()`, `createGroup()`, `createSpotLight(...)`, `createRaycaster()`, `createVector2(x, y)`,
  `createCanvasTexture(canvas)`, and `create<T>(className, args...)` for any other class. New types `Group`,
  `SpotLight`, `Raycaster` (with `Intersection`), `Vector2`, `Texture`, `CanvasTexture`, `LightShadow` (`Light.shadow`,
  non-null on directional, point and spot lights), `ShadowMap`,
  and the constants `TextureWrapping` / `TextureFilter`. New members: `Object3D.renderOrder`, `parent`,
  `removeFromParent()`, `updateWorldMatrix(...)`, `localToWorld(v)`, `lookAt(Vector3)`; `Light.dispose()`, `shadow` on
  directional, point and spot lights; `HemisphereLight.groundColor`; `Material.needsUpdate`;
  `WebGLRenderer.shadowMap`. Spross's are taken from its Apache-2.0 workshop; Klang's AGPL files were rewritten from
  three.js's API, not copied.

- **Kraft pixi.js: the members the projects filled in themselves (ULTRA-00245 from Spross, ULTRA-00262 from
  Klang).** `raw`, `createContainer()`, `create<T>(className, args...)`; `Container.zIndex`, `sortableChildren`,
  `addChildAt`, `sortChildren()`, `scale: ObservablePoint`; `Text.anchor`; `Graphics.poly(points, close)`;
  `Application.resize()` and `queueResize()`. New: `app.followElementSize(element)` keeps the app the size of an
  element also when layout alone resizes it (a `ResizeObserver` through `queueResize()`); `resizeTo` follows the
  window's resize event only. Spross's code is taken from its Apache-2.0 workshop.

- **Kraft router: guard a page against leaving (ULTRA-00266, from Klang).** `guardLeaving { target -> ... }` in a
  component answers `LeaveResult.Proceed`, `Stop` or `Ask(confirm)`, asked before every navigation away while it is
  mounted: `navToUri`, intercepted links, `replaceUri`, Back/Forward and a typed hash (undone by putting the address
  back). Leaving means another path (before `?` and `#`), when RouterComponent remounts the page; a query-only change
  (every `urlParam`) never asks. `beforeUnload = true`
  arms the browser's prompt. A confirmed `Ask` on a Back replays the Back; a middleware redirect inside an approved
  navigation is not asked again. `router.withoutLeaveGuards { router.navToUri("/login") }` passes every guard (logout).
  `navBack()` and `clearHistoryAndNavTo()` change the router's history only once no guard holds them. A custom
  `RouterStrategy` calls `router.followBrowserNavigation()` from its listeners to take part; `RouterStrategy` gains
  `normalize(uri)` (the URI in the browser's encoding; a strategy whose `render` adds a prefix overrides it) and
  `restoreUri(uri): Boolean`, with defaults. Not covered: a hash typed into the address bar under hash
  routing is held, but leaves one extra history entry, and so does a held Forward; a held Back drops the forward
  history, as any new entry does.

- **Kraft: drag and drop rebuilt in Kraft core, `io.peekandpoke.kraft.dnd`, registered in every app (ULTRA-00265, from Klang's look editor; the maintainer's design).**
  A `DndManager` with an auto-mounted stage that draws only the drag preview (z-index above modals and popups), drags
  started from a component's `pointerdown` (`dnd.startDrag(event, payload, source, preview)`, a threshold before it
  begins), and drop zones components register while mounted (`dropZone<T> { onDragStart / onDragStop / onEnter /
  onOver / onLeave / onDrop }`). Mouse, touch and pen; Esc cancels; the drop knows its source.
  `DropZoneState` in kraft-semanticui is an optional helper.

- **Kraft: `WakeLockComponent` (ULTRA-00275, from gfx-playground).** Keeps the screen awake while mounted. Several
  share one lock (a counter: the last unmount releases it); the lock is taken again when the page becomes visible; no
  API, no error. `WakeLockController` (`wakeLockCtrl.acquire()`, `isActive`), registered in every app like
  `windowCtrl` (`kraftApp { wakeLockCtrl(...) }` to replace it; `WakeLockController.default` outside components). Hardened
  against the original: no leaked listener, no lock kept after an unmount during a pending request, one request at a
  time.

- **Kraft: `ResponsiveController` knows portrait and landscape (ULTRA-00276, for Klang's mobile version).** `State`
  has `orientation` (`Portrait` when height ≥ width, as the CSS media query; `isPortrait`, `isLandscape`), and each
  orientation has its own `Breakpoints`: a phone held sideways (up to 959 px wide) stays `Mobile`. It follows rotation
  (`screen.orientation`, the orientation media query) as well as resize, and measures again on the next frame for
  browsers that report the old size in the rotation event.

### Breaking changes

- **`ResponsiveController(breakpoints = ...)` is now `ResponsiveController(portrait = ..., landscape = ...)`**
  (ULTRA-00276); `Breakpoints.default` is now `Breakpoints.portrait` (768 / 1200, as before) and
  `Breakpoints.landscape` (960 / 1200). A desktop window 768 to 959 px wide is now `Mobile`, not `Tablet`, and a
  change of height alone can now change the display type (a viewport of that width that turns landscape: an on-screen
  keyboard that resizes the layout, a DevTools panel docked below).
  `State` has a new constructor parameter, `orientation`. A positional `ResponsiveController(Breakpoints(...))` still
  compiles and now sets the portrait breakpoints only: landscape viewports (most desktop windows) use the landscape
  default; pass both.

- **The old Semantic UI drag and drop is gone** (`DndDragHandle`, `DndDropTarget`, `greenHighlights`,
  `blueHighlights`): it had no users outside the examples. Port to the new drag and drop (see above and the docs page).

### Changed

- **Kraft router, hash strategy: plain clicks on route links (`href="#/..."`) now go through the router** (ULTRA-00266),
  as the path strategy's links already did, so a leave guard holds them before the browser writes the address. Other
  fragment links (`#section`) stay the browser's.
- **Kraft router: `replaceUri` keeps the history entry's state** (both strategies), so a `BackNavigationTrap`'s marker
  survives a `urlParam` change inside an open modal.
- **Kraft testing: the `TestBed` block's receiver** (ULTRA-00243) has `app` and `router`: inside the block they win
  over a file-level `val router`, so a spec that built its own router at file level and named it `router` now gets the
  app's. Rename it, or use the app's.
- **`ResponsiveController` is a `KraftApp.Disposable`:** disposing the app (TestBed does after each test) removes its
  window `resize` listener.
- **`WindowController()` is deprecated** (ULTRA-00268): it returns `WindowController.default`. Code that created its
  own controller (klang's `UiWork.window`) gets the shared one and can switch to `WindowController.default`.

### Fixes

- **Kraft: `ResponsiveController.DisplayType.isNotDesktop` / `isNotMobile` were `true` for `Desktop` / `Mobile`**
  (an initializer in the enum's constructor read entries not yet assigned; `State.isNotDesktop` was right).

- **Streams: one handler given twice is two subscriptions** (ULTRA-00274). A stream kept its subscribers in a set of
  handlers, so the same handler (and every lambda that captures nothing, such as the default of
  `subscribeToStream()`, which is one shared instance) subscribed twice held one entry: the first to leave ended the
  other, and a source computed only while listened to (fold, smooth, ticker) stopped under it. Each subscription now
  has an entry of its own; the same handler twice is notified twice. `StreamSource.subscriptions` therefore holds
  these entries, not the handlers given: unsubscribe with the returned `Unsubscribe`, not `subscriptions.remove(h)`.
- **Kraft routing: a malformed percent-escape no longer makes route matching throw** (ULTRA-00273): `#/edit/1?q=%`
  routes, with the text as written.
- **Kraft: `urlParam` keeps the path as the address has it** (ULTRA-00278): it rendered the whole address anew from
  the route, which could write the path differently (`@` as `%40`), and a leave guard took the param change for
  leaving the page.
- **Kraft Semantic UI: a link inside a FadingModal or a DropdownMenu reaches the router** (ULTRA-00277): their click
  handlers stopped every click, so route links were followed by the browser (a page reload under path routing); they
  now hand link clicks to the router (`Router.takeLinkClick(event)`, for any component that stops click propagation).
  A navigation to another page now dismisses an open FadingModal under both strategies (it answers `null`); a
  query-only `replaceUri` (a `urlParam`) does not, while under hash routing a pushed move, also a query-only one, is
  a Back for its trap and dismisses it, as before. A modal shown in the same handler as a navigation belongs to the
  new page. `RouterStrategy.linkClicked(event)` is the hook: a custom strategy with its own click listener overrides
  it, or links inside modals and menus are left to the browser.
- **Kraft: the popups stage removes its own document listeners** (ULTRA-00272); each app left two behind.

- **Streams: a subscribe that throws leaves nothing behind.** When `onSub()` throws, or the handler throws on its first
  value, `StreamSourceImpl` and `StreamWrapperBase` drop the handler (the caller got no unsubscribe) and release what
  the subscription started; `smooth()` and `sampled()` undo a half-made subscription, so the next subscriber starts
  afresh. A `smooth()` motion that a throwing law stalled goes on when the law changes, and lands on a `null` law.

- **Kraft: `ResponsiveController` measured the page, not the viewport** (ULTRA-00276): the height came from
  `document.body`, so on a long page it was the content's height. It now reads `document.documentElement`, and it
  emits only when the state changed (it emitted on every resize event).

- **Streams: `ticker(interval: Duration)` with a very long or infinite interval** wrapped to a negative delay and
  ticked back to back (`Duration.INFINITE` became -1 ms); it is clamped to `Int.MAX_VALUE` ms now.
- **Kraft router: `replaceUri` under hash routing (ULTRA-00263, from Klang).** It pushed the route as a path, which
  dropped the fragment, so the router never saw the new route: every `urlParam` change under hash routing was lost to
  the other subscribers of `router.current`. It now replaces the fragment in place. Under path routing `replaceUri`
  resolved the route twice and emitted twice; it now emits once. A `uri` given with its `#` counts as the same address.
- **Kraft core tests compile again:** two form specs called `FormController(this)`, private since 0.116.0; they use
  `FormController.controller(this)`.

## 0.116.0

### New

- **Streams: `filterIsInstanceOf(cls)` (ULTRA-00241).** Filters by a `KClass`, so the call needs no type arguments:
  `stream.filterIsInstanceOf(Diagnostics::class)` instead of `stream.filterIsInstance<Diagnostics, _>()`. The class
  must still be a subtype of the stream's type. With `initial`, it returns a non-null `Stream<I>`. It has a name of
  its own because a `KClass` also fits `filterIsInstance(initial)`: as an overload the call would be ambiguous on a
  `Stream<Any?>`. Watch for `filterIsInstance(X::class)` there today: it compiles as `initial` and filters for
  `KClass` values.

- **Streams: `smooth()`, `quantize()` and `FrameClock` (ULTRA-00242, from Klang's KLANG-00345).**
  `Stream<Double?>.smooth(sharePer10Ms)` approaches each new value a step per frame, exponentially, at the same pace at
  any frame rate; `smooth(smoothing)` takes any law. Within `near` it lands exactly and stops asking for frames.
  `quantize(size, offset)` snaps to a grid. `FrameClock` is the clock they run on: animation frames on JS, a 60 Hz
  coroutine ticker elsewhere, a hand-driven one in tests.
- **Maths: `Smoothing` laws and `Double.quantize` (ULTRA-00242).** `Exponential`, `Linear`, `AttackRelease` and
  `Spring`, each a pure `step(motion, goal, elapsedMs)` exact for any elapsed time, with `isSettled(motion, goal,
  near)`.

### Changed

- **`ultra:streams` depends on `ultra:maths`** (and so on `ultra:datetime`), for `smooth()`'s laws. Kraft apps get
  both through `kraft:core`.
- **`ticker()` and `animTicker()` run on `FrameClock`.** `TickerFrame` times are in milliseconds with fractions (were
  whole milliseconds on `ticker()`); `animTicker()`'s first frame is timed like the rest (`performance.now()`, was
  `Date.now()`). `ticker(clock)` is new. On the JVM and native, `ticker()` still calls back on `Dispatchers.Default`;
  `FrameClock.ticker(context = ...)` picks the thread. Streams are not thread-safe: subscribing from another thread
  while a frame emits can, rarely, start a second chain of frames, which the old coroutine loop could not.

### Docs

- The maths docs said "no dependencies"; maths depends on `ultra:datetime` and kotlinx.serialization.
- The streams `filter` examples read an operator nobody listened to and printed values it never had; they subscribe
  now, and say that a filter sees values only while someone listens. `filterNotNull`'s result is `Stream<T>`, not
  nullable.
- The streams `filterIsInstance` examples wrote one type argument, which does not compile; they now show both forms.

## 0.115.0

### Breaking changes

- **Kraft modals: every modal answers exactly once (ULTRA-00233).** `ModalsManager.Handle` becomes
  `Handle<RESULT : Any>`, `FadingModal<P>` becomes `FadingModal<P, RESULT>`, `FadingModal.Props` becomes
  `FadingModal.Props<RESULT>`, and `ModalRenderer` takes the type parameter. The compiler finds these.
  - `handle.resolve(result)` decides the answer (the first call wins), `handle.onResult { result: RESULT? -> }` gets
    it once the modal is gone, `null` meaning dismissed. `onClose` runs after `onResult`.
  - `closeAll()` now runs the handlers (each modal answers what it resolved, else `null`); it used to run none.
  - `OkCancelModal`'s `onResult` takes `Result?`: `null` when dismissed by the backdrop, back navigation or
    `closeAll()`, which used to give no answer at all. Its default is `{}`.
  - `FadingModal.close(result)` answers and closes, `close()` dismisses. `close(onClose)` is deprecated; for this
    release `close()` and `close(result)` still call through it, so overrides keep running.
  - New: `ModalsManager.showAndAwait { }` returns the answer in a coroutine.
- **Upgrading with no compile error to warn you:**
  - `if (result == Cancel) ... else delete()`, `when (result) { Cancel -> ...; else -> delete() }` and string
    templates compile unchanged and now see `null` on a dismissal: treat `null` like Cancel;
  - handlers registered inside a modal's render function run once per render of the modal stage: register them on
    the handle `show` returns, or once in a component's `init`;
  - answers arrive after the fade-out (`fadeOutTimeMs`, 500 ms by default), where OkCancel's Cancel used to answer on
    the click and Ok after 150 ms; `<body>` scrolls again when the last modal unmounts.

- **Kraft testing (ULTRA-00240):**
  - `TestBed` now unmounts the app after each test, so components run their unmount hooks; `VDomEngine` gains
    `unmount(element)` (a custom engine must implement it).
  - `awaitCss` fails with an `AssertionError` naming the selector on timeout, where it returned an empty query.
  - `KQuery.first()`, `last()` and `nth()` are members: without an import they used to resolve to the stdlib's
    `List.first()` (an `Element`); now they always return a `KQuery`. For the element use `[0]` or `single()`.
    Imports of `io.peekandpoke.kraft.testing.first` / `last` / `nth` must go. These still compile and now see a
    KQuery: `.first()` followed by `as`, `unsafeCast`, `shouldBe`, `shouldBeInstanceOf`, `shouldNotBeNull()` or a
    string template.
  - New: `awaitGone(css)`, `eventually { }` (retries suspending assertions), `KQuery.hasFocus()`.

### Fixes

- **Kraft modals:** OkCancel's buttons are real `<button type="button">`s and Cancel has the focus on open; Ok then
  Cancel within the fade no longer answers twice; a modal opened from a modal's answer no longer reuses the closed
  one's component (the stage keys modals by id); `<body>` scrolls again after `closeAll()`; closing the top of two
  stacked modals no longer closes the one below (`BackNavigationTrap` ignores a step back onto its own entry).

## 0.114.0

### Breaking changes

- **Account activation hardening (funktor auth)** closes account pre-hijacking: an attacker who pre-registers someone
  else's address can no longer end up sharing that account.
  - The activation link opens a page with an **Activate** button; only the click activates. Opening the link changes
    nothing, so mail scanners no longer activate accounts.
  - A pending (never-activated) account expires after `RealmTokenConfig.pendingAccountLifetime` (7 days) and can be
    cancelled from the activation mail. Expiry or cancel **retires** it: its email becomes a key that keeps only a
    hash of the address, its auth records are deleted, and the address can sign up again. The data stays with the
    retired row.
  - A verified SSO sign-in on a pending password account activates it and deletes the sign-up password.
  - Resends are spaced by growing delays (`RealmTokenConfig.activationResendDelays`, replacing
    `activationResendCooldown`); `AuthResendActivationResponse.nextResendAt` says when.
  - **`AuthUserAdapter.retire(user, retirement)` is new and abstract.** Every realm implements it: rename every unique
    key with the given `AccountRetirement`, or throw `AuthError.notSupported()` in a realm without sign-up.
  - `AuthRealm.Messaging.sendAccountActivationEmail` and `AccountActivationEmailTemplate.Params` take a `cancelUrl`.
    `AuthProvider.resendActivation` takes the owner; `AuthProvider.cancelSignUp`, `AuthApiClient.CancelSignUp` and
    the route `AuthFrontendRoutes.cancelSignUp` are new.
  - Auth-record storage: `PendingActivation` gains `claimedBy`, `resends` and `lastSentAt`; there is a new
    `SignUpCancelToken` record. The storage adapter gains conditional writes (`replaceRecordIfClaimedBy`,
    `removeRecordIfClaimedBy`; the Vault `Repo` names them `replaceIfClaimedBy`, `removeIfClaimedBy`), `removeAllOfOwner`
    and `findCreatedBefore`, and loses `save`. There is a new index on
    (realm, type, createdAt) on both backends. Existing records need no migration.
- **Upgrading with no compile error to warn you:**
  - an app's own activation-mail renderer must render `cancelUrl`;
  - an app's own router must mount `cancel-signup`;
  - an app's own activation page must not POST on load;
  - an app's own SSO provider must route existing accounts through `AuthRealm.resolveSsoAccount`;
  - an app's own `AuthRealm.Messaging` lacks the retired-recipient guard;
  - `AuthRecordStorage.OnAfterSave` listeners do not see the conditional writes.
- **What changes for users:**
  - GitHub sign-in now asks for the `user:email` scope;
  - the first expiry sweep after upgrading retires every pending account older than the lifetime, and retired rows
    stay in the user collection;
  - an account activated by SSO has no password until a reset;
  - the expiry worker comes with `funktor/all`'s `Funktor` module.
- **Insights:** the v2 kontainer slice keeps only the instantiated services and drops `numOld` / `numTotal`.
- **Codegen:** `sdk:ts:generate` refuses packages the app's `package.json` does not list.

### Changes

- **Global locks expire by heartbeat**, not by creation time: a long-running holder keeps its lock, and a dead
  server's lock lapses after the ttl. Safe across a rolling deploy with old servers. The locks listing shows the last
  heartbeat.
- **Insights:** superuser endpoints and Vue views for the kontainer and database graphs. Monko query text is kept,
  now that it holds typed placeholders instead of values.

### Fixes

- **ultra log:** one dispatch coroutine per appender. An appender that suspends (e.g. a database appender) no longer
  delays or drops lines for the appenders after it; the insights per-request log slice lost lines this way.
- **ApiAcl:** the `canFullyAccess` / `canPartiallyAccess` KDoc says what they mean. `forCall` estimates `Granted`
  unless it is given an `estimateFn`.

## 0.113.0

### Breaking changes

- **The `macosX64` (Intel Mac) native target is gone** from `ultra:common`, `cache`, `datetime`, `maths` and
  `streams` — Kotlin deprecated it. `macosArm64`, `linuxX64`, `linuxArm64` and `mingwX64` stay.

### Build

- The build scripts no longer use what Gradle 9.6 deprecated in the Kotlin DSL (`by project` / `by extra` delegates,
  `tasks.registering`, `tasks.create`, the yarn-lock setters); the build configures without warnings.

Otherwise the same code as 0.112.0.

## 0.112.0

### Breaking changes

- **kotlinx-datetime 0.8.0** (was 0.6.2). `Instant` and `Clock` now come from `kotlin.time`;
  `Kronos.fromClock(...)` takes a `kotlin.time.Clock`. On the JVM, kotlinx `Month` / `DayOfWeek` are no longer
  aliases of the `java.time` types.
- **`installNativeTimezones()` is removed** (ultra and the Kraft datetime addon), and Kraft no longer installs a time
  zone provider by default. `Mp*` types need no setup in the browser any more: ultra resolves zones itself, through the
  browser's own IANA database (`Intl`), with no bundled data. The Kraft js-joda loaders (`fullTimezones()`, …) remain,
  for raw kotlinx `TimeZone.of(...)` only.
- **Zone ids are case-sensitive on JS too**: case variants of known ids (`europe/berlin`) throw
  `IllegalTimeZoneException`, as on the JVM.
- **`MpLocalTime` is `Int`-based**: `ofMilliSeconds(Int)`, `ofSecondOfDay(Int)`, `inWholeMilliSeconds(): Int`,
  `MpLocalTimeSlot.ofSecondsOfDay(Int, Int)`. Values outside a day now WRAP into it, also negative ones
  (`ofMilliSeconds(-3_600_000)` is 23:00). The stored value is unchanged (still a `Long` on the wire).
- `TimeZone.UTC` is written as `"UTC"` (was `"Z"`) by the slumber codec for raw kotlinx `LocalDateTime`; old `"Z"`
  records still read back.

### New

- Converters between `Mp*` types and kotlinx-datetime types (`.kotlinx` / `.mp`), next to the existing `java.time`
  ones.
- `MpTimezone` overloads where only kotlinx `TimeZone` ones existed (`MpInstantRange.plus/minus`,
  `MpZonedDateTimeRange.contains`, `MpZonedDateTime.parse/tryParse`); `MpTimezone.of("SYSTEM")` is the system zone.
- pixijs addon: `ApplicationOptions.backgroundAlpha`.

### Fixed

- **pixijs addon works with webpack 5.108** (Kotlin 2.4): webpack dropped pixi's side-effect imports, so `app.ticker`
  was undefined and a `Graphics` rendered nothing. The addon now registers pixi's extensions itself; consumers need no
  webpack rule (Klang can drop `webpack.config.d/04-pixi-side-effects.js`).
- Named zones gave wrong offsets for dates before the common era on JS.
- `MpLocalTime.of(...)` with large minute / second values.

### Performance (browser)

ultra's zone and date arithmetic no longer goes through `Intl` on every call nor through kotlinx 0.8's emulated-`Long`
conversion. In spross's browser profile, datetime fell from 8.7 % to 1.7 % of wall time against 0.111.0;
in ultra's headless-Chrome benchmark `instant.atZone(zone).toLocalDateTime()` went from ~33 µs to ~3 µs.

Zone math follows java.time semantics on every target and is checked against java.time for every JDK zone.
