package io.peekandpoke.funktor.saas.isolation

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.User
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.security.user.UserProvider
import io.peekandpoke.ultra.security.user.UserRecord
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored

private interface AmBase

private data class AmOwned(val orgId: String) : AmBase, OrgAware {
    override val org: Ref<Organisation> get() = Ref(orgId) { error("not resolved in test") }
}

private data class AmPlain(val text: String) : AmBase

/** Serves fixed rows by key. */
private class AmRepo<T : Any>(
    override val storedType: TypeRef<T>,
    private val rows: Map<String, T>,
) : Repository<T> {
    override val name: String = "am_rows"
    override val connection: String = "default"

    override suspend fun ensureRepository() {}
    override suspend fun findById(id: String?): Stored<T>? =
        rows[id]?.let { Stored(value = it, _id = "am_rows/$id", _key = id!!) }

    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

class ApiMapperSpec : StringSpec({

    val acme = "organisation/acme"
    val globex = "organisation/globex"

    val owned = AmRepo(kType<AmOwned>(), mapOf("a" to AmOwned(acme), "g" to AmOwned(globex), "bare" to AmOwned("acme")))
    val base = AmRepo(kType<AmBase>(), mapOf("a" to AmOwned(acme), "p" to AmPlain("plain")))

    fun mapper(permissions: UserPermissions, type: String = "Tenant", operators: String? = null) = ApiMapper(
        userProvider = UserProvider.static(
            User(record = UserRecord.LoggedIn(userId = UserId("u1"), type = type), permissions = permissions)
        ),
        operatorAccess = operators?.let { SaasOperatorAccess(userType = it) },
    )

    val inAcme = UserPermissions(org = OrgId(acme))

    "load returns a row of the selected org only" {
        mapper(inAcme).load(owned, "a").shouldNotBeNull()
        mapper(inAcme).load(owned, "g").shouldBeNull()
        mapper(inAcme).load(owned, "missing").shouldBeNull()
        mapper(inAcme).load(owned, null).shouldBeNull()
    }

    "without a selected org nothing loads, also a row whose org id is a bare key" {
        mapper(UserPermissions()).load(owned, "bare").shouldBeNull()
        mapper(UserPermissions()).load(owned, "a").shouldBeNull()
    }

    "for a base-type repository only an OrgAware row of the org loads (ULTRA-00386 D-m4)" {
        mapper(inAcme).load(base, "a").shouldNotBeNull()
        mapper(inAcme).load(base, "p").shouldBeNull()
    }

    "operatorIn is null for a non-operator and loads in the given org for an operator" {
        val globexOrg = Stored(value = Organisation(slug = "globex", name = "Globex"), _id = globex, _key = "globex")

        mapper(UserPermissions(isSuperUser = true, org = OrgId(acme)), operators = "Operator").operatorIn(globexOrg)
            .shouldBeNull()

        val superInAcme = UserPermissions(isSuperUser = true, org = OrgId(acme))
        val operator = mapper(superInAcme, type = "Operator", operators = "Operator")
            .operatorIn(globexOrg).shouldNotBeNull()

        operator.org shouldBe OrgId(globex)
        operator.load(owned, "g").shouldNotBeNull()
        operator.load(owned, "a").shouldBeNull()
        operator.load(base, "p").shouldBeNull()
    }
})
