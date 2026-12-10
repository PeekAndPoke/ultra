package io.peekandpoke.funktor.auth

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.auth.domain.AuthRecord
import io.peekandpoke.funktor.auth.domain.TokenHash
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.Kontainer
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.value
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

abstract class AuthRecordStorageBaseSpec : FreeSpec() {

    abstract fun KontainerBuilder.configureKontainer()

    abstract fun FunktorAuthBuilder.configureAuth()

    /** Removes the `claimedBy` key from the stored record [key] — the shape a pre-upgrade marker has. */
    abstract suspend fun Kontainer.stripClaimedBy(key: String)

    suspend fun createKontainer(): Kontainer {
        return createAuthTestContainer(
            configureKontainer = { configureKontainer() },
            configureAuth = { configureAuth() },
        )
    }

    init {
        "Creating a passwords and reloading the latest one must work" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            authRecords
                .create(AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner1"), token = "pw1"))

            // ensure they get a different timestamp
            delay(1.milliseconds)

            val owner1pw2 = authRecords
                .create(AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner1"), token = "pw2"))

            delay(2.milliseconds)

            authRecords
                .create(AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner2"), token = "pw1"))

            // ensure they get a different timestamp
            delay(1.milliseconds)

            val owner2pw2 = authRecords
                .create(AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner2"), token = "pw2"))

            withClue("Loading latest password of owner1") {
                val loaded = authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("realm"), UserId("owner1"))

                loaded.shouldNotBeNull()
                loaded._id shouldBe owner1pw2._id
                loaded.resolve().realm shouldBe owner1pw2.resolve().realm
                loaded.resolve().ownerId shouldBe owner1pw2.resolve().ownerId
                loaded.resolve().token shouldBe owner1pw2.resolve().token
            }

            withClue("Loading latest password of owner2") {
                val loaded = authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("realm"), UserId("owner2"))

                loaded.shouldNotBeNull()
                loaded._id shouldBe owner2pw2._id
                loaded.resolve().realm shouldBe owner2pw2.resolve().realm
                loaded.resolve().ownerId shouldBe owner2pw2.resolve().ownerId
                loaded.resolve().token shouldBe owner2pw2.resolve().token
            }

            withClue("Loading from a realm that does not have password stored") {
                val loaded = authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("UNKNOWN"), UserId("owner1"))

                loaded.shouldBeNull()
            }

            withClue("Loading for an owner that does not have password stored") {
                val loaded = authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("realm"), UserId("UNKNOWN"))

                loaded.shouldBeNull()
            }
        }

        "Creating and loading a password reset token must work" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val kronos = kontainer.get(Kronos::class)

            val token1 = authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner1"),
                    tokenHash = TokenHash.of("token1"),
                    expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds(),
                )
            )

            val token2 = authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner2"),
                    tokenHash = TokenHash.of("token2"),
                    expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds(),
                )
            )

            withClue("Loading password reset token of owner1") {
                val loaded = authRecords
                    .findByRawToken(type = AuthRecord.PasswordRecoveryToken, realm = RealmId("realm"), raw = "token1")

                loaded.shouldNotBeNull()
                loaded._id shouldBe token1._id
                loaded.resolve().realm shouldBe token1.resolve().realm
                loaded.resolve().ownerId shouldBe token1.resolve().ownerId
                loaded.resolve().token shouldBe token1.resolve().token
                loaded.resolve().expiresAt shouldBe token1.resolve().expiresAt
            }

            withClue("Loading password reset token of owner2") {
                val loaded = authRecords
                    .findByRawToken(type = AuthRecord.PasswordRecoveryToken, realm = RealmId("realm"), raw = "token2")

                loaded.shouldNotBeNull()
                loaded._id shouldBe token2._id
                loaded.resolve().realm shouldBe token2.resolve().realm
                loaded.resolve().ownerId shouldBe token2.resolve().ownerId
                loaded.resolve().token shouldBe token2.resolve().token
                loaded.resolve().expiresAt shouldBe token2.resolve().expiresAt
            }
        }

        "Creating a password reset token that has already expired" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val kronos = kontainer.get(Kronos::class)

            authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner1"),
                    tokenHash = TokenHash.of("token1"),
                    expiresAt = kronos.instantNow().minus(1.hours).toEpochSeconds(),
                )
            )

            val loaded = authRecords
                .findLatestRecordBy(AuthRecord.PasswordRecoveryToken, RealmId("realm"), UserId("owner1"))

            loaded.shouldBeNull()
        }

        "findByToken returns null for an unknown token" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val kronos = kontainer.get(Kronos::class)

            // Populate the store so the backend isn't just returning null from an empty table.
            authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner1"),
                    tokenHash = TokenHash.of("known-token"),
                    expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds(),
                )
            )

            val loaded = authRecords
                .findByRawToken(type = AuthRecord.PasswordRecoveryToken, realm = RealmId("realm"), raw = "unknown-token")

            loaded.shouldBeNull()
        }

        "findByToken scopes lookups by realm" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val kronos = kontainer.get(Kronos::class)

            authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm-a"),
                    ownerId = UserId("owner1"),
                    tokenHash = TokenHash.of("shared-token"),
                    expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds(),
                )
            )

            withClue("Same token in a different realm should not match") {
                val loaded = authRecords
                    .findByRawToken(type = AuthRecord.PasswordRecoveryToken, realm = RealmId("realm-b"), raw = "shared-token")
                loaded.shouldBeNull()
            }

            withClue("Same token in the right realm should match") {
                val loaded = authRecords
                    .findByRawToken(type = AuthRecord.PasswordRecoveryToken, realm = RealmId("realm-a"), raw = "shared-token")
                loaded.shouldNotBeNull()
            }
        }

        "A pending-activation marker must round-trip with no token and no expiry" {
            // The shape is unique among auth records: BOTH `token` and `expiresAt` are null. And the
            // null expiry is load-bearing rather than incidental — `findLatestRecordBy` drops expired
            // records, so a marker that read back as expired would silently activate the account.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            authRecords.create(
                AuthRecord.PendingActivation(realm = RealmId("realm"), ownerId = UserId("owner1"))
            )

            val loaded = authRecords
                .findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))

            loaded.shouldNotBeNull()
            loaded.resolve().ownerId shouldBe UserId("owner1")
            loaded.resolve().token.shouldBeNull()
            loaded.resolve().expiresAt.shouldBeNull()
        }

        "removeAllByOwner must remove a user's records, scoped to realm and owner" {
            // This is what "activate the account" actually does. Untested until activation needed it,
            // and a backend where it silently removed nothing would leave every activated account
            // still locked out — with the API answering success = true.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            authRecords.create(AuthRecord.PendingActivation(RealmId("realm-a"), UserId("owner1")))
            authRecords.create(AuthRecord.PendingActivation(RealmId("realm-a"), UserId("owner2")))
            authRecords.create(AuthRecord.PendingActivation(RealmId("realm-b"), UserId("owner1")))
            authRecords.create(
                AuthRecord.Password(realm = RealmId("realm-a"), ownerId = UserId("owner1"), token = "pw")
            )

            authRecords.removeAllByOwner(AuthRecord.PendingActivation, RealmId("realm-a"), UserId("owner1"))

            withClue("the target marker is gone") {
                authRecords
                    .findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm-a"), UserId("owner1"))
                    .shouldBeNull()
            }

            withClue("another owner in the same realm keeps theirs") {
                authRecords
                    .findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm-a"), UserId("owner2"))
                    .shouldNotBeNull()
            }

            withClue("the same owner in another realm keeps theirs") {
                authRecords
                    .findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm-b"), UserId("owner1"))
                    .shouldNotBeNull()
            }

            withClue("another record TYPE of the same owner is untouched") {
                authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("realm-a"), UserId("owner1"))
                    .shouldNotBeNull()
            }
        }

        "hasNotExpired must treat a NULL expiresAt as never expiring" {
            // THE property that makes a PendingActivation marker permanent. A marker has no expiry, and
            // every lookup filters on `hasNotExpired()` — so if null were ever read as "expired", the
            // marker would vanish from every query and an unactivated account would silently become
            // activated. Nothing else in the suite pins this.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val marker = authRecords.create(
                AuthRecord.PendingActivation(realm = RealmId("realm"), ownerId = UserId("owner1"))
            )

            with(authRecords) {
                withClue("a record with no expiry has not expired") {
                    marker.hasNotExpired() shouldBe true
                    marker.hasExpired() shouldBe false
                }
            }
        }

        "hasExpired must be decided by the clock, on both sides of the boundary" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            val future = authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner1"),
                    tokenHash = TokenHash.of("future"),
                    expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds(),
                )
            )

            val past = authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner2"),
                    tokenHash = TokenHash.of("past"),
                    expiresAt = kronos.instantNow().minus(1.hours).toEpochSeconds(),
                )
            )

            // Exactly `now` in whole seconds. `hasNotExpired` compares `expiresAt > secondsNow()`, so
            // the boundary second counts as EXPIRED — asserted rather than left to chance, because a
            // flipped comparison would keep a just-expired token usable for one more second.
            val boundary = authRecords.create(
                AuthRecord.PasswordRecoveryToken(
                    realm = RealmId("realm"),
                    ownerId = UserId("owner3"),
                    tokenHash = TokenHash.of("boundary"),
                    expiresAt = kronos.secondsNow(),
                )
            )

            with(authRecords) {
                withClue("expiry in the future") {
                    future.hasNotExpired() shouldBe true
                    future.hasExpired() shouldBe false
                }

                withClue("expiry in the past") {
                    past.hasNotExpired() shouldBe false
                    past.hasExpired() shouldBe true
                }

                withClue("expiry exactly now counts as expired") {
                    boundary.hasExpired() shouldBe true
                }
            }
        }

        "findAllByOwner must return every live record, scoped to type, realm and owner, and drop expired ones" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            suspend fun token(realm: String, owner: String, token: String, expiresIn: Long) =
                authRecords.create(
                    AuthRecord.PasswordRecoveryToken(
                        realm = RealmId(realm),
                        ownerId = UserId(owner),
                        tokenHash = TokenHash.of(token),
                        expiresAt = kronos.instantNow().plus(expiresIn.hours).toEpochSeconds(),
                    )
                )

            token(realm = "realm-a", owner = "owner1", token = "a1", expiresIn = 1)
            token(realm = "realm-a", owner = "owner1", token = "a2", expiresIn = 1)
            token(realm = "realm-a", owner = "owner1", token = "expired", expiresIn = -1)
            token(realm = "realm-a", owner = "owner2", token = "other-owner", expiresIn = 1)
            token(realm = "realm-b", owner = "owner1", token = "other-realm", expiresIn = 1)

            authRecords.create(
                AuthRecord.PendingActivation(realm = RealmId("realm-a"), ownerId = UserId("owner1"))
            )

            val found = authRecords.findAllByOwner(
                AuthRecord.PasswordRecoveryToken, RealmId("realm-a"), UserId("owner1"),
            )

            withClue("only the live tokens of that type, realm and owner") {
                found.map { it.resolve().tokenHash } shouldContainExactlyInAnyOrder listOf(TokenHash.of("a1"), TokenHash.of("a2"))
            }
        }

        "removeById must remove exactly one record" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val keep = authRecords.create(
                AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner1"), token = "keep")
            )
            val drop = authRecords.create(
                AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner2"), token = "drop")
            )

            authRecords.removeById(drop._id)

            withClue("the removed record is gone") {
                authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("realm"), UserId("owner2"))
                    .shouldBeNull()
            }

            withClue("the other record is untouched") {
                authRecords
                    .findLatestRecordBy(AuthRecord.Password, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull()
                    .resolve().token shouldBe keep.resolve().token
            }
        }

        "removeById must report 1 for the call that removed a record and 0 for every later one" {
            // Single-use under concurrency rests on THIS count: of two requests that both found a token,
            // only the one whose delete reports 1 may act on it.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val record = authRecords.create(
                AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner1"), token = "pw")
            )

            authRecords.removeById(record._id).count shouldBe 1L
            authRecords.removeById(record._id).count shouldBe 0L
        }

        "removeAllByOwner(exceptId) must keep exactly the excepted record" {
            // What token rotation relies on: the newest link is created first, then every OTHER one
            // goes. A backend that ignored `exceptId` would delete the link it is about to mail.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            suspend fun token(owner: String, token: String) = authRecords.create(
                AuthRecord.EmailVerificationToken(
                    realm = RealmId("realm"),
                    ownerId = UserId(owner),
                    tokenHash = TokenHash.of(token),
                    expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds(),
                )
            )

            token("owner1", "old-1")
            token("owner1", "old-2")
            val keep = token("owner1", "newest")
            token("owner2", "someone-else")

            val removed = authRecords.removeAllByOwner(
                AuthRecord.EmailVerificationToken, RealmId("realm"), UserId("owner1"), exceptId = keep._id,
            )

            removed.count shouldBe 2L

            authRecords.findAllByOwner(AuthRecord.EmailVerificationToken, RealmId("realm"), UserId("owner1"))
                .map { it._id } shouldBe listOf(keep._id)

            authRecords.findByRawToken(AuthRecord.EmailVerificationToken, RealmId("realm"), "someone-else")
                .shouldNotBeNull()
        }

        "removeAllByOwner(exceptId) given the BARE key keeps that record too, on both backends (ULTRA-00111)" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))
            val keep = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))

            authRecords.removeAllByOwner(
                AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"), exceptId = keep._key,
            ).count shouldBe 1L

            authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                .map { it._id } shouldBe listOf(keep._id)
        }

        "A pending-activation marker's resend schedule must survive save and reload" {
            // The growing resend delay lives on the marker, so a backend that dropped these fields on
            // save would reset every account to the first, shortest delay — an unbounded faucet again.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val created = authRecords.create(
                AuthRecord.PendingActivation(realm = RealmId("realm"), ownerId = UserId("owner1"))
            )

            created.value.resends shouldBe 0
            created.value.lastSentAt.shouldBeNull()

            val sentAt = MpInstant.parse("2026-10-19T12:34:56Z")

            authRecords.replaceIfUnclaimed(created.modify { it.copy(resends = 3, lastSentAt = sentAt) }).shouldNotBeNull()

            val loaded = authRecords
                .findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                .shouldNotBeNull()

            loaded._id shouldBe created._id
            loaded.value.resends shouldBe 3
            loaded.value.lastSentAt shouldBe sentAt

            withClue("the replace REPLACES — it must not add a second marker") {
                authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .size shouldBe 1
            }
        }

        "removeAllOfOwner must remove every record TYPE of one owner in one realm, except the one kept" {
            // What retiring an account does first: credentials and tokens go, the marker stays until last.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            val expiresAt = kronos.instantNow().plus(1.hours).toEpochSeconds()
            val realm = RealmId("realm-a")
            val owner = UserId("owner1")

            authRecords.create(AuthRecord.Password(realm = realm, ownerId = owner, token = "pw"))
            authRecords.create(AuthRecord.EmailVerificationToken(realm, owner, expiresAt, tokenHash = TokenHash.of("v")))
            authRecords.create(AuthRecord.SignUpCancelToken(realm, owner, expiresAt, tokenHash = TokenHash.of("c")))
            authRecords.create(AuthRecord.PasswordRecoveryToken(realm, owner, expiresAt, tokenHash = TokenHash.of("p")))
            authRecords.create(AuthRecord.PendingActivation(realm = realm, ownerId = owner))
            // Untouchable neighbours:
            authRecords.create(AuthRecord.Password(realm = realm, ownerId = UserId("owner2"), token = "pw2"))
            authRecords.create(AuthRecord.Password(realm = RealmId("realm-b"), ownerId = owner, token = "pw3"))

            authRecords.removeAllOfOwner(realm, owner, except = AuthRecord.PendingActivation).count shouldBe 4L

            authRecords.findLatestRecordBy(AuthRecord.Password, realm, owner).shouldBeNull()
            authRecords.findLatestRecordBy(AuthRecord.EmailVerificationToken, realm, owner).shouldBeNull()
            authRecords.findLatestRecordBy(AuthRecord.SignUpCancelToken, realm, owner).shouldBeNull()
            authRecords.findLatestRecordBy(AuthRecord.PasswordRecoveryToken, realm, owner).shouldBeNull()

            withClue("the excepted type stays") {
                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, realm, owner).shouldNotBeNull()
            }
            withClue("another owner in the same realm is untouched") {
                authRecords.findLatestRecordBy(AuthRecord.Password, realm, UserId("owner2")).shouldNotBeNull()
            }
            withClue("the same owner in another realm is untouched") {
                authRecords.findLatestRecordBy(AuthRecord.Password, RealmId("realm-b"), owner).shouldNotBeNull()
            }

            withClue("without an exception, the rest goes too") {
                authRecords.removeAllOfOwner(realm, owner).count shouldBe 1L
                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, realm, owner).shouldBeNull()
            }
        }

        "findCreatedBefore must return only that type in that realm created before the cutoff, oldest first" {
            // What the expiry sweep reads. A backend that ignored the cutoff would retire FRESH sign-ups.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            val first = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))
            delay(5.milliseconds)
            val second = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner2")))
            authRecords.create(AuthRecord.PendingActivation(RealmId("other-realm"), UserId("owner3")))
            authRecords.create(AuthRecord.Password(realm = RealmId("realm"), ownerId = UserId("owner4"), token = "pw"))
            delay(5.milliseconds)

            val cutoff = kronos.instantNow()
            delay(5.milliseconds)

            authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("fresh")))

            authRecords.findCreatedBefore(AuthRecord.PendingActivation, RealmId("realm"), cutoff, limit = 10)
                .map { it._id } shouldBe listOf(first._id, second._id)

            withClue("the limit takes the OLDEST") {
                authRecords.findCreatedBefore(AuthRecord.PendingActivation, RealmId("realm"), cutoff, limit = 1)
                    .map { it._id } shouldBe listOf(first._id)
            }

            withClue("orClaimedBy also selects a FRESH marker claimed that way, in createdAt order") {
                val fresh = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("fresh-claimed")))
                authRecords.replaceIfUnclaimed(
                    fresh.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) }
                ).shouldNotBeNull()

                authRecords.findCreatedBefore(
                    AuthRecord.PendingActivation, RealmId("realm"), cutoff,
                    orClaimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE, limit = 10,
                ).map { it._id } shouldBe listOf(first._id, second._id, fresh._id)

                authRecords.findCreatedBefore(AuthRecord.PendingActivation, RealmId("realm"), cutoff, limit = 10)
                    .map { it._id } shouldBe listOf(first._id, second._id)
            }

            withClue("`after` pages on: strictly newer than the given instant") {
                authRecords.findCreatedBefore(
                    AuthRecord.PendingActivation, RealmId("realm"), cutoff, after = first.value.createdAt, limit = 10,
                ).map { it._id } shouldBe listOf(second._id)
            }
        }

        "replaceIfUnclaimed must replace a live record, and must NEVER bring a deleted one back" {
            // The resend schedule's write. A save (upsert) here re-inserted a marker that a concurrent
            // activation had just removed — the active account read pending again and the sweep retired it.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val marker = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))

            withClue("a live record is replaced in place") {
                val replaced = authRecords.replaceIfUnclaimed(marker.modify { it.copy(resends = 2) }).shouldNotBeNull()
                replaced._id shouldBe marker._id

                val loaded = authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull()
                loaded._id shouldBe marker._id
                loaded.value.resends shouldBe 2
                loaded.value.createdAt.toEpochMillis() shouldBe marker.value.createdAt.toEpochMillis()
            }

            authRecords.removeById(marker._id)

            withClue("a deleted record stays deleted") {
                authRecords.replaceIfUnclaimed(marker.modify { it.copy(resends = 3) }).shouldBeNull()
                authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1")) shouldBe
                        emptyList()
            }
        }

        "replacePendingActivationIfUnchanged: of two re-sends that read the same marker, only the FIRST write lands" {
            // ULTRA-00130. Both passed the delay check on the same read; the second must lose at the database, or both
            // send a mail and the growing delays bound nothing.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val read = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1"), resends = 4))
            fun advanced() = read.modify { it.copy(resends = it.resends + 1) }

            withClue("the first write lands") {
                authRecords.replacePendingActivationIfUnchanged(read = read, next = advanced()).shouldNotBeNull()
            }

            withClue("the second, from the same read, matches nothing and writes nothing") {
                authRecords
                    .replacePendingActivationIfUnchanged(read = read, next = advanced().modify { it.copy(resends = 99) })
                    .shouldBeNull()

                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull().value.resends shouldBe 5
            }

            withClue("a claimed marker loses too, whatever its resends") {
                val current = authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull()
                authRecords
                    .replaceIfUnclaimed(current.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) })
                    .shouldNotBeNull()

                authRecords.replacePendingActivationIfUnchanged(read = current, next = current.modify { it.copy(resends = 6) })
                    .shouldBeNull()
            }
        }

        "replacePendingActivationIfUnchanged under a real burst: exactly one of 50 parallel writers lands, none throws" {
            // The sequential case above cannot show what the database does when the writes overlap; this does. A
            // writer that loses must get null, not a conflict error (Karango) or a second success.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val read = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))

            val results = coroutineScope {
                (1..50).map { i ->
                    async(Dispatchers.IO) {
                        authRecords.replacePendingActivationIfUnchanged(
                            read = read,
                            next = read.modify { it.copy(resends = 1, lastSentAt = MpInstant.fromEpochMillis(i.toLong())) },
                        )
                    }
                }.awaitAll()
            }

            results.count { it != null } shouldBe 1
            authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                .shouldNotBeNull().value.resends shouldBe 1
        }

        "a sign-up-attempt notice round-trips under its fixed key, and only the first insert lands (ULTRA-00051)" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val realm = RealmId("realm")
            val owner = UserId("users/owner1")
            val first = AuthRecord.SignUpAttemptNotice(
                realm = realm, ownerId = owner, createdAt = MpInstant.parse("2026-12-10T10:00:00Z"),
            )

            authRecords.findSignUpAttemptNotice(realm, owner).shouldBeNull()

            val inserted = coroutineScope {
                (1..20).map {
                    async(Dispatchers.IO) { authRecords.insertSignUpAttemptNotice(first) }
                }.awaitAll()
            }

            withClue("of 20 parallel first notices exactly one inserts, none throws") {
                inserted.count { it } shouldBe 1
            }

            val loaded = authRecords.findSignUpAttemptNotice(realm, owner).shouldNotBeNull()

            withClue("it decodes to what was stored: realm, owner, no resend yet, no expiry") {
                loaded._key shouldBe AuthRecord.SignUpAttemptNotice.keyOf(realm, owner)
                loaded.value.realm shouldBe realm
                loaded.value.ownerId shouldBe owner
                loaded.value.resends shouldBe 0
                loaded.value.lastSentAt.shouldBeNull()
                loaded.value.expiresAt.shouldBeNull()
            }

            withClue("another owner, or another realm, has its own record") {
                authRecords.findSignUpAttemptNotice(realm, UserId("users/owner2")).shouldBeNull()
                authRecords.findSignUpAttemptNotice(RealmId("other"), owner).shouldBeNull()
            }

            val sentAt = MpInstant.parse("2026-12-10T10:05:00Z")

            val replaced = coroutineScope {
                (1..20).map {
                    async(Dispatchers.IO) {
                        authRecords.replaceSignUpAttemptNoticeIfUnchanged(
                            read = loaded, next = loaded.modify { it.copy(resends = 1, lastSentAt = sentAt) },
                        )
                    }
                }.awaitAll()
            }

            withClue("of 20 parallel notices from the same read exactly one replaces, none throws") {
                replaced.count { it != null } shouldBe 1
            }

            withClue("the reserved slot survives save and reload") {
                val reloaded = authRecords.findSignUpAttemptNotice(realm, owner).shouldNotBeNull()
                reloaded.value.resends shouldBe 1
                reloaded.value.lastSentAt shouldBe sentAt
            }

            withClue("a restarted cycle's fields survive save and reload (round 3)") {
                val read = authRecords.findSignUpAttemptNotice(realm, owner).shouldNotBeNull()
                val cycleAt = MpInstant.parse("2026-12-17T10:01:00Z")

                authRecords.replaceSignUpAttemptNoticeIfUnchanged(
                    read = read,
                    next = read.modify { it.copy(resends = 2, lastSentAt = cycleAt, cycleStartedAt = cycleAt, cycleFirst = 2) },
                ).shouldNotBeNull()

                authRecords.findSignUpAttemptNotice(realm, owner).shouldNotBeNull().value.let {
                    it.resends shouldBe 2
                    it.cycleStartedAt shouldBe cycleAt
                    it.cycleFirst shouldBe 2
                    it.lastSentAt shouldBe cycleAt
                }
            }
        }

        "removeIfUnclaimed under a real burst: exactly one of 50 parallel removers removes it, none throws" {
            // Activation's commit (it removes the marker) racing another activation or a retire's claim.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val marker = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))

            val removed = coroutineScope {
                (1..50).map { async(Dispatchers.IO) { authRecords.removeIfUnclaimed(marker._id) } }.awaitAll()
            }

            removed.count { it } shouldBe 1
        }

        "an activation's remove that overlaps re-send writes still REMOVES: an overlap is no failed condition" {
            // The writes a re-send makes leave the marker unclaimed, so a remove "while unclaimed" holds whatever order
            // they land in. Karango aborts an overlapping write (1200); answering that as "lost" refused activations.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            repeat(10) { round ->
                val marker = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner-$round")))

                val removed = coroutineScope {
                    // Re-sends that all read the marker: at most one of them lands, as in production.
                    val writes = (1..10).map {
                        async(Dispatchers.IO) {
                            authRecords.replacePendingActivationIfUnchanged(read = marker, next = marker.modify { it.copy(resends = 1) })
                        }
                    }
                    val remove = async(Dispatchers.IO) { authRecords.removeIfUnclaimed(marker._id) }

                    writes.awaitAll()
                    remove.await()
                }

                withClue("round $round") { removed shouldBe true }
            }
        }

        "removeAllByOwner under a real burst: every row goes, none of 20 parallel removers throws" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            repeat(10) {
                authRecords.create(
                    AuthRecord.SignUpCancelToken(
                        RealmId("realm"), UserId("owner1"), expiresAt = Long.MAX_VALUE / 2, tokenHash = TokenHash.of("c-$it"),
                    )
                )
            }

            val counts = coroutineScope {
                (1..20).map {
                    async(Dispatchers.IO) {
                        authRecords.removeAllByOwner(AuthRecord.SignUpCancelToken, RealmId("realm"), UserId("owner1")).count
                    }
                }.awaitAll()
            }

            counts.sum() shouldBe 10L
            authRecords.adapter.findAllByOwner(RealmId("realm"), AuthRecord.SignUpCancelToken.identifier, UserId("owner1")) shouldBe
                emptyList()
        }

        "a CLAIMED marker can be neither replaced nor removed by the conditional writes — the claim is atomic" {
            // The commit point of retire-vs-activation: whoever claims (retire) or removes (activation) first wins,
            // and the other's conditional write changes nothing.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val marker = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))
            val claimed = authRecords.replaceIfUnclaimed(
                marker.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) }
            ).shouldNotBeNull()

            withClue("the claim persisted") {
                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull().value.claimedBy shouldBe AuthRecord.PendingActivation.CLAIMED_BY_RETIRE
            }

            withClue("a second claim (or a resend's write) loses") {
                authRecords.replaceIfUnclaimed(marker.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) })
                    .shouldBeNull()
            }

            withClue("an activation's conditional delete loses, and the marker stays") {
                authRecords.removeIfUnclaimed(claimed._id) shouldBe false
                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull().value.claimedBy shouldBe AuthRecord.PendingActivation.CLAIMED_BY_RETIRE
            }

            withClue("a write conditional on the CURRENT claim (a takeover) wins, and only that one") {
                authRecords.replaceIfClaimedBy(
                    claimed.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) },
                    expected = AuthRecord.PendingActivation.CLAIMED_BY_SSO,
                ).shouldBeNull()
                val taken = authRecords.replaceIfClaimedBy(
                    claimed.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) },
                    expected = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE,
                ).shouldNotBeNull()
                authRecords.removeIfClaimedBy(taken._id, expected = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE) shouldBe false
                authRecords.removeIfClaimedBy(taken._id, expected = AuthRecord.PendingActivation.CLAIMED_BY_SSO) shouldBe true
            }

            withClue("an UNCLAIMED marker is removed by it, once") {
                val other = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner2")))
                authRecords.removeIfUnclaimed(other._id) shouldBe true
                authRecords.removeIfUnclaimed(other._id) shouldBe false
            }
        }

        "the conditional writes refuse an id of another collection, and one with several slashes (ULTRA-00111)" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()

            val marker = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))
            val collection = marker._id.substringBefore('/')
            val foreignId = "other_auth_records/${marker._key}"

            withClue("a remove by an id of another collection removes nothing here") {
                authRecords.removeIfUnclaimed(foreignId) shouldBe false
                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull()
            }

            withClue("a remove by an id with several slashes is refused") {
                shouldThrow<IllegalArgumentException> { authRecords.removeIfUnclaimed("$collection/${marker._key}/x") }
            }

            withClue("a replace of an entity of another collection is refused") {
                shouldThrow<IllegalArgumentException> {
                    authRecords.replaceIfUnclaimed(
                        Stored(value = marker.value, _id = foreignId, _key = marker._key)
                    )
                }
            }

            withClue("removeAllByOwner excepts nothing for an id of another collection, as for any unknown id") {
                authRecords.removeAllByOwner(
                    AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"), exceptId = foreignId,
                ).count shouldBe 1L
            }
        }

        "a PRE-UPGRADE marker (no `claimedBy` key at all) counts as unclaimed everywhere" {
            // Markers written before the claim existed carry no key. A filter that required it would leave them
            // un-activatable, un-resendable and invisible to the sweep — stuck pending forever.
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            val marker = authRecords.create(AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1")))
            kontainer.stripClaimedBy(marker._key)
            delay(5.milliseconds)
            val cutoff = kronos.instantNow()

            withClue("the sweep selects it once aged") {
                authRecords.findCreatedBefore(
                    AuthRecord.PendingActivation, RealmId("realm"), cutoff,
                    orClaimedBy = AuthRecord.PendingActivation.CLAIMED_BY_RETIRE, limit = 10,
                ).map { it._id } shouldBe listOf(marker._id)
            }

            withClue("replaceIfUnclaimed takes it") {
                authRecords.replaceIfUnclaimed(marker.modify { it.copy(resends = 1) }).shouldNotBeNull()
                authRecords.findLatestRecordBy(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .shouldNotBeNull().value.resends shouldBe 1
            }

            withClue("removeIfUnclaimed takes it") {
                kontainer.stripClaimedBy(marker._key)
                authRecords.removeIfUnclaimed(marker._id) shouldBe true
                authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1")) shouldBe
                        emptyList()
            }
        }

        "A sign-up cancel token must round-trip through findByToken, scoped by type, and expire with the account" {
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            val kronos = kontainer.get(Kronos::class)
            authRecords.adapter.removeAll()

            val expiresAt = kronos.instantNow().plus(150.hours).toEpochSeconds()

            authRecords.create(
                AuthRecord.SignUpCancelToken(RealmId("realm"), UserId("owner1"), expiresAt = expiresAt, tokenHash = TokenHash.of("cancel-1"))
            )
            authRecords.create(
                AuthRecord.SignUpCancelToken(
                    RealmId("realm"), UserId("owner2"),
                    expiresAt = kronos.instantNow().minus(1.hours).toEpochSeconds(), tokenHash = TokenHash.of("cancel-old"),
                )
            )

            val loaded = authRecords.findByRawToken(AuthRecord.SignUpCancelToken, RealmId("realm"), "cancel-1")
                .shouldNotBeNull()
            loaded.value.ownerId shouldBe UserId("owner1")
            loaded.value.expiresAt shouldBe expiresAt

            authRecords.findLatestRecordBy(AuthRecord.SignUpCancelToken, RealmId("realm"), UserId("owner1"))
                .shouldNotBeNull()
            authRecords.findByRawToken(AuthRecord.EmailVerificationToken, RealmId("realm"), "cancel-1").shouldBeNull()
            authRecords.findByRawToken(AuthRecord.SignUpCancelToken, RealmId("realm"), "cancel-old").shouldBeNull()
        }

        "records under a caller-given key of 24 hex characters are reached by the conditional writes (ULTRA-00376)" {
            // Monko stores such a key as its ObjectId, and still matches a legacy String _id (MonkoHexIdSpec)
            val kontainer = createKontainer()
            val authRecords = kontainer.funktorAuth.deps.storage.authRecords
            authRecords.adapter.removeAll()
            val repo = (authRecords.adapter as AuthRecordStorage.Adapter.Vault).inner

            suspend fun marker(key: String) =
                repo.insert(New(_key = key, value = AuthRecord.PendingActivation(RealmId("realm"), UserId("owner1"))))

            val keep = marker("5f2b8c1e9d3a4b6c7e8f9a01")
            marker("5f2b8c1e9d3a4b6c7e8f9a02")

            withClue("removeAllByOwner excepts it") {
                authRecords.removeAllByOwner(
                    AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"), exceptId = keep._id,
                ).count shouldBe 1L

                authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                    .map { it._id } shouldBe listOf(keep._id)
            }

            val claimed = withClue("replaceIfClaimedBy replaces it in place") {
                authRecords.replaceIfClaimedBy(
                    keep.modify { it.copy(claimedBy = AuthRecord.PendingActivation.CLAIMED_BY_SSO) }, expected = null,
                ).shouldNotBeNull().also {
                    authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1"))
                        .map { stored -> stored._id to (stored.value as AuthRecord.PendingActivation).claimedBy }
                        .shouldBe(listOf(keep._id to AuthRecord.PendingActivation.CLAIMED_BY_SSO))
                }
            }

            withClue("removeIfClaimedBy removes it") {
                val sso = AuthRecord.PendingActivation.CLAIMED_BY_SSO
                authRecords.removeIfClaimedBy(claimed._id, expected = sso) shouldBe true

                authRecords.findAllByOwner(AuthRecord.PendingActivation, RealmId("realm"), UserId("owner1")) shouldBe
                        emptyList()
            }
        }
    }
}
