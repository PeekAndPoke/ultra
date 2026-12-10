package io.peekandpoke.funktor.saas.isolation

import io.kotest.assertions.withClue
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
import org.slf4j.Logger
import org.slf4j.helpers.NOPLogger
import java.lang.reflect.Proxy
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

    "a field typed OrgId looks org-owned" {
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalByOrgId::class) shouldBe "field 'owner' references OrgId"
    }

    "only single references count: a collection or map of org references does not (maintainer, 2026-12-10)" {
        listOf(OalByOrgIds::class, OalByRefList::class, OalByOrgIdMap::class).forEach { cls ->
            withClue("$cls") { OrgAwareEntityLintOnAppStarting.orgOwnershipHint(cls).shouldBeNull() }
        }
    }

    "every org-like name, exactly these, looks org-owned whatever its type" {
        listOf(
            OalN1::class to "org",
            OalN2::class to "orgId",
            OalN3::class to "orgRef",
            OalN4::class to "organisation",
            OalN5::class to "organisationId",
            OalN6::class to "organization",
            OalN7::class to "organizationId",
            OalByName::class to "orgId",
            OalByOtherName::class to "organisation",
        ).forEach { (cls, field) ->
            OrgAwareEntityLintOnAppStarting.orgOwnershipHint(cls) shouldBe
                    "field '$field' is named like an organisation reference"
        }

        OrgAwareEntityLintOnAppStarting.ORG_FIELD_NAMES shouldBe
                setOf("org", "orgId", "orgRef", "organisation", "organisationId", "organization", "organizationId")
    }

    "an OrgAware entity, one without org fields, an abstract and a sealed type are not flagged" {
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalMarked::class).shouldBeNull()
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalPlain::class).shouldBeNull()
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalAbstract::class).shouldBeNull()
        OrgAwareEntityLintOnAppStarting.orgOwnershipHint(OalSealed::class).shouldBeNull()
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

    "a base over OrgAware subtypes is the boot check's (an error there), not this lint's" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(Database.of { listOf(OalDocRepo()) }, findings).report(NOPLogger.NOP_LOGGER)

        findings.warnings.shouldBeEmpty()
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

    "a class that cannot be checked is named, a StackOverflowError included, and the others are still checked" {
        listOf(IllegalStateException("boom"), StackOverflowError()).forEach { failure ->
            val findings = AppStartFindings()
            val database = Database.of { listOf(OalByRefRepo(), OalByNameRepo()) }
            val lint = OrgAwareEntityLintOnAppStarting(database, findings)
            lint.hintOf = {
                if (it == OalByRef::class) throw failure else OrgAwareEntityLintOnAppStarting.orgOwnershipHint(it)
            }

            lint.report(NOPLogger.NOP_LOGGER)

            withClue("$failure") {
                findings.errors.shouldBeEmpty()
                findings.warnings.map { it.message.substringBefore(" looks") } shouldBe listOf(
                    "could not check entity 'OalByRef' (${failure::class.simpleName}), see the log",
                    "Entity 'OalByName' (repository 'oal_by_name')",
                )
            }
        }
    }

    "a failure outside the per-repository and per-class checks is still one warning" {
        val findings = AppStartFindings()

        // The repository's name is read to describe it, before its own check runs
        OrgAwareEntityLintOnAppStarting(Database.of { listOf(OalNamelessRepo()) }, findings)
            .report(NOPLogger.NOP_LOGGER)

        findings.errors.shouldBeEmpty()
        findings.warnings.map { it.message } shouldBe
                listOf("could not check the entities (IllegalStateException), see the log")
    }

    "without AppStartFindings the warnings go to the log, naming the source once" {
        val logged = mutableListOf<String>()
        val logger = Proxy.newProxyInstance(Logger::class.java.classLoader, arrayOf(Logger::class.java)) { _, m, args ->
            if (m.name == "warn") logged += args[0] as String
            when (m.returnType) {
                Boolean::class.javaPrimitiveType -> true
                String::class.java -> "capturing"
                else -> null
            }
        } as Logger

        OrgAwareEntityLintOnAppStarting(Database.of { listOf(OalByRefRepo(), OalBrokenRepo()) }, null).report(logger)

        logged.map { it.substringBefore(" looks") } shouldBe listOf(
            "${OrgAwareEntityLintOnAppStarting.SOURCE}: could not check repository 'oal_broken' " +
                    "(IllegalStateException), see the log",
            "${OrgAwareEntityLintOnAppStarting.SOURCE}: Entity 'OalByRef' (repository 'oal_by_ref')",
        )
    }

    "without a Database there is nothing to check" {
        val findings = AppStartFindings()

        OrgAwareEntityLintOnAppStarting(null, findings).report(NOPLogger.NOP_LOGGER)

        findings.warnings.shouldBeEmpty()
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

data class OalByRefList(val owners: List<Ref<Organisation>>)

data class OalByOrgIdMap(val owners: Map<String, OrgId>)

data class OalN1(val org: String)

data class OalN2(val orgId: Int)

data class OalN3(val orgRef: String)

data class OalN4(val organisation: String)

data class OalN5(val organisationId: String)

data class OalN6(val organization: String)

data class OalN7(val organizationId: String)

data class OalByName(val orgId: String)

data class OalByOtherName(val organisation: String)

data class OalMarked(override val org: Ref<Organisation>) : OrgAware

data class OalPlain(val name: String)

abstract class OalAbstract(val org: Ref<Organisation>)

sealed class OalSealed(val org: Ref<Organisation>)

sealed interface OalDoc {
    data class OalDocInvoice(override val org: Ref<Organisation>) : OalDoc, OrgAware

    data class OalDocMemo(val text: String) : OalDoc
}

private class OalByRefRepo : OalRepo<OalByRef>("oal_by_ref", kType())

private class OalByRefAgainRepo : OalRepo<OalByRef>("oal_by_ref_again", kType())

private class OalDocRepo : OalRepo<OalDoc>("oal_docs", kType())

private class OalByNameRepo : OalRepo<OalByName>("oal_by_name", kType())

/** Its name cannot be read. */
private class OalNamelessRepo : OalRepo<OalPlain>("x", kType()) {
    override val name: String get() = error("no name")
}

/** Its stored classes cannot be listed. */
private class OalBrokenRepo : OalRepo<OalPlain>("oal_broken", kType()) {
    override fun getAllStoredClasses(): Set<KClass<out OalPlain>> = error("broken")
}

private class OalMarkedRepo : OalRepo<OalMarked>("oal_marked", kType())

private abstract class OalRepo<T : Any>(override open val name: String, override val storedType: TypeRef<T>) : Repository<T> {
    override val connection: String = "default"

    override suspend fun ensureRepository() {}
    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}
