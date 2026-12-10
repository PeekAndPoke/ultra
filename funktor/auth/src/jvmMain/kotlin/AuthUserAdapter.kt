package io.peekandpoke.funktor.auth

import io.peekandpoke.funktor.auth.model.AuthDisplayName
import io.peekandpoke.funktor.auth.model.AuthUser
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.Stored
import kotlinx.serialization.json.JsonObject

/**
 * OPERATIONS on a realm's users — loading, creating, wire-serialization.
 *
 * This is the operations seam of the auth system, provided once per realm ([AuthRealm.users]).
 * New user operations (update, GDPR erasure, admin search, ...) are added HERE, so the realm
 * interface stops growing. Intrinsic user DATA is read via the [AuthUser] bound instead.
 *
 * NOTE `loadByEmail` and the [retire] contract assume the email is the account's unique key, backed by
 * a unique index in the realm's repository.
 */
interface AuthUserAdapter<USER : AuthUser> {

    /**
     * Parameters for creating a new user during sign-up, see [createForSignup].
     */
    @ConsistentCopyVisibility
    data class CreateUserForSignupParams private constructor(
        val email: EmailAddress,
        val displayName: String,
    ) {
        companion object {
            /**
             * [email] is ALREADY canonical.
             *
             * There is deliberately NO `String` overload: it would be the throwing one of an
             * otherwise identical-looking pair, and the reflex choice for a caller holding raw
             * input. Spell the conversion at the call site with [EmailAddress.of] /
             * [EmailAddress.parseOrNull] so the failure mode is visible there.
             *
             * [displayName] (an SSO profile name) is kept, trimmed, only when it meets [AuthDisplayName];
             * missing or refused, it falls back to the CANONICAL local part, so an auto-derived name is
             * lowercase (`John.Doe@x.com` → `john.doe`). Should even that break the rule, its first
             * [AuthDisplayName.MAX_LENGTH] chars.
             */
            fun of(email: EmailAddress, displayName: String? = null): CreateUserForSignupParams {
                // THE creation boundary — the one place RFC format is enforced. A lookup deliberately
                // does not check it (an odd-but-stored address must stay matchable), but writing a
                // NEW account with a malformed address is a real defect.
                require(email.isValidFormat) { "Cannot create a user with a malformed email address" }

                return CreateUserForSignupParams(
                    email = email,
                    displayName = displayName?.let(AuthDisplayName::normalizeOrNull)
                        ?: AuthDisplayName.normalizeOrNull(email.localPart)
                        ?: email.localPart.take(AuthDisplayName.MAX_LENGTH).trim(),
                )
            }
        }
    }

    /**
     * What the user chose on the activation page, see [activate].
     */
    @ConsistentCopyVisibility
    data class ActivateUserParams private constructor(
        /** Trimmed and checked against [AuthDisplayName]. */
        val displayName: String,
    ) {
        companion object {
            /** Null when [displayName] breaks [AuthDisplayName]. */
            fun of(displayName: String): ActivateUserParams? =
                AuthDisplayName.normalizeOrNull(displayName)?.let(::ActivateUserParams)
        }
    }

    /**
     * Loads a user by its id.
     *
     * [id] is the realm-qualified Vault `_id` (`<user collection>/<key>`). Implementations should
     * pass `id.value` straight to their repository. `Repository.findById` finds nothing for an `_id`
     * of ANOTHER realm's collection, on both backends (ULTRA-00111), but it accepts a BARE key, which
     * resolves in this realm's collection. Callers that use the result as an authorization subject
     * must round-trip it (`?.takeIf { it._id == id.value }`), as `B2bMembersApi.b2bUserOf` does.
     */
    suspend fun loadById(id: UserId): Stored<USER>?

    /**
     * Loads a user by its email.
     *
     * [EmailAddress] is canonical by construction, so this lookup is case-insensitive by TYPE — the
     * repos' `findByEmail` are case-sensitive exact matches and no longer need callers to remember
     * to normalize. Feed raw user input through [EmailAddress.of] first.
     */
    suspend fun loadByEmail(email: EmailAddress): Stored<USER>?

    /**
     * Creates a new user during sign-up. Providers call this for the given email/displayName.
     *
     * Refuse with `AuthError.notSupported()` or not at all: any other refusal that depends on the address (an
     * `AuthError` thrown for some addresses only) answers a sign-up unlike the 200 every other address gets, which
     * tells a caller something about that address (ULTRA-00051).
     */
    suspend fun createForSignup(params: CreateUserForSignupParams): Stored<USER>

    /**
     * Writes what the user chose on the activation page into [user], an account the framework has just activated
     * through its activation link: sign-up takes no profile fields, so whoever signs up someone else's address
     * cannot choose them. Returns the saved user.
     *
     * Required, with no default: a silent no-op would drop the name the page made mandatory. A realm without
     * sign-up throws `AuthError.notSupported()`, as for [createForSignup].
     */
    suspend fun activate(user: Stored<USER>, params: ActivateUserParams): Stored<USER>

    /**
     * Retires [user]: renames its email with [retirement] and saves, so the address can sign up again. The row
     * and the data that references it stay, but no plaintext of the address may: also clear any field derived
     * from it, e.g. a display name defaulted from its local part. Another unique field needs its own non-
     * guessable rename.
     *
     * Required, with no default: a silent no-op would leave the address taken forever. The framework
     * calls this only for a never-activated account (expired or cancelled), removes the auth records
     * itself, and checks afterwards that the address no longer resolves to [user]. A realm without
     * sign-up throws `AuthError.notSupported()`, as for [createForSignup].
     */
    suspend fun retire(user: Stored<USER>, retirement: AccountRetirement): Stored<USER>

    /** Serializes the given user for the wire (e.g. the sign-in response payload). */
    suspend fun serialize(user: Stored<USER>): JsonObject
}
