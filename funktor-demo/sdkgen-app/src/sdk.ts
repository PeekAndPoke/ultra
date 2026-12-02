/**
 * The SDK, wired once.
 *
 * Everything here is a module-level SINGLETON on purpose. `AuthSession` holds the session and
 * `AclLoader` holds the access matrix, so a second instance of either means two disagreeing answers
 * to "who is signed in" — and the transport reads the session per request, so it must be the same
 * one the login form wrote to.
 *
 * The one rule worth stating: **build the transport ONCE and share the `SdkConfig`.** A client
 * constructed with a bare `fetchTransport()` sends no credentials, which does not fail loudly — it
 * gets a 401 that looks like a permissions problem.
 */
import { AclLoader } from './funktorsdk/runtime/acl-loader.ts'
import { AuthSession, authTransport } from './funktorsdk/runtime/auth.ts'
import { sdkConfig } from './funktorsdk/runtime/client.ts'
import { fetchTransport } from './funktorsdk/runtime/http.ts'
import { startAutoRefresh } from './funktorsdk/runtime/refresh.ts'
import { AuthClient } from './funktorsdk/api/authClient.ts'
import { FunktorInsightsClient } from './funktorsdk/api/funktorInsightsClient.ts'
import type { UserPermissions } from './funktorsdk/models.ts'

/**
 * The API is mounted behind a HOST matcher — `host("api.*".toRegex())` in the demo's `server.kt` —
 * so it is not served on plain localhost. The server's CORS list allows this app's dev origin.
 */
const API_BASE_URL = 'http://api.funktor-demo.localhost:36587'

/**
 * The realm this app signs in to.
 *
 * A CONSTANT because the demo is single-realm, and that is the whole reason `AuthSession` does not
 * carry the realm itself: `refreshToken({ realm })` closes over this. A multi-realm app would need
 * the session to remember which realm minted its token — an open question, deliberately not answered
 * by a single-realm demo.
 */
export const REALM = 'operators'

export const session = new AuthSession<UserPermissions>()

/**
 * Exported because CONTRIBUTED pages need it.
 *
 * A page shipped by a Kotlin module is constructed by the router, so nothing passes it a client — it
 * builds one from this, which `main.ts` provides to the app. See `runtime`-adjacent
 * `funktorsdk/ui/sdkContext.ts`.
 */
export const config = sdkConfig(
    API_BASE_URL,
    authTransport(fetchTransport(), session, {
        // A 401 `session_stale` (permissions changed): refresh once and send the request again
        refresh: () => auth.login.refreshToken({ realm: REALM }),
        // A 401 `session_ended` (revoked, expired, signed out elsewhere): the server already ended it
        onSessionEnded: () => endLocally(),
    }),
)

export const auth = new AuthClient(config)
export const insights = new FunktorInsightsClient(config)

/**
 * The access matrix, fetched per tab.
 *
 * Not persisted with the session: it is one entry per non-denied route, it belongs to the current
 * token, and `localStorage` is the wrong home for it. So opening a tab re-fetches, which is why the
 * `loading` state is real rather than theoretical — see [AclLoader].
 */
export const acl = new AclLoader(session, () => auth.login.getMyApiAccess(), {
    // Only fires when a load gives up with NOTHING to fall back on. A failure that still has a
    // previous matrix keeps the stale one and never lands here.
    onUnavailable: () => signOut(),
})

/**
 * Ends the session and drops the matrix.
 *
 * Both, always. A matrix outliving its session is a stale grant, and `AclLoader` cannot observe
 * `AuthSession` on its own.
 */
export function signOut(): void {
    // Ends the server's session too. The token is attached when the request is built, before the local
    // sign-out below; a failure changes nothing here, the session is dropped locally either way.
    if (session.state().isLoggedIn) void auth.login.signOut({ realm: REALM }).catch(() => undefined)

    endLocally()
}

/** Drops the session on this device only: the server's is already gone. */
function endLocally(): void {
    session.signOut()
    acl.clear()
}

/**
 * Loads the matrix if there is a session and no matrix yet.
 *
 * **The `absent` check is the load-bearing half.** `AclLoader.load()` is idempotent only while a
 * request is IN FLIGHT — once it resolves, a further call starts a fresh fetch and drops the state
 * back to `loading`. This is called from `router.beforeEach`, so without the guard every single
 * navigation re-fetched the whole matrix (85 entries on the demo, from a superuser-only endpoint) and
 * blanked the menu while it did. Found by `/feature-review`, 2026-08-09.
 *
 * A RE-load after a token refresh is a different thing and is triggered explicitly below.
 */
export function ensureAcl(): void {
    if (session.state().isLoggedIn && acl.state()._type === 'absent') acl.load()
}

// Refresh before expiry. Without this a session simply dies at `exp` and the user is "randomly
// logged out" with no error naming the cause.
startAutoRefresh(session, () => auth.login.refreshToken({ realm: REALM }), {
    onFailed: () => signOut(),
})

/**
 * Re-load the matrix whenever a NEW session lands.
 *
 * `AclLoader`'s contract: "the matrix belongs to the current token" — a refresh mints a new one and
 * restates `permissions`, so a matrix from before it is a second, disagreeing source of truth. There
 * is no success hook on `startAutoRefresh`, and `subscribe` fires on sign-in, sign-out AND refresh,
 * so the user id is what distinguishes them.
 *
 * This was previously masked by `ensureAcl` re-fetching on every navigation. Fixing that made the
 * gap live, which is a fair description of why the two belong in one change.
 */
let lastToken: string | null = null

session.subscribe((state) => {
    if (!state.isLoggedIn) {
        lastToken = null
        return
    }

    // Keyed on the TOKEN, not the user id: a refresh keeps the same user and mints a new token, and
    // that is exactly the case the matrix must follow. Keying on `userId` would silently skip it.
    if (state.token === lastToken) return

    lastToken = state.token
    // `clear()` first, so `ensureAcl`'s `absent` guard lets the reload through — and so the old
    // matrix cannot be read as current in the window before the new one lands.
    acl.clear()
    ensureAcl()
})

// A reload restores the session from storage but NOT the matrix, so ask for it on boot.
ensureAcl()
