package io.peekandpoke.funktor.demo.server

import com.typesafe.config.ConfigFactory
import com.typesafe.config.ConfigParseOptions
import com.typesafe.config.ConfigSyntax
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.peekandpoke.funktor.auth.api.AuthApiFeature
import io.peekandpoke.funktor.auth.api.AuthApiFeature.RealmParam
import io.peekandpoke.funktor.auth.model.AuthRecoverAccountRequest
import io.peekandpoke.funktor.auth.model.RealmId
import io.peekandpoke.funktor.auth.provider.EmailAndPasswordAuth
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.lifecycle.AppStartException
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.messaging.Email
import io.peekandpoke.funktor.messaging.Mailing
import io.peekandpoke.funktor.messaging.MailingDevConfig
import io.peekandpoke.funktor.messaging.MessagingStartCheck
import io.peekandpoke.funktor.messaging.api.EmailBody
import io.peekandpoke.funktor.messaging.api.EmailDestination
import io.peekandpoke.funktor.messaging.api.SentMessageModel
import io.peekandpoke.funktor.messaging.senders.CapturedEmails
import io.peekandpoke.funktor.messaging.storage.SentMessagesStorage
import io.peekandpoke.funktor.testing.AppSpec
import io.peekandpoke.funktor.testing.runQueuedJobsStrictly

/**
 * ULTRA-00124 item 7: the demo's own mail chain, end to end. Every realm mails a reset from the address in the demo
 * config, and the persisted copy keeps no link.
 */
class MessagingDemoTest : AppSpec<FunktorDemoConfig>(testApp) {

    private val config by service(FunktorDemoConfig::class)

    init {
        installAllFixturesBeforeSpec()

        "the committed sender address is the one the realms used before" {
            config.mailing.senderEmail shouldBe "treore@jointhebase.co"
        }

        "the test environment reports that mail is captured, as a warning" {
            apiApp { anonymous { request(HttpMethod.Get, "/") {} } }

            val findings = kontainer.get(AppStartFindings::class)

            findings.warnings shouldContain AppStartFindings.Finding(MessagingStartCheck.SOURCE, MessagingStartCheck.TEST_MODE)
            findings.errors.map { it.source } shouldNotContainSource MessagingStartCheck.SOURCE
        }

        "the committed dev overrides template parses into a MailingDevConfig" {
            // The template used to say `messaging { ignoredDomains }`: config loading ignored both keys, so a developer
            // who copied it got NO dev config at all, and a dev box mailed the real recipients. It is safe by default.
            val template = ConfigFactory.parseResources(
                "config/dev.overrides.conf.tpl",
                ConfigParseOptions.defaults().setSyntax(ConfigSyntax.CONF).setAllowMissing(false),
            )

            val typed = AppConfig.of<FunktorDemoConfig>(template.withFallback(rawTestConfig()).resolve())

            typed.devOverrides?.mailing shouldBe MailingDevConfig(
                disableEmails = true,
                destination = null,
                ignoreDomains = listOf("example.com"),
            )
        }
    }
}

/** A sender address unlike the committed one, so a realm that ignores the config fails. */
private const val REALM_MAIL_SENDER = "realm-mail@funktor-demo.test"

private val realmMailApp = funktorApp<FunktorDemoConfig>(
    kontainers = { config ->
        AppKontainers(createBlueprint(config.copy(mailing = FunktorDemoConfig.MailingConfig(senderEmail = REALM_MAIL_SENDER))))
    },
)

/** ULTRA-00124 item 7: every realm mails a reset from the address in the config, and stores no link. */
class MessagingDemoRealmMailTest : AppSpec<FunktorDemoConfig>(realmMailApp) {

    private val authApi by service(AuthApiFeature::class)
    private val emails by service(CapturedEmails::class)
    private val sentMessages by service(SentMessagesStorage::class)

    init {
        installAllFixturesBeforeSpec()

        listOf(
            "admin-user" to "karsten.john.gerber@googlemail.com",
            "operators" to "karsten.john.gerber@googlemail.com",
            "b2b" to "single@b2b.test",
            "b2b2c" to "single@b2b2c.test",
        ).forEach { (realm, address) ->
            "a password reset in realm '$realm' mails from the configured address, not a literal, and stores no link" {
                emails.clear()
                sentMessages.clear()

                apiApp {
                    anonymous {
                        authApi.authLogin.recoverAccountInitPasswordReset(
                            RealmParam(RealmId(realm)),
                            body = AuthRecoverAccountRequest.InitPasswordReset(
                                provider = EmailAndPasswordAuth.ID,
                                email = address,
                            ),
                        ) {
                            status shouldBe HttpStatusCode.OK
                        }
                    }
                }

                // The request only queues the mail; the worker sends it (ULTRA-00391)
                kontainer.runQueuedJobsStrictly()

                val mail = emails.lastTo(address).shouldNotBeNull()

                mail.source shouldBe REALM_MAIL_SENDER
                mail.destination shouldBe EmailDestination.to(address)
                mail.body.content shouldContain "reset-password"

                val record = sentMessages.findByRefs(setOf(address)).toList().single().resolve()
                record.tags shouldBe setOf("password-reset")

                val stored = record.content as SentMessageModel.Content.EmailContent

                stored.source shouldBe REALM_MAIL_SENDER
                stored.body.content shouldNotContain "reset-password/"
                stored.body.content shouldContain "#anonymized"
            }
        }

    }
}

private infix fun List<String>.shouldNotContainSource(source: String) {
    withClue("errors from $source: $this") { contains(source) shouldBe false }
}

/** The committed test config, resolved the way the app loads it. */
private fun rawTestConfig() = AppConfig.loadFile("config/application.test.conf")

//  Dev without a dev config  /////////////////////////////////////////////////////////////////////////////////////////

/** [testApp] in the dev environment, with the given dev overrides. */
private fun devApp(devOverrides: FunktorDemoConfig.DevOverrides?) = funktorApp<FunktorDemoConfig>(
    kontainers = { config ->
        AppKontainers(
            createBlueprint(
                config.copy(
                    ktor = config.ktor.copy(deployment = KtorConfig.Deployment(environment = "dev")),
                    devOverrides = devOverrides,
                )
            )
        )
    },
)

/** ULTRA-00124 item 1: the demo in dev without its gitignored overrides file does not start, and says why. */
class MessagingDevWithoutOverridesTest : AppSpec<FunktorDemoConfig>(devApp(devOverrides = null)) {
    init {
        "the demo in dev without a dev config does not start, and names the fix" {
            val thrown = shouldThrowAny {
                apiApp { anonymous { request(HttpMethod.Get, "/") {} } }
            }

            val message = generateSequence(thrown) { it.cause }.filterIsInstance<AppStartException>()
                .firstOrNull().shouldNotBeNull().message.shouldNotBeNull()

            message shouldContain "[${MessagingStartCheck.SOURCE}] ${MessagingStartCheck.DEV_WITHOUT_DEV_CONFIG}"
        }
    }
}

/** The demo in dev with its overrides: it starts, and the dev config reaches the chain. */
class MessagingDevWithOverridesTest : AppSpec<FunktorDemoConfig>(
    devApp(FunktorDemoConfig.DevOverrides(mailing = MailingDevConfig(disableEmails = true)))
) {
    init {
        "the demo in dev with a dev config starts, and disableEmails reaches the chain" {
            apiApp { anonymous { request(HttpMethod.Get, "/") {} } }

            kontainer.get(AppStartFindings::class).errors.map { it.source } shouldNotContainSource MessagingStartCheck.SOURCE

            val result = kontainer.get(Mailing::class).send(
                Email(
                    source = "noreply@funktor-demo.io",
                    destination = EmailDestination.to("someone@corp.test"),
                    subject = "dev",
                    body = EmailBody.Text("dev"),
                )
            )

            // disableEmails swaps the provider for the NullEmailSender, so nothing reaches SES
            result.attributes["handledBy"] shouldBe "NullEmailSender"
        }
    }
}
