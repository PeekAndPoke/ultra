package io.peekandpoke.funktor

import io.ktor.server.plugins.NotFoundException
import io.peekandpoke.funktor.core.AppKontainers
import io.peekandpoke.funktor.core.config.ktor.KtorConfig
import io.peekandpoke.funktor.core.funktorApp
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.core.model.InsightsConfig
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.monko.MongoDbConfig
import io.peekandpoke.monko.MonkoDriver
import io.peekandpoke.monko.MonkoIndexBuilder
import io.peekandpoke.monko.MonkoRepository
import io.peekandpoke.monko.lang.property
import io.peekandpoke.monko.monko
import io.peekandpoke.ultra.common.HasClientMessage
import io.peekandpoke.ultra.log.LogAppender
import io.peekandpoke.ultra.log.LogEvent
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.vault.New
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

//  ULTRA-00053 / ULTRA-00055: what an error answer discloses, probed through real routes  /////////////////////////////

/** What the probe stores: one string, the secret. */
data class Ed0Thing(val email: String)

class Ed0KaThingsRepo(driver: KarangoDriver) : EntityRepository<Ed0Thing>(
    name = "error_disclosure_ka_things",
    storedType = kType(),
    driver = driver,
)

/** A unique index over a value, so a second insert of the same email fails in the driver. */
class Ed0MoThingsRepo(driver: MonkoDriver) : MonkoRepository<Ed0Thing>(
    name = "error_disclosure_mo_things",
    storedType = kType(),
    driver = driver,
) {
    override fun MonkoIndexBuilder<Ed0Thing>.buildIndexes() {
        uniqueIndex { field { it.property<String>("email") } }
    }
}

/** Every line the app logs, as a console appender writes it. */
class Ed0CapturingAppender : LogAppender {
    val lines = CopyOnWriteArrayList<String>()

    override suspend fun append(event: LogEvent) {
        lines.add(LogAppender.format(event))
    }
}

/** Declares a client-safe text; its message is internal. */
class Ed0DeclaredException : RuntimeException(Ed0Api.INTERNAL_TEXT), HasClientMessage {
    override val clientMessage = Ed0Api.DECLARED_TEXT
}

enum class Ed0Backend { KARANGO, MONKO }

data class Ed0TimeParams(val at: LocalTime)

data class Ed0BackendParams(val backend: Ed0Backend)

/** An app body type whose `require` quotes the caller's value, as app code does. */
data class Ed0EchoBody(val code: String) {
    init {
        require(code.length < 5) { "Code '$code' is too long" }
    }
}

/** An app body type whose `init` has a bug: a server error, never the client's (ULTRA-00340 FW1-M1). */
data class Ed0BuggyBody(val code: String) {
    init {
        throw NullPointerException(Ed0Api.INTERNAL_TEXT)
    }
}

/** A polymorphic body whose children have no @SerialName: their identifiers are qualified class names. */
sealed interface Ed0Shape {
    data class Circle(val r: Int) : Ed0Shape

    data class Square(val s: Int) : Ed0Shape
}

data class Ed0ShapeBody(val shape: Ed0Shape)

/** Public on purpose: an anonymous caller reaches every failure. */
class Ed0Api : ApiRoutes("error-disclosure-e2e", authFloor = { public() }) {

    companion object {
        /** Seeded per JVM, so a value from an earlier run can never make a leak check pass by accident. */
        val secret: String = "ed0-secret-${UUID.randomUUID()}"

        /** What exception messages in this stack carry: a query, a path, class names, and a stored value. */
        val INTERNAL_TEXT = "Error while querying: FOR d IN error_disclosure_things FILTER d.email == '$secret' " +
                "RETURN d; file /var/lib/ed0/data.db; class java.lang.Object, io.peekandpoke.ed0.Thing"

        const val DECLARED_TEXT = "The probe could not be completed"

        const val INTERNAL_URI = "/_/e2e/errors/internal"
        const val DECLARED_URI = "/_/e2e/errors/declared"
        const val TIME_URI = "/_/e2e/errors/time/{at}"
        const val DB_URI = "/_/e2e/errors/db/{backend}"
        const val NOT_FOUND_URI = "/_/e2e/errors/not-found"
        const val BODY_URI = "/_/e2e/errors/body"
        const val BUGGY_BODY_URI = "/_/e2e/errors/buggy-body"
        const val SHAPE_BODY_URI = "/_/e2e/errors/shape-body"
    }

    val internal = route {
        get<ApiResponse<String>>(INTERNAL_URI).handle { throw IllegalStateException(INTERNAL_TEXT) }
    }

    val declared = route {
        get<ApiResponse<String>>(DECLARED_URI).handle { throw Ed0DeclaredException() }
    }

    val notFound = route {
        get<ApiResponse<String>>(NOT_FOUND_URI).handle { throw NotFoundException(INTERNAL_TEXT) }
    }

    val body = route {
        post<Ed0EchoBody, ApiResponse<String>>(BODY_URI).handle { body -> ApiResponse.ok(body.code) }
    }

    val buggyBody = route {
        post<Ed0BuggyBody, ApiResponse<String>>(BUGGY_BODY_URI).handle { body -> ApiResponse.ok(body.code) }
    }

    val shapeBody = route {
        post<Ed0ShapeBody, ApiResponse<String>>(SHAPE_BODY_URI).handle { body -> ApiResponse.ok(body.shape.toString()) }
    }

    val time = route {
        get<Ed0TimeParams, ApiResponse<String>>(TIME_URI).handle { params -> ApiResponse.ok(params.at.toString()) }
    }

    /** A second insert under the same key (Karango) or the same unique email (Monko): the driver throws. */
    val db = route {
        get<Ed0BackendParams, ApiResponse<String>>(DB_URI).handle { params ->
            val kontainer = call.kontainer

            when (params.backend) {
                Ed0Backend.KARANGO -> kontainer.get(Ed0KaThingsRepo::class).apply {
                    remove(secret)
                    insert(New(_key = secret, value = Ed0Thing(email = secret)))
                    insert(New(_key = secret, value = Ed0Thing(email = secret)))
                }

                Ed0Backend.MONKO -> kontainer.get(Ed0MoThingsRepo::class).apply {
                    ensureIndexes()
                    removeAll()
                    insert(Ed0Thing(email = secret))
                    insert(Ed0Thing(email = secret))
                }
            }

            ApiResponse.ok("the failure did not happen")
        }
    }
}

/** Denies everyone, so a 401 shows what it says of the failed rules. */
class Ed0ForbiddenApi : ApiRoutes("error-disclosure-forbidden-e2e", authFloor = { forbidden() }) {

    companion object {
        const val URI = "/_/e2e/errors/forbidden"
    }

    val forbidden = route {
        get<ApiResponse<String>>(URI).handle { ApiResponse.ok("unreachable") }
    }
}

class Ed0Feature : ApiFeature {
    val api = Ed0Api()
    val forbidden = Ed0ForbiddenApi()
    override val name = "error-disclosure-e2e"
    override val description = "Routes that fail in every way an error answer must not disclose (ULTRA-00053)"
    override fun getRouteGroups() = listOf(api, forbidden)
}

/** funktor-all's test app in [environment], with the probe, both databases and a log capture. */
fun errorDisclosureApp(environment: String) = funktorApp<FunktorAllTestConfig>(
    kontainers = { config ->
        val inEnvironment = config.copy(
            ktor = config.ktor.copy(deployment = KtorConfig.Deployment(environment = environment)),
            // Insights may not run in production; the probe needs none
            funktor = config.funktor.copy(insights = InsightsConfig.Disabled),
        )

        AppKontainers(
            createBlueprint(inEnvironment).extend {
                monko(config = MongoDbConfig.forUnitTests)

                singleton(Ed0Feature::class)
                singleton(Ed0CapturingAppender::class)
                dynamic(Ed0KaThingsRepo::class)
                dynamic(Ed0MoThingsRepo::class)
            }
        )
    },
)
