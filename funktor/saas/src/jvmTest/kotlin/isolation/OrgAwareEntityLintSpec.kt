package io.peekandpoke.funktor.saas.isolation

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.lifecycle.AppLifeCycleHooks
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import org.slf4j.helpers.NOPLogger

// ULTRA-00094 item 2: entities that look org-owned but are not OrgAware are a start WARNING
class OrgAwareEntityLintSpec : StringSpec({

    "a field referencing Organisation, by Ref or Stored or directly, looks org-owned" {
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalByRef::class) shouldBe
                "field 'owner' references Organisation"
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalByStored::class) shouldBe
                "field 'tenant' references Organisation"
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalDirect::class) shouldBe
                "field 'company' references Organisation"
    }

    "a field named like an org reference looks org-owned, whatever its type" {
        listOf(OalByName::class to "orgId", OalByOtherName::class to "organisation").forEach { (cls, field) ->
            OrgAwareEntityLintOnAppStarting.orgOwnershipHint(cls) shouldBe
                    "field '$field' is named like an organisation reference"
        }
    }

    "an OrgAware entity, one without org fields, and an abstract type are not flagged" {
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalMarked::class).shouldBeNull()
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalPlain::class).shouldBeNull()
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalAbstract::class).shouldBeNull()
    }

    "the start reports one warning per flagged entity type, naming it and its repository, and no error" {
        val findings = AppStartFindings()
        val database = Database.of {
            // One class per repository, as in an app: the lookup keys repositories by class
            listOf(OalByRefRepo(), OalMarkedRepo())
        }

        OrgAwareEntityLintOnAppStarting(database, findings).report(NOPLogger.NOP_LOGGER)

        findings.errors.shouldBeEmpty()
        findings.warnings shouldHaveSize 1
        findings.warnings.single().source shouldBe OrgAwareEntityLintOnAppStarting.SOURCE
        findings.warnings.single().message shouldContain "Entity 'OalByRef' (repository 'oal_by_ref') looks org-owned"
    }

    "a lint that cannot run is a warning, never an error" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(Database.of { error("x") }, findings).report(NOPLogger.NOP_LOGGER)

        findings.errors.shouldBeEmpty()
        findings.warnings.single().message shouldBe "${OrgAwareEntityLintOnAppStarting.SOURCE} could not run " +
                "(IllegalStateException), see the log"
    }

    "runs with the start checks" {
        OrgAwareEntityLintOnAppStarting(Database.withNoRepos, AppStartFindings()).executionOrder shouldBe
                AppLifeCycleHooks.ExecutionOrder.StartChecks
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

data class OalByRef(val owner: Ref<Organisation>, val name: String)

data class OalByStored(val tenant: Stored<Organisation>)

data class OalDirect(val company: Organisation)

data class OalByName(val orgId: String)

data class OalByOtherName(val organisation: String)

data class OalMarked(override val org: Ref<Organisation>) : OrgAware

data class OalPlain(val name: String)

abstract class OalAbstract(val org: Ref<Organisation>)

private class OalByRefRepo : OalRepo<OalByRef>("oal_by_ref", kType())

private class OalMarkedRepo : OalRepo<OalMarked>("oal_marked", kType())

private abstract class OalRepo<T : Any>(override val name: String, override val storedType: TypeRef<T>) : Repository<T> {
    override val connection: String = "default"

    override suspend fun ensureRepository() {}
    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}
