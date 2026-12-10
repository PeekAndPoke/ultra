package io.peekandpoke.funktor

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.funktor.saas.isolation.OrgAware
import io.peekandpoke.funktor.saas.isolation.OrgAwareEntityLintOnAppStarting
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Ref

//  ULTRA-00094 item 2: an entity that looks org-owned but is not OrgAware is a start WARNING  ////////////////////////

/** Looks org-owned by its field's type. */
data class Oa1Invoice(val org: Ref<Organisation>, val total: Int)

/** Looks org-owned by its field's name. */
data class Oa1Note(val orgId: String, val text: String)

/** Org-owned and marked: no warning. */
data class Oa1Order(override val org: Ref<Organisation>) : OrgAware

class Oa1KaInvoicesRepo(driver: KarangoDriver) : EntityRepository<Oa1Invoice>(
    name = "org_aware_lint_ka_invoices",
    storedType = kType(),
    driver = driver,
)

class Oa1KaOrdersRepo(driver: KarangoDriver) : EntityRepository<Oa1Order>(
    name = "org_aware_lint_ka_orders",
    storedType = kType(),
    driver = driver,
)

class Oa1MoNotesRepo(driver: MonkoDriver) : MonkoRepository<Oa1Note>(
    name = "org_aware_lint_mo_notes",
    storedType = kType(),
    driver = driver,
)

private val oa1App = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(config).extend {
                monko(config = MongoDbConfig.forUnitTests)

                dynamic(Oa1KaInvoicesRepo::class)
                dynamic(Oa1KaOrdersRepo::class)
                dynamic(Oa1MoNotesRepo::class)
            }
        )
    },
)

/** The lint over the repositories of both backends, in a real start. */
class OrgAwareEntityLintE2eSpec : AppSpec<FunktorAllTestConfig>(oa1App) {
    init {
        "the app starts, with one warning per entity that looks org-owned but is not OrgAware, on both backends" {
            testApp(host = "api.funktor.local").anonymous {
                request(HttpMethod.Get, "/") {}
            }

            val findings = kontainer.get(AppStartFindings::class)
            val lint = findings.warnings.filter { it.source == OrgAwareEntityLintOnAppStarting.SOURCE }

            findings.errors.shouldBeEmpty()

            withClue("lint warnings: $lint") {
                lint.filter { "'org_aware_lint_" in it.message } shouldHaveSize 2
                lint.any {
                    "Entity 'Oa1Invoice' (repository 'org_aware_lint_ka_invoices')" in it.message &&
                            "field 'org' references Organisation" in it.message
                } shouldBe true
                lint.any {
                    "Entity 'Oa1Note' (repository 'org_aware_lint_mo_notes')" in it.message &&
                            "field 'orgId' is named like an organisation reference" in it.message
                } shouldBe true
                lint.none { "Oa1Order" in it.message } shouldBe true
            }
        }
    }
}
