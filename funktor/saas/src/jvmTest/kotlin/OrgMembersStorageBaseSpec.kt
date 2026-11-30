package io.peekandpoke.funktor.saas

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.saas.domain.OrgMember
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.storage.OrgMembersStorage
import io.peekandpoke.funktor.saas.storage.OrgsStorage
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.OrgMembership
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.vault.New
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

abstract class OrgMembersStorageBaseSpec : FreeSpec() {

    abstract fun KontainerBuilder.configureKontainer()
    abstract fun FunktorSaasBuilder.configureSaas()

    private suspend fun setup(): Pair<OrgsStorage, OrgMembersStorage> {
        val kontainer = createSaasTestContainer(
            configureKontainer = { configureKontainer() },
            configureSaas = { configureSaas() },
        )
        val orgs = kontainer.get(OrgsStorage::class).also { it.clear() }
        val members = kontainer.get(OrgMembersStorage::class).also { it.clear() }
        return orgs to members
    }

    init {
        "add() a membership, then find it by user, by org and by (org, user)" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))

            val m = members.add(org = acme, userId = UserId("b2b_users/u1"), roles = setOf("owner"))

            m.value().userId shouldBe UserId("b2b_users/u1")
            m.value().roles shouldBe setOf("owner")
            // The org ref carries the canonical _id (OrgAware contract) and its _key.
            m.value().org._id shouldBe acme._id
            m.value().org._key shouldBe acme._key

            members.findByUser(UserId("b2b_users/u1")) shouldHaveSize 1
            members.findByOrg(acme.asRef) shouldHaveSize 1
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull()
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/does-not-exist")) shouldBe null
        }

        "findByUser returns every org the user belongs to; findByOrg every member of an org" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val globex = orgs.create(Organisation(slug = "globex", name = "Globex"))

            members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))
            members.add(globex, UserId("b2b_users/u1"), roles = setOf("member"))
            members.add(acme, UserId("b2b_users/u2"), roles = setOf("admin"))

            members.findByUser(UserId("b2b_users/u1")).map { it.value().org._key }.toSet() shouldBe
                    setOf(acme._key, globex._key)
            // Pin the userId scoping: u2 ALSO has an acme row, so a dropped userId filter would return
            // 3 rows for u1 — the size + the u2-only check catch a cross-user leak on the login path.
            members.findByUser(UserId("b2b_users/u1")) shouldHaveSize 2
            members.findByUser(UserId("b2b_users/u2")).map { it.value().org._key } shouldBe listOf(acme._key)
            members.findByOrg(acme.asRef).map { it.value().userId }.toSet() shouldBe
                    setOf(UserId("b2b_users/u1"), UserId("b2b_users/u2"))
            members.findByOrg(globex.asRef) shouldHaveSize 1

            // findByOrgAndUser resolves the row for THAT org specifically — not the user's other-org row.
            members.findByOrgAndUser(globex.asRef, UserId("b2b_users/u1")).shouldNotBeNull().value().let {
                it.org._key shouldBe globex._key
                it.roles shouldBe setOf("member")
            }
        }

        "save() persists a modified membership (roles change), keeping (org, userId)" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val m = members.add(acme, UserId("b2b_users/u1"), roles = setOf("member"))

            members.save(m.modify { it.copy(roles = setOf("owner", "admin")) })

            val reread = members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull().value()
            reread.roles shouldBe setOf("owner", "admin")
            reread.userId shouldBe UserId("b2b_users/u1")
            reread.org._key shouldBe acme._key
        }

        "(org, userId) is unique: the backend index rejects a second row for the same pair" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))

            // Past add()'s own check, straight to the repository: only the unique index can refuse this.
            shouldThrowAny {
                members.save(New(OrgMember(org = acme.asRef, userId = UserId("b2b_users/u1"), roles = setOf("admin"))))
            }
            members.findByOrg(acme.asRef) shouldHaveSize 1
        }

        "add() of a live pair throws AlreadyMemberException" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))

            shouldThrow<OrgMembersStorage.AlreadyMemberException> {
                members.add(acme, UserId("b2b_users/u1"), roles = setOf("admin"))
            }
        }

        "the same user may belong to two different orgs (unique is on the PAIR, not the user)" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val globex = orgs.create(Organisation(slug = "globex", name = "Globex"))

            members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))
            members.add(globex, UserId("b2b_users/u1"), roles = setOf("member"))

            members.findByUser(UserId("b2b_users/u1")) shouldHaveSize 2
        }

        "remove() soft-deletes: excluded from reads, sibling survives, (org,userId) slot retained" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val m1 = members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))
            members.add(acme, UserId("b2b_users/u2"), roles = setOf("member"))

            members.remove(m1)

            // Excluded from EVERY read (findByUser/findByOrg/findByOrgAndUser apply the notDeleted filter).
            members.findByUser(UserId("b2b_users/u1")) shouldHaveSize 0
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")) shouldBe null
            // The other member survives — remove targets one row, not the collection.
            members.findByOrg(acme.asRef).map { it.value().userId } shouldBe listOf(UserId("b2b_users/u2"))
            // Soft-delete (not hard): the (org,userId) row is retained as an audit record.
            members.findByOrgAndUserIncludingDeleted(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull()
                .value().softDelete.shouldNotBeNull()
        }

        "add() of a removed pair reactivates the retained row: same _id, live, the new roles and branchIds" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val first = members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"), branchIds = setOf("berlin"))
            members.remove(first)

            val again = members.add(acme, UserId("b2b_users/u1"), roles = setOf("member"), branchIds = setOf("paris"))

            again._id shouldBe first._id
            again.value().softDelete shouldBe null
            again.value().roles shouldBe setOf("member")
            again.value().branchIds shouldBe setOf("paris")
            // Kept, at the precision the backend stores (Mongo keeps milliseconds, add() returns nanoseconds).
            again.value().createdAt.toEpochMillis() shouldBe first.value().createdAt.toEpochMillis()

            // Live on every read, and still ONE row for the pair.
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull().let {
                it._id shouldBe first._id
                it.value().roles shouldBe setOf("member")
                it.value().branchIds shouldBe setOf("paris")
            }
            members.findByOrg(acme.asRef).map { it._id } shouldBe listOf(first._id)
        }

        "add() of a LIVE pair still throws, also after a reactivation" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val first = members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))
            members.remove(first)
            members.add(acme, UserId("b2b_users/u1"), roles = setOf("member"))

            // A domain error, not the raw unique-index error of the backend.
            shouldThrow<OrgMembersStorage.AlreadyMemberException> {
                members.add(acme, UserId("b2b_users/u1"), roles = setOf("admin"))
            }

            // The failed add() changed nothing.
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull().value().roles shouldBe
                    setOf("member")
        }

        "two concurrent add() of a removed pair leave ONE live row for the pair" {
            // Both may read the soft-deleted row and reactivate it (two saves of the same _id), or the second may
            // see the first one's live row and fail on the unique index. Either way there is no second row.
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val first = members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner"))
            members.remove(first)

            val results = coroutineScope {
                listOf(setOf("member"), setOf("admin")).map { roles ->
                    async(Dispatchers.IO) { runCatching { members.add(acme, UserId("b2b_users/u1"), roles = roles) } }
                }.awaitAll()
            }

            val succeeded = results.mapNotNull { it.getOrNull() }
            succeeded.shouldNotBeEmpty()
            succeeded.map { it._id }.toSet() shouldBe setOf(first._id)
            // A call that lost the race failed: as a live duplicate, or (Arango) as a write-write conflict on the
            // same row. Either way not a second row.

            members.findByOrg(acme.asRef).map { it._id } shouldBe listOf(first._id)
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull().value().let {
                it.softDelete shouldBe null
                // Not atomic: the last reactivation wins, so the stored roles are those of a successful call.
                succeeded.map { s -> s.value().roles } shouldContain it.roles
            }
        }

        "findByOrgAndUserIncludingDeleted sees a soft-deleted row that findByOrgAndUser hides" {
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            val m = members.add(acme, UserId("b2b_users/u1"), roles = setOf("member"))

            // Active: both reads return the row.
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull()
            members.findByOrgAndUserIncludingDeleted(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull()

            members.remove(m) // soft-delete

            // The notDeleted read hides it; the including-deleted read still returns the retained slot
            // (carrying the soft-delete marker) — this is what add()'s reactivation relies on.
            members.findByOrgAndUser(acme.asRef, UserId("b2b_users/u1")) shouldBe null
            members.findByOrgAndUserIncludingDeleted(acme.asRef, UserId("b2b_users/u1")).shouldNotBeNull().value().let {
                it.userId shouldBe UserId("b2b_users/u1")
                it.softDelete.shouldNotBeNull()
            }

            // An absent pair is null on the including-deleted read too.
            members.findByOrgAndUserIncludingDeleted(acme.asRef, UserId("b2b_users/nope")) shouldBe null
        }

        "sessionMembershipsOf maps stored rows to session memberships (orgId=_id, roles, branchIds)" {
            // Pins the storage->session seam the login path (getMemberships) depends on: a regression
            // dropping roles/branchIds here would strip org roles from the JWT yet keep the
            // org-selection acceptance tests (which assert only org slugs) green.
            val (orgs, members) = setup()
            val acme = orgs.create(Organisation(slug = "acme", name = "Acme"))
            members.add(acme, UserId("b2b_users/u1"), roles = setOf("owner", "admin"), branchIds = setOf("berlin"))

            members.sessionMembershipsOf(UserId("b2b_users/u1")) shouldBe setOf(
                OrgMembership(orgId = OrgId(acme._id), branchIds = setOf("berlin"), roles = setOf("owner", "admin")),
            )
            members.sessionMembershipsOf(UserId("b2b_users/unknown")) shouldBe emptySet()
        }
    }
}
