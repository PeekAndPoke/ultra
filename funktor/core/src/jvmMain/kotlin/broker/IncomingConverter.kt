package io.peekandpoke.funktor.core.broker

import io.ktor.http.Parameters
import io.ktor.server.plugins.NotFoundException
import io.peekandpoke.ultra.common.Lookup
import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.security.csrf.CsrfProtection
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.reflect.KType
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.primaryConstructor

/**
 * Converter for incoming url data
 */
class IncomingConverter(
    private val csrfProtection: CsrfProtection,
    private val lookUp: IncomingConverterLookup,
    private val converters: Lookup<IncomingParamConverter>,
) {
    /** Converts to [type]; a non-null [csrfToken] (the `{csrf}` path value) must be valid for the result. */
    suspend fun convert(
        routeParams: Parameters,
        queryParams: Parameters,
        type: TypeRef<*>,
        csrfToken: String? = null,
    ): Any {
        return convert(routeParams, queryParams, type.type, csrfToken)
    }

    /** Converts to [type]; a non-null [csrfToken] (the `{csrf}` path value) must be valid for the result. */
    suspend fun convert(
        routeParams: Parameters,
        queryParams: Parameters,
        type: KType,
        csrfToken: String? = null,
    ): Any {
        return convert(routeParams, queryParams, ReifiedKType(type), csrfToken)
    }

    /** Converts to [type]; a non-null [csrfToken] (the `{csrf}` path value) must be valid for the result. */
    suspend fun convert(
        routeParams: Parameters,
        queryParams: Parameters,
        type: ReifiedKType,
        csrfToken: String? = null,
    ): Any {

        return when (type.cls) {

            // No params, but a `{csrf}` in the path is still checked: the renderer signs it over Unit
            Unit::class, Any::class -> Unit.also { checkCsrf(csrfToken, it) }

            else -> coroutineScope {

                // check if all non optional values are provided
                val callParams = type.ctorParams2Types
                    .map { it to (routeParams[it.first.name!!] ?: queryParams[it.first.name!!]) }
                    .filter { (_, v) -> v is String }
                    .map { (k, v) ->
                        async {
                            try {
                                // Ktor has decoded the value already; decoding it again turns '+' into ' '
                                val converted = convert(v as String, k.second)

                                if (converted == null && !k.first.type.isMarkedNullable) {
                                    throw IllegalArgumentException("Route-Parameter '${k.first.name}' cannot be null")
                                }

                                k.first to converted
                            } catch (e: CouldNotConvertException) {
                                // A 400 names the parameter and the format, never the value (ULTRA-00053)
                                throw CouldNotConvertException.forParameter(k.first.name!!, e)
                            } catch (_: IllegalArgumentException) {
                                // NOTICE: we ignore decoding errors if the parameter is optional
                                if (k.first.isOptional) {
                                    null
                                } else {
                                    throw NotFoundException()
                                }
                            }
                        }
                    }
                    .awaitAll()
                    .filterNotNull()
                    .toMap()

                val result = when (val ctor = type.cls.primaryConstructor) {

                    null -> type.cls.createInstance()

                    else -> ctor.callBy(callParams)
                }

                checkCsrf(csrfToken, result)

                return@coroutineScope result
            }
        }
    }

    /** An invalid `{csrf}` token answers like a route that does not exist: [NotFoundException]. */
    private fun checkCsrf(csrfToken: String?, params: Any) {
        if (csrfToken == null) return

        if (!csrfProtection.validateToken(params.toString(), csrfToken)) {
            throw NotFoundException()
        }
    }

    suspend fun convert(value: String, type: KType): Any? {

        // Get the converter class from the shared lookup
        val converterClass = findConverter(type)
            ?: throw NoConverterFoundException("There is no incoming param converter that can handle the type '$type'")

        return converters.get(converterClass).convert(value, type)
    }

    private fun findConverter(type: KType) = lookUp.getOrPut(type) {
        converters.all().firstOrNull { it.canHandle(type) }?.let { it::class }
    }
}
