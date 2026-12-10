# ULTRA-00051: Auth API must not echo internal error messages on public routes

> **Status (2026-12-10): DONE.** merged into master 2026-12-10 (0390aaf88), gates clean, MINORs checked by the coordinator
>
> **Part of:** ULTRA-00250 (Route auth and error disclosure epic)

**Plan:** none — from ULTRA-00054 (error response disclosure audit) (finding 7).
Applies the design in ULTRA-00055 (exception disclosure architecture) (default-deny at
the render boundary, `HasClientMessage` opt-in) to `AuthError` specifically. That design is settled —
this task does not re-open it.
**Security-critical:** yes

## Problem

`funktor/auth/src/jvmMain/kotlin/api/AuthApi.kt:57,79,106,127,148,170,193,216,235`:

```kotlin
} catch (e: AuthError) {
    ApiResponse.forbidden<AuthSignInResponse>().withInfo(e.message ?: "")
}
```

`AuthError.message` reaches the client unconditionally — no environment gate, no filtering. Seven of
the nine catch sites are on `public()` routes, so the audience is anonymous.

Route gating, read from `AuthApi.kt`:

| Handler | Line of `withInfo` | `authorize` | Line |
|---|---|---|---|
| `signIn` | 57 | `public()` | `AuthApi.kt:46` |
| `selectOrg` | 79 | `public()` | `AuthApi.kt:69` |
| `setPassword` | 106 | `authenticated()` | `AuthApi.kt:90` |
| `signUp` | 127 | `public()` | `AuthApi.kt:116` |
| `activateAccount` | 148 | `public()` | `AuthApi.kt:138` |
| `recoverAccountInitPasswordReset` | 170 | `public()` | `AuthApi.kt:159` |
| `recoverAccountValidatePasswordResetToken` | 193 | `public()` | `AuthApi.kt:182` |
| `recoverAccountSetPasswordWithToken` | 216 | `public()` | `AuthApi.kt:205` |
| `refreshToken` | 235 | `authenticated()` | `AuthApi.kt:227` |
| `resendActivation` (the TENTH site, added by the activation-resend feature) | `AuthLoginApi.kt:132` | `public()` (group floor) | `AuthLoginApi.kt:23` |

Added 2026-10-19 by ULTRA-00222 (activation hardening) (round-2 MINOR of the activation-resend gate). The
table above still cites the pre-split `AuthApi.kt`; since the split the public handlers live in `AuthLoginApi.kt` and the
authenticated ones in `AuthUserApi.kt`. The same change added `cancelSignUp` (`AuthLoginApi.kt:137`, `public()`), which
deliberately does NOT echo `e.message` — it answers a bare `400 {success: false}` — so it is not an eleventh site.
Round 2 of that gate (2026-10-19) gave `activateAccount` and `resendActivation` the same treatment: those two sites no
longer echo, so the remaining public echo sites are `signIn`, `selectOrg`, `signUp` and the three recovery handlers.

## 1. Complete inventory of `AuthError` construction sites

`AuthError` is `open class AuthError(message: String, cause: Throwable?) : Throwable`
(`funktor/auth/src/jvmMain/kotlin/AuthError.kt:3`). Eight factory functions plus six ad-hoc
`AuthError("literal")` constructions. Full set from a repo-wide grep of non-`build/` `.kt` files:

### Factories — `AuthError.kt`

| Factory | Message | Interpolates | Line |
|---|---|---|---|
| `providerNotFound` | `Provider '$provider' not found` | **caller-controlled** — `provider` comes off the request body | `AuthError.kt:6-7` |
| `providerDoesNotSupportAction` | `Provider '$provider' does not support action '$action'` | **caller-controlled** provider + internal capability name | `AuthError.kt:9-10` |
| `userNotFound` | `User '$user' not found` | **internal** — a user id | `AuthError.kt:12-13` |
| `notSupported` | `Not supported` | none | `AuthError.kt:15-16` |
| `invalidCredentials` | `Invalid credentials` | none | `AuthError.kt:18-19` |
| `noOrganisationAccess` | `No organisation access` | none | `AuthError.kt:22-23` |
| `invalidRequest` | `Invalid request` | none | `AuthError.kt:25-26` |
| `weakPassword` | `Weak password` | none | `AuthError.kt:28-29` |

### Call sites

Reachability column: which of the nine `AuthLoginApi` catch sites can surface it. "public" means at least
one reaching route is `public()`.

| Site | Message produced | Data in message | Reachable from |
|---|---|---|---|
| `AuthSystem.kt:80` | `Found duplicated authentication realms: $duplicatedRealms` | internal realm ids | startup validation, not a request path — see Open questions |
| `AuthSystem.kt:91` (`getRealm`) | `Realm not found: $realm` | **caller-controlled** — `params.realm` echoed back | **public** — every route calls `getRealm` |
| `AuthProvider.kt:41,50,59,68,77,86` | `Not supported` | none | public (default impls for all six capabilities) |
| `AuthRealm.kt:235` | `Provider '…' does not support action 'SignIn'` | caller-controlled | **public** — `signIn` |
| `AuthRealm.kt:320` | `User not found: $userId` | internal user id (from the caller's own JWT) | `refreshToken`, `authenticated()` |
| `AuthRealm.kt:326,362,367,402,408,412,414` | `No organisation access` | none | **public** — `signIn`, `selectOrg` |
| `AuthRealm.kt:339` | `Token refresh denied` | none | `refreshToken`, `authenticated()` |
| `AuthRealm.kt:447` (`getProvider`) | `Provider '$id' not found` | **caller-controlled** | **public** — all provider-dispatching routes |
| `AuthRealm.kt:455` | `Provider '…' does not support action '…'` | caller-controlled | **public** |
| `EmailAndPasswordAuth.kt:211` | `Invalid request` | none | **public** — `signIn` |
| `EmailAndPasswordAuth.kt:214,217,220,223` | `Invalid credentials` | none | **public** — `signIn` |
| `EmailAndPasswordAuth.kt:236,241` | `Invalid request` | none | **public** — `signUp` |
| `EmailAndPasswordAuth.kt:243` | `Weak password` | none | **public** — `signUp` |
| `EmailAndPasswordAuth.kt:245` | **`User already exists`** | none, but the *fact* is the leak | **public** — `signUp` |
| `EmailAndPasswordAuth.kt:253` | **`User already exists`** (concurrent-race branch) | none | **public** — `signUp` |
| `EmailAndPasswordAuth.kt:275` | `Weak password` | none | `setPassword`, `authenticated()` |
| `EmailAndPasswordAuth.kt:278` | **`User '$userId' not found`** | internal user id | `setPassword`, `authenticated()` |
| `EmailAndPasswordAuth.kt:282` | `Invalid credentials` | none | `setPassword` |
| `GoogleSsoAuth.kt:151` | `Invalid request` | none | **public** |
| `GoogleSsoAuth.kt:154,156,162,176,178,182` | `Invalid credentials` | none | **public** |
| `GoogleSsoAuth.kt:173` | `Invalid sign-up request for Google` | none | **public** — `signUp` |
| `GithubSsoAuth.kt:166,169,172,175,178,192,195,198` | `Invalid credentials` | none | **public** |
| `GithubSsoAuth.kt:189` | `Invalid sign-up request for GitHub` | none | **public** — `signUp` |

Three classes of leak, in descending severity:

1. **Account enumeration** — `EmailAndPasswordAuth.kt:245,253` (`"User already exists"`), reachable
   anonymously on `signUp`.
2. **Caller input echoed back** — `AuthSystem.kt:91` and `AuthRealm.kt:447,455` interpolate the
   `realm` / `provider` strings the caller supplied into a response body. Reflection of unvalidated
   input, and it doubles as a discovery oracle for valid realm and provider ids.
3. **Internal identifier disclosure** — `AuthRealm.kt:320` and `EmailAndPasswordAuth.kt:278` put a
   user id in the body. Both sit behind `authenticated()` and both echo the caller's *own* id, so
   the practical severity is low; they still violate the "`message` is never rendered" rule.

## 2. Account-enumeration analysis

### Sign-up — confirmed oracle

`EmailAndPasswordAuth.signUp` (`EmailAndPasswordAuth.kt:231-264`) runs in this order:

1. request type check → `invalidRequest` (`:236`)
2. email syntax check → `invalidRequest` (`:241`)
3. password policy → `weakPassword` (`:243`)
4. **`realm.loadUserByEmail(...) != null` → `AuthError("User already exists")` (`:245`)**
5. `createUserForSignup`, with the duplicate-key catch also throwing `"User already exists"` (`:249-254`)

At the API layer (`AuthApi.kt:126-127`) both the exists and the not-exists failure produce
`ApiResponse.badRequest(AuthSignUpResponse.failed)`, so **status and body already match** — the
message is the only differentiator on the success/failure boundary. But the exists case is compared
against a *successful* sign-up, and those differ completely (200 + `AuthSignUpResponse` carrying a
sign-in). See the sign-up design problem in §4.

### Sign-in — message is already uniform

`EmailAndPasswordAuth.signIn` (`EmailAndPasswordAuth.kt:208-226`) throws `invalidCredentials` for
all four of: bad email syntax (`:214`), blank password (`:217`), **user not found (`:220`)**, and
wrong password (`:223`). Message-wise there is no oracle here. This is correct and should be
preserved as-is.

Caveat resolved: `signIn` normalises with `email.trim().lowercase()` (`:219`) and `signUp` looks up
with `createParams.email`, which `AuthRealm.CreateUserForSignupParams.of` normalises the same way
(`AuthRealm.kt:148-151`). No case-variation bypass.

### Other enumeration surfaces checked

- `recoverAccountInitPasswordReset` (`EmailAndPasswordAuth.kt:303-339`) **returns the same
  `AuthRecoverAccountResponse.InitPasswordReset` for an unknown email** (`:307-308`) as for a known
  one (`:338`). Message-wise correct. It is, however, a strong *timing* oracle — see §3.
- `recoverAccountValidatePasswordResetToken` (`:344-354`) returns `success = tokenRecord != null`.
  That is a token-validity oracle by design, not an account oracle.
- `noOrganisationAccess` on `signIn` (`AuthRealm.kt:362`) is thrown only **after** credentials
  verify, so it is not an unauthenticated oracle. It does tell an authenticated caller that the
  account exists but has no org — acceptable.

## 3. Timing oracles

The configured default hasher is `CompoundPasswordHasher.default`
(`ultra/security/src/jvmMain/kotlin/index_jvm.kt:23`), whose primary is
`Argon2PasswordHasher.id_m65536i2p4o32` (`CompoundPasswordHasher.kt:18-26`) — 64 MiB, 2 iterations,
4 lanes. That is a deliberately expensive, and therefore highly measurable, unit of work.

### Sign-in: confirmed timing oracle

`EmailAndPasswordAuth.kt:219-220` — on unknown email, `signIn` throws immediately. It never reaches
`validateCurrentPassword` (`:222`), which is the only path to `services.checkPassword` (`:395`) and
hence to Argon2. So:

- unknown email → one repository lookup, no KDF
- known email + wrong password → repository lookup + `findLatestPasswordRecord` (`:391-393`) + a full
  Argon2 verification

`letTheBotsWait()` (`AuthApi.kt:254-256`) adds `delay(Random.nextLong(250, 500))` before the try
block. This does **not** close the channel: it adds uniform noise of fixed width to both branches
while the KDF adds a consistent positive offset to only one, so the branch means separate cleanly
under averaging over a modest number of samples. Random jitter raises the sample count an attacker
needs; it does not remove the signal.

**Fix:** in the not-found branch, verify the submitted password against a fixed dummy hash produced
by the same primary hasher, then throw `invalidCredentials`. The dummy hash must be generated with
the *configured* hasher (not a hardcoded constant), or the `hash.id` mismatch guard at
`CompoundPasswordHasher.kt:52` / `BcryptPasswordHasher.kt:35-37` will return `false` early and skip
the KDF entirely — reintroducing the very oracle the fix is meant to close. This is the trap worth
calling out explicitly in review.

### Sign-up: timing oracle in the opposite direction

`signUp` throws at `:245` before `createUserForSignup` (`:250`) and before `createPasswordRecord`,
which is the only caller of `services.hashPassword` (`:405`). So an **existing** email returns
*faster* than a fresh one — the reverse polarity of sign-in, but the same class of leak. Equalising
sign-up timing needs a dummy hash on the already-exists branch too.

### Password recovery: timing oracle

`recoverAccountInitPasswordReset` returns early at `:307-308` for an unknown email, skipping token
generation (`:311`), a record write (`:314-322`) and an **email send** (`:324-330`). The email send
is a network round-trip — the largest timing difference of the three flows, and it makes the
constant-response guarantee at `:308` largely cosmetic. Equalising this properly means moving the
send off the request path (queue it), not padding the response.

Whether the third flow is in scope for this task or split out is a decision for implementation; it
is the same bug class and the same file, so folding it in is reasonable.

## 4. Design

### `AuthError` gets a closed code set and implements `HasClientMessage`

```kotlin
package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.core.exceptions.HasClientMessage

open class AuthError(
    val code: Code,
    message: String,
    cause: Throwable? = null,
) : Throwable(message = message, cause = cause), HasClientMessage {

    /** Closed set of client-safe outcomes. No internals, no input echo. */
    enum class Code(val clientMessage: String) {
        INVALID_REQUEST("Invalid request"),
        INVALID_CREDENTIALS("Invalid credentials"),
        WEAK_PASSWORD("Weak password"),
        NO_ORGANISATION_ACCESS("No organisation access"),
        NOT_SUPPORTED("Not supported"),
    }

    override val clientMessage: String get() = code.clientMessage

    companion object {
        fun providerNotFound(provider: String, cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, "Provider '$provider' not found", cause)

        fun providerDoesNotSupportAction(provider: String, action: String, cause: Throwable? = null) =
            AuthError(Code.NOT_SUPPORTED, "Provider '$provider' does not support action '$action'", cause)

        fun userNotFound(user: String, cause: Throwable? = null) =
            AuthError(Code.INVALID_CREDENTIALS, "User '$user' not found", cause)

        fun notSupported(cause: Throwable? = null) =
            AuthError(Code.NOT_SUPPORTED, "Not supported", cause)

        fun invalidCredentials(cause: Throwable? = null) =
            AuthError(Code.INVALID_CREDENTIALS, "Invalid credentials", cause)

        fun noOrganisationAccess(cause: Throwable? = null) =
            AuthError(Code.NO_ORGANISATION_ACCESS, "No organisation access", cause)

        fun invalidRequest(cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, "Invalid request", cause)

        fun weakPassword(cause: Throwable? = null) =
            AuthError(Code.WEAK_PASSWORD, "Weak password", cause)

        fun userAlreadyExists(cause: Throwable? = null) =
            AuthError(Code.INVALID_REQUEST, "User already exists", cause)
    }
}
```

`message` keeps the diagnostic detail — ids, provider names, realm names — for the log. The
constructor is deliberately code-first so the six ad-hoc `AuthError("literal")` sites
(`AuthSystem.kt:80,91`, `AuthRealm.kt:320,339`, `GoogleSsoAuth.kt:173`, `GithubSsoAuth.kt:189`, plus
`EmailAndPasswordAuth.kt:245,253`) cannot compile without picking a code. Making the old
`(message, cause)` constructor unavailable is the point; a deprecated overload would let sites drift
back.

Note `userAlreadyExists` maps to `INVALID_REQUEST`, not to a code of its own — an
`ACCOUNT_EXISTS` code would just relocate the oracle from the message into the code field.

### Call-site → code mapping

| Sites | Code |
|---|---|
| `AuthSystem.kt:91`, `AuthRealm.kt:447` (realm/provider not found) | `INVALID_REQUEST` |
| `AuthRealm.kt:235,455`, `AuthProvider.kt:41,50,59,68,77,86` | `NOT_SUPPORTED` |
| `AuthRealm.kt:320,339` | `INVALID_CREDENTIALS` |
| `AuthRealm.kt:326,362,367,402,408,412,414` | `NO_ORGANISATION_ACCESS` |
| `EmailAndPasswordAuth.kt:211,236,241` | `INVALID_REQUEST` |
| `EmailAndPasswordAuth.kt:214,217,220,223,282` | `INVALID_CREDENTIALS` |
| `EmailAndPasswordAuth.kt:243,275` | `WEAK_PASSWORD` |
| `EmailAndPasswordAuth.kt:245,253` | `INVALID_REQUEST` (via `userAlreadyExists`) |
| `EmailAndPasswordAuth.kt:278` | `INVALID_CREDENTIALS` |
| `GoogleSsoAuth.kt:151,173`, `GithubSsoAuth.kt:189` | `INVALID_REQUEST` |
| `GoogleSsoAuth.kt:154,156,162,176,178,182`, `GithubSsoAuth.kt:166,169,172,175,178,192,195,198` | `INVALID_CREDENTIALS` |
| `AuthSystem.kt:80` (startup) | `INVALID_REQUEST` — never rendered, see Open questions |

### API layer

The nine catch blocks render `e.clientMessage`, never `e.message`, and log the full detail with the
correlation id from the umbrella task:

```kotlin
} catch (e: AuthError) {
    log.warning("Sign-in failed [$correlationId]", e)
    ApiResponse.forbidden<AuthSignInResponse>().withInfo(e.clientMessage)
}
```

Once the umbrella's default-deny boundary lands, these blocks can go away entirely — an uncaught
`AuthError` would render `clientMessage` automatically. Keeping the explicit catches until then is
fine; they must not be the long-term mechanism. **Sequencing note:** this task can ship before the
umbrella (the codes and the timing fix stand alone) but the `HasClientMessage` import needs the
interface to exist first, so land the umbrella's interface definition ahead of this.

### Making sign-up responses identical — the unresolved trade-off

The spec item "sign-up returns an identical response whether or not the account exists" **cannot be
satisfied by the error-message fix alone**, and this is the one genuinely open design decision here.

`AuthRealm.signUp` (`AuthRealm.kt:249-271`) auto-signs-in the new user (`:260-265`) and returns
`AuthSignUpResponse(signIn = signInResponse, requiresActivation = …)`. A successful sign-up therefore
returns 200 with a token; an already-exists sign-up returns 400. Identical responses require
changing what *success* looks like, not what failure looks like.

Two options:

- **A — neutral sign-up response.** Sign-up always returns the same 200
  `AuthSignUpResponse(signIn = null, requiresActivation = true)`. A fresh email gets an activation
  mail; an existing email gets a "someone tried to sign up with your address" mail. This is the
  standard resolution and it fits the existing intent: `EmailAndPasswordAuth.kt:262` already sets
  `requiresActivation = true`. **Cost:** drops auto-sign-in, a breaking client-visible change, and it
  depends on activation actually working — which today it does not (`AuthSystem.activate` is a stub
  returning `success = false`, `AuthSystem.kt:100-104`, with `// TODO: send account activation email`
  at `AuthRealm.kt:255`). Option A is blocked on implementing activation.
- **B — equalise failure responses only.** Same code, body and timing across all sign-up *failure*
  modes; accept that success and already-exists still differ. Reduces the oracle to "a request that
  fails" vs "a request that succeeds", which an attacker can still read.

**Recommendation: B now, A once activation is implemented.** B is shippable in this task; A is the
correct end state and should be tracked as a follow-up rather than silently dropped. Recording this
explicitly matters — the spec checkbox as originally written implies A is achievable now, and it is
not.

## Spec

- [x] `AuthError` carries a closed `Code` set and implements `HasClientMessage`; the constructor
      forces every site to pick a code
- [x] All 14 construction sites in the §1 table are mapped per the §4 table
- [x] The nine `AuthLoginApi` catch sites render `clientMessage`, never `message` (per the decision: one fixed
      text per flow on the public routes)
- [x] No caller-supplied `realm` / `provider` string is echoed into any response body (the bodies' messages; the
      insights head echoes the url: ULTRA-00390)
- [x] Sign-in: unknown-user path performs a dummy verification with the **configured** hasher
      before throwing `invalidCredentials`
- [x] Sign-up: superseded by option A (decided 2026-12-09): an active address answers 200 like a fresh one; the
      timing left is in the QUESTIONs
- [x] Decision on option A recorded (maintainer decisions 2026-12-09)
- [ ] Full detail still logged server-side with a correlation id: logged with the code and the escaped detail,
      no correlation id (QUESTION)
- [x] `recoverAccountInitPasswordReset` timing split into its own task: ULTRA-00389

## Implementation notes

- `letTheBotsWait()` (`AuthApi.kt:254-256`) is jitter, not a timing defence. Keep it, do not count
  on it, and do not let it be the reason a dummy verification is skipped.
- The dummy hash must be derived from the injected `PasswordHasher`, not a literal — see the
  `hash.id` guard at `CompoundPasswordHasher.kt:52`.
- `EmailAndPasswordAuth.kt:247-248` already documents that the exists check is best-effort and needs
  a unique index for TOCTOU safety. Unchanged by this task; both race branches map to the same code.
- Timing tests are inherently flaky on shared CI. Prefer asserting *call counts* on a
  `PasswordHasher` test double (both branches invoke `check` exactly once) over wall-clock
  measurement. Keep a wall-clock test if desired, but do not gate CI on it.

## 5. Tests asserting exact `AuthError` message text

All must move from message assertions to code assertions (`error.code shouldBe
AuthError.Code.X`). 29 assertions across three specs.

| Spec | Lines | Current assertion | Becomes |
|---|---|---|---|
| `funktor/auth/src/jvmTest/kotlin/provider/EmailAndPasswordAuthSpec.kt` | 117, 296, 320, 344 | `"Invalid request"` | `INVALID_REQUEST` |
| | 138, 159, 185, 229, 567 | `"Invalid credentials"` | `INVALID_CREDENTIALS` |
| | 370, 491 | `"Weak password"` | `WEAK_PASSWORD` |
| | **400** | **`"User already exists"`** | `INVALID_REQUEST` — plus a new assertion that the message is *not* in the response body |
| | **521** | **`"User 'user-id' not found"`** | `INVALID_CREDENTIALS`; the id must not appear in any rendered output |
| `funktor/auth/src/jvmTest/kotlin/provider/GoogleSsoAuthSpec.kt` | 119 | `"Invalid request"` | `INVALID_REQUEST` |
| | 143, 182, 263, 287, 317 | `"Invalid credentials"` | `INVALID_CREDENTIALS` |
| | 239 | `"Invalid sign-up request for Google"` | `INVALID_REQUEST` |
| `funktor/auth/src/jvmTest/kotlin/provider/GithubSsoAuthSpec.kt` | 145, 175, 208, 240, 280, 371, 403, 435 | `"Invalid credentials"` | `INVALID_CREDENTIALS` |
| | 341 | `"Invalid sign-up request for GitHub"` | `INVALID_REQUEST` |

`AuthRealmSpec.kt` contains no `AuthError` assertions (grepped — no matches), so it needs no changes
for the message rename. There is currently **no API-level auth spec at all**: `funktor/auth/src/jvmTest`
holds nine files, none exercising `AuthLoginApi` through HTTP (no `AppSpec`, `AppUnderTest`, `withInfo` or
`MatrixTest2d` reference anywhere under that directory). The response-body assertions below are all
new tests in a new spec, not edits to existing ones. That is the larger share of the test work.

## 6. Rate limiting — absent

A case-insensitive grep for `ratelimit|rate_limit|rate limit|throttl|bucket4j` across `funktor/` and
`ultra/` (excluding `build/`) returned **zero matches**. There is no rate-limiting mechanism in the
repo, so these public auth routes have no request-rate control beyond `letTheBotsWait()`'s 250–500 ms
delay, which caps a single connection's throughput but does nothing against parallel requests.

This materially raises the severity of every oracle above — enumeration and timing attacks both need
volume, and nothing limits volume. It is nonetheless a **separate gap**, deliberately out of scope
here: it belongs at the routing layer, not in `AuthError`. Worth its own task.

## Test evidence

- [x] Unit: every `AuthError.Code` maps to its expected `clientMessage`; the three provider specs
      pass with code assertions
- [x] Unit: sign-in against a `PasswordHasher` double — unknown user and wrong password each invoke
      `check` exactly once (and `DummyPasswordHashSpec` through the real `Services` and hasher)
- [x] Unit: sign-up — already-exists and fresh-email paths perform the same number of hash operations
      (none: sign-up is email first and hashes nothing on any path)
- [x] API: sign-in for unknown user vs wrong password → byte-identical response (status, body,
      message list)
- [x] API: sign-up failure modes → identical status and body (active, pending, fresh, a lost race, a realm
      whose adapter creates no users)
- [ ] API: no response body from any auth route contains a user id, an email, a realm id, a provider
      id, or the literal `"User already exists"`
- [x] API: a caller-supplied `realm` / `provider` string is never reflected in the body
- [x] End-to-end via `AppSpec`/`AppUnderTest` against **both DB backends** (Karango and Monko subclasses of
      `AuthEnumerationE2eSpec`, not `MatrixTest2d`)
      (`funktor/testing/src/jvmMain/kotlin/MatrixTest2d.kt:118`) — auth touches storage, and the
      existing storage specs are already split Karango/Monko
      (`AuthRecordStorageKarangoSpec.kt` / `AuthRecordStorageMonkoSpec.kt`)
- [x] Full test command(s) run + green: `./gradlew :funktor:auth:jvmTest`

## Open questions

Not verified — do not treat as established.

- **Does `withInfo` actually reach the client body?** Inherited from the umbrella task's channel-A
  analysis; `ApiResponse.messages` serialisation was not independently read here.
- ~~**Email normalisation mismatch.**~~ **RESOLVED — no bug.** Verified by the coordinator:
  `AuthRealm.CreateUserForSignupParams.of` normalises with `email.trim().lowercase()`
  (`funktor/auth/src/jvmMain/kotlin/AuthRealm.kt:148-151`), identical to `signIn`
  (`EmailAndPasswordAuth.kt:219`). The exists check at `:245` therefore cannot be bypassed with case
  variation. Recorded so nobody re-investigates.
- **`AuthSystem.kt:80` reachability.** Classified as startup-time realm validation from its context,
  but the calling path was not traced. If it can fire during a request it leaks realm ids.
- **`HasClientMessage` package and module.** The umbrella task defines the interface but not where it
  lives. The import in §4 is a placeholder; `funktor/auth` must be able to depend on it.
- **Correlation id.** The umbrella task flags this as unresolved (`OPEN QUESTION`, its "Correlation
  id — reuse, don't invent" section). This task assumes one exists but does not settle it.
- **Downstream `AuthError` subclasses.** `AuthError` is `open` (`AuthError.kt:3`). No subclasses exist
  in this repo, but downstream apps may have some; the constructor change is source-breaking for them
  and needs a migration note.
- **`AuthApi.getRealm` (`AuthApi.kt:23-38`)** is `public()` and returns `okOrNotFound` — a realm
  existence oracle by construction. Presumably intentional (the frontend needs it pre-auth), but not
  confirmed.

## Implementation (2026-12-10, wt/routes)

Per the maintainer decisions (2026-12-09); option A for sign-up (decided), so the option-B items of the Spec are
superseded. Password-recovery timing is ULTRA-00389.

- `funktor/auth/src/jvmMain/kotlin/AuthError.kt`: `AuthError(code: Code, message = code.clientMessage, cause)`
  implements `HasClientMessage`; the free-text constructor is gone. `Code` is a closed enum with a `wire` name and a
  fixed `clientMessage`: `INVALID_REQUEST`, `INVALID_CREDENTIALS`, `WEAK_PASSWORD`, `NO_ORGANISATION_ACCESS`,
  `NOT_SUPPORTED`, `SESSION_ENDED`, `SESSION_NOT_ESTABLISHED`, `PASSWORD_CHANGED_MEANWHILE`. The factories keep their
  names; the ones that interpolate (`providerNotFound`, `providerDoesNotSupportAction`, `userNotFound`, new
  `realmNotFound` and `userAlreadyExists`) put the detail into `message`, which only the log sees.
- The ad-hoc sites: `AuthRealm` "User not found" (`userNotFound`, `INVALID_CREDENTIALS`), "Token refresh denied"
  (`INVALID_CREDENTIALS`), "Could not establish a session" x2 (`SESSION_NOT_ESTABLISHED`); `AuthSystem` duplicated
  realms (startup only, `INVALID_REQUEST`) and "Realm not found" (`realmNotFound`); the SSO "Invalid sign-up request"
  (`INVALID_REQUEST`, message kept); `SignUpUser` race branch (`userAlreadyExists`).
- `funktor/auth/src/jvmMain/kotlin/api/authAnswers.kt` (new, internal): `refusedPublicly` answers one fixed text per
  flow ("Sign-in failed", "Sign-up failed", "Password reset failed") as the info message; `refusedWithCode` answers
  the code's `clientMessage` as info and its `wire` name as an error message. Both log the refusal at INFO with the
  code and the full `message`.
- `AuthLoginApi` (public): sign-in and org selection, sign-up, the three recovery routes use `refusedPublicly`; no
  `e.message` is rendered anywhere, so no realm or provider name is echoed. `AuthUserApi` (authenticated):
  `setPassword` and `refreshToken` use `refusedWithCode`. The info message stays first, so the Kotlin client's
  `requestSetPasswordResult` (first message's text) shows the same text as before.
- Sign-up with an ACTIVE address (`EmailAndPasswordAuth.signUp`): no throw; `noticeSignUpAttempt` mails the owner and
  the call returns `SignUpResult(existing, requiresActivation = true)`, the answer of a fresh sign-up. A failed
  notice is logged, never fails the sign-up.
- New mail: `emails/SignUpAttemptEmailTemplate.kt` (abstract + `DefaultSignUpAttemptEmailTemplate`, en/de, no link);
  `AuthEmailTemplates` gains `signUpAttempt` (one property and its `validate()` line; the kraft-msg track edits this
  file too); `AuthRealm.Messaging.sendSignUpAttemptEmail(user)` (abstract: a custom `Messaging` gets a compile
  signal) and its `DefaultMessaging` implementation through `sendAuthEmail` (tag `sign-up-attempt`). I did not touch
  `sendAuthEmail` itself; my lines in `AuthRealm.kt` are the interface method, the new override placed just above
  `sendAccountActivationEmail`, one import, and the four `AuthError` sites.
- Sign-in timing: an unknown address runs `checkAgainstDummy(password)`, one `services.checkPassword` against
  `services.dummyPasswordHash()`; so does a known account without a password record (`validateCurrentPassword`).
  `Services.dummyPasswordHash()` defaults to `hashPassword(DUMMY_PASSWORD)`; `DefaultServices` makes it once per
  hasher instance (weak map), with the configured hasher, so the `hash.id` guard of `CompoundPasswordHasher` cannot
  skip the KDF. `DUMMY_PASSWORD` is random per process.

### QUESTIONs

- QUESTION: the public sign-in answer is "Sign-in failed" for every refusal, also for the late-sign-in race that
  used to say "Session ended" (`PasswordRaceE2eSpec`) and for "No organisation access". Read "answer generically"
  as one text per flow. The kraft login page now shows "Sign-in failed" where it showed "Invalid credentials".
- QUESTION: the authenticated answers carry the code twice: the readable text as info (first, what the clients
  show) and the wire name as an error message, mirroring `session_ended` on a 401. A typed field instead?
- QUESTION: sign-up timing (corrected in round 1). A fresh address: the user, the marker and two token records are
  written and the activation mail goes out inline. An active address past its notice delay: one record write and
  the notice inline. A pending address past its re-send delay: the re-sent mail inline. Inside a delay, and for
  the loser of a race, nothing is written or sent. So two sign-ups in a row look alike for every kind of address
  (the first mails, the second does not); what is left is the first call of each: the inline mail dominates, the
  write pattern differs (a fresh address writes four rows, an active one one). The inline mail as such is
  ULTRA-00391 (every auth mail off the request path; maintainer, 2026-12-10). Since round 2 the notice cycle
  restarts after `pendingAccountLifetime`, as an expired pending address does, and since round 3 an activation
  continues the pending account's schedule; so which calls mail no longer tells either. That holds only while the
  owner does nothing: an owner who CANCELS a pending sign-up frees the address, and the next sign-up mails at once
  where a still-pending address would wait (known window below).
- Known window (maintainer, 2026-12-10, "Accept + seed activation"): an owner who cancels a pending sign-up splits
  the schedule (the address is free, so the next sign-up mails at once, where a pending one inside its delay would
  not). Accepted; ULTRA-00391's queued mail closes it. The activation half is built: activation (by link, by a
  reset, by SSO) seeds the `SignUpAttemptNotice` from the pending marker (`SignUpAttemptNotice.continuing`), so an
  address activated inside a delay stays silent like a pending one.
- The recovery mail (`recoverAccountInitPasswordReset`) is not throttled per address; that is ULTRA-00389.
- QUESTION: the owner notice waits out the same growing delay per account as re-sent activation mails
  (`activationResendDelays`), stored per owner in a new `AuthRecord.SignUpAttemptNotice` (fixed key, inserted by the
  first notice, then replaced only while unchanged; a throttled notice sends nothing and answers the same). This is
  the coordinator's decision of round 1, reversible; it needs the maintainer's yes. Alternative: one fixed delay,
  or a separate config list.
- QUESTION: a realm whose user adapter creates no users (`createForSignup` throws `notSupported`) but whose provider
  has the SignUp capability now answers a fresh address 200 with no session (was 400 "Sign-up failed"), logged as
  an error; an existing address answers 200 there too, so a 400 told them apart. Chosen over refusing before the
  lookup because nothing can know before the create that the adapter refuses (that would need new adapter API).
  The cost: in such a misconfigured realm a user sees "check your mail" and no mail comes. ANSWERED (maintainer,
  2026-12-10, "Email provider only"): the email-and-password provider only; SSO keeps its 400.
- Known window (not closed): a sign-up that reads the address after a concurrent winner created the user but
  before it wrote the pending marker takes the account for an active one and may send one notice to a pending
  account. Bounded by the notice delay (one per burst); closing it needs a marker written before the user, which
  the adapter contract does not allow. Such a notice leaves a `SignUpAttemptNotice` record on the pending account.
  Activation does not remove it: the activated account then starts its notice delays from that record (harmless:
  at worst one notice waits its delay, and a cycle restarts after `pendingAccountLifetime` anyway); a retire
  removes it with every other record of the owner (`removeAllOfOwner`). The gated burst e2e (all requests at the
  create at once) sends exactly one mail; the window is a request that reads between the create and the marker.
- QUESTION: breaking for custom implementations: `EmailAndPasswordAuth.Services` gains `dummyPasswordHash()`
  without a default (a default could only hash per call, which made an unknown address the slow one) and three
  notice-record methods; `AuthRecordStorage.Adapter` gains `insertRecordUnderKey`, its `Vault.Repo`
  `insertUnderKey`. Every implementation in this repo is updated.
- QUESTION: the refusals are logged at INFO with the code and the detail, without an error id (ULTRA-00053's id is
  for status-page answers). Enough?
- QUESTION: `Messaging.sendSignUpAttemptEmail` has no default, so an app with its own `AuthRealm.Messaging` must add
  it (breaking, compile signal). A no-op default would silently drop the notice.
- QUESTION: the insights head of every answer echoes the request url, the realm id in the path with it
  (ULTRA-00390 decides that); the bodies' messages name no realm or provider.
- Not done here: rate limiting (section 6), the `getRealm` existence oracle (Open questions), SSO sign-up refusals
  (unverified address and the like) stay 400 "Sign-up failed": the decision names the email sign-up.

### Round 1 fixes (2026-12-10)

- MAJOR A: `provider/DummyPasswordHashSpec.kt` (new) runs the real `EmailAndPasswordAuth.Services(deps)` over a
  `CompoundPasswordHasher` of recording leaves in the order of `CompoundPasswordHasher.default`: two unknown-address
  sign-ins check twice, on the primary (Argon2) leaf only; the dummy hash is made once, by the primary, and carries
  its id.
- MAJOR B: `noticeSignUpAttempt` reserves a slot first (`reserveSignUpAttemptNotice`): no record, insert one under
  `SignUpAttemptNotice.keyOf(realm, owner)` (false when a concurrent notice inserted it); a record inside its delay,
  nothing; past it, replace while `resends` is unchanged. Only the winner mails. New: `AuthRecord.SignUpAttemptNotice`,
  `AuthRecordStorage.findSignUpAttemptNotice`, `insertSignUpAttemptNotice`, `replaceSignUpAttemptNoticeIfUnchanged`
  (the existing conditional replace on `resends`), `Adapter.insertRecordUnderKey` (Karango and Monko share
  `insertUnderKey` with the auth generation's insert).
- MAJOR C: `EmailAndPasswordAuth.signUp`: a refused create reloads the address; a user there (the winner) answers
  `SignUpResult(winner, requiresActivation = true)` and sends nothing; no user, the refusal is rethrown.
- Security MINOR 6: `AuthRealm.signUp` answers a `NOT_SUPPORTED` refusal from below the provider like any sign-up,
  with no session, logged as an error (see QUESTIONs). My lines in `AuthRealm.kt`: the `signUp` KDoc and its try/catch
  around `provider.signUp`, and "three" to "four" in the `DefaultMessaging.templates` KDoc.
- MINOR 1: `sendLogged` wraps the activation and the notice send (a throw becomes a failed `EmailResult`, logged);
  the notice's bookkeeping is wrapped too; `CancellationException` is rethrown. The "Never fails" KDoc is true now.
- MINOR 2: `Services.dummyPasswordHash()` has no default any more (a per-request `Services` has nothing to cache in).
- MINOR 3 and 4: `AuthAnswers.refusalLogLine` escapes control characters and U+2028/U+2029 as `<0xNN>`; the
  refusal is logged with `error.cause`.
- MINOR 6: stale text fixed in `HasClientMessage` (ultra/common), `AuthRealm.kt` and `AuthEmailTemplates.kt` (four
  mails), the `login.ts` comment (it cited "Realm not found: $realm"), `RealmTokenConfig.activationResendDelays`
  KDoc (now also the notice), and the demo realms' "fails closed as a 403" comments (`B2bRealm`, `B2b2cRealm`).
- MINOR 7: `AuthEmailTemplatesSpec` renders `signUpAttempt` in the branding list, the sender-name list, no-link
  (en, de) and the German subject and body; `DefaultMessagingRetiredRecipientSpec` refuses it for a retired account.
- MINOR 8: KDoc on `AuthProvider.SignUpResult`.
- MINOR 9, for the coordinator (both on master): ULTRA-00127 section 3 and ULTRA-00128 (lines 31, 46, 85, 100) still
  say an active address answers 400 "User already exists"; since this ticket it answers 200 and mails a throttled
  notice.
- NITs: `?: run { checkAgainstDummy(password); throw ... }` and `?: run { ...; return null }`; Spec checkboxes
  current.

### Test evidence (2026-12-10)

- `AuthEnumerationE2eSpec` (funktor/all, new), as `AuthEnumerationKarangoE2eSpec` and `AuthEnumerationMonkoE2eSpec`
  (the activation-hardening apps: users AND auth records on Karango in one, on Monko in the other), 6 cases each:
  - sign-up with an ACTIVE address answers exactly like a fresh one (status, data, messages equal);
  - it mails the owner one notice ("Someone tried to sign up with your address"), with no link, and the account
    stays active with its password;
  - public sign-in: an unknown address and a wrong password give the same answer, 403 with only "Sign-in failed";
  - an unknown realm and an unknown provider (both carrying a marker) answer "Sign-in failed" and no message names
    them; a password reset with an unknown provider answers only "Password reset failed";
  - an authenticated `setPassword` with a wrong current password answers info "Invalid credentials" and error
    `invalid_credentials`.
- `AccountActivationEmailE2eSpec`: "Signing up again with an ACTIVATED address" now expects 200 and exactly the
  notice (was 400 and no mail). `PasswordRaceE2eSpec`: the late sign-in says "Sign-in failed" (was "Session
  ended"); the losing password change says the info text and `password_changed_meanwhile`.
- Unit (funktor/auth): `AuthErrorSpec` (new, 3): every code's wire name and client text; the interpolating factories
  keep the name in `message` only; `userAlreadyExists` says "Invalid request". `EmailAndPasswordAuthSpec`: an
  unknown address and a known account without a password record each run exactly one `checkPassword` against a
  hash the configured hasher made (call counts on the `Services` double, no wall clock); an ACTIVE address signs up
  with `SignUpResult(existing, requiresActivation = true)` and one notice. The provider specs' message assertions
  still hold: every factory keeps its text as the default message.
- RED before: against the old code the e2e sign-up cases get a 400, the sign-in cases see "Invalid credentials" or
  the realm/provider names, the setPassword case has no code; pinned by the mutants below.
- Mutation check (backup under `.build-claude/tools/`, mutate, run, restore, cmp), all RED, all restored:
  - U1 active address throws `userAlreadyExists` again: e2e 4 of 12
  - U2 no notice mailed: e2e 2 of 12
  - U3 `refusedPublicly` renders `error.message`: e2e 6 of 12
  - U4 `refusedWithCode` without the code: e2e 2 of 12
  - U5 no dummy check for an unknown address: `:funktor:auth:jvmTest` 1 of 444
  - U6 no dummy check for an account without a password record: `:funktor:auth:jvmTest` 1 of 448
- Green (XML counts): `:funktor:auth:jvmTest` 448 / 0 / 0; under the heavy-build lock, after the last mutant was restored:
  `:funktor:all:jvmTest` 773 / 0 / 0; `:funktor-demo:server:test` 58 / 0 / 0. After that run only line wrapping and two KDoc lines changed;
  re-checked with `:funktor:auth:jvmTest` 448 / 0 / 0 and a compile of the funktor/all tests and the demo server.

### Test evidence, round 1 (2026-12-10)

- New tests: `DummyPasswordHashSpec` (real `Services`, recording leaves); `EmailAndPasswordAuthSpec`: the notice
  inside its delay sends nothing and past it replaces the slot and sends one; a lost insert sends nothing; a
  throwing notice mail or store, and a throwing activation mail, never fail the sign-up; a lost race answers the
  winner and mails nothing; a `NOT_SUPPORTED` refusal answers 200 with no session through `AuthRealm.signUp`.
  `AuthAnswersSpec` (log line escaping). `AuthRecordStorageBaseSpec` (Karango and Monko): the notice record
  serializes and round-trips under its fixed key; of 20 parallel first inserts one lands; of 20 parallel replaces
  from one read one lands. Mail specs as in MINOR 7. `AuthEnumerationE2eSpec` (both backends): three sign-ups of an
  active address mail one notice and answer alike; past the delay (mutable clock) the next one goes out and
  `resends` is 1 in the stored record; a burst of 12 sign-ups of one fresh address, held by the new `SignUpGate`
  (`ActivationHardeningE2eApps`) until all passed the existence check, answers 200 to all, one account, one
  activation mail.
- Mutants (backup under `.build-claude/tools/`, mutate, run, restore, cmp), all RED, all restored:
  - R1 constant dummy hash `"x:y:z"`: auth 1 of 461
  - R2 dummy hash from a non-primary leaf (PBKDF2): auth 1 of 461
  - R3 dummy hash cache removed: auth 1 of 461
  - R4 notice delay check removed: e2e 2 of 16 (both backends)
  - R5 race reload removed: e2e 2 of 16 (both backends; it survived before the `SignUpGate`), auth 1 of 461
  - R6 `NOT_SUPPORTED` rethrown in `AuthRealm.signUp`: auth 1 of 461
  - R7 log escaping removed: auth 1 of 461
  - R9 `sendLogged` catch narrowed: auth 1 of 461
  - R10 notice catch narrowed: auth 1 of 461
  - R11 notice replace without the `resends` condition: auth 2 of 461 (both backends)
  - R12k / R12m insert under key without the key (Karango / Monko): auth 9 of 461 each
  - R8 (numbered for MINOR 4, the refusal log passing `error.cause`) was not run: no test observes the throwable a
    log call receives, so the mutant could only survive; it stays a reviewed log call.
- Green (XML counts), one run under the heavy-build lock after the last change: `:funktor:auth:jvmTest` 461 / 0 / 0,
  `:funktor:all:jvmTest` 778 / 0 / 0, `:funktor-demo:server:test` 58 / 0 / 0, `:ultra:codegen:test` 331 / 0 / 0,
  `:ultra:common:jvmTest` 389 / 0 / 0, `:funktor:saas:jvmTest` 66 / 0 / 0.

### Round 2 fixes and test evidence (2026-12-10)

- MAJOR M1: `SignUpAttemptNotice` gains `cycleStartedAt` and `cycleFirst`; `resends` only grows (so the conditional
  replace on it also tells two restarts apart) and `resends - cycleFirst` indexes the delays. A cycle older than
  `pendingAccountLifetime` restarts with this notice (`cycleStartedAt = now`, `cycleFirst = resends + 1`).
- "Email provider only": `AuthRealm.signUp` answers `NOT_SUPPORTED` with 200 only for `EmailAndPasswordAuth`;
  KDoc and CHANGELOG say so. My lines in `AuthRealm.kt`: that condition, the KDoc and one import.
- MINOR 1: `sendLogged` and `noticeSignUpAttempt` log the throwable at WARNING and rethrow `Error`.
- MINOR 4: the recovery mail, the post-reset and the `setPassword` "password changed" mails go through `sendLogged`.
- Test support: `TestMessaging`'s unexpected-call defaults throw `AssertionError` (was `error()`, which the mail
  wrappers now swallow); the `ResendGate` KDoc is back on its object.
- Tests: `EmailAndPasswordAuthSpec`: a past-delay notice whose replace lost sends nothing; a cycle older than the
  lifetime restarts and mails (resends 10, cycleFirst 10, both stamps now); the race test records every mail (none);
  an SSO provider's `NOT_SUPPORTED` stays a refusal; a reset request whose mail throws answers like one for an unknown
  address. `DummyPasswordHashSpec`: the second sign-in runs through a SECOND `Services` on the same hasher, one
  hash in all. `AuthEnumerationE2eSpec` (both backends): an active address and one with no account signed up at the
  same five clock times (0, 6 min, 22 min, lifetime + 1 min, lifetime + 7 min) mail at exactly the same calls (all
  five); the gated burst sends the fresh address exactly one mail, the activation link.
- Mutants, all RED, restored (cmp): N1 no restart: auth 1 of 464, e2e 2 of 18 (both backends); N2 a lost replace
  counts as won: auth 1 of 464; N3 the catch for every provider: auth 1 of 464; N4 the recovery mail unwrapped: auth
  1 of 464. Not mutated: the `Error` rethrow (no test throws an `Error` from a mail, other than the `AssertionError`
  defaults, whose escape is the point).
- Green (XML counts), one run under the heavy-build lock after the last change: `:funktor:auth:jvmTest` 464 / 0 / 0,
  `:funktor:all:jvmTest` 780 / 0 / 0, `:funktor-demo:server:test` 58 / 0 / 0.

### Round 3 fixes and test evidence (2026-12-10)

- MINOR 1: before the notice, `signUp` re-reads the row by id and mails only if it is the same id, the same address
  and not retired (as `AuthRealm.resolveSsoAccount`); otherwise the address is free and the sign-up goes on to the
  create.
- MINOR 2: the cycle restarts at `now >= cycleStart + pendingAccountLifetime`, as `AuthRealm.isExpired`.
- MINOR 4: `escapes(e)` (CancellationException, VirtualMachineError, AssertionError) is all `sendLogged`,
  `noticeSignUpAttempt` and the seeding throw on; any other `Error` is logged (`NotImplementedError` at ERROR).
- MINOR 6: `AuthUserAdapter.createForSignup` KDoc and the CHANGELOG say a conditional refusal is an oracle.
- Item 8, "Accept + seed activation": `SignUpAttemptNotice.continuing(marker)` (createdAt, resends, lastSentAt of
  the marker; the first cycle: `cycleStartedAt` null, `cycleFirst` 0) is inserted after an activation by link, by a
  reset that activates, and by SSO (`AuthRealm.resolveSsoAccount`, after the claim is removed). Insert only, best
  effort. My lines in `AuthRealm.kt`: that block (one try/catch).
- Tests: `EmailAndPasswordAuthSpec`: a retired or vanished re-read signs up anew with no notice; the boundary
  instant restarts the cycle; a second-cycle record waits its own first delay (nothing at +10 min, one notice at +17,
  `cycleFirst` and `cycleStartedAt` unchanged); a `TODO()` notice mail answers like any sign-up, an `AssertionError`
  escapes; the store-throws case has its own throwing handler (defaults now `AssertionError`); the recovery test
  compares against the literal `InitPasswordReset`; the link activation and the activating reset seed the notice.
  `SignUpAttemptNoticeSpec`: `continuing`. `SsoPendingAccountBaseSpec` (both backends): the SSO activation seeds it.
  `AuthRecordStorageBaseSpec` (both backends): non-default `cycleStartedAt` and `cycleFirst` round-trip.
  `AuthEnumerationE2eSpec` (both backends): a sixth step one minute after the fifth (silent on both sides); an
  address activated inside a delay and a pending one probed alike (both, both, silent, both). The active-account
  fixture now signs up and activates more than `pendingAccountLifetime` in the past: activated just now it would
  sit inside its seeded first delay.
- Mutants, all RED, restored (cmp): P1 re-read check `true`: auth 1 of 468; P2 `>` for `>=`: auth 1; P3
  `cycleStart = createdAt`: auth 1, e2e 4 of 20 (both backends); P4a AssertionError swallowed: auth 1; P4b every
  `Error` rethrown: auth 1; P5 no seeding on link activation: auth 1, e2e 2 of 20 (both backends); P6 none on the
  activating reset: auth 1; P7 none on SSO: auth 2 (both backends); P8 `continuing` drops `resends`: auth 1.
- Recovery mail per address: unthrottled; ULTRA-00389.
- Green (XML counts): `:funktor:auth:jvmTest` 468 / 0 / 0, enumeration e2e 20 / 0 / 0, `:funktor:all:jvmTest` 782 / 0 / 0, `:funktor-demo:server:test` 58 / 0 / 0.

### Proposed CHANGELOG

- Breaking: funktor-auth: `AuthError(message, cause)` is gone; `AuthError(code: AuthError.Code, message, cause)`
  takes a fixed code, and `AuthError` implements `HasClientMessage`. Subclasses and direct constructions must pick a
  code; the factories are unchanged (plus `realmNotFound`, `userAlreadyExists`). (ULTRA-00051)
- Breaking: funktor-auth: public auth routes no longer echo error messages. Sign-in and org selection answer
  "Sign-in failed", sign-up "Sign-up failed", the password reset routes "Password reset failed", whatever the
  reason; no realm or provider name appears. (ULTRA-00051)
- Breaking: funktor-auth: a refused `setPassword` or `refreshToken` answers the code's text as an info message and
  its wire name (e.g. `invalid_credentials`, `password_changed_meanwhile`) as an error message. (ULTRA-00051)
- Breaking: funktor-auth: email sign-up with the address of an ACTIVE account answers 200 like a fresh sign-up
  (was 400 "User already exists") and mails the owner a notice, at most once per `activationResendDelays` step per
  account, the cycle restarting after `pendingAccountLifetime` as a pending account's does, and an activation
  (by link, reset or SSO) continuing the pending account's schedule (stored in the new auth record
  `sign-up-attempt-notice`). `AuthRealm.Messaging` gains
  `sendSignUpAttemptEmail(user)` (no default: an app's own `Messaging` must implement it; it should not throw, a throw
  is logged and the sign-up answers as always); `AuthEmailTemplates` gains `signUpAttempt`
  (`SignUpAttemptEmailTemplate`, default en/de). (ULTRA-00051)
- Fixes: funktor-auth: sign-in with an unknown address, or for an account without a password, no longer skips the
  password hash: it runs one check against a dummy hash made once by the configured hasher. Against a wrong
  password three database reads remain (the auth generation, then the generation and the password record again
  to find the current password), so the timing is closer, not equal. (ULTRA-00051)
- Fixes: funktor-auth: the losers of concurrent sign-ups of one fresh address answer 200 like the winner (were 400),
  and, through the email-and-password provider, a realm whose user adapter refuses sign-up answers 200 with no
  session (was 400), logged as an error; SSO sign-up keeps the 400. The mails of sign-up, recovery, a reset and
  `setPassword` never fail the request: a failing or throwing send is logged (a `NotImplementedError` at ERROR);
  only a `VirtualMachineError` or an `AssertionError` escapes. (ULTRA-00051)
- Changed: funktor-auth: `AuthUserAdapter.createForSignup` should refuse with `AuthError.notSupported()` or not at
  all: any other refusal that depends on the address answers that sign-up unlike every other, which tells a caller
  something about the address. (ULTRA-00051)
- Breaking: funktor-auth: `EmailAndPasswordAuth.Services` gains `dummyPasswordHash()` (no default) and three methods
  for the notice record; `AuthRecordStorage.Adapter` gains `insertRecordUnderKey`, `Adapter.Vault.Repo`
  `insertUnderKey`. (ULTRA-00051)
- Changed: funktor-auth: a refused auth call is logged with its cause, and control characters in its detail are
  escaped. (ULTRA-00051)

### Docs statements made false (not edited; for the DOCS follow-up)

- `docs-site/src/data/llms/funktor.md:267`: "an ACTIVE address answers "User already exists" (400)".
- `docs-site/src/pages/ultra/funktor/auth.astro:194-197` (Aside): an active address answers "User already exists",
  "the sign-up form still tells whether an address has an account".
- `docs-site/src/pages/ultra/funktor/auth.astro:185`: "Someone signs in: "Invalid credentials"" (now "Sign-in
  failed").
- `docs-site/src/data/llms/funktor.md:410`, `auth.astro:394`: a losing password change "answers 400 "Password
  changed meanwhile, try again"": still the first message, now followed by the code.
- `docs-site/src/data/llms/funktor.md:603, 628, 645` ("The three transactional auth mails", "`AuthEmailTemplates`
  holds the three", "all three mails share it"), `messaging.astro:131, 164` ("the auth module's three transactional
  mails", "all three mails"): now four.
- `docs-site/src/data/llms/funktor.md:278`, `auth.astro:220` (`activationResendDelays`: "wait before each re-send"):
  the same delays now space the owner notices.

## Review record (filled by /feature-review)

| Reviewer | Verdict | Confirmed findings |
|---|---|---|
| 1. Implementation & code style | | |
| 2. Domain expert | | |
| 3. Security | | |

Fixes applied: see the round ledgers.

### Round 1 ledger (2026-12-10; all three charters NOT clean)

Each finding checked against the code before acting (paths at 400ff97c2).

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR A | `provider/EmailAndPasswordAuth.kt:239-242` | `DefaultServices.dummyPasswordHash` never runs in a test | CONFIRMED, fix | the unit specs use a `Services` double; the specs with real `Services(deps)` never sign in an unknown address |
| 1 | MAJOR B | `provider/EmailAndPasswordAuth.kt:579-585` | the owner notice is unthrottled and inline: a mail faucet, and two sign-ups in a row tell active (both mail) from pending (second within the delay, no mail) | CONFIRMED, fix (coordinator decision, QUESTION to the maintainer); inline: left open, ULTRA-00391 | `noticeSignUpAttempt` sends on every call; `reSendIfPending` is throttled |
| 1 | MAJOR C | `provider/SignUpUser.kt:25-26`, `EmailAndPasswordAuth.kt:527` | the losers of a sign-up race on a fresh address get 400 while an existing account always gets 200 | CONFIRMED, fix | the create refusal becomes `userAlreadyExists`, rendered "Sign-up failed" 400 |
| 1 | MINOR 1 | `EmailAndPasswordAuth.kt:578, 664` | a throwing `Messaging` fails the sign-up (500) on one path only; "Never fails" KDoc is false | CONFIRMED, fix | neither send is wrapped |
| 1 | MINOR 2 | `EmailAndPasswordAuth.kt:128` | the `Services.dummyPasswordHash` default hashes on every call: a custom `Services` pays a hash plus a check for an unknown address | CONFIRMED, fix (default removed) | a cache in an interface default would key on the `Services` instance, which is built per request |
| 1 | MINOR 3 | `api/authAnswers.kt:33` | log forging: caller-supplied realm/provider names reach the log line raw | CONFIRMED, fix | `providerNotFound` and `realmNotFound` interpolate the path segment into `message` |
| 1 | MINOR 4 | `api/authAnswers.kt:33` | the refusal log drops `error.cause` | CONFIRMED, fix | `info(String)` only |
| 1 | MINOR 5 | ticket, Proposed CHANGELOG | timing line overstates; two DB reads left unnamed; the new `Messaging` method's no-throw contract unsaid | CONFIRMED, fix | |
| 1 | MINOR 6 | `HasClientMessage.kt:7-8`, `AuthRealm.kt:97`, `AuthEmailTemplates.kt:41, 61`, `login.ts:56-63`, ticket docs refs | stale text ("until ULTRA-00051", "three mails", "Realm not found: $realm") | CONFIRMED, fix | |
| 1 | MINOR (security 6) | `AuthRealm.signUp`, `SignUpUser.kt` | an adapter that refuses sign-up (`notSupported`) on a fresh address answers 400 while an existing address answers 200 | CONFIRMED, fix | see Round 1 fixes for the choice |
| 1 | MINOR 7 | `emails/AuthEmailTemplatesSpec.kt` | `signUpAttempt` missing from the all-mails lists; the de rendering untested | CONFIRMED, fix | |
| 1 | MINOR 8 | `provider/AuthProvider.kt:21` | `SignUpResult` KDoc says nothing of a pre-existing user or of "no session" | CONFIRMED, fix | |
| 1 | MINOR 9 | ULTRA-00127, ULTRA-00128 | their premises (400 for an active address) are stale | CONFIRMED, note only | they are on master: listed below for the coordinator |
| 1 | NIT | `EmailAndPasswordAuth.kt:434, 1173` | `.also { }` on a throw / null reads oddly | CONFIRMED, fix | |
| 1 | NIT | ticket Spec | checkboxes stale | CONFIRMED, fix | |

**Red-team follow-up**: ULTRA-00058 (redteam error disclosure)

### Round 2 ledger (2026-12-10; rung 2; NOT clean)

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 2 | MAJOR (security; domain MINOR 1) | `provider/EmailAndPasswordAuth.kt` (`reserveSignUpAttemptNotice`) | The notice counter never restarts, while a pending account's does after `pendingAccountLifetime` (it is retired and signed up anew): after 7 days, or on any address probed before, mail or no mail tells an active address from no account. | CONFIRMED, fix (maintainer: "Reset + queue ticket") | A retired pending account starts again at the first delay; the notice record kept its grown delay forever. |
| 2 | MINOR | `AuthRealm.signUp` | The `NOT_SUPPORTED` catch also turned SSO refusals into 200. | CONFIRMED, fix (maintainer: "Email provider only") | |
| 2 | MINOR 1 | `sendLogged`, `noticeSignUpAttempt` | The throwable is not logged; an `Error` is swallowed. | CONFIRMED, fix | |
| 2 | MINOR 2 | `EmailAndPasswordAuth.kt:655-658`, race test | The "replace lost" arm is untested; the race test does not prove no mail. | CONFIRMED, fix | |
| 2 | MINOR 3 | `DummyPasswordHashSpec` | One `Services` instance does not pin "once per hasher across requests". | CONFIRMED, fix | |
| 2 | MINOR 4 | `EmailAndPasswordAuth.kt:917, 968, 1072-1074` | The recovery mail, the post-reset and the `setPassword` notices are not wrapped: a throwing `Messaging` gives a 500 for a known address and 200 for an unknown one. | CONFIRMED, fix | |
| 2 | MINOR 5 | e2e burst | The fresh address's mail count is not pinned; the stray notice record on a pending account is unexplained. | CONFIRMED, fix | |
| 2 | MINOR 6 | CHANGELOG | Three reads remain, not two; the `NOT_SUPPORTED` scope. | CONFIRMED, fix | |
| 2 | MINOR 7 | Test evidence | R8 is missing from the mutant list without a word. | CONFIRMED, fix | |
| 2 | MINOR 8 | Round 1 ledger, MAJOR B | The inline-mail half needs its disposition. | CONFIRMED, fix | |
| 2 | NIT | `ActivationHardeningE2eApps.kt`, `Services.dummyPasswordHash` | `SignUpGate` sits between `ResendGate`'s KDoc and its object; the KDoc should say a per-request hasher defeats the cache. | CONFIRMED, fix | |
| 2 | not verified (domain) | sign-up | Does sign-up accept a retired-format address? | CHECKED: no | A retired key fails `isValidFormat` (pinned by `AccountRetirementSpec:55`, `ActivationHardeningE2eSpec:786`), so sign-up answers the generic 400 "Sign-up failed" of any malformed address; the retired key is no deliverable address, so that tells nothing. |

### Round 3 ledger (2026-12-10; rung 2; CLEAN: 0 CRITICAL, 0 MAJOR)

Each MINOR checked against the code at 3203b948e before acting.

| Round | Sev | path:line | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 3 | MINOR 1 (all three) | `provider/EmailAndPasswordAuth.kt` (`signUp`, before `noticeSignUpAttempt`) | `existing` may be stale: a pending account retired meanwhile (its marker gone) reads as active and gets the notice, while its address is free. | CONFIRMED, fix | `existing` is used as loaded; `resolveSsoAccount` (`AuthRealm.kt` ~1016) re-reads by id for the same reason (ULTRA-00288). |
| 3 | MINOR 2 | `EmailAndPasswordAuth.kt:661` | The restart uses `>`, `AuthRealm.isExpired` uses `<=` (expired AT the boundary): one instant where they differ. | CONFIRMED, fix | |
| 3 | MINOR 3 | `EmailAndPasswordAuth.kt` (`cycleStart`), e2e, storage spec | The `cycleStartedAt` read is untested: a mutant reading `createdAt` survives; the new fields never round-trip. | CONFIRMED, fix | |
| 3 | MINOR 4 | `sendLogged`, `noticeSignUpAttempt` | Rethrowing every `Error` lets a `TODO()` stub (`NotImplementedError`) answer one kind of address with a 500. | CONFIRMED, fix | Only `VirtualMachineError` and `AssertionError` should escape. |
| 3 | MINOR 5 | `EmailAndPasswordAuthSpec` (`TestServices`) | The notice defaults throw `IllegalStateException`, which the notice swallows: an unexpected call goes unseen. | CONFIRMED, fix | |
| 3 | MINOR 6 | `AuthUserAdapter.createForSignup` KDoc, CHANGELOG | A conditional `AuthError` refusal there (other than `NOT_SUPPORTED`) is an existence oracle; nothing says so. | CONFIRMED, fix (KDoc and CHANGELOG) | |
| 3 | NIT 7 | recovery test | Compare against the literal `InitPasswordReset`. | CONFIRMED, fix | |
| 3 | MINOR 8 | ticket QUESTION | An owner who cancels or activates splits the schedules (M1): the "which calls mail no longer tells" claim holds only while the owner does nothing. | CONFIRMED; maintainer "Accept + seed activation": cancel half a known window (ULTRA-00391), activation half built | The address-keyed throttle is not built. |
| 3 | NIT 9 | ticket | The recovery mail is unthrottled. | CONFIRMED, one line (ULTRA-00389) | |

## Maintainer decisions (2026-12-10)

- Item 8 of round 3: "Accept + seed activation". The cancel half is a known window (closed by ULTRA-00391's queued
  mail); on activation the `SignUpAttemptNotice` is seeded from the pending marker (createdAt, resends, lastSentAt;
  cycle fields consistent), so an activated address continues the same schedule.

- "Reset + queue ticket": the notice cycle restarts once the current one is older than `pendingAccountLifetime`,
  as a pending account's does; the timing of inline mail as such goes to ULTRA-00391 (every auth mail off the
  request path).
- "Email provider only": a `NOT_SUPPORTED` sign-up refusal answers 200 with no session only for the email-and-password
  provider; SSO keeps its 400.

## Maintainer decisions (2026-12-09)

- Sign-up with the address of an active account answers exactly like a fresh sign-up (200) and mails the owner a notice ('someone tried to sign up with your address'); one new mail template.
- `AuthError`'s free-text constructor is removed: every site picks a fixed error code (breaking; CHANGELOG). Machine-readable codes only on authenticated flows; public sign-in and recovery answer generically.
- Password-recovery timing (queue the mail) becomes its own ticket.
- No decision needed, do it: sign-in with an unknown email hashes a dummy password (timing); no echo of realm and provider names.

## History

- 2026-10-21: numbered ULTRA-00051 (was `docs/tasks/20260720-auth-error-account-enumeration.md`).
- 2026-12-10: implemented on wt/routes (codes, generic public answers, active-address sign-up with an owner notice, dummy hash); IN REVIEW.
- 2026-12-10: IN PROGRESS. IN REVIEW: implemented on wt/routes, waiting for the review gate
- 2026-12-10: review round 1 NOT clean (3 MAJOR, MINORs); all confirmed and fixed on wt/routes (ledger and Round 1
  fixes above); waiting for round 2.
- 2026-12-10: round 2 NOT clean (security MAJOR: the notice cycle never restarted); maintainer decisions "Reset +
  queue ticket" and "Email provider only"; all fixed on wt/routes; waiting for round 3 (rung 2).
- 2026-12-10: round 3 CLEAN (0 CRITICAL, 0 MAJOR); its MINORs fixed on wt/routes, and the maintainer's "Accept + seed
  activation" built (activation seeds the notice schedule; the cancel window stays, closed by ULTRA-00391).
- 2026-12-10: DONE. merged into master 2026-12-10 (0390aaf88), gates clean, MINORs checked by the coordinator
