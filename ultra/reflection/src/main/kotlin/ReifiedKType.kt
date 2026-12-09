package io.peekandpoke.ultra.reflection

import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty1
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.full.withNullability
import kotlin.reflect.jvm.isAccessible

/**
 * Creates a reified version of the given [KType]
 *
 * What does that mean? What do you get?
 *
 * - a list [ctorParams2Types] of ctor parameters paired with their fully reified types.
 * - a list [ctorFields2Types] of ctor fields paired with their fully reified types.
 *
 * This is very handy e.g. for serialization and de-serialization.
 *
 * @param type the type to reify; its type arguments supply the concrete types for the type
 *   parameters of [cls].
 */
class ReifiedKType(val type: KType) {

    /**
     * Raw cls of the [type]
     *
     * Throws when the classifier of [type] is not a class, e.g. a type parameter.
     */
    @Suppress("UNCHECKED_CAST")
    val cls = type.classifier as? KClass<Any>
        ?: error("The classifier of [$type] must be a class, but was [${type.classifier}]")

    /**
     * Primary constructor of [cls], or `null` when there is none.
     *
     * Always present for data and value classes.
     */
    val ctor = cls.primaryConstructor

    /**
     * All properties declared in the type and all supertypes, made accessible.
     *
     * See [KClass.memberProperties]
     */
    val allProperties: List<KProperty1<Any, *>> by lazy {
        cls.memberProperties
            .onEach { it.isAccessible = true }
            .toList()
    }

    /**
     * All properties declared in the type and all supertypes associated with their reified types.
     *
     * See [reifyType]
     * See [KClass.memberProperties]
     */
    val allPropertiesToTypes: List<Pair<KProperty1<Any, *>, KType>> by lazy {
        allProperties.map { it to reifyType(it.returnType) }
    }

    /**
     * All properties declared directly in the type, made accessible.
     *
     * See [KClass.declaredMemberProperties]
     */
    val declaredProperties: List<KProperty1<Any, *>> by lazy {
        cls.declaredMemberProperties
            .onEach { it.isAccessible = true }
            .toList()
    }

    /**
     * All properties declared directly in the type associated with their reified types.
     *
     * See [reifyType]
     * See [KClass.declaredMemberProperties]
     */
    val declaredPropertiesToTypes: List<Pair<KProperty1<Any, *>, KType>> by lazy {
        declaredProperties.map { it to reifyType(it.returnType) }
    }

    /**
     * Ctor parameters paired with their reified types, empty when [ctor] is `null`.
     *
     * See [reifyType]
     */
    val ctorParams2Types: List<Pair<KParameter, KType>> by lazy {
        ctor?.parameters
            ?.map { it to reifyType(it.type) }
            ?: emptyList()
    }

    /**
     * The [declaredProperties] backing each ctor parameter, paired with their reified types.
     *
     * Assumes every ctor parameter is declared as a property, as data and value classes guarantee.
     */
    val ctorFields2Types: List<Pair<KProperty1<Any, *>, KType>> by lazy {
        ctorParams2Types.map { (param, type) ->
            val property = declaredProperties.firstOrNull { it.name == param.name }
                ?: error(
                    "Ctor parameter '${param.name}' of [$cls] is not declared as a property"
                )

            property to type
        }
    }

    /**
     * Internal helper for reifying generic types of properties of the class
     *
     * Type parameters are looked up positionally in [cls] and substituted from the arguments of
     * [type]. A parameter without a concrete argument (a star projection, or a parameter of another
     * class) becomes its first upper bound, e.g. `Any?` for a plain `T`. A star projection written
     * in a property type, like `List<*>`, is passed through unchanged.
     *
     * [visiting] holds the parameters whose bound is being reified, so a recursive bound such as
     * `T : Comparable<T>` ends as `Comparable<*>` instead of recursing forever.
     */
    private fun reifyType(subject: KType, visiting: Set<KTypeParameter> = emptySet()): KType =
        when (val classifier = subject.classifier) {

            // Do we have a type parameter here?
            is KTypeParameter -> {
                val resolved = resolveArgument(classifier) ?: reifyBound(classifier, visiting)

                // A nullable use-site stays nullable, even when T substitutes to a non-null type.
                // Losing this makes a `T?` field reject null on deserialization.
                when {
                    subject.isMarkedNullable -> resolved.withNullability(true)
                    else -> resolved
                }
            }

            // Do we have a class?
            is KClass<*> -> {
                // Let's reify all the classes type parameters as well
                classifier.createType(
                    subject.arguments.map { arg ->
                        val argType = arg.type
                        val argClassifier = argType?.classifier

                        when {
                            // KTypeProjection requires variance and type to be null together, so a
                            // star projection must be left alone - giving it a type throws.
                            argType == null -> arg
                            // A parameter met again inside its own bound: cut the cycle with a star.
                            argClassifier is KTypeParameter && argClassifier in visiting &&
                                    resolveArgument(argClassifier) == null -> KTypeProjection.STAR

                            else -> arg.copy(type = reifyType(argType, visiting))
                        }
                    },
                    subject.isMarkedNullable
                )
            }

            // Otherwise we take the type as is
            else -> subject
        }

    /**
     * The concrete argument of [type] for [param], or `null` for a star projection or a parameter
     * that is not one of [cls] (e.g. of an enclosing class).
     */
    private fun resolveArgument(param: KTypeParameter): KType? {
        val index = cls.typeParameters.indexOf(param)

        return type.arguments.getOrNull(index)?.type
    }

    /** The first upper bound of [param], reified; nullable when the bound is. */
    private fun reifyBound(param: KTypeParameter, visiting: Set<KTypeParameter>): KType {
        if (param in visiting) return TypeRef.AnyNull.type

        val bound = param.upperBounds.firstOrNull() ?: return TypeRef.AnyNull.type

        return reifyType(bound, visiting + param)
    }
}
