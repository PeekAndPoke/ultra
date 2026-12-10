@file:Suppress("MoveVariableDeclarationIntoWhen")

package io.peekandpoke.funktor.rest

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.route
import io.ktor.server.sse.sse
import io.ktor.util.AttributeKey
import io.peekandpoke.funktor.core.broker.convertIncomingParameters
import io.peekandpoke.funktor.core.kontainer
import io.peekandpoke.funktor.core.user
import io.peekandpoke.funktor.rest.auth.AuthRule
import io.peekandpoke.funktor.rest.auth.HideFailureAsNotFound
import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.common.TypedKey
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.user.UserPermissions

/**
 * Two-phase authorization (part 3 of the auth-hardening quartet).
 *
 * Every route is evaluated in two passes AROUND param conversion — because conversion runs
 * `IncomingVaultConverter.findById(...)`, a DB read, and its miss throws `NotFoundException`:
 *
 * 1. **Phase 1 — caller-only rules** ([ApiRoute.phase1Denials]) run FIRST, before any param/body is
 *    read. The mandatory group floor is caller-only, so an unauthorized caller is rejected here with
 *    ZERO entity loads — no pre-auth DB reads, and (crucially) a 401 that is identical whether the
 *    requested id exists or not, closing the 404-vs-401 existence oracle.
 * 2. **Conversion** — params/body materialized. Only reachable by callers who passed phase 1.
 * 3. **Phase 2 — param-dependent rules** ([ApiRoute.checkParamPhase]) run with the resolved params.
 *    A failure of a [HideFailureAsNotFound] rule (the framework consistency / caller-binding rules)
 *    throws the SAME `NotFoundException` a missing entity throws — a byte-identical 404.
 */

/**
 * Carries an [ApiRoute]'s [TypedAttributes] onto the ktor route it was mounted as.
 *
 * `ApiRoute` is a build-time object captured in a handler closure — nothing about it is reachable from
 * an [ApplicationCall]. ktor's own `Route.attributes` is public and lives for the application's
 * lifetime, so one entry there makes the whole bag readable at request time via
 * `(call as? RoutingPipelineCall)?.route?.attributes`.
 *
 * The bag is carried WHOLE under a single key rather than translated entry by entry: funktor's
 * [TypedKey] and ktor's [AttributeKey] are unrelated types with no shared registry, so a per-key
 * mapping would need a translation table. This way every future request-time attribute is free.
 */
val FunktorRouteAttributes = AttributeKey<TypedAttributes>("funktor.route.attributes")

/**
 * Dispatches to the correct handler based on the [ApiRoute] variant (plain, params, body, SSE).
 *
 * Returns the mounted ktor route — the method-selector node that request resolution lands on, and the
 * one carrying [FunktorRouteAttributes]. Returned so a caller (and a test) can assert against the exact
 * node `insightsOptions()` reads, rather than against the subtree it sits in.
 */
fun <RESPONSE> Route.handle(route: ApiRoute<RESPONSE>): Route {
    val mounted = when (route) {
        is ApiRoute.Plain<*> -> handlePlain(route)
        is ApiRoute.WithParams<*, *> -> handleWithParams(route)
        is ApiRoute.WithBody<*, *> -> handleWithBody(route)
        is ApiRoute.WithBodyAndParams<*, *, *> -> handleWithBodyAndParams(route)
        is ApiRoute.Sse<*> -> handleSse(route)
    }

    mounted.attributes.put(FunktorRouteAttributes, route.attributes)

    return mounted
}

/**
 * The gates every HTTP route passes BEFORE any param/body is materialized: the phase-1 caller-only rules (401), then
 * the [passesContentType] gate (415). Returns true when the request may go on; otherwise it has already responded and
 * the caller must stop. No entity is ever loaded for a request rejected here.
 *
 * Every HTTP handler starts here, so a new route kind cannot skip the Content-Type gate by not reading a body.
 */
@PublishedApi
internal suspend fun RoutingContext.passesPreConversionGates(route: ApiRoute<*>, uri: String): Boolean {
    val denials = route.phase1Denials(AuthRule.EstimateCtx.of(call.user))

    if (denials.isNotEmpty()) {
        call.apiRespondUnauthorized<Any?>(route.method, uri, denials)
        return false
    }

    return call.passesContentType()
}

/** Safe methods (GET, HEAD, and OPTIONS so preflights pass): no Content-Type needed. */
private val safeMethods = setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options)

/**
 * Content-Type gate: every request that is not GET, HEAD or OPTIONS must declare `application/json`, with a body or
 * without one, or it gets a 415 and stops (ULTRA-00299).
 *
 * ### Without a body too
 *
 * A bodiless POST is the textbook simple request: `fetch(url, {method: "POST", credentials: "include"})` arrives
 * from any site with no preflight. The gate used to hang on the two body-reading handlers only, so a plain POST
 * route was ungated. Gating on the METHOD covers every route kind; PUT, PATCH and DELETE always preflight anyway, and
 * one rule for every unsafe method is simpler to reason about.
 *
 * ### This is a CSRF control, not a tidiness rule
 *
 * A **simple request** — POST with `text/plain`, `application/x-www-form-urlencoded` or `multipart` — is
 * sent cross-origin by the browser with **no CORS preflight**. CORS then governs only whether the
 * *response* is readable; the side effect has already happened. A JSON API is normally immune by
 * accident, because `application/json` is not a simple content type and therefore always preflights.
 *
 * This one was not immune: the body was received as bytes and parsed as JSON whatever the header said,
 * so `<form enctype="text/plain">` reached a handler. Refusing anything but JSON restores the preflight,
 * which is what makes the CORS allowlist the actual gate.
 *
 * Exposure was limited while every credential is a bearer token — an attacker page cannot set
 * `Authorization`, so such a request arrives anonymous and dies at the floor. It still mattered for
 * `public()` routes with side effects, and it is a landmine for any future ambient credential.
 *
 * Matched explicitly rather than with `ContentType.match`, which treats `* / *` as a match — an absent
 * or wildcard header must be refused, not waved through. Parameters such as `charset` are fine.
 *
 * ### Exactly one header line, and no comma — defence, NOT a demonstrated bypass
 *
 * Raised in review: `ContentType.parse` delegates to `parseHeaderValue(...).last()`, so a comma-joined
 * `text/plain, application/json` would resolve to its LAST entry, while `request.header(...)` returns the
 * FIRST of duplicated header *lines* — two layers disagreeing about which value is authoritative, which
 * in a fail-closed control would be a fail-open.
 *
 * **Unproven, and honestly so.** It could not be reproduced through the test harness: ktor's CLIENT
 * normalises such a value before sending, so the server only ever saw a clean `application/json`
 * (measured). A raw socket or an intermediary that joins duplicate headers might still produce it; that
 * was not tested. RFC 9110 §8.3 makes `Content-Type` a single media type, so a list is malformed
 * regardless — rejecting both shapes costs nothing and removes the disagreement rather than picking a
 * side.
 */
private suspend fun ApplicationCall.passesContentType(): Boolean {

    if (request.httpMethod in safeMethods) return true

    val lines = request.headers.getAll(HttpHeaders.ContentType).orEmpty()

    val declared = lines.singleOrNull()
        ?.takeIf { !it.contains(',') }
        ?.let { runCatching { ContentType.parse(it) }.getOrNull() }

    val isJson = declared != null &&
            declared.contentType.equals("application", ignoreCase = true) &&
            declared.contentSubtype.equals("json", ignoreCase = true)

    if (isJson) return true

    apiRespond(ApiResponse.unsupportedMediaType<Any?>().withError("Expected Content-Type: application/json"))
    return false
}

/**
 * Phase-2 outcome: runs [onGranted] when no param-dependent rule failed; otherwise fails closed. A
 * failed rule marked [HideFailureAsNotFound] throws the same `NotFoundException` a missing entity
 * would — a byte-identical 404 that leaks nothing about existence or ownership. Any other failure
 * responds 401.
 */
/**
 * Runs every registered phase-2 [RouteParamsGuard] (from the request kontainer) against the resolved
 * [params] + [permissions]. Returns true if any guard denies — the caller then throws the shared
 * `NotFoundException` (404, byte-identical to not-found). Guards run only on param-bearing routes;
 * `Unit`/null params abstain. Not a [RoutingContext] extension so the SSE path (a `ServerSSESession`)
 * can reuse it — hence the explicit [call].
 */
private fun deniedByGuards(call: ApplicationCall, params: Any?, permissions: UserPermissions): Boolean {
    if (params == null || params == Unit) return false
    return call.kontainer.getAll(RouteParamsGuard::class).any {
        it.guard(params, permissions) == GuardVerdict.DenyAsNotFound
    }
}

@PublishedApi
internal suspend fun RoutingContext.dispatchPhase2(
    route: ApiRoute<*>,
    uri: String,
    failed: List<AuthRule<*, *>>,
    onGranted: suspend RoutingContext.() -> Unit,
) {
    when {
        failed.isEmpty() -> onGranted()
        failed.any { it is HideFailureAsNotFound } -> throw NotFoundException()
        else -> call.apiRespondUnauthorized<Any?>(route.method, uri, failed)
    }
}

/**
 * Registers a handler for a [ApiRoute.Plain] that returns an ApiResponse
 */
fun <RESPONSE> Route.handlePlain(route: ApiRoute.Plain<RESPONSE>): Route {

    val uri = route.route.pattern.pattern

    return route(uri, route.method) {
        handle {
            // Phase 1 — caller-only rules, then the Content-Type gate
            if (!passesPreConversionGates(route, uri)) return@handle
            // Checks a `{csrf}` in the path (ULTRA-00165); there are no params to convert
            call.convertIncomingParameters(route.route)
            // Phase 2 — param-dependent rules (no params here, but forCall {} rules may exist)
            val ctx: AuthRule.CheckCtx<Unit, Unit> = AuthRule.CheckCtx.plain(call)
            dispatchPhase2(route, uri, route.checkParamPhase(ctx).failedRules) {
                route.handler(this)
            }
        }
    }
}

/**
 * Registers a handler for a [ApiRoute.Plain] that returns a raw response
 */
inline fun <reified RESULT : Any> Route.handle(
    route: ApiRoute.Plain<RESULT>,
    noinline body: suspend RoutingContext.() -> RESULT,
): Route {

    val uri = route.route.pattern.pattern

    return route(uri, route.method) {
        // Same bridge as the dispatching `handle` above — without it a route mounted through this
        // overload silently ignores `noInsights()` and records in full.
        attributes.put(FunktorRouteAttributes, route.attributes)

        handle {
            // Phase 1 — caller-only rules, then the Content-Type gate
            if (!passesPreConversionGates(route, uri)) return@handle
            // Checks a `{csrf}` in the path (ULTRA-00165); there are no params to convert
            call.convertIncomingParameters(route.route)
            // Phase 2 — param-dependent rules
            val ctx: AuthRule.CheckCtx<Unit, Unit> = AuthRule.CheckCtx.plain(call)
            dispatchPhase2(route, uri, route.checkParamPhase(ctx).failedRules) {
                call.respond(body())
            }
        }
    }
}

/**
 * Registers a handler for a [ApiRoute.WithParams]
 */
fun <PARAMS, RESPONSE> Route.handleWithParams(
    route: ApiRoute.WithParams<PARAMS, RESPONSE>,
): Route {

    val uri = route.route.pattern.pattern

    return route(uri, route.method) {
        handle {
            // Phase 1 — caller-only rules, then the Content-Type gate, BEFORE param conversion (no findById yet)
            if (!passesPreConversionGates(route, uri)) return@handle
            // Param conversion — reachable only past the floor
            val params: PARAMS = call.convertIncomingParameters(route.route)
            // Phase 2 — param-dependent rules
            val ctx: AuthRule.CheckCtx<PARAMS, Unit> = AuthRule.CheckCtx.paramsOnly(call = call, params = params)
            dispatchPhase2(route, uri, route.checkParamPhase(ctx).failedRules) {
                if (deniedByGuards(call, params, ctx.permissions)) throw NotFoundException()
                route.handler(this, params)
            }
        }
    }
}

/**
 * Registers a handler for a [ApiRoute.WithBody]
 */
fun <BODY, RESPONSE> Route.handleWithBody(
    route: ApiRoute.WithBody<BODY, RESPONSE>,
): Route {

    val uri = route.route.pattern.pattern

    return route(uri, route.method) {
        handle {
            // Phase 1 — caller-only rules, then the Content-Type gate, BEFORE receiving/deserializing the body
            if (!passesPreConversionGates(route, uri)) return@handle
            // Checks a `{csrf}` in the path (ULTRA-00165); there are no params to convert
            call.convertIncomingParameters(route.route)
            // Receive the request body — reachable only past the floor and the Content-Type gate
            val bodyContent = call.receive<ByteArray>()
            // Awake the request body
            @Suppress("UNCHECKED_CAST")
            val bodyAwoken = restCodec
                .deserialize(route.bodyType.type, String(bodyContent)) as BODY
            // Phase 2 — body-dependent rules
            val ctx: AuthRule.CheckCtx<Unit, BODY> = AuthRule.CheckCtx.bodyOnly(call = call, body = bodyAwoken)
            dispatchPhase2(route, uri, route.checkParamPhase(ctx).failedRules) {
                route.handler(this, bodyAwoken)
            }
        }
    }
}

/**
 * Registers a handler for a [ApiRoute.WithBodyAndParams]
 */
fun <PARAMS, BODY, RESPONSE> Route.handleWithBodyAndParams(
    route: ApiRoute.WithBodyAndParams<PARAMS, BODY, RESPONSE>,
): Route {

    val uri = route.route.pattern.pattern

    return route(uri, route.method) {
        handle {
            // Phase 1 — caller-only rules, then the Content-Type gate, BEFORE param conversion / body receive
            if (!passesPreConversionGates(route, uri)) return@handle
            // Param conversion + body receive — reachable only past the floor
            val params: PARAMS = call.convertIncomingParameters(route.route)
            val bodyContent = call.receive<ByteArray>()
            // Awake the request body
            @Suppress("UNCHECKED_CAST")
            val bodyAwoken = restCodec.deserialize(route.bodyType.type, String(bodyContent)) as BODY
            // Phase 2 — param/body-dependent rules
            val ctx: AuthRule.CheckCtx<PARAMS, BODY> =
                AuthRule.CheckCtx.paramsAndBody(call = call, params = params, body = bodyAwoken)
            dispatchPhase2(route, uri, route.checkParamPhase(ctx).failedRules) {
                if (deniedByGuards(call, params, ctx.permissions)) throw NotFoundException()
                route.handler(this, params, bodyAwoken)
            }
        }
    }
}

/**
 * Registers a handler for a [ApiRoute.Sse] starting a server sse session.
 *
 * Uses the same two-phase logic as the HTTP variants ([ApiRoute.phase1Denials] /
 * [ApiRoute.checkParamPhase]) but inlined, because the SSE session (`this`) is not a
 * [io.ktor.server.routing.RoutingContext] and cannot use the [passesPreConversionGates]/[dispatchPhase2]
 * helpers. NOTE: the 401/404 here are emitted from INSIDE `sse { }`; delivering them cleanly assumes
 * the SSE response is not yet committed. Only funktor-demo installs the ktor SSE plugin today, for two
 * public showcase routes, so a 401/404 delivered from within the session is unexercised; validate it when
 * an SSE route with auth rules is adopted (rejecting before the session opens would be the robust approach).
 */
fun <PARAMS> Route.handleSse(route: ApiRoute.Sse<PARAMS>): Route {

    val uri = route.route.pattern.pattern

    return sse(uri) {
        // SSE session
        val session = this
        // Phase 1 — caller-only rules, BEFORE param conversion
        val denials = route.phase1Denials(AuthRule.EstimateCtx.of(call.user))
        if (denials.isNotEmpty()) {
            call.apiRespondUnauthorized<Unit>(route.method, uri, denials)
            return@sse
        }
        // Param conversion — reachable only past the floor
        val params = call.convertIncomingParameters(route.route)
        // Phase 2 — param-dependent rules
        val ctx: AuthRule.CheckCtx<PARAMS, Unit> = AuthRule.CheckCtx.paramsOnly(call, params)
        val failed = route.checkParamPhase(ctx).failedRules
        when {
            failed.isEmpty() && deniedByGuards(call, params, ctx.permissions) -> throw NotFoundException()
            failed.isEmpty() -> route.handler(session, params)
            failed.any { it is HideFailureAsNotFound } -> throw NotFoundException()
            else -> call.apiRespondUnauthorized<Unit>(route.method, uri, failed)
        }
    }
}
