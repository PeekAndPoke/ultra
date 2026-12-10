package io.peekandpoke.funktor.saas.isolation

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored
import org.slf4j.helpers.NOPLogger
import kotlin.reflect.KClass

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

    "a field typed OrgId, directly or as a type argument, looks org-owned" {
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalByOrgId::class) shouldBe "field 'owner' references OrgId"
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalByOrgIds::class) shouldBe "field 'owners' references OrgId"
    }

    "a field named like an org reference looks org-owned, whatever its type" {
        listOf(
            OalByName::class to "orgId",
            OalByOtherName::class to "organisation",
            OalByOrgRef::class to "orgRef",
        ).forEach { (cls, field) ->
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

    "a base that is not OrgAware over an OrgAware subtype is warned about, once, naming the subtypes" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(Database.of { listOf(OalDocRepo(), OalMarkedRepo()) }, findings)
            .report(NOPLogger.NOP_LOGGER)

        findings.errors.shouldBeEmpty()
        findings.warnings.map { it.message } shouldBe listOf(
            "Entity base 'OalDoc' (repository 'oal_docs') is not OrgAware but its subtypes OalDocInvoice are: " +
                    "a route param Stored<OalDoc> is not forced to declare its org. Declare OrgAware on " +
                    "'OalDoc', or make such routes OrgAwareParam.",
        )
    }

    "an OrgAware base, or one without OrgAware subtypes, is not warned about" {
        OrgAwareEntityLintOnAppStarting
            .orgAwareSubtypes(OalMarkedDoc::class, listOf(OalMarkedDoc::class, OalMarkedDocA::class))
            .shouldBeEmpty()
        OrgAwareEntityLintOnAppStarting.orgAwareSubtypes(OalPlain::class, listOf(OalPlain::class)).shouldBeEmpty()
    }

    "a class stored by two repositories is one warning naming both" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(Database.of { listOf(OalByRefRepo(), OalByRefAgainRepo()) }, findings)
            .report(NOPLogger.NOP_LOGGER)

        findings.warnings.map { it.message.substringBefore(" looks") } shouldBe
                listOf("Entity 'OalByRef' (repository 'oal_by_ref', 'oal_by_ref_again')")
    }

    "a lint that cannot run is a warning, never an error, naming the source once" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(Database.of { error("x") }, findings).report(NOPLogger.NOP_LOGGER)

        findings.errors.shouldBeEmpty()
        findings.warnings.single().let {
            it.source shouldBe OrgAwareEntityLintOnAppStarting.SOURCE
            it.message shouldBe "could not check the repositories (IllegalStateException), see the log"
        }
    }

    "a repository that cannot be checked is named, and the others are still checked" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(Database.of { listOf(OalBrokenRepo(), OalByRefRepo()) }, findings)
            .report(NOPLogger.NOP_LOGGER)

        findings.errors.shouldBeEmpty()
        findings.warnings.map { it.message.substringBefore(" looks") } shouldBe listOf(
            "could not check repository 'oal_broken' (IllegalStateException), see the log",
            "Entity 'OalByRef' (repository 'oal_by_ref')",
        )
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

data class OalByRef(val owner: Ref<Organisation>, val name: String)

data class OalByStored(val tenant: Stored<Organisation>)

data class OalDirect(val company: Organisation)

data class OalByOrgId(val owner: OrgId)

data class OalByOrgIds(val owners: List<OrgId>)

data class OalByName(val orgId: String)

data class OalByOrgRef(val orgRef: String)

data class OalByOtherName(val organisation: String)

data class OalMarked(override val org: Ref<Organisation>) : OrgAware

data class OalPlain(val name: String)

abstract class OalAbstract(val org: Ref<Organisation>)

sealed interface OalDoc {
    data class OalDocInvoice(override val org: Ref<Organisation>) : OalDoc, OrgAware

    data class OalDocMemo(val text: String) : OalDoc
}

sealed interface OalMarkedDoc : OrgAware

data class OalMarkedDocA(override val org: Ref<Organisation>) : OalMarkedDoc

private class OalByRefRepo : OalRepo<OalByRef>("oal_by_ref", kType())

private class OalByRefAgainRepo : OalRepo<OalByRef>("oal_by_ref_again", kType())

private class OalDocRepo : OalRepo<OalDoc>("oal_docs", kType())

/** Its stored classes cannot be listed. */
private class OalBrokenRepo : OalRepo<OalPlain>("oal_broken", kType()) {
    override fun getAllStoredClasses(): Set<KClass<out OalPlain>> = error("broken")
}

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
