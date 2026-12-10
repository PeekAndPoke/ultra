package io.peekandpoke.funktor.auth.domain

import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.security.user.EmailAddress
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.vault.Vault
import io.peekandpoke.ultra.vault.hooks.Timestamped
import java.security.MessageDigest
import java.util.Base64

@Vault
sealed interface AuthRecord : Timestamped {

    /**
     * A password hash. Which record is the user's CURRENT password is decided by the [AuthGeneration] naming it, not by
     * which is newest: set a password with `AuthRealm.setPasswordOf`, never by creating a [Password] (once the user
     * has a generation record naming a password, it stays inert); read the current one with
     * `AuthRecordStorage.findCurrentPassword` (ULTRA-00378).
     */
    data class Password(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hashed password */
        override val token: String,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<Password> {
            override val identifier = "password"
        }

        override val expiresAt: Long? = null

        override val tokenHash: TokenHash? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    data class PasswordRecoveryToken(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hash of the random secret; the raw token is never stored, see [TokenHash]. */
        override val tokenHash: TokenHash,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<PasswordRecoveryToken> {
            override val identifier = "password-recovery-token"
        }

        /** One-shot secrets are stored as [tokenHash] only. */
        override val token: String? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * The account has not yet proven it owns its email address. PRESENCE is the state — there is no
     * "activated" flag anywhere, and no row means activated.
     *
     * Deliberately separate from [EmailVerificationToken], and deliberately non-expiring. Using "an
     * unexpired verification token exists" as the state would fail OPEN: `findLatestRecordBy` filters
     * expired records out, so every account that let its activation link lapse would silently become
     * activated. Keeping the state here lets the token expire on its own schedule.
     *
     * Written by `EmailAndPasswordAuth.signUp`, which stores NO password (email first): a pending account holds no
     * credential. ACTIVATED by exactly three operations, each of which leaves no password behind that the mailbox
     * owner did not choose:
     * - **`activateAccount`** — the mailed link's page, where its holder chooses the first password (a POST, never
     *   a page load), next to "I did not sign up — cancel".
     * - **a completed password reset** — proves the mailbox; any other password goes.
     * - **SSO with a provider-verified address** — `AuthRealm.resolveSsoAccount` deletes any password FIRST: an
     *   account signed up before email first still holds its sign-up password, possibly a pre-registering
     *   attacker's.
     *
     * Authenticated `setPassword` deliberately does NOT clear it: it proves the current password, not
     * the mailbox. Otherwise the marker goes only with the account itself, when it is RETIRED — cancelled
     * from the mail, or past `RealmTokenConfig.pendingAccountLifetime`; see `AuthRealm.retirePendingAccount`.
     */
    data class PendingActivation(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** Activation mails re-sent so far, by signing up again; indexes `RealmTokenConfig.activationResendDelays`. */
        val resends: Int = 0,
        /** When the last activation mail was sent; null means the sign-up mail at [createdAt]. */
        val lastSentAt: MpInstant? = null,
        /**
         * Who has CLAIMED this account for a one-way change: [CLAIMED_BY_RETIRE] or [CLAIMED_BY_SSO]; null while
         * nobody has. Set by a conditional write (`AuthRecordStorage.replaceIfUnclaimed`) BEFORE anything
         * destructive happens, so of a retire and an activation exactly one proceeds. A claimed account stays
         * blocked — no sign-in, activation, reset, SSO, re-sent mail — until the claimant finishes.
         */
        val claimedBy: String? = null,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<PendingActivation> {
            override val identifier = "pending-activation"

            /** The account is being retired; the next sweep finishes a retire that stopped part-way. */
            const val CLAIMED_BY_RETIRE = "retire"

            /** The account is being activated by SSO with a verified address; the next SSO sign-in finishes it. */
            const val CLAIMED_BY_SSO = "sso"
        }

        /** Never expires: it is state, not a secret. */
        override val expiresAt: Long? = null

        /** Carries no secret. */
        override val token: String? = null

        override val tokenHash: TokenHash? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * When the owner of an ACTIVE account was last told that someone signed up with its address (ULTRA-00051): the
     * same growing delay as re-sent activation mails (`RealmTokenConfig.activationResendDelays`) keeps that notice
     * from becoming a mail faucet. One per owner and realm, under the fixed key [keyOf]: inserted by the first notice,
     * then only replaced while [resends] is unchanged, so of concurrent sign-ups one sends.
     *
     * The delays run in CYCLES as long as a pending account lives (`RealmTokenConfig.pendingAccountLifetime`): an
     * expired pending address signs up anew and starts again at the first delay, so an active one must too, or the
     * mail pattern tells them apart.
     */
    data class SignUpAttemptNotice(
        override val realm: RealmId,
        override val ownerId: UserId,
        /** When the first notice was sent. */
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /**
         * Notices sent after the very first, over all cycles: only ever grows, so the conditional replace (which
         * checks this field, as for [PendingActivation.resends]) also tells two cycle restarts apart.
         */
        val resends: Int = 0,
        /** When the last notice was sent; null means the first, at [createdAt]. */
        val lastSentAt: MpInstant? = null,
        /** When the current cycle began, with a notice; null means [createdAt]. */
        val cycleStartedAt: MpInstant? = null,
        /** [resends] at the start of the current cycle: `resends - cycleFirst` indexes the delays. */
        val cycleFirst: Int = 0,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<SignUpAttemptNotice> {
            override val identifier = "sign-up-attempt-notice"

            /**
             * The notice record an account activated out of [marker] starts with: the pending account's re-send
             * schedule, continued, so activating inside a delay does not change which sign-ups mail (ULTRA-00051).
             */
            fun continuing(marker: PendingActivation) = SignUpAttemptNotice(
                realm = marker.realm,
                ownerId = marker.ownerId,
                createdAt = marker.createdAt,
                resends = marker.resends,
                lastSentAt = marker.lastSentAt,
            )

            /** The fixed `_key` of the record of [owner] in [realm]: a valid Arango key and Mongo `_id`. */
            fun keyOf(realm: RealmId, owner: UserId): String =
                "sun-" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256")
                        .digest((realm.value + Char(0) + owner.value).toByteArray(Charsets.UTF_8))
                )
        }

        /** Never expires: a record that went away would reset the delay. */
        override val expiresAt: Long? = null

        /** Carries no secret. */
        override val token: String? = null

        override val tokenHash: TokenHash? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * Single-use token sent to a user's email address to verify ownership at sign-up time.
     * Consumed by `EmailAndPasswordAuth.activateAccount`, which also removes the [PendingActivation]
     * marker. The activation page's own cancel button may also present it to `cancelSignUp`; the mail's cancel
     * link carries a [SignUpCancelToken] instead. Never outlives the pending account.
     */
    data class EmailVerificationToken(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hash of the random secret; the raw token is never stored, see [TokenHash]. */
        override val tokenHash: TokenHash,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<EmailVerificationToken> {
            override val identifier = "email-verification-token"
        }

        /** One-shot secrets are stored as [tokenHash] only. */
        override val token: String? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * The secret behind the activation mail's "Didn't sign up? Cancel" link: single-use, one per MAIL (stored hashed,
     * it cannot be read back to mail again), expiring WITH the account rather than with the activation link, so a
     * victim can cancel from any of them for the account's whole pending life. At most
     * `RealmTokenConfig.maxSignUpCancelTokens` per account; activation, cancel and retire remove them all.
     */
    data class SignUpCancelToken(
        override val realm: RealmId,
        override val ownerId: UserId,
        /** The pending account's own expiry, in epoch seconds. */
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hash of the random secret; the raw token is never stored, see [TokenHash]. */
        override val tokenHash: TokenHash,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<SignUpCancelToken> {
            override val identifier = "sign-up-cancel-token"
        }

        /** One-shot secrets are stored as [tokenHash] only. */
        override val token: String? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * Single-use token sent to the user's *new* email address when they request an email change.
     * Carries the pending-new-email so it can be applied on confirmation. Consumed by
     * `AuthSystem.confirmEmailChange(realm, token)`.
     */
    data class EmailChangeToken(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hash of the random secret; the raw token is never stored, see [TokenHash]. */
        override val tokenHash: TokenHash,
        /** The email the user wants to switch to. Canonical — see [EmailAddress]. */
        val pendingEmail: EmailAddress,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<EmailChangeToken> {
            override val identifier = "email-change-token"
        }

        /** One-shot secrets are stored as [tokenHash] only. */
        override val token: String? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * Single-use, short-lived token issued when a sign-in resolves to multiple organisations.
     * The user exchanges it (plus a chosen org id) at `select-org` for a full session.
     */
    data class OrgSelectionToken(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hash of the random secret; the raw token is never stored, see [TokenHash]. */
        override val tokenHash: TokenHash,
        /**
         * The user's auth generation ([AuthGeneration]) the sign-in read before it checked the credential this token
         * stands for; a password change or reset after that read refuses `selectOrg`. Null on a token written before
         * the field existed: it counts as generation 0.
         */
        val generation: Long? = null,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<OrgSelectionToken> {
            override val identifier = "org-selection-token"
        }

        /** One-shot secrets are stored as [tokenHash] only. */
        override val token: String? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * A sign-in session: one row per sign-in, created by `AuthRealm.issueSignIn` / `selectOrg`.
     *
     * The JWT carries the raw session id (`funktor:sid`); the row keeps only its [tokenHash]. Every request resolves
     * the row through `SessionStore.Cached`: gone or expired ends the session, a [permissionVersion] newer than the
     * token's (`funktor:sv`) makes it stale, a [generation] behind the user's [AuthGeneration] ends it. Revoking is
     * deleting the row.
     */
    data class Session(
        override val realm: RealmId,
        override val ownerId: UserId,
        /** Epoch seconds; moved forward by each refresh (sliding), never past `RealmTokenConfig.sessionMaxLifetime`. */
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** The hash of the session id; the raw id is only in the JWT, see [TokenHash]. */
        override val tokenHash: TokenHash,
        /** Bumped on every permission change of the owner; a token minted with an older version is stale. */
        val permissionVersion: Long = 0,
        /** Information only, for the user's session list. */
        val userAgent: String?,
        /** Information only, for the user's session list. */
        val ipAddress: String?,
        /** Last time this session was seen making a request; written at most once per `sessionTouchInterval`. */
        val lastSeenAt: MpInstant = MpInstant.Epoch,
        /**
         * The user's [AuthGeneration] read BEFORE the credential of this sign-in was checked; re-stamped for the session
         * that changed the password. A row stored before the field existed counts as 0.
         */
        val generation: Long = 0,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<Session> {
            override val identifier = "session"
        }

        /** Sessions are stored as [tokenHash] only. */
        override val token: String? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /**
     * The per-user auth generation of [realm] (ULTRA-00378): one record per user, under [keyOf], never expiring and
     * never removed with the user's other records, so it never goes back. A user without one is at generation 0.
     *
     * Each password change, reset and retirement takes one step, by a conditional write on the generation it read
     * (`AuthRecordStorage.advanceGeneration`); of two writers that read the same generation, exactly one wins. The same
     * write makes [password] current, so the step and the password it brings are one atomic change. A session whose
     * [Session.generation] is behind is ended, except [keep] while it is one step behind (the session that changed the
     * password, between the step and its re-stamp).
     */
    data class AuthGeneration(
        override val realm: RealmId,
        override val ownerId: UserId,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        /** 0 when adopted (naming the password the user already had), 1 after the first step, one more per step. */
        val generation: Long,
        /**
         * The `_key` of the user's current [Password] record; a key whose record is gone means no password. Null: no step
         * named one (a retirement), and the newest record counts, as for a user without this record.
         */
        val password: String? = null,
        /** The hash of the session id that survives the step to [generation], or null. */
        val keep: TokenHash? = null,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<AuthGeneration> {
            override val identifier = "auth-generation"

            /** The fixed `_key` of the record of [owner] in [realm]: a valid Arango key and Mongo `_id`. */
            fun keyOf(realm: RealmId, owner: UserId): String =
                "gen-" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256")
                        .digest((realm.value + Char(0) + owner.value).toByteArray(Charsets.UTF_8))
                )
        }

        /** Never expires: a generation that went back would bring ended sessions back. */
        override val expiresAt: Long? = null

        /** Carries no secret. */
        override val token: String? = null

        override val tokenHash: TokenHash? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)

        /**
         * True when the session [row] is ended by this generation: it is behind, and not the user's own kept session
         * one step behind (between the step and its re-stamp).
         */
        fun ends(row: Session): Boolean =
            row.generation < generation && !keeps(row)

        private fun keeps(row: Session): Boolean =
            row.tokenHash == keep && row.ownerId == ownerId && row.realm == realm && row.generation == generation - 1
    }

    /**
     * DEPRECATED (ULTRA-00378): nothing writes or reads it any more; [AuthGeneration] replaced it, because comparing
     * instants of different instances is only as tight as their clocks agree. Kept for one release so the stored
     * `session-cutoff` records still decode until their TTL removes them; removed in a later release.
     *
     * Was: the sessions-valid-after stamp of a user, written by a password change, reset or retirement.
     */
    data class SessionCutoff(
        override val realm: RealmId,
        override val ownerId: UserId,
        /** Epoch seconds: once every session older than [at] has expired, the stamp has nothing left to end. */
        override val expiresAt: Long,
        override val createdAt: MpInstant = MpInstant.Epoch,
        override val updatedAt: MpInstant = createdAt,
        val at: MpInstant,
        /** The hash of the session id that survives the stamp, or null. */
        val keep: TokenHash? = null,
    ) : AuthRecord {
        companion object : Polymorphic.TypedChild<SessionCutoff> {
            override val identifier = "session-cutoff"
        }

        /** Carries no secret. */
        override val token: String? = null

        override val tokenHash: TokenHash? = null

        override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
        override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
    }

    /** The realm that record belongs to */
    @Vault.Field
    val realm: RealmId

    /**
     * The id of the owner / user.
     *
     * Always the realm-qualified Vault `_id` (`<user collection>/<key>`), which is what makes it
     * globally unique across the per-realm user stores.
     */
    @Vault.Field
    val ownerId: UserId

    /** Epoch seconds timestamp, when this entry expires, or NULL if it never expires */
    @Vault.Field
    val expiresAt: Long?

    /** The password hash ([Password]); null for every other record. */
    @Vault.Field
    val token: String?

    /** The hash of a one-shot secret (a mailed link, an org-selection token) or of a [Session] id; else null. */
    @Vault.Field
    val tokenHash: TokenHash?

    @Vault.Field
    override val createdAt: MpInstant

    @Vault.Field
    override val updatedAt: MpInstant
}
