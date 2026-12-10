package io.peekandpoke.funktor.rest

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.peekandpoke.funktor.core.broker.OutgoingConverter
import io.peekandpoke.funktor.core.broker.TypedRoute
import io.peekandpoke.funktor.core.broker.UriPattern
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.rest.auth.AuthRule
import io.peekandpoke.funktor.rest.auth.OrAuthRule
import io.peekandpoke.funktor.rest.auth.PublicRule
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.security.user.UserPermissions
import kotlinx.coroutines.runBlocking
import org.slf4j.helpers.NOPLogger
import kotlin.reflect.KClass

/**
 * [ValidateRoutesOnAppStarting] is a thin runner: it feeds every route to every injected
 * [RouteBootCheck] and aggregates the errors. This spec exercises the runner plus the REST checks it
 * ships ([ConverterCompatBootCheck], [AuthChainBootCheck], [UriParamsBootCheck], [RequiredGuardsBootCheck]).
 * `ApiRoutes.addRoute` still
 * rejects a fail-open chain at CONSTRUCTION, so the auth-chain check is a boot backstop.
 */
class ValidateRoutesOnAppStartingSpec : StringSpec({

    fun plainRoute(path: String, authRules: List<AuthRule<Unit, Unit>>) = ApiRoute.Plain(
        method = HttpMethod.Get,
        route = TypedRoute.Plain(pattern = UriPattern(path)),
        responseType = kType<Unit>(),
        authRules = authRules,
    )

    // Group floor is { isSuperUser() }; addRoute prepends it to every added route.
    fun groupWith(vararg routes: ApiRoute<*>): ApiRoutes =
        object : ApiRoutes("test", authFloor = { isSuperUser() }) {
            init {
                routes.forEach { addRoute(it) }
            }
        }

    fun validatorFor(
        group: ApiRoutes,
        converter: OutgoingConverter = OutgoingConverter(emptyList()),
    ): ValidateRoutesOnAppStarting {
        val feature = object : ApiFeature {
            override val name = "test-feature"
            override val description = "test"
            override fun getRouteGroups() = listOf(group)
        }
        return ValidateRoutesOnAppStarting(
            checks = lazy { listOf(ConverterCompatBootCheck(converter), AuthChainBootCheck()) },
            features = lazy { listOf(feature) },
            findings = AppStartFindings(),
        )
    }

    //  addRoute construction gate (unchanged)  ////////////////////////////////////////////////////

    "a route whose own rules bury a constant is rejected at construction (addRoute)" {
        shouldThrow<IllegalStateException> {
            groupWith(
                plainRoute("/bad", listOf(OrAuthRule(listOf(AuthRule.forRole("admin"), PublicRule()))))
            )
        }.message shouldContain "SOLE rule"
    }

    "a route added with no rules of its own still gets the floor (non-empty) and passes" {
        validatorFor(groupWith(plainRoute("/ok", emptyList()))).validate() shouldBe emptyList()
    }

    "a healthy group with a strengthening route passes the boot validator" {
        val group = groupWith(
            plainRoute("/a", emptyList()),
            plainRoute("/b", listOf(AuthRule.forUserType("OperatorUser"))),
        )
        validatorFor(group).validate() shouldBe emptyList()
    }

    //  ConverterCompatBootCheck via the runner  ///////////////////////////////////////////////////

    "the runner reports each converter failure as a start-up error" {
        data class UnhandledParam(val x: String)

        val paramRoute = ApiRoute.WithParams<UnhandledParam, Unit>(
            method = HttpMethod.Get,
            route = TypedRoute.WithParams(kType<UnhandledParam>(), UriPattern("/p/{x}")),
            responseType = kType<Unit>(),
            authRules = listOf(AuthRule.isSuperUser()),
        )

        // OutgoingConverter(emptyList()) can't handle the param
        val feature = object : ApiFeature {
            override val name = "test-feature"
            override val description = "test"
            override fun getRouteGroups() = listOf(groupWith(paramRoute))
        }
        val findings = AppStartFindings()
        val runner = ValidateRoutesOnAppStarting(
            checks = lazy { listOf(ConverterCompatBootCheck(OutgoingConverter(emptyList())), AuthChainBootCheck()) },
            features = lazy { listOf(feature) },
            findings = findings,
        )

        runner.validate().size shouldBe 1

        testApplication {
            application { runBlocking { runner.onAppStarting(this@application) } }
            startApplication()
        }

        findings.errors.single().let {
            it.source shouldBe ValidateRoutesOnAppStarting.SOURCE
            it.message shouldContain "UnhandledParam"
        }
    }

    "a route validation that cannot run is ONE error (fail closed)" {
        val findings = AppStartFindings()

        ValidateRoutesOnAppStarting(
            checks = lazy { listOf(AuthChainBootCheck()) },
            features = lazy { error("x") },
            findings = findings,
        ).report(NOPLogger.NOP_LOGGER)

        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                ValidateRoutesOnAppStarting.SOURCE,
                "Route validation could not run (IllegalStateException), see the log",
            ),
        )
    }

    //  The checks in isolation  ///////////////////////////////////////////////////////////////////

    "AuthChainBootCheck flags a chain that buries a constant (backstop for non-DSL assembly)" {
        // Bypass addRoute: hand-build a route with a fail-open chain the DSL would have rejected.
        val bad = plainRoute("/x", listOf(OrAuthRule(listOf(AuthRule.forRole("admin"), PublicRule()))))
        AuthChainBootCheck().validate(bad).let { errors ->
            errors.size shouldBe 1
            errors.first() shouldContain "SOLE rule"
        }
    }

    "AuthChainBootCheck flags a route with no auth rules at all, which would serve PUBLIC (ULTRA-00059)" {
        // Bypass addRoute: no group, so no floor is prepended
        AuthChainBootCheck().validate(plainRoute("/naked", emptyList())) shouldBe listOf(
            "Route 'GET /naked' has no auth rules even though its group declares a floor — internal invariant " +
                    "violation (the floor must be prepended to every route); a normal ApiRoutes group cannot cause " +
                    "this. Please report it."
        )
    }

    "AuthChainBootCheck passes a healthy chain" {
        AuthChainBootCheck().validate(plainRoute("/x", listOf(AuthRule.isSuperUser()))) shouldBe emptyList()
    }

    //  UriParamsBootCheck (ULTRA-00094 item 1)  ///////////////////////////////////////////////////////////////////

    fun <P> paramsRoute(type: TypeRef<P>, path: String) = ApiRoute.WithParams<P, Unit>(
        method = HttpMethod.Get,
        route = TypedRoute.WithParams(type, UriPattern(path)),
        responseType = kType<Unit>(),
        authRules = emptyList(),
    )

    "a route whose non-optional params miss the pattern is BUILT now; the start check names each missing param" {
        // Built without throwing: the rule moved from construction to start
        val route = paramsRoute(kType<VrMissing>(), "/items/{id}")

        route.typedRoute.missingUriParams() shouldBe listOf("shop", "page")

        UriParamsBootCheck().validate(route) shouldBe listOf(
            "Route 'GET /items/{id}': params 'VrMissing' have 'shop', 'page' neither in the pattern nor optional. " +
                    "Fix: add {shop} to the pattern or give it a default, add {page} to the pattern or give it a " +
                    "default."
        )
    }

    "params in the pattern or optional pass the start check" {
        UriParamsBootCheck().validate(paramsRoute(kType<VrMissing>(), "/s/{shop}/i/{id}/{page}")) shouldBe emptyList()
        UriParamsBootCheck().validate(paramsRoute(kType<VrOptional>(), "/items/{id}")) shouldBe emptyList()
        UriParamsBootCheck().validate(plainRoute("/plain", emptyList())) shouldBe emptyList()
    }

    "the runner lists every bad route" {
        val group = groupWith(paramsRoute(kType<VrMissing>(), "/a/{id}"), paramsRoute(kType<VrMissing>(), "/b/{shop}"))
        val feature = object : ApiFeature {
            override val name = "test-feature"
            override val description = "test"
            override fun getRouteGroups() = listOf(group)
        }

        ValidateRoutesOnAppStarting(
            checks = lazy { listOf(UriParamsBootCheck()) },
            features = lazy { listOf(feature) },
            findings = AppStartFindings(),
        ).validate().map { it.substringBefore(":") } shouldBe listOf("Route 'GET /a/{id}'", "Route 'GET /b/{shop}'")
    }

    //  @RequiresRouteGuard (ULTRA-00094 item 6)  //////////////////////////////////////////////////////////////////

    fun runnerWith(guards: List<RouteParamsGuard>, vararg routes: ApiRoute<*>): ValidateRoutesOnAppStarting {
        val feature = object : ApiFeature {
            override val name = "test-feature"
            override val description = "test"
            override fun getRouteGroups() = listOf(groupWith(*routes))
        }

        return ValidateRoutesOnAppStarting(
            checks = lazy { listOf(RequiredGuardsBootCheck(lazy { guards })) },
            features = lazy { listOf(feature) },
            findings = AppStartFindings(),
        )
    }

    /** The error for one route; the two-route wording is pinned as a literal below. */
    fun uncovered(marker: String, route: String): String =
        "Marker '$marker' (@RequiresRouteGuard) is implemented by the params of 1 route ($route), but no registered " +
                "RouteParamsGuard covers it, so this route would go unchecked. Fix: install the module that registers " +
                "its guard (see the marker's KDoc; for OrgAwareParam: funktorSaas), or declare the marker in your own " +
                "guard's RouteParamsGuard.covers."

    "params implementing a marker that needs a guard fail the start when no registered guard covers it" {
        val route = paramsRoute(kType<VrGuardedParams>(), "/g/{id}")

        listOf(
            emptyList(),
            listOf(VrGuard(covers = emptySet())),
            listOf(VrGuard(covers = setOf(VrOther::class))),
        ).forEach { guards ->
            runnerWith(guards, route).validate() shouldBe listOf(
                uncovered("VrNeedsGuard", "'GET /g/{id}' (params 'VrGuardedParams')")
            )
        }
    }

    "coverage is exact: a guard covering a supertype of the marker does not cover it" {
        val route = paramsRoute(kType<VrGuardedParams>(), "/g/{id}")

        listOf(VrNeedsGuardBase::class, Any::class).forEach { supertype ->
            runnerWith(listOf(VrGuard(covers = setOf(supertype))), route).validate() shouldBe listOf(
                uncovered("VrNeedsGuard", "'GET /g/{id}' (params 'VrGuardedParams')")
            )
        }
    }

    "a guard covering the marker lets the route start; unmarked params need none" {
        val route = paramsRoute(kType<VrGuardedParams>(), "/g/{id}")

        runnerWith(listOf(VrGuard(covers = setOf(VrNeedsGuard::class))), route).validate() shouldBe emptyList()
        runnerWith(emptyList(), paramsRoute(kType<VrOptional>(), "/o/{id}")).validate() shouldBe emptyList()
    }

    "any registered guard may cover the marker, not only the first" {
        val route = paramsRoute(kType<VrGuardedParams>(), "/g/{id}")
        val guards = listOf(VrGuard(covers = setOf(VrOther::class)), VrGuard(covers = setOf(VrNeedsGuard::class)))

        runnerWith(guards, route).validate() shouldBe emptyList()
    }

    "the marker is found through an unannotated intermediate interface and through an abstract base class" {
        val viaInterface = paramsRoute(kType<VrViaInterfaceParams>(), "/i/{id}")
        val viaBase = paramsRoute(kType<VrViaBaseParams>(), "/b/{id}")

        runnerWith(emptyList(), viaInterface, viaBase).validate() shouldBe listOf(
            "Marker 'VrNeedsGuard' (@RequiresRouteGuard) is implemented by the params of 2 routes ('GET /i/{id}' " +
                    "(params 'VrViaInterfaceParams'), 'GET /b/{id}' (params 'VrViaBaseParams')), but no registered " +
                    "RouteParamsGuard covers it, so these routes would go unchecked. Fix: install the module that " +
                    "registers its guard (see the marker's KDoc; for OrgAwareParam: funktorSaas), or declare the " +
                    "marker in your own guard's RouteParamsGuard.covers."
        )

        runnerWith(listOf(VrGuard(covers = setOf(VrNeedsGuard::class))), viaInterface, viaBase)
            .validate() shouldBe emptyList()
    }

    "a params class annotated itself is a marker of its own" {
        val route = paramsRoute(kType<VrSelfMarkedParams>(), "/s/{id}")

        runnerWith(emptyList(), route).validate() shouldBe listOf(
            uncovered("VrSelfMarkedParams", "'GET /s/{id}' (params 'VrSelfMarkedParams')")
        )
        runnerWith(listOf(VrGuard(covers = setOf(VrSelfMarkedParams::class))), route).validate() shouldBe emptyList()
    }

    "a body implementing a marker is refused even when a guard covers the marker: guards never see bodies" {
        val guards = listOf(VrGuard(covers = setOf(VrNeedsGuard::class)))

        val withBody = ApiRoute.WithBody(
            method = HttpMethod.Post,
            route = TypedRoute.Plain(pattern = UriPattern("/body")),
            bodyType = kType<VrMarkedBody>(),
            responseType = kType<Unit>(),
        )
        val withListBody = ApiRoute.WithBodyAndParams<VrOptional, List<VrMarkedBody>, Unit>(
            method = HttpMethod.Put,
            route = TypedRoute.WithParams(kType<VrOptional>(), UriPattern("/list/{id}")),
            bodyType = kType<List<VrMarkedBody>>(),
            responseType = kType<Unit>(),
        )
        val plainBody = ApiRoute.WithBody(
            method = HttpMethod.Post,
            route = TypedRoute.Plain(pattern = UriPattern("/plain-body")),
            bodyType = kType<VrOptional>(),
            responseType = kType<Unit>(),
        )

        runnerWith(guards, withBody, withListBody, plainBody).validate() shouldBe listOf(
            "Route 'POST /body': body 'VrMarkedBody' implements 'VrNeedsGuard' (@RequiresRouteGuard), but markers on " +
                    "a body are never guarded; move it to the params.",
            "Route 'PUT /list/{id}': body 'List<VrMarkedBody>' implements 'VrNeedsGuard' (@RequiresRouteGuard), but " +
                    "markers on a body are never guarded; move it to the params.",
        )
    }

    "a guard that declares nothing covers nothing (the source compatible default)" {
        object : RouteParamsGuard {
            override fun guard(params: Any, permissions: UserPermissions) = GuardVerdict.Pass
        }.covers shouldBe emptySet()
    }
})

data class VrMissing(val id: String, val shop: String, val page: Int)

data class VrOptional(val id: String, val page: Int = 1)

interface VrNeedsGuardBase

@RequiresRouteGuard
interface VrNeedsGuard : VrNeedsGuardBase

interface VrOther

data class VrGuardedParams(val id: String) : VrNeedsGuard

interface VrViaInterface : VrNeedsGuard

data class VrViaInterfaceParams(val id: String) : VrViaInterface

abstract class VrViaBase : VrNeedsGuard

data class VrViaBaseParams(val id: String) : VrViaBase()

@RequiresRouteGuard
data class VrSelfMarkedParams(val id: String)

data class VrMarkedBody(val name: String) : VrNeedsGuard

class VrGuard(override val covers: Set<KClass<*>>) : RouteParamsGuard {
    override fun guard(params: Any, permissions: UserPermissions) = GuardVerdict.Pass
}
