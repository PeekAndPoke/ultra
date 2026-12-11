## Funktor — Modular Server Framework

### Overview {#funktor-overview}

# Funktor — Modular Server Framework on Ktor

A modular server framework built on Ktor for Kotlin/JVM. Provides auth, REST APIs, clustering, messaging, and
observability as composable modules wired through Kontainer (DI).

### App start

Start-up checks report into `AppStartFindings` (`error(source, message)`, `warning(source, message)`) instead of
throwing. After the last `OnAppStarting` hook, and before any server, worker or `OnAppStarted` hook, the start stops
with one `AppStartException` listing every error; warnings are logged once. Every check runs, and a check that throws
is a finding too (no try/catch needed); once an error exists, no hook after the checks runs (repairs, migrations,
ensured data). Funktor's checks: repository hooks, the
csrf secret, the session store and duplicate realms (auth), insights environment and collector keys, the messaging
sender, route validation.
`EnsureRepositoriesOnAppStarting` runs after them, writes nothing when an error exists, and reports each repository it
cannot set up; a refused index is only logged. Below the checks, a hook that throws `AppStartException` stops the start
(no later hook runs); any other failure of such a hook is only logged.

An app adds its own check as a kontainer hook at `ExecutionOrder.StartChecks` (a `lifeCycle { onAppStarting { } }`
handler runs after the gate); messages name things, never stored values:

```kotlin
class MyConfigCheck(
    private val config: MyConfig,
    private val findings: AppStartFindings,
) : AppLifeCycleHooks.OnAppStarting {
    // Before every hook with side effects
    override val executionOrder = ExecutionOrder.StartChecks

    override suspend fun onAppStarting(application: Application) {
        if (config.apiKeyName.isBlank()) findings.error("MyConfigCheck", "my.apiKeyName is not set")
    }
}

// register it
singleton(MyConfigCheck::class)
```

### Environments and fixtures

`ktor.deployment.environment` names the environment. Only `dev`, `test`, `qa`, `qa-<name>` and `qa<digits>` (any
case) are development (`KtorConfig.isDevelopment`); every other name (`staging`, `local`, `ci`, a typo) is production:
`isProduction` is `!isDevelopment`, `isNotProduction` equals `isDevelopment`. Code that switches real side effects on
`isProduction` does the production thing on those names too. A blank environment or an unresolved `${...}` refuses to
start: loading the config (`App.run`, `TestBed`, `AppConfig.of`) throws `ConfigError`; a `KtorConfig` built in code is
not checked.

Outside `dev` and `test` (qa included) the start stops while `funktor.security.csrfSecret`, trimmed, is the default
`CHANGE_ME`, blank, or the `UltraSecurityConfig.testOnly` secret. Set both keys, the secret through the override
idiom (an unset variable keeps the placeholder, which the start check refuses) or `${CSRF_SECRET}` to require it:
`funktor { security { csrfSecret = "CHANGE_ME", csrfSecret = ${?CSRF_SECRET}, csrfTtlMillis = 300000 } }`. A bare
`csrfSecret = ${?CSRF_SECRET}` with the variable unset, or a block without `csrfTtlMillis`, fails at config load
(`ConfigError`).

Fixtures install only on development environments: elsewhere the `NullFixtureInstaller` is bound, the `fixtures:*` CLI
commands do not exist, `SimpleFixtureInstaller` refuses to clear or install, and in `funktor/testing`
`installFixturesBeforeSpec` / `installAllFixturesBeforeSpec` fail the spec.

### Typed route links: encoding and `{csrf}`

`TypedRouteRenderer` encodes path and query values once; the server decodes once. A `+` in a path segment stays `+`
(send a space as `%20`). A pattern with `{csrf}` gets a token there when rendered, signed over the params, the user
and the client IP, valid for `csrfTtlMillis`. Every `{csrf}` route checks it, `Unit` params included; an invalid or
expired token answers 404 (SSE: the stream closes). Only the path segment counts; a `csrf` query parameter is ignored.
A link rendered for another user or IP (a mail sent from a background job) fails.

### Admin UI (inspect)

`funktor:inspect` (in `funktor:all`): Kraft pages for superusers, under `/_/funktor/inspect`
(`FunktorInspectRoutes(mount = ...)` for another prefix). App introspection (API access matrix, system info, config,
lifecycle hooks, CLI commands, auth realms, fixtures, repairs), cluster (locks, workers, background jobs, depot,
storage, request history), log entries, and recorded requests when an insights client is given. Every API behind
them is superuser only.

```kotlin
val funktorInspect = FunktorInspectUi(
    loggingApi = LoggingApiClient(Apis.config),
    clusterApi = FunktorClusterApiClient(Apis.config),
    introspectionApi = IntrospectionApiClient(Apis.config),
    insightsApi = InsightsApiClient(Apis.config), // optional
)

// in the router
funktorInspect { mountFunktorInspect(this) }

// a link to the overview
router.navToUri(evt, funktorInspect.routes.overview())
```

## REST Module

Type-safe API routes with compile-time parameter, body, and response types.

### Typed API endpoints

Define endpoints in shared code (Kotlin Multiplatform `commonMain`), mount on the server with handlers:

```kotlin
// Shared endpoint definition
companion object {
    val GetUsers = TypedApiEndpoint.Get(
        uri = "/api/users",
        response = UserModel.serializer().apiList(),
    )
}

// Server-side handler
val getUsers = GetUsers.mount {
    docs { name = "List users" }
    .codeGen { funcName = "getUsers" }
    .authorize { authenticated() }
    .handle { ApiResponse.ok(userService.listAll()) }
}
```

`TypedApiEndpoint` subclasses: `Get`, `Post`, `Put`, `Delete`, `Head`, `Sse`. Each carries an `httpMethod` property
and a `uri` pattern.

### Request content type

Every request that is not GET, HEAD or OPTIONS must declare `Content-Type: application/json`, with a body or without;
otherwise 415. A cross-site form or simple request cannot set it without a CORS preflight. No opt-out: multipart and
form-urlencoded posts to API routes (third-party form callbacks too) get 415. The Kotlin `ApiClient`, the generated TS
SDK and `AppUnderTest` send it; hand-written clients must. `charset` and other parameters are fine; absent, wildcard,
two header lines or a comma list: 415 (`ApiResponse`, "Expected Content-Type: application/json"). Regenerate an older TS SDK and deploy the frontend before or
with the server (old bundles get 415 on bodiless requests, sign-out included, silently). A cross-origin server needs
`allowHeader(HttpHeaders.ContentType)` in CORS.

### Error answers

A 400, 404 or 500 from the status pages carries `errorId` (12 hex), logged as `Error-Id: <id>`. A 500 says "An
internal error occurred. Please quote the error id when reporting it.", never the exception's message. An exception's
own text reaches a client only through `HasClientMessage.clientMessage` (`ultra/common`), shown to anonymous callers
too: no internals, no echo of input. Do not make `clientMessage` its only `String` constructor parameter (coroutine
stack-trace recovery re-creates exceptions through it with the internal message).

```kotlin
class QuotaExceeded(
    val quota: Int,
    message: String,   // internal: logged, never shown
) : RuntimeException(message), HasClientMessage {
    override val clientMessage get() = "Your plan allows $quota projects"
}
```

A bad URL parameter: 400 naming the parameter and the converter's format if declared ("Parameter 'at' must be a time
like '13:45' or '13:45:00'"), never the value. Stack traces and a 401's "Failed auth rules" only for a
superuser caller, in every environment (`ApiStatusPages.exposesDiagnostics(call)`, `clientMessageOf(cause)`).
`ApiResponse.errorId` is on every answer (null unless an error): Kotlin clients on an older ultra with a strict `Json`
fail to decode, so deploy clients first.

A body Slumber cannot read: 400 "Could not convert request body to 'Order': ..." with the simple type name and fixed
words, never a value. Slumber's line ("Cannot read root.items[1]: expected Int, got null"); through a map, "a value
inside a map is missing or of the wrong type"; a missing or unknown discriminator, "the type discriminator is missing
or unknown"; a constructor's `require`/`check` (`IllegalArgumentException`, `IllegalStateException`), "a value does
not satisfy its type's constraints" (its text is logged only). A constructor throwing anything else is a server bug:
500, the exception answered by the status pages as its own type. Validate with `require`: `LocalDate.parse` or
`first()` failing in a constructor is a 500, not a 400.

### Authentication pipeline

Three Ktor auth providers chain into a sealed `Caller` principal. Install them on
`AuthenticationConfig` in the same order you list them in `authenticate(...)`:

```kotlin
authentication {
    jwtCaller(AUTH_JWT, realm = "MyApp")             // Caller.JwtCaller
    apiKeyCaller(AUTH_API_KEY, realm = "MyApp") {    // Caller.ApiKeyCaller
        token -> kontainer.get<ApiKeyService>().tryResolve(token)
    }
    anonymous(AUTH_ANON)                             // Caller.AnonymousCaller (terminal)
}

routing {
    authenticate(AUTH_JWT, AUTH_API_KEY, AUTH_ANON) { /* routes */ }
}
```

Under Ktor's default `FirstSuccessful` strategy the first provider to return a principal wins.
`anonymous()` always returns one, so it MUST be listed last. Invalid credentials (expired JWT,
revoked key) silently fall through to `Caller.AnonymousCaller` rather than producing a 401 —
routes that require real auth check `User.isAnonymous()`.

`currentUserProvider()` (extension on `ApplicationCall`) dispatches the `Caller` into a `UserProvider`
whose `User` carries a sealed `UserRecord`:

```kotlin
when (record) {
    is UserRecord.Anonymous -> // no credentials
    is UserRecord.System    -> // internal system actor
    is UserRecord.LoggedIn  -> // JWT-authenticated end-user
    is UserRecord.ApiKey    -> // API-key authenticated; carries keyId + keyName for audit
}

installKontainer { call ->
    app.kontainers.create { with { call.currentUserProvider() } }
}
```

Default `jwtCaller(name, realm)` uses the kontainer-bound `JwtGenerator`. For extra checks
(a deny list, audience switching) pass a custom `validate` lambda; the lambda has
`ApplicationCall` as receiver so the per-call kontainer is in scope. With funktor auth installed the
session check runs after any `validate` (see Sessions and revocation).

**API-key resolver responsibilities (security-critical):** hashed storage (Argon2/HMAC, never
plaintext), constant-time comparison via `MessageDigest.isEqual`, fast-reject by prefix before
any DB lookup, never log the raw token. `Caller.ApiKeyCaller.permissions` defaults to
`UserPermissions.anonymous` — derive privileges from your authoritative store, not from caller
input.

### The authorization floor

Every `ApiRoutes` group MUST declare an `authFloor` — the parameter has no default, so a group cannot
be written without deciding who may reach it. The floor is prepended to every route in the group and
is append-only: a route may add restrictions, never remove them. Floors are materialized and validated
at group construction, so a malformed one aborts app start.

```kotlin
class OrgsApi(access: SaasOperatorAccess) : ApiRoutes("orgs", authFloor = {
    isSuperUser()
    forUserType(access.userType)
}) {
    val list = OrgsApiClient.List.mount {
        handle { ApiResponse.ok(funktorSaas.findAll().map { it.asApiModel() }) }
    }
}
```

A public group declares `authFloor = { public() }`.

### Authorization DSL

Rules are STATEMENTS, not values. Each call appends to the chain and the chain is an AND. There is
**no `and`/`or` infix** — nest a block combinator for alternatives.

```kotlin
.authorize {
    // chain is an AND — both must hold
    authenticated()
    forPermission("orders.read")

    // alternatives: forAny {} is OR, forAll {} is AND
    forAny {
        forRole("admin")
        forGroup("staff")
    }

    // receiver carries call, params and body
    forCall("owns resource") { params.ownerId == user.record.userId }
}
```

| Rule | Passes for |
|---|---|
| `authenticated()` | any non-anonymous caller |
| `isSuperUser()` | super users |
| `forUserType(t)` | callers of that user type |
| `forRole(r)` / `forAnyRole(…)` | role holders |
| `forGroup(g)` / `forAnyGroup(…)` | group members |
| `forPermission(p)` / `forAnyPermission(…)` | permission holders |
| `forCall(desc) { }` | a custom predicate over params/body |
| `public()` / `forbidden()` | everyone / nobody — SOLE rule only, so in practice a group floor |

**`public()` and `forbidden()` must be the SOLE rule of a chain.** Combined with (or nested inside)
anything else they silently become a no-op or an always-allow, so the builder throws at BOOT. Every route
starts with its group's floor, so a route's `authorize {}` can never hold them alone: a public route belongs
in a group with `authFloor = { public() }`. To serve both a public and a protected audience, split into
separate `ApiRoutes` groups each with its own floor.
An empty `forAll {}`/`forAny {}` is rejected too — an empty AND allows everyone, an empty OR denies
everyone.

The statements-only shape is deliberate: an expression DSL let the last expression silently win, which
reads as a tightening and evaluates as a replacement.

Rules also support **access estimation** — `ApiRoute.estimateAccess(user)` evaluates them without making
a request, powering the API access matrix and admin dashboards.

### Params loaded from the URI

A `Stored<T>` / `Storable<T>` field of a params class is loaded by the id in the URI segment of the same name, before
the handler; a miss answers 404. Name params classes after the entity (`EventParam`), not `IdParam`. A non-optional
param missing from the URI pattern fails the start (an error per such route, all at once: add `{id}` or a default);
codegen refuses such a route. Only `ApiFeature` routes are checked, not a direct `TypedRoute` or the `Routes` DSL.

```kotlin
data class EventParam(val id: Stored<Event>)   // "/events/{id}": loaded by its id

val get = GetEvent.mount(EventParam::class) {
    handle { params -> ApiResponse.ok(params.id.asApiModel()) }   // no findById, no okOrNotFound
}
```

### Two-phase evaluation

- Phase 1, BEFORE param conversion: caller-only rules (floor and permission checks, the caller-only members
  of a top-level AND). A refused caller costs no DB read; no 404-vs-401 existence oracle.
- Phase 2, after conversion: param-dependent rules (`forCall {}`, the `ConsistentParam` rule), then every
  `RouteParamsGuard`. A guard or a failed `ConsistentParam` answers 404, like a missing id.

`ConsistentParam.isConsistent()`: opt-in check that the params belong together (no default). It never sees the
caller, so it is NOT a tenant boundary; org isolation is saas's forced `OrgAware` / `OrgAwareParam`.
Extension points, registered in the kontainer: `RouteBootCheck.validate(route): List<String>` (every check over every
route at start; a message stops the start) and `RouteParamsGuard.guard(params, caller: User): GuardVerdict`
(`Pass` / `DenyAsNotFound`, phase 2). saas adds its org isolation this way. `validateAll(routes)` (default: `validate`
per route) for one error over several routes.

`@RequiresRouteGuard` on a params marker interface: the start fails while a route's params implement it and no
registered guard lists it in `RouteParamsGuard.covers` (exact class; a supertype does not count). A custom guard must
list its markers in `covers`. A route whose body type (or one of its type arguments) implements a marker fails the
start whatever the guards (guards never see bodies): put the marker on the params.

### API features

Group related routes into `ApiFeature` implementations and register them in Kontainer. Funktor finds them
there (boot validation, the API access matrix, the code generator
when `funktorCodegen()` is registered); the app mounts their routes itself:

```kotlin
// inside app.module(this) { app, config, init -> routing { ... } }
authenticate(AUTH_JWT, AUTH_ANON) {
    init.getAll(ApiFeature::class).flatMap { it.getRouteGroups() }.flatMap { it.all }.forEach { handle(it) }
}
```

One group per audience (a floor is per group, append-only). Migrating: `ApiRoutes("my")` plus a per-route
`authorize { isSuperUser() }` becomes `ApiRoutes("my", authFloor = { isSuperUser() })`, per-route blocks only to
tighten, public routes in their own group.

## Auth Module

Multi-realm authentication with pluggable providers, JWT tokens, and frontend session management. App routes deny by
default: every `ApiRoutes` group declares an `authFloor` (REST Module).

### Realms

An `AuthRealm<USER>` represents a user population with its own providers, password policy, and user model.
An app can have multiple realms (admin users, customers, etc.).

Key methods: `generateJwt()`, `signIn()`, `signUp()`, `activate()`, `refreshToken()`. User operations live on
`AuthRealm.users: AuthUserAdapter<USER>` — `loadById(UserId)`, `loadByEmail(EmailAddress)`, `createForSignup`,
`activate(user, ActivateUserParams)` (writes the name chosen at activation), `retire(user, AccountRetirement)`
(see Retirement) and `serialize`. `activate` and `retire` have NO default; a realm without sign-up throws
`AuthError.notSupported()` from both. Ids and emails are `@JvmInline value class`es — `UserId`, `OrgId`, `RealmId`,
`EmailAddress` — so an `EmailAddress` lookup is case-insensitive by type.

### JWT signing keys and rotation

```hocon
funktor {
  auth {
    jwt {
      issuer = "my-app"
      audience = "api"
      permissionsNs = "permissions"
      userNs = "user"
      keys = [
        # the FIRST key signs, every key verifies
        { id = "2026-12", secret = ${JWT_SIGNING_KEY}, alg = "HS512", issued = "2026-12-10" }
        { id = "2026-06", secret = ${JWT_SIGNING_KEY_PREVIOUS} }
      ]
    }
  }
}
```

`id` is the token's `kid`; `alg` only `HS512`; `issued` is metadata, read by nothing. **The first key signs, all
verify.** Secrets out of the repo (env var or an included, ignored file). Generate: `openssl rand -base64 64`; 64
bytes is the HS512 floor (RFC 7518 §3.2), below it the app refuses to start. The start logs the signing `kid`, never
the secret.

- One node: prepend the new key, deploy, drop the old one once its tokens have expired.
- Fleet: append first (every node verifies), deploy everywhere, then reorder to put it first. One step bounces users
  to anonymous mid-rollout.
- Trap: appending without the reorder is a silent no-op; the old key keeps signing. Check the logged `kid`.
- COMPROMISED key: not a rotation. Remove it at once; everyone is signed out. A grace period lets a forged token be
  refreshed onto the new key; a verify-only flag would not help. Individual sessions: revoke them (Sessions).

### Providers

- `EmailAndPasswordAuth` — sign up, sign in, password recovery, password change
- `GoogleSsoAuth` — Google OAuth flow
- `GithubSsoAuth` — GitHub OAuth flow; the identity is the public `/user` address, which GitHub must list as
  verified in `/user/emails` (the `user:email` scope, or a GitHub App's "Email addresses" permission)

### Sign-up and activation

Email first: a new account proves its address before it holds anything. Sign-up takes the address ONLY (no
password, no name), queues a mail with a link (sent after the call, see Auth mails) and issues NO session. The link opens "Choose your password", which asks for the
password and the display name; submitting it activates the account and signs the user in.

```kotlin
// Sign-up: the address, nothing else (`api` is the realm's AuthApiClient)
api.signUp(AuthSignUpRequest.EmailAndPassword(provider = "email-password", email = email))

// The mailed link's page: the first password and the name activate the account
val response = authState.activateAccount(
    AuthActivateAccountRequest(provider, token, password = password, displayName = name),
)

val problem = when {
    response == null -> "The server could not be reached."
    response.success -> null // signed in: response.signIn
    response.failure == Failure.WeakPassword -> "Please choose a stronger password."
    response.failure == Failure.InvalidDisplayName -> AuthDisplayName.refusalOf(name)?.message
    else -> "This link is used, unknown or expired."
}
```

- `AuthActivateAccountResponse(success, signIn, failure)`. Password policy and name are checked BEFORE the token:
  a refused input is a 200, `success = false`, `failure` = `WeakPassword` | `InvalidDisplayName`, link still
  usable. A dead link: `success = false`, no reason. `signIn` is `Success`, `OrgSelectionRequired`, or null (no
  org yet; provider without sign-in).
- Org realm: `AuthState` hands an `OrgSelectionRequired` from activation to the login page, which opens on the
  picker ONCE (`AuthState.takeActivationOrgSelection()`).

The life of a pending account:

| When | What happens |
|---|---|
| link opened | nothing; only the page's POST activates (mail scanners follow links) |
| address signs up again | re-sent once the account's next delay passed; answered exactly like a fresh sign-up; older links live `activationLinkOverlap` more, then die |
| "Didn't sign up? Cancel" | every mail has its OWN cancel link, valid as long as the account; retires it. The activation page's cancel button does the same with the activation token |
| password reset completes | activates too (proves the mailbox) |
| SSO with the address | provider-verified (Google `email_verified`, GitHub's verified public address): activates and deletes any earlier password; else `invalidCredentials`. No password until a reset |
| sign-in attempt | "Sign-in failed", like a wrong password, no hint to activate |
| `pendingAccountLifetime` passed | retired at next use (sign-up, activation, reset, SSO) or by `funktor/all`'s `PendingAccountsExpiryWorker` (every 15 min, registered by the `Funktor` module); address free again |

- Activation, cancel, retire, SSO and an activating reset remove ALL the sign-up's links.
- Activated by reset or SSO: never asked for a name, keeps the default (the address's local part).
- New, pending and ACTIVE addresses answer sign-up alike (200). The owner of an active account gets a notice
  (`AuthEmailTemplates.signUpAttempt`, via `AuthRealm.Messaging.sendSignUpAttemptEmail`: an app's own `Messaging` must
  implement it), spaced by `activationResendDelays` per account, the cycle restarting after `pendingAccountLifetime`;
  an activation continues the pending account's schedule. Known window: an owner's cancel frees the address, so the
  next sign-up mails at once where a pending one would wait. The first call of each still sends its mail inline.
- "Not activated" is the PRESENCE of a marker record — not a boolean on the user (the only safe default would
  lock out every existing account) and not "an unexpired token exists" (that test erases itself on expiry).
- SSO reaches an account (active, pending or new) only through an address the provider verified.

`RealmTokenConfig` (per realm):

| Setting | Default | Meaning |
|---|---|---|
| `pendingAccountLifetime` | 7 days | life of a never-activated account; no link outlives it |
| `emailVerificationTokenLifetime` | 24 h | life of an activation link — a credential (sets the password, signs in) |
| `activationResendDelays` | 5m, 15m, 1h, 4h, 12h, 24h | wait before each re-send, and before each owner notice of an active account, per account; last entry repeats; not empty |
| `activationLinkOverlap` | 30 min | older links stay usable this long after a re-send; 0 = only the newest |
| `maxSignUpCancelTokens` | 12 | cancel links kept per account, oldest dropped; default delays = sign-up mail + 11 re-sends in 7 days, so every mailed link lives as long as the account; >= 2 |
| `randomTokenByteLength` | 256 | bytes per one-shot token; >= 32 |

#### Retirement

Expiry and cancel RETIRE the account: auth records deleted, then `AuthUserAdapter.retire(user, AccountRetirement)`,
then a check that the address no longer resolves to the account. The row stays (other collections reference it);
its email becomes `retired-<64 hex>@<32 hex>#retired.invalid` (SHA-256 of the address, no plaintext; the `#` makes
it unparseable as a sign-up). `retire` must rename EVERY unique key (`retirement.rename(email)`) and clear fields
derived from the address. `AccountRetirement.retiredKeyPrefix(email)` finds an address's retired rows,
`isRetired(email)` detects them. A `retire()` that throws or renames nothing leaves the account pending, logs an
error; the next sweep retries. `DefaultMessaging` refuses to mail a retired address.

#### Display name (`AuthDisplayName`, common code)

Shared by page and server: 1 to 100 UTF-16 chars after trimming, one line, only characters that show. Refused:
control chars, invisible ones (format controls, tag block, default-ignorable, blank-rendering letters), undisplayable
ones (private use, noncharacters, broken UTF-16), a leading combining mark, > 30 marks in a row. The England,
Scotland and Wales flag emoji are refused (tag characters).

- `refusalOf(raw): Refusal?` — `problem`, `codePoint`, `position`, and `message` for the user, e.g.
  "Your name contains an invisible character (U+200B) at the start. ..."
- `normalizeOrNull(raw): String?` — trimmed, or null when refused. `MAX_LENGTH = 100`, `DESCRIPTION`.
- SSO sign-up (`CreateUserForSignupParams.of(email, displayName)`): the profile name if the rule accepts it,
  else the canonical (lower-case) local part, cut to 100 if needed.

#### One-shot tokens are stored hashed

Activation, cancel, reset, email-change and org-selection tokens are stored as `tokenHash: TokenHash`
(base64url SHA-256), never the raw token, which exists only in the mail or the answer. A read of the auth records
yields no working link. Unsalted and fast on purpose — safe only because tokens are long and random (hence the
32-byte floor). Lookups go through `AuthRecordStorage.findByRawToken`, which hashes inside.

### Organisations (OrgPolicy)

`AuthRealm.orgPolicy` declares the relationship. Default `OrgPolicy.None` (org-less realm).

Under `OrgPolicy.Required`, sign-in resolves accessible orgs and runs the 0/1/n flow: zero refuses,
one auto-selects, many return `OrgSelectionRequired` backed by a single-use selection token. Token
refresh keeps the SAME org and never silently changes it.

```kotlin
class B2bRealm(...) : AuthRealm<B2bUser> {
    override val orgPolicy = OrgPolicy.Required

    override suspend fun getMemberships(user: Stored<B2bUser>): Set<OrgMembership> =
        orgMembers.sessionMembershipsOf(UserId(user._id))

    // How "accessible" is defined is the APP's call — the framework only asks.
    override suspend fun getAccessibleOrgs(memberships: Set<OrgMembership>): List<AuthOrgRef> =
        orgs.accessibleActiveOrgs(memberships)
}
```

`sessionMembershipsOf` takes a `UserId`; `Stored<T>._id` is a `String`, so it must be wrapped.
`accessibleActiveOrgs` is an APP-level helper (see the demo's `saas_org_hooks.kt`), not framework API —
the framework defines the hook, the app decides what "accessible" means.

### Typed identifiers

`RealmId`, `UserId`, `OrgId` and `EmailAddress` are value classes threaded end to end — JWT claims,
URI params, storage, API surface. `EmailAddress` is canonical by construction:
`EmailAddress.of(raw)` trims and lower-cases; the constructor refuses non-canonical, blank, too long, or control /
line-separator characters. Lookups are case-insensitive by type rather than by convention at each call site.

### Localized auth emails

Locale precedence: the user's `language.messaging` -> the realm's `defaultLanguage` -> the framework
fallback. A CHAIN, not an either/or — otherwise a German-only deployment mails English to a user
whose stored language it has no rendering for.

```kotlin
class MyRealm(...) : AuthRealm<MyUser> {
    override val defaultLanguage = Locale("de")

    override val messaging = AuthRealm.DefaultMessaging(
        senderEmail = "noreply@example.com",
        senderName = "Example",
        applicationName = "Example",
        realm = this,
        templates = AuthEmailTemplates.default(myBrandedLayout),
    )
}
```

See the Messaging module for the template and layout surface.

### Auth mails

Auth mails (sign-up activation, sign-up attempt notice, password reset, password changed) leave the request: the call
queues a background job; the background-job worker renders and sends the mail after the call returns (the route's
timing does not tell whether a mail went out). Launch the workers outside tests:

```kotlin
fun Application.module() = app.module(this) { app, config, init ->
    if (!config.ktor.isTest) {
        lifeCycle { launchWorkers { init.clone() } }
    }
}
```

- Without the workers, auth mails wait in the queue and nothing says so.
- Start checks, only when a realm has an `EmailAndPasswordAuth` provider: `AuthMailJobsStartCheck` (`funktor/all`)
  refuses a jobs queue that is not stored (`cluster = { useKarango() }` or `useMonko()`); `AuthMailQueueStartCheck`
  refuses an app wired by hand without an `AuthMailQueue`.
- Retries: 3 tries, 30 s apart, so a mail may arrive twice. Each failed try revokes the tokens it issued (a mail that
  reported failure but arrived holds a dead link). While a reset, notice or password-changed mail for the same data
  waits, another request queues nothing.
- Templates, `Messaging` and the `AuthUserAdapter` (`loadById`, `loadByEmail`) run on the worker: no request state
  (call, session).
- The jobs queue is shared state: during a rolling deploy, or with several apps on one queue, a node that does not know
  the job may claim it; when all 3 tries land there the mail is lost. Keep auth apps on their own jobs queue.
- Tests: `kontainer.runQueuedJobs()` before reading `CapturedEmails`; never launch the workers in tests.

### Auth API endpoints

All endpoints use the `{realm}` path parameter:

| Method | URI                                                 | Auth          | Description                                   |
|--------|-----------------------------------------------------|---------------|-----------------------------------------------|
| GET    | `/auth/{realm}/realm`                               | public        | Get realm config (providers, password policy) |
| POST   | `/auth/{realm}/signin`                              | public        | Sign in                                       |
| POST   | `/auth/{realm}/select-org`                          | public        | Pick the org after `OrgSelectionRequired`     |
| POST   | `/auth/{realm}/signup`                              | public        | Sign up (address only)                        |
| POST   | `/auth/{realm}/activate`                            | public        | Choose password and name, activate, sign in   |
| POST   | `/auth/{realm}/activate/cancel`                     | public        | "Didn't sign up?" — retire a pending account  |
| PUT    | `/auth/{realm}/update`                              | authenticated | Set password                                  |
| PUT    | `/auth/{realm}/recover/reset-password/init`         | public        | Start password reset                          |
| PUT    | `/auth/{realm}/recover/password-reset/validate`     | public        | Validate reset token                          |
| PUT    | `/auth/{realm}/recover/password-reset/set-password` | public        | Complete password reset                       |
| GET    | `/auth/{realm}/refresh-token`                       | authenticated | Refresh JWT token (a stale token too)         |
| DELETE | `/auth/{realm}/session`                             | authenticated | Sign out: end the current session             |
| DELETE | `/auth/{realm}/sessions/others`                     | authenticated | Sign out everywhere else                      |
| GET    | `/auth/{realm}/sessions`                            | authenticated | The user's sessions (never a session id)      |
| POST   | `/auth/{realm}/sessions/end`                        | authenticated | End one own session by its `id`               |
| GET    | `/auth/my-api-access`                               | authenticated | Get user's API access matrix                  |

Refusals never echo the reason (it is logged). Public routes answer fixed texts: sign-in and select-org "Sign-in
failed" (403), sign-up "Sign-up failed" (400), the reset routes "Password reset failed"; no realm or provider name.
`update` and `refresh-token` answer the code's text as info and its wire name (`invalid_credentials`, `weak_password`,
`session_ended`, `password_changed_meanwhile`, ...) as error message. `AuthError(code: AuthError.Code, message, cause)`
or its factories. `createForSignup` should refuse only with `AuthError.notSupported()`; any other address-dependent
refusal makes that sign-up answer differently. Sign-up, recovery, reset and set-password mails never fail the request
(a failed send is logged).

Sign-in / refresh `AuthSignInResponse.Success` states `permissions`, `expiresAt` (null: no expiry) and `userId`, so no
client decodes the JWT; DISPLAY-ONLY, the server re-derives permissions from the verified token on every request. The
token is in `session: Session` (sealed, only `Bearer(token)`); read it via the `bearerToken` extension (not on the
wire, so clients narrow first). `OrgSelectionRequired` is the other variant.

### Sessions and revocation

Every sign-in creates a session row; the JWT carries `funktor:sid` (the id, stored only hashed), `funktor:sv`
(permission version) and `funktor:realm`. The library adds them to the token the realm's `generateJwt` returns.
Every JWT request checks the row (in `jwtCaller`, after `validate`); a refused session authenticates nobody:

- 401 `session_ended`: gone, revoked, expired, or a token without a session id. Sign in again.
- 401 `session_stale`: permissions changed since minting. Refresh once, resend. Refresh re-derives memberships and
  refuses org access that is gone.

The code is the first error message text in the `ApiResponse` envelope and the `error_description` of
`WWW-Authenticate: Bearer error="invalid_token"`. A public route with a refused token answers as for anonymous.

- **30 s window:** each instance caches rows and auth generations for `RealmTokenConfig.sessionCacheTtl`; a change made on
  another instance arrives within it. Refresh always reads the database. A token newer than the cached row re-reads it.
- **Bumps:** saas membership add / remove / change, and saving the org (plan, status: every member);
  `authSystem.permissionsChanged(realm, userId)` for app permissions (`realm = null`: all realms).
- **Revoked:** password change (all other sessions), password reset (all), account retirement (all). Each steps the
  user's auth generation (a counter in the database): sessions of an older generation end, and a sign-in (select-org
  too) that read the generation before its credential check and was overtaken creates no session. SSO and sign-up
  read it after the provider; an activation's session carries the generation its own step reached. Password change and reset are conditional writes: a reset always wins; a
  losing change answers 400 "Password changed meanwhile, try again" with the code `password_changed_meanwhile`.
- **Current password:** the record the user's auth generation names, not the newest. Set one from code with
  `realm.setPasswordOf(userId, password)` (ends the user's sessions, like a reset); never create an
  `AuthRecord.Password`: once the user has a generation record naming a password, it stays inert. A custom password provider overrides `signInChecked` (reads
  `realm.authGenerationOf` before its check) and validates against `AuthRecordStorage.findCurrentPassword`.
- **Upgrading:** no rolling deploy and no rollback across this release: an older instance checks the newest record and
  ignores the generation. Stop every instance, then start the new one.
- **Cap:** `maxSessionsPerUser` (default 50, null = off) per user and realm; a sign-in beyond it ends the least
  recently used session (`lastSeenAt`).
- **Lifetimes:** `sessionLifetime` (30 days) from sign-in, slid to now + 30 days by each refresh;
  `sessionMaxLifetime` (null = off) caps from sign-in. `lastSeenAt` is written once per `sessionTouchInterval`.
- **On / off:** on with `useKarango()` / `useMonko()`; `withoutSessions()` turns them off; an app with funktor auth and
  neither does not start, realms or not.

Clients: Kraft `install(FunktorAuthSession) { authState = { State.auth } }` on the shared `HttpClient` (stale:
refresh + resend; ended: sign out to the login page); `authState.signOut()` ends the server session too. TypeScript:
`authTransport(inner, session, { refresh, onSessionEnded })` (default on ended: `session.signOut()`).

Upgrade: every user signs in once (old tokens have no session id); tokens an app mints itself with `createJwt` are
refused; install the client handling or users are signed out at the first permission change; an app with funktor auth but
no auth backend (realms or not, or a custom `AuthSystem.Deps` without a store) must choose one or `withoutSessions()`; a new auth-records
index (`ownerId`, `_type`) is created at start.

### API access matrix (ApiAcl)

`GET /auth/my-api-access` returns a flat list of API endpoints the current user can access, with their estimated
access level (`Granted` or `Partial`). Denied endpoints are filtered out.

**ADVISORY ONLY** — decides what to RENDER. The server is the authority; this enforces nothing.

```kotlin
// Fetch once after login
val matrix = api.auth.getMyApiAccess().first().data!!
val acl = ApiAcl(matrix)

if (acl.canAccess(MyApiClient.GetEvent)) { /* show it */ }
if (acl.canAccess(MyApiClient.DeleteEvent)) { /* destructive too — Partial IS access */ }
```

Predicates (same names in the generated TypeScript SDK's `runtime/acl.ts`):

| | true when |
|---|---|
| `canAccess` | not `Denied` — the everyday predicate. **Includes `Partial`, and that is access** |
| `canFullyAccess` | `Granted` — narrow; the route works whichever resource it is pointed at |
| `canPartiallyAccess` | `Partial` |
| `isDenied` | the negation of `canAccess` |

`canAccess` ≡ `!isDenied`; the three exact predicates are mutually exclusive and exhaustive.

**`Partial` means "callable, and the server checks the arguments"** — typically "do you own this
resource". The user may use the route and its UI; the per-resource rule is the backend's job. So
`canAccess` is the predicate for visibility, destructive actions included — gating a delete on
`canFullyAccess` hides it from the user on their OWN resource.

**`canFullyAccess` means only that no rule REPORTED an argument check** — not that the route works
for every resource. `forCall` estimates `Partial` unless given an `estimateFn`, so an ownership check
written with it reads as partial access; a caller-only rule ("is admin") passes
`estimateFn = { ApiAccessLevel.Granted }` to read as full access. Handler checks and `RouteParamsGuard`s such as the saas
`OrgIsolationGuard` are not `AuthRule`s, so `estimateAccess` cannot see them either.

**`Partial` comes only from a rule that estimates it**: `forCall` (unless given an `estimateFn`) or an
`AccessLevelCheck`. The other built-in rules yield `Granted` or `Denied`, and `and`/`or` fold with
`maxOf`/`minOf`.

Key classes:

- `UserApiAccessMatrix` — serializable model (`List<Entry>` with method, uri, level)
- `ApiAcl` — client-side lookup, keyed on `method|uri` (the uri PATTERN, placeholders included)
- `ApiAcl.empty` — denies everything, **including `public()` routes**. A logged-out visitor gets this,
  so do not gate a sign-in control on it
- `UserApiAccessProvider` — server-side interface, implemented by `ApiAccessDescriptor`

### Frontend session lifecycle

`AuthState<USER>` manages the full auth lifecycle in Kraft SPAs. Enabled by default:

- **Periodic refresh** — checks token expiry every 60s, refreshes 2 min before expiry
- **Focus check** — verifies token when browser tab regains focus
- **Graceful expiry** — saves current page, logs out, redirects to login; after re-login, returns to previous page
- **Page reload** — clears expired tokens from localStorage on app init

```kotlin
// Zero config — auto-refresh enabled by default
val auth = authState<MyUser>(
    frontend = AuthFrontend.default(config = AuthFrontendConfig(redirectAfterLogin = Nav.dashboard())),
    api = Apis.auth,
    router = { kraft.router },
)

// Custom config
val auth = authState<MyUser>(
    // ...
    sessionConfig = AuthSessionConfig(
        checkIntervalMs = 30_000,
        refreshBeforeExpiryMs = 120_000L,
        onTokenRefreshed = { refreshApiAcl() },
        onSessionExpired = { showLoginDialog() },
    ),
)

// Disable
sessionConfig = AuthSessionConfig.disabled
```

Key classes:

- `AuthState<USER>` — reactive stream of auth data (token, user, permissions, expiry)
- `AuthSessionConfig` — controls refresh interval, focus check, expiry behavior
- `AuthFrontend` — mounts login/reset-password routes
- `AuthFrontendConfig` — redirect-after-login, background image
- `AuthApiClient` — typed API client for all auth endpoints
- `FunktorAuthSession`: ktor client plugin, refresh on `session_stale`, sign out on `session_ended`

### Route protection

```kotlin
fun RootRouterBuilder.mountNav(authState: AuthState<MyUser>) {
    authState.mount(this)  // login + reset-password routes (public)

    val authMiddleware = authState.routerMiddleWare(Nav.auth.login())

    middleware(authMiddleware) {
        // Protected routes — unauthenticated users redirected to login
        mount(Nav.dashboard) { DashboardPage() }
    }
}
```

The middleware saves the current URI before redirecting. After login, `authState.redirectAfterLogin(defaultUri)`
navigates back to the original page.

### Upgrading to email-first sign-up: what gives NO compile signal

The compiler and `CHANGELOG.md` cover the API. These do not:

App's own pages, mails, routes:
- sign-up form still sending a password or name: ignored by the server;
- activation page must POST `password` AND `displayName` (no name: 400, link stays usable), never on load;
- activation mail template must render `cancelUrl`; its copy should say the link chooses the password;
- own router must mount `AuthFrontendRoutes.cancelSignUp` (`AuthState.mount` does).

App's own providers and hooks:
- SSO provider: route every existing account through `AuthRealm.resolveSsoAccount` (asks `isEmailVerified` for
  ACTIVE accounts too); check verification before `createForSignup`;
- a `displayName` passed to `CreateUserForSignupParams.of` that the rule refuses becomes the local part;
- `createForSignup` refusing with anything but `AuthError.notSupported()` (answers that sign-up unlike others);
- own `AuthRealm.Messaging` lacks `DefaultMessaging`'s retired-recipient guard;
- `AuthRecordStorage.OnAfterSave` listeners do not see the conditional writes (claims, re-send schedules,
  activations).

Every app:
- links mailed before token hashing stop working; old one-shot rows (`token`, no `tokenHash`) cannot be read
  back — delete them from dev databases. `activation-resend-token` rows are dead weight too;
- accounts pending from before email first still hold their sign-up password: it no longer signs in; the link
  replaces it; SSO deletes it;
- the first sweep retires every pending account older than `pendingAccountLifetime`; retired rows stay in the
  user collection (lists and admin screens show them unless they filter `AccountRetirement.isRetired`);
- without `funktor/all`'s `Funktor` module there is no sweep: expiry happens only at use;
- GitHub needs the `user:email` scope (GitHub App: "Email addresses" permission). `GithubSignInButton` asks for
  it, sends a one-time `state` and returns to the page's route, also under hash routing; an authorize URL the app
  builds itself is no longer acted on;
- a Google account with an unverified address can no longer sign in, also to accounts SSO created earlier;
  sessions taken that way before the upgrade survive — rotate the JWT signing key to end them;
- `RealmTokenConfig` throws at construction for `randomTokenByteLength < 32` or `maxSignUpCancelTokens < 2`.

## Cluster Module

Global locks (`cluster.locks.global.lock(key, timeout) { }`, `tryToLock`) stay alive by heartbeat; a lock whose last
beat is older than `ttl` is dead and may be taken over. `useKarango`/`useMonko` (in `funktor(config, cluster = { ... })`) take `ttl` (60 s),
`heartbeatInterval` (`ttl / 3`, keep it there or below) and `maxHold` (off), checked when the blueprint is built, the same
on every server. Past `maxHold` the heartbeat stops with one warning; the lock dies about one `heartbeatInterval` (plus
the last beat's duration) before `maxHold + ttl`, never later. The handler is not cancelled: its work may run twice and
stuck handlers can pile up, so give them their own timeouts. `maxHold` applies to every lock of the provider,
`tryToLockReloadAndSave` included. `ttl` > two intervals + worst DB stall + clock skew (NTP required), at most 15 min;
`ttl`/`heartbeatInterval` the same on every server (change in two deploys). A lock found taken over is logged (work may run
twice), the handler runs on; an invariant still needs a conditional write. Without `maxHold`, bound handlers with `withTimeout`;
`funktor:cluster:release-locks` frees every lock by hand.

Depot: `listItems(path)` returns folders and files mixed, by name (`DepotItem.nameOrder`), on every backend; a
third-party `DepotRepository` must sort the same way. On S3 it reads every page of the folder;
`listItems(path, limit)` lists the whole folder before taking the first `limit` by name.

Background jobs run only where the workers run (`lifeCycle { launchWorkers { init.clone() } }`). `queueIfNotPresent(data)`
dedupes waiting jobs by a 32-bit hash of the data; `Handler.queueIfNotWaiting(data, key)` keeps one waiting job per
caller key (e.g. a digest), inserts once and throws on a storage failure like `queue()`. A custom
`BackgroundJobs.Queue` must honour `BackgroundJobQueued.dedupeKey` in `queueIfNotPresent` (auth mails rely on it).

Testing (`funktor/testing`, no workers launched): `kontainer.runQueuedJobs(): QueuedJobsRun` runs until none is due,
pulling forward only never-tried jobs due within `QueuedJobsRun.pullForward` (5 s), and answers what ran (`failed`
lists failed or unclaimed jobs); `runQueuedJobsStrictly()` fails on a failed try or a job not run;
`makeQueuedJobsDue()` makes every waiting job due, retries included; `backgroundJobsContaining(text)` lists stored jobs
holding a text (prove a secret never reaches a job).

## Logging Module

`logging = { useKarango() }` or `useMonko()` stores the app's log lines in `system_logs`. A line expires 30 days after it
was written (TTL index; on MongoDB over `_ttl`, a BSON Date copy of `expiresAt`, the creation time in epoch seconds).
MongoDB lines written by an older release have no `_ttl` and stay until deleted by hand, best BEFORE upgrading
while the old index on `expiresAt` serves the query (the first start builds the new index and waits for it):
`db.system_logs.deleteMany({ _ttl: { $exists: false }, expiresAt: { $lt: Math.floor(Date.now() / 1000) - 30 * 24 * 3600 } })`.

## Messaging Module

Email sending, dev overrides, storage of sent messages, and the auth email templates.

### The sender chain is composed by the framework

An app supplies only its provider; the framework composes the rest at ONE site. In test mode it
substitutes a capturing sender and never touches the app's provider — so a test can never send real
mail by forgetting to override something.

```kotlin
funktorMessaging(config) {
    useSender(devConfig) { AwsSesSender.of(sesConfig) }
}
```

The provider is a lambda: built at most once, never in test mode. It cannot be a kontainer service (a second
`EmailSender` candidate makes the blueprint ambiguous). `devConfig` is passed in because it lives on the app's own
config class.

Tests read what was "sent" from the capture rather than from storage, because auth mails are
persisted with anonymized links (see below). Auth mails are sent by a background job: call `kontainer.runQueuedJobs()`
(or `runQueuedJobsStrictly()`) before reading `CapturedEmails`, and do not launch the workers in tests (they claim the
jobs in a race with it). Failure helpers on `CapturedEmails`: `parkSends()` / `releaseSends()` hold every send,
`failSendsTo(vararg addresses, throwing = false)` / `stopFailingSends()` fail sends to those addresses.

A start check (`MessagingStartCheck`) stops the start outside `dev` and `test` without `useSender` (discard on purpose:
`useSender { NullEmailSender() }`), and in `dev` without a `MailingDevConfig` (allow: `allowDevWithoutDevConfig()`).
It warns in test mode, for a dev config that neither disables nor redirects, and for a dev config outside dev, test and
qa. `Email.sourceName` is the `From` display name (SES, SendGrid), stored with the message; control characters are
refused; auth mails use the realm's `senderName`.

### Auth email templates

The four transactional auth mails (account activation, password changed, password recovery, the sign-up attempt
notice to an active account's owner) are
rendered IN KOTLIN via the kotlinx.html DSL, one template class each, selected per locale.

```kotlin
abstract class AccountActivationEmailTemplate :
    LocalizedEmailTemplate<AccountActivationEmailTemplate.Params>() {

    data class Params(
        val recipient: EmailAddress,
        val senderEmail: String,
        val senderName: String,
        val applicationName: String,
        val activationUrl: String,  // "Choose your password"; a live single-use token
        val cancelUrl: String,      // "Didn't sign up? Cancel"; its own token per mail
    )
}
```

- Each template declares its own nested `Params` — a renamed or removed value is a COMPILE ERROR,
  not a placeholder shipped to a recipient. A value the renderer IGNORES is not: an activation
  template that never renders `cancelUrl` silently mails no cancel link.
- Renderings live in `Map<Locale, (Params, Locale) -> Email>`; a shared walker resolves
  `de-CH -> de -> en`.
- The renderer is HANDED the locale it matched, so the map key and the rendering cannot drift into a
  mixed-language mail.
- `AuthEmailTemplates` holds the four by NAME (`.accountActivation`, `.passwordChanged`,
  `.passwordRecovery`, `.signUpAttempt`), no lookup by string key. It validates at wiring time that each template can
  render its own guaranteed locale.

### Branding via EmailLayout

```kotlin
val branded = EmailLayout { locale, content ->
    EmailBody.Html {
        body {
            div { +"…header…" }
            content()
            div { +footerFor(locale) }
        }
    }
}

AuthEmailTemplates.default(branded)   // all four mails share it
```

The layout takes the LOCALE because a footer carries the imprint and unsubscribe line, which have to
be translated. A layout blind to the locale can only put an English footer under a German body.

Override one mail by subclassing its template and passing it alongside the layout:

```kotlin
AuthEmailTemplates(layout = branded, accountActivation = MyActivationMail(branded))
```

### What a template does NOT control

A template builds the `Email` and nothing downstream of it. The caller applies the storing policy and
re-asserts the envelope, so a template cannot:

- choose whether its own live token is persisted, or
- add a cc/bcc that would deliver an activation link to a second mailbox.

### Sent-message storage and anonymization

`EmailStoring.withAnonymizedContent(refs, tags)` strips links (`href` attributes and bare URLs, so plain-text mails
too) from the PERSISTED copy (body and subject), so the
sent-messages inspector, which support staff can read, holds no activation or reset link. Links only: a secret that is
not a URL (a code) is stored verbatim unless passed to `.redacting(secret)`, which blanks it in the stored copy. Use `withoutContent` to store metadata
only, `withContent` to store verbatim.

## SaaS Module

Organisations, memberships, and a boot-enforced cross-tenant isolation boundary.

```kotlin
funktor(
    config = config,
    auth = { useKarango() },
    saas = {
        useKarango()   // or useMonko()
        operatorAccess(userType = OperatorUserModel.USER_TYPE)   // optional, see Operator access
    },
)
```

Registers the org/membership repositories AND the isolation boot check + request guard; the `orgs` API only
with `operatorAccess`. The check and guard come with the saas module itself (`funktorSaas`, which `funktor(...)`
always installs); in a blueprint without it an `OrgAwareParam` route refuses to start (see Org isolation). The saas
module needs a `UserProvider` (`ultraSecurity(...)`, installed by `funktor(...)`); without one the kontainer fails
validation.

### Storage

```kotlin
orgs.findBySlug("acme")
orgs.ensureBySlug(slug = "acme", name = "Acme Inc")
orgs.create(organisation); orgs.save(organisation)

orgMembers.sessionMembershipsOf(UserId(user._id))   // -> Set<OrgMembership>
```

An `Organisation` has a `slug`, `name` and `OrgStatus`. Only `Active` orgs should be sign-in-able —
see the Auth module for how a realm turns memberships into a session (`OrgPolicy.Required`, 0/1/n).

### Memberships

An `OrgMember` row per (org, user): `userId` (realm-qualified user `_id`), `roles`, `branchIds`. Memberships live in
this collection, not on the user record; the realm's `getMemberships()` reads them into the session. `OrgMember` is
`OrgAware`, so `/orgs/{org}/members/{member}` routes get org isolation for free.

```kotlin
orgMembers.findByOrg(org); orgMembers.findByOrgAndUser(org, userId)
orgMembers.add(org, userId, roles = setOf(OrgRole.OWNER))
orgMembers.remove(member)   // soft delete
```

- `remove` soft-deletes: the row stays as a record and drops out of every read, the session and the last-owner count.
- `add` on a removed pair reactivates the same row with the new roles; on a live member it throws
  `AlreadyMemberException`. Not atomic: serialize adds per org.
- Every write marks the member's sessions stale.

`OrgRole.OWNER` / `OrgRole.ADMIN` are reserved; other roles are the app's. Predicates `isOrgOwner`, `isOrgAdmin`,
`canManageOrgMembers` (role sets) and `isOwner`, `isAdmin`, `canManageMembers` (`OrgMembership`); `ownerIdsOf` and
`wouldRemoveLastOwner` guard the last owner. Authorize with the auth rule DSL so super-users pass the role rules;
that does not open other orgs (only an operator crosses orgs, see Operator access).

`Slugs` validates for subdomain use: 2–63 chars; `normalize()` trims and lower-cases;
`validationError(slug)` returns a reason string rather than a bare boolean.

### Org isolation

```kotlin
// 1. mark the entity as org-owned
data class Invoice(override val org: Ref<Organisation>, val total: Money) : OrgAware

// 2. the route params must carry the addressed org
data class InvoiceParams(
    override val org: Stored<Organisation>,
    val invoice: Stored<Invoice>,
) : OrgAwareParam
```

- **At boot:** any route resolving an `OrgAware` entity is FORCED to be `OrgAwareParam`. A route that
  loads org-owned data without knowing which org the request addresses fails app start. A `Stored<X>` /
  `Storable<X>` counts as org-owned also when the repository resolving X can return an `OrgAware` row (without a
  repository: X's polymorphic hierarchy, default types included): in a mixed hierarchy (`Doc` over
  `Invoice : OrgAware` and a global `Memo`) `Memo` routes need `{org}` too. Lay routes out from biggest to finest
  (`/org/{org}/invoice/{invoice}`).
- **At request time:** the guard answers 404 when the request's org is not the caller's selected org (unless the
  caller is an operator), and compares each loaded entity's `org` ref against the request's org and refuses a
  mismatch. An own-org row of ANOTHER type (an `Invoice` id in a `Stored<Memo>` slot of the same
  repository) passes the guard: the route's `ConsistentParam.isConsistent()` must check the params fit (404 if not).
- **Start warning:** a stored entity type that looks org-owned (a field typed `Organisation`/`OrgId`, a single `Ref`
  or `Storable` of one, or named `org`, `orgId`, `orgRef`, `organisation`, `organisationId`, `organization`,
  `organizationId`) but is not `OrgAware`. Warning only; collections of org refs do not count.
- Enforcement lives in the saas module (`funktorSaas`, which `funktor(...)` always installs). Composed by hand
  without it, an `OrgAwareParam` route refuses to start (the marker is `@RequiresRouteGuard`, no guard covers it); a
  route resolving an `OrgAware` entity without `OrgAwareParam` is caught only by saas's boot check. Body entities are
  never covered by the guard (see Loading ids from a request body); a body implementing `OrgAwareParam` refuses the
  start.

**Contract:** `OrgAware.org` must carry the org's CANONICAL `_id` (collection-qualified, e.g.
`organisation/acme`), because the guard compares on `_id`. A persisted `Ref<Organisation>` satisfies
this automatically; a hand-built one must use `_id`, never a bare `_key`. Getting it wrong fails
CLOSED — every same-org request 404s — so it is an availability landmine, not an IDOR.

### Operator access

`operatorAccess(userType)` in the saas config names the user type that operates the SaaS. Operators are its
super-users (super-user AND that type):

- `OrgsApi` (the organisations API) is served, to operators only (floor `isSuperUser()` + `forUserType(userType)`).
- An operator passes `OrgAwareParam` routes of any org, writes included. Nothing audits that.
- Unconfigured: no `OrgsApi`, nobody crosses orgs. A super-user is bound to its selected org (404 elsewhere); with
  no selected org it gets 404 on every `OrgAwareParam` route.
- One operator user type per saas config block (a second call with another type fails). A hand-registered
  `OrgsApiFeature` needs `operatorAccess` or fails kontainer validation.

### Loading ids from a request body

The guard checks URL params only. Bodies carry ids (Strings); load them with `apiMapper` (on `RoutingContext`,
`ApplicationCall`, `KontainerAware`; one `ApiMapper` per request):

```kotlin
// Ids, never a Ref, Stored or New of an org-owned type: the start refuses those in a body
data class MoveInvoiceBody(val invoiceId: String, val projectId: String)

// POST /orgs/{org}/invoices/move, OrgParams is OrgAwareParam
val move = MoveInvoice.mount(OrgParams::class) {
    handle { _, body ->
        val invoice = apiMapper.load(invoiceRepo, body.invoiceId)
        val project = apiMapper.load(projectRepo, body.projectId)

        if (invoice == null || project == null) {
            ApiResponse.notFound()   // missing or another org's: the same answer
        } else {
            ApiResponse.ok(invoices.move(invoice, project).asApiModel())
        }
    }
}
```

- `apiMapper.load(repo, id)`: the row only when it is `OrgAware` and in the caller's SELECTED org. Missing, another
  org's, not `OrgAware` (base-type repository) and a null id all give null: answer 404.
- On an `OrgAwareParam` route a non-operator only gets in when the route's org is the selected one, so the plain
  mapper loads in the route's org. An operator on another org's route uses `apiMapper.operatorIn(params.org)` (null
  for non-operators); the plain mapper still loads in the operator's selected org.
- For a `New`: carry the fields, build the entity in the handler with the org from `apiMapper.org`.

Start refusal (`OrgAwareBodyBootCheck`), a request body holding:

- `Stored` / `New` / `Storable` of an org-owned type (`OrgAware`, or its repository or own hierarchy can return an
  `OrgAware` row); the value type of any `Stored` / `New` / `Storable` is walked too.
- ANY `Ref` (and any `Storable`, treated like a `Ref`) once a repository can return an `OrgAware` row (always with a
  saas storage backend: `OrgMember`), or when there is no `Database`.
- a type that cannot be listed: `Ref<*>` or another star projection, a `childTypes` cycle, a generic `Stored<T>`.

Why: nothing org-checks a body. A `Ref` loads the row its id names, in any collection and any org, whatever its
declared type; a `Stored` / `New` is built from the client's JSON, `_id` and `org` included.
