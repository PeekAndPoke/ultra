package io.peekandpoke.funktor

import io.peekandpoke.funktor.auth.FunktorAuthBuilder
import io.peekandpoke.funktor.auth.emails.AuthMailQueue
import io.peekandpoke.funktor.auth.funktorAuth
import io.peekandpoke.funktor.cluster.FunktorClusterBuilder
import io.peekandpoke.funktor.cluster.funktorCluster
import io.peekandpoke.funktor.core.broker.funktorBroker
import io.peekandpoke.funktor.core.config.AppConfig
import io.peekandpoke.funktor.core.funktorCore
import io.peekandpoke.funktor.core.model.AppInfo
import io.peekandpoke.funktor.core.model.default
import io.peekandpoke.funktor.insights.funktorInsights
import io.peekandpoke.funktor.inspect.introspection.funktorIntrospection
import io.peekandpoke.funktor.logging.FunktorLoggingBuilder
import io.peekandpoke.funktor.logging.funktorLogging
import io.peekandpoke.funktor.messaging.FunktorMessagingBuilder
import io.peekandpoke.funktor.messaging.funktorMessaging
import io.peekandpoke.funktor.rest.FunktorRestBuilder
import io.peekandpoke.funktor.rest.funktorRest
import io.peekandpoke.funktor.saas.FunktorSaasBuilder
import io.peekandpoke.funktor.saas.funktorSaas
import io.peekandpoke.ultra.kontainer.KontainerBuilder
import io.peekandpoke.ultra.kontainer.module

/** All-in-one Funktor kontainer module: registers core, auth, broker, rest, cluster, logging, messaging, and insights. */
val Funktor = module { params: FunktorParams ->
    funktorCore(params.config, params.appInfo)
    funktorAuth(params.auth)
    funktorBroker()
    funktorRest(params.config, params.rest)
    funktorCluster(params.cluster)
    // Auth's pending-account expiry runs as a cluster worker — this module is the one that sees both.
    dynamic(PendingAccountsExpiryWorker::class)
    // Auth mails as background jobs, off the request path (ULTRA-00391); also the AuthMailQueue funktor-auth uses
    dynamic(AuthMailJobHandler::class)
    dynamic(AuthMailQueue::class, AuthMailJobQueue::class)
    dynamic(AuthMailJobsStartCheck::class)
    funktorLogging(params.logging)
    funktorMessaging(params.config, params.messaging)
    funktorSaas(params.saas)
    funktorInsights()
    funktorIntrospection()
}

/** Convenience function for registering the full Funktor stack with config and builder lambdas. */
fun KontainerBuilder.funktor(
    config: AppConfig,
    appInfo: AppInfo = AppInfo.default(),
    rest: FunktorRestBuilder.() -> Unit = {},
    logging: FunktorLoggingBuilder.() -> Unit = {},
    cluster: FunktorClusterBuilder.() -> Unit = {},
    messaging: FunktorMessagingBuilder.() -> Unit = {},
    saas: FunktorSaasBuilder.() -> Unit = {},
    auth: FunktorAuthBuilder.() -> Unit = {},
) = module(
    Funktor,
    FunktorParams(
        appInfo = appInfo,
        config = config,
        rest = rest,
        logging = logging,
        cluster = cluster,
        messaging = messaging,
        saas = saas,
        auth = auth,
    )
)

/** Parameters bundle for the all-in-one [Funktor] module. */
@ConsistentCopyVisibility
data class FunktorParams internal constructor(
    val config: AppConfig,
    val appInfo: AppInfo,
    val rest: FunktorRestBuilder.() -> Unit,
    val logging: FunktorLoggingBuilder.() -> Unit,
    val cluster: FunktorClusterBuilder.() -> Unit,
    val messaging: FunktorMessagingBuilder.() -> Unit,
    val saas: FunktorSaasBuilder.() -> Unit,
    val auth: FunktorAuthBuilder.() -> Unit,
)
