package io.peekandpoke.funktor.demo.server

import io.peekandpoke.ultra.common.model.Redacted
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.config.funktor.FunktorConfig
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.messaging.MailingDevConfig
import io.peekandpoke.funktor.messaging.senders.aws.AwsSesConfig
import io.peekandpoke.funktor.messaging.senders.sendgrid.SendgridConfig
import io.peekandpoke.karango.config.ArangoDbConfig
import io.peekandpoke.monko.MongoDbConfig

data class FunktorDemoConfig(
    override val ktor: KtorConfig,
    override val funktor: FunktorConfig = FunktorConfig(),
    override val keys: Map<String, Redacted<String>> = emptyMap(),
    val arangodb: ArangoDbConfig,
    val mongodb: MongoDbConfig,
    val api: ApiConfig,
    val aws: AwsConfig,
    val sendgrid: SendgridConfig,
    val mailing: MailingConfig,
    val devOverrides: DevOverrides? = null,
) : AppConfig {

    data class DevOverrides(
        val mailing: MailingDevConfig? = null,
    )

    /** The identity the auth realms send their mail from. */
    data class MailingConfig(
        val senderEmail: String,
    )

    data class ApiConfig(
        val baseUrl: String,
    )

    data class AwsConfig(
        val ses: AwsSesConfig,
    )
}
