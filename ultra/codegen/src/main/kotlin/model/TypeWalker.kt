package io.peekandpoke.ultra.codegen.model

import io.peekandpoke.ultra.common.slumber.Slumber
import io.peekandpoke.ultra.reflection.ReifiedKType
import io.peekandpoke.ultra.reflection.hasAnyAnnotationOnPropertyDefinedOnSuperTypes
import io.peekandpoke.ultra.reflection.hasAnyAnnotationRecursive
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicChildUtil
import io.peekandpoke.ultra.slumber.builtin.polymorphism.PolymorphicParentUtil
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.createType
import kotlin.reflect.full.withNullability

/**
 * Walks the transitive closure of types reachable from a set of roots and turns it into a [TypeModel].
 *
 * Classification mirrors Slumber's own dispatch order, because the generated types must describe what
 * Slumber *writes*, not what Kotlin declares. Where the two could drift, this walker defers to the
 * slumber-side utility (`PolymorphicParentUtil`, `PolymorphicChildUtil`, `DataClassSlumberer`'s field
 * selection) rather than re-deriving the rule.
 *
 * The walk is cycle-safe via a `seen` set, and every reference it emits is a symbolic [TypeId], so a
 * type may be referenced long before (or without ever) being declared.
 */
class TypeWalker(
    private val claims: TsTypeClaims,
) {
    /** A starting point for the walk, with a label used in the "reached via" trail. */
    data class Root(val type: KType, val label: String)

    private data class Pending(val id: TypeId, val path: List<String>)

    private val decls = LinkedHashMap<TypeId, TsTypeDecl>()
    private val usedClaims = LinkedHashMap<String, TsTypeClaim>()
    private val unresolved = mutableListOf<TypeModel.Unresolved>()
    private val longValued = mutableListOf<TypeModel.Reached>()
    private val undetermined = mutableListOf<TypeModel.Undetermined>()
    private val seen = mutableSetOf<TypeId>()
    private val queue = ArrayDeque<Pending>()

    /** Walks from [roots] and returns the resulting model. */
    fun walk(roots: List<Root>): TypeModel {
        val rootRefs = LinkedHashMap<String, TsTypeRef>()

        roots.forEach { root ->
            // Resolving a root registers whatever it references AND yields the root's own reference.
            // The reference is kept: an endpoint's response type is a position, not a declaration, so
            // a client member can only render `z.array(Talk)` from the ref. Deriving it a second time
            // at emit is the obvious alternative and the wrong one — two resolution paths drift, and
            // the emitted schema would stop describing what the walk validated.
            rootRefs[root.label] = resolveRef(root.type, listOf(root.label))
        }

        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            declare(next)
        }

        return TypeModel(
            decls = decls.toMap(),
            usedClaims = usedClaims.toMap(),
            unresolved = unresolved.toList(),
            longValued = longValued.toList(),
            undetermined = undetermined.toList(),
            rootRefs = rootRefs.toMap(),
        )
    }

    /**
     * A reference to [cls] as declared, carrying [type]'s arguments.
     *
     * The declaration is enqueued under a class-keyed id so that `PageOf<Talk>` and `PageOf<Speaker>`
     * produce ONE declaration; the arguments are resolved here and travel on the reference. Resolving
     * them also keeps them reachable — `PageOf<Talk>` must still discover `Talk`.
     */
    private fun namedRef(type: KType, cls: KClass<*>, path: List<String>): TsTypeRef {
        val id = TypeId.declOf(cls, type)

        enqueue(id, path)

        // mapIndexed, NOT mapIndexedNotNull: a star projection has a null type, and DROPPING it would
        // leave the reference with fewer arguments than the declaration has parameters. For a
        // one-parameter generic that emits the bare factory where a schema belongs, which tsc happily
        // accepts (`z.object`'s shape is loose) and which then throws on the first parse. The container
        // branches already record this; the user-generic path did not.
        val args = type.arguments.mapIndexed { index, arg ->
            arg.type?.let { resolveRef(it, path + "<$index>") }
                ?: undeterminable(
                    path = path + "<$index>",
                    reason = "type argument ${index + 1} of '${cls.simpleName}' is a star projection, " +
                            "so the argument type is not knowable",
                )
        }

        return TsTypeRef.Named(id, args)
    }

    /**
     * The arguments to pass to [child] when it is referenced as a variant of [parent].
     *
     * Resolved through the child's own supertype entry for the parent, which is the only place the
     * real mapping exists. `Left<R, L> : Either<L, R>` binds the parent's first parameter to the
     * child's `L`, so the reference must be `Left<R, L>` — passing `[L, R]` positionally silently
     * swaps them.
     *
     * Returns null when the mapping is not a bijection over bare parameters — a child that rebinds
     * (`Batched<U> : Feed<List<U>>`), drops or duplicates one. Those are expressible in Kotlin and not
     * in this model, so the caller reports them rather than guessing.
     */
    private fun variantArgs(
        child: KClass<*>,
        parent: KClass<*>,
        parentParams: List<String>,
    ): List<TsTypeRef>? {
        if (child.typeParameters.isEmpty() && parentParams.isEmpty()) return emptyList()

        val asParent = child.allSupertypes.firstOrNull { it.classifier == parent }
            ?: return null

        if (asParent.arguments.size != parentParams.size) return null

        // childParamName -> the parent parameter it stands for
        val binding = mutableMapOf<String, String>()

        asParent.arguments.forEachIndexed { index, arg ->
            val classifier = arg.type?.classifier

            if (classifier is KTypeParameter) {
                binding[classifier.name] = parentParams[index]
            }
        }

        // A duplicate binding (`Both<A> : Same<A, A>`) is not a bijection either — without this the
        // map silently last-wins and emits `Both<Y>`, which the KDoc above promises not to do.
        if (binding.size != parentParams.size) return null

        // Every one of the child's parameters must be accounted for, or the reference is incomplete.
        return child.typeParameters
            .map { binding[it.name] ?: return null }
            .map { TsTypeRef.TypeParam(it) }
    }

    /**
     * The class viewed through its OWN type parameters, e.g. `PageOf<T>` rather than `PageOf<Talk>`.
     *
     * Reifying against this leaves every parameter as itself, which is exactly what a generic
     * declaration's body needs — `ReifiedKType` substitutes arguments for parameters, so handing it the
     * parameters as the arguments makes that substitution the identity.
     */
    private fun selfType(cls: KClass<*>): KType = cls.createType(
        arguments = cls.typeParameters.map { KTypeProjection.invariant(it.createType()) },
        nullable = false,
    )

    /**
     * Records a position whose type could not be determined and returns `unknown` for it.
     *
     * Returning rather than throwing keeps the walk going, so one run reports EVERY such position
     * instead of the first — the same reason validation collects problems rather than failing fast.
     */
    /**
     * The wire shape [cls] declares via `@Slumber.As`, or `null` when it declares none.
     *
     * Reflective on purpose: the annotation carries `RUNTIME` retention so consumers like this one can
     * read it, and karango/monko read the same annotation through KSP at build time.
     *
     * A type declaring ITSELF is refused rather than followed — it would recurse forever, and it
     * cannot be what anyone meant.
     */
    private fun declaredWireShape(cls: KClass<*>): KType? {
        val declared = cls.annotations.filterIsInstance<Slumber.As>().firstOrNull()?.shape ?: return null

        check(declared != cls) {
            "'${cls.qualifiedName}' declares @Slumber.As(${cls.simpleName}::class) — itself. A wire " +
                    "shape must be a different type, or resolving it never terminates."
        }

        return declared.createType()
    }

    private fun undeterminable(path: List<String>, reason: String): TsTypeRef {
        undetermined.add(TypeModel.Undetermined(path = path, reason = reason))

        return TsTypeRef.TsUnknown
    }

    /** Enqueues [id] for declaration unless it is already known. */
    private fun enqueue(id: TypeId, path: List<String>) {
        if (seen.add(id)) {
            queue.addLast(Pending(id, path))
        }
    }

    /**
     * Turns a Kotlin type into a symbolic reference, enqueuing any named type it reaches.
     *
     * Order matters and mirrors Slumber: a claim wins over everything (a custom codec reshapes the
     * JSON, so the declared structure is irrelevant), then primitives, then collections.
     */
    private fun resolveRef(type: KType, path: List<String>): TsTypeRef {
        // Inside a generic declaration's own body, a parameter stays a parameter: `items: T[]`.
        (type.classifier as? KTypeParameter)?.let { param ->
            val ref: TsTypeRef = TsTypeRef.TypeParam(param.name)

            return if (type.isMarkedNullable) ref.asNullable() else ref
        }

        val cls = type.classifier as? KClass<*>
            ?: return undeterminable(
                path = path,
                reason = "type parameter '$type' was never reified, so its shape is not knowable",
            )

        val nullable = type.isMarkedNullable

        val ref = resolveNonNullRef(type, cls, path)

        return if (nullable) ref.asNullable() else ref
    }

    /**
     * Terminal and container cases, in the SAME ORDER as `BuiltInModule.getSlumberer`.
     *
     * Order is load-bearing there and therefore here: a user value class is resolved before
     * primitives and collections, so a `value class Ids(val v: List<String>)` aliases rather than
     * becoming an array.
     */
    private fun resolveNonNullRef(type: KType, cls: KClass<*>, path: List<String>): TsTypeRef {
        // A claim short-circuits everything below it — a custom codec reshapes the JSON, so the
        // declared structure is irrelevant.
        claims.find(cls)?.let { claim ->
            usedClaims[claim.qualifiedName] = claim

            // Resolve the arguments even though the claim swallows the type: a payload reachable ONLY
            // through a claimed generic would otherwise never be declared and would vanish from the SDK.
            type.arguments.forEachIndexed { index, arg ->
                arg.type?.let { resolveRef(it, path + "<$index>") }
            }

            if (claim.opaque) {
                return TsTypeRef.TsUnknown
            }

            // `TsTypeClaim` has no way to express a PARAMETERISED claim, so a claimed generic would
            // render as a bare name where the claimed TypeScript type needs arguments. Loud rather
            // than wrong: nothing ships a generic claim today, and guessing here would be silent.
            if (cls.typeParameters.isNotEmpty()) {
                return undeterminable(
                    path = path,
                    reason = "'${cls.simpleName}' is claimed by '${claim.claimedBy}' but has type " +
                            "parameters, and a claim cannot carry type arguments",
                )
            }

            return TsTypeRef.Named(TypeId.declOf(cls, type))
        }

        // No claim — but the TYPE ITSELF may declare its wire shape. `@Slumber.As` says "on the wire
        // this IS that", so resolve the declared shape instead of inspecting the class, exactly as a
        // claim would.
        //
        // ORDER MATTERS: a claim still wins. A claim is a downstream override for a type we may not
        // own, and silently preferring the annotation would change output that contributors control.
        //
        // This is NOT purely additive, and the tests said so: a type that is custom-coded, UNCLAIMED
        // and annotated used to fail the codec-parity check and now resolves. That is the point of
        // the annotation — but it means the check's remaining subjects are types with no declared
        // shape: `java.time.*`, `kotlinx.datetime.*`, and anything third-party.
        //
        // NOTE the direction: `@Slumber.As` describes what the SLUMBERER writes. That is the right
        // direction for a response payload, which is what a generated schema parses. It is NOT
        // necessarily right for a request body, which the server AWAKES — `Redacted<T>` emits a
        // placeholder String but awakes from T's own raw shape. See §10 of
        // ULTRA-00170 (slumber as declared wire shape).
        declaredWireShape(cls)?.let { shape ->
            return resolveRef(shape, path)
        }

        // Nothing / Unit -> NullCodec
        if (cls == Unit::class || cls == Nothing::class) {
            return TsTypeRef.TsNull
        }

        // A user value class is checked BEFORE primitives and collections, exactly as Slumber does.
        if (cls.isUserValueClass()) {
            return namedRef(type, cls, path)
        }

        when (cls) {
            // Slumber writes whatever the RUNTIME value happens to be, so nothing about the wire
            // shape follows from the declared type. Loud, with `claims.opaque<Any>()` as the opt-in.
            Any::class -> return undeterminable(
                path = path,
                reason = "'Any' carries no static shape — Slumber serializes the runtime value",
            )

            String::class, Char::class -> return TsTypeRef.TsString

            Boolean::class -> return TsTypeRef.TsBoolean

            Byte::class, Short::class, Int::class, Float::class, Double::class, Number::class ->
                return TsTypeRef.TsNumber

            Long::class -> {
                // Slumber writes a Long as a JSON number, so JSON.parse already truncates above 2^53.
                // Advisory, not an error: the loss is in the wire format, not in this generator.
                longValued.add(TypeModel.Reached(TypeId.of(type), path))
                return TsTypeRef.TsNumber
            }
        }

        // A Map slumbers to a JSON object; JSON keys are always strings whatever the Kotlin key type.
        if (cls.isMapLike()) {
            val value = type.arguments.getOrNull(1)?.type
            return TsTypeRef.RecordOf(
                value = value?.let { resolveRef(it, path + "*") }
                    ?: undeterminable(
                        path = path + "*",
                        reason = "map value type is not knowable — a star projection, or a subclass " +
                                "that fixes its type arguments",
                    )
            )
        }

        // Any Iterable or array slumbers to a JSON array. A primitive array (IntArray) carries no
        // type argument, so its element type comes from the lookup table instead.
        if (cls.isArrayLike()) {
            val item = cls.primitiveArrayElementType() ?: type.arguments.getOrNull(0)?.type

            return TsTypeRef.ArrayOf(
                item = item?.let { resolveRef(it, path + "*") }
                    ?: undeterminable(
                        path = path + "*",
                        reason = "element type is not knowable — a star projection, or a subclass " +
                                "that fixes its type arguments",
                    )
            )
        }

        // Anything else becomes a named reference and gets declared. The declaration is keyed by the
        // CLASS, so every instantiation shares it; the arguments ride on the reference instead.
        return namedRef(type, cls, path)
    }

    /** Classifies [pending] and records the resulting declaration (or an unresolved entry). */
    private fun declare(pending: Pending) {
        val id = pending.id
        val cls = id.cls
        val path = pending.path

        // A claimed type is referenced, never declared — its shape comes from the claim.
        //
        // Recording it in `usedClaims` is what `resolveNonNullRef` does for every ordinary reference.
        // It matters here because union variants are enqueued directly, so a CLAIMED polymorphic child
        // reaches this path without ever passing through `resolveNonNullRef` — and without the entry
        // its import is never emitted and the reference renders as the literal `unknown`.
        claims.find(cls)?.let { claim ->
            usedClaims[claim.qualifiedName] = claim
            return
        }

        // Mirrors the classification order of `BuiltInModule.getSlumberer`.
        when {
            cls.isUserValueClass() -> decls[id] = declareAlias(id, cls, path)

            cls.isEnumClass() -> decls[id] = declareEnum(id, cls)

            PolymorphicParentUtil.isPolymorphicParent(cls) -> decls[id] = declareUnion(id, cls, path)

            // A Kotlin `object` slumbers to an empty map via ObjectInstanceCodec — so it is an object
            // type with no properties. This branch is what makes the very common
            // `sealed class X { object A : X() }` variant work.
            cls.objectInstance != null -> decls[id] = declareSingleton(id, cls)

            cls.isData -> decls[id] = declareObj(id, cls, path)

            // Slumber hands a no-arg-constructor class to DataClassSlumberer even when it is not a
            // data class, so it must be typed the same way here.
            cls.hasNoArgPrimaryCtor() -> decls[id] = declareObj(id, cls, path)

            else -> unresolved.add(
                TypeModel.Unresolved(
                    id = id,
                    path = path,
                    reason = unresolvedReason(cls),
                )
            )
        }
    }

    /** A Kotlin `object`: `ObjectInstanceCodec` writes an empty map, plus any discriminator. */
    private fun declareSingleton(id: TypeId, cls: KClass<*>): TsTypeDecl.Obj = TsTypeDecl.Obj(
        id = id,
        name = TsNames.of(id),
        props = emptyList(),
        discriminator = discriminatorFor(cls),
    )

    private fun declareEnum(id: TypeId, cls: KClass<*>): TsTypeDecl.EnumDecl = TsTypeDecl.EnumDecl(
        id = id,
        name = TsNames.of(id),
        // EnumCodec serializes via Enum.name, so the constant names are the wire values.
        values = cls.java.enumConstants.filterIsInstance<Enum<*>>().map { it.name },
    )

    /** A value class aliases its single underlying property — `ValueClassSlumberer` writes the bare value. */
    private fun declareAlias(id: TypeId, cls: KClass<*>, path: List<String>): TsTypeDecl.Alias {
        val reified = ReifiedKType(selfType(cls))

        val underlying = reified.ctorFields2Types.firstOrNull()?.second

        return TsTypeDecl.Alias(
            id = id,
            name = TsNames.of(id),
            typeParams = cls.typeParameters.map { it.name },
            target = underlying
                ?.let { resolveRef(it, path + "value") }
                ?: undeterminable(
                    path = path + "value",
                    reason = "value class has no readable constructor property to alias",
                ),
        )
    }

    /** A polymorphic parent becomes a discriminated union over its concrete children. */
    private fun declareUnion(id: TypeId, cls: KClass<*>, path: List<String>): TsTypeDecl.Union {
        // The DISCRIMINATOR hops to the root, the CHILDREN do not — and the asymmetry is deliberate.
        //
        // The field name comes from whatever `createParentSlumberer` writes, and that resolves
        // `getParent(cls)` first (`builtin/polymorphism/Polymorphic.kt:122-124`). Skipping the hop made
        // the two halves of one union disagree: variants carried `kind` while the union discriminated
        // on `_type`, which throws at module evaluation.
        //
        // The variant SET is a different question. `createParentSlumberer` builds a wide map because it
        // looks up the runtime class of any value; but a field declared as an intermediate sealed class
        // can only ever hold that class's own subclasses, so widening to the root would emit
        // declarations for types the endpoint cannot return. `createParentAwaker` — the parsing
        // direction, which is what the generated schema performs — keys on `cls` for the same reason.
        val parent = PolymorphicParentUtil.getParent(cls) ?: cls

        val children = PolymorphicParentUtil.getChildren(cls)

        val ownParams = cls.typeParameters.map { it.name }

        val variants = children.map { child ->
            val childId = TypeId.declOf(child, child.createBareType())

            enqueue(childId, path + "<${child.simpleName}>")

            // Bind the child's parameters to the parent's through the child's OWN supertype entry,
            // not positionally. `Left<R, L> : Either<L, R>` is legal Kotlin, and passing the parent's
            // parameters straight through inverts it — emitting a type and schema that agree with each
            // other, satisfy `satisfies`, pass tsc, and then reject every real payload. Arity is
            // neither a necessary nor a sufficient test for that.
            val args = variantArgs(child, cls, ownParams)
                ?: run {
                    undeterminable(
                        path = path + "<${child.simpleName}>",
                        reason = "variant '${child.simpleName}' does not bind its parent's type " +
                                "parameters one-to-one, so the parent's arguments cannot be passed down",
                    )
                    emptyList()
                }

            TsTypeRef.Named(childId, args)
        }

        return TsTypeDecl.Union(
            id = id,
            name = TsNames.of(id),
            discriminatorField = PolymorphicParentUtil.getDiscriminator(parent),
            variants = variants,
            typeParams = ownParams,
        )
    }

    /**
     * A data class becomes an object type.
     *
     * Field selection mirrors `DataClassSlumberer` exactly: constructor properties, plus any property
     * carrying `@Slumber.Field` directly or inherited. The wire name is the property name, unmodified.
     */
    private fun declareObj(id: TypeId, cls: KClass<*>, path: List<String>): TsTypeDecl.Obj {
        // Reify against the class's OWN parameters, so the body keeps `T` instead of substituting an
        // instantiation's argument. This is the whole difference between generic emission and
        // monomorphization.
        val reified = ReifiedKType(selfType(cls))

        val fields = reified.ctorFields2Types
            .plus(
                reified.allPropertiesToTypes.filter { (prop, _) ->
                    prop.hasAnyAnnotationRecursive { it is Slumber.Field } ||
                            prop.hasAnyAnnotationOnPropertyDefinedOnSuperTypes(reified.cls) { it is Slumber.Field }
                }
            )
            .distinctBy { (prop, _) -> prop }

        // A constructor parameter with a default may be omitted: by a client sending this type as a
        // request body, and by kotlinx Json (default settings), which does not write a value equal to
        // its default. Slumber writes every key. Treating it as optional only loosens parsing.
        val optionalNames = reified.ctor?.parameters
            ?.filter { it.isOptional }
            ?.mapNotNull { it.name }
            ?.toSet()
            .orEmpty()

        val props = fields.map { (prop, propType) ->
            TsProp(
                name = prop.name,
                type = resolveRef(propType, path + prop.name),
                optional = prop.name in optionalNames,
            )
        }

        return TsTypeDecl.Obj(
            id = id,
            name = TsNames.of(id),
            props = props,
            discriminator = discriminatorFor(cls),
            typeParams = cls.typeParameters.map { it.name },
        )
    }

    /**
     * The discriminator this class writes, or `null` when it is not a polymorphic child.
     *
     * Mirrors `PolymorphicChildUtil.isPolymorphicChild` / `getIdentifier`, so a class picked up as a
     * child by Slumber gets the same literal here — including the `@SerialName`-only case.
     */
    private fun discriminatorFor(cls: KClass<*>): TsDiscriminator? {
        if (!PolymorphicChildUtil.isPolymorphicChild(cls)) {
            return null
        }

        val parent = PolymorphicParentUtil.getParent(cls) ?: cls

        return TsDiscriminator(
            field = PolymorphicParentUtil.getDiscriminator(parent),
            literal = PolymorphicChildUtil.getIdentifier(cls),
        )
    }

    private fun unresolvedReason(cls: KClass<*>): String = when {
        cls.isValue ->
            "kotlin stdlib value class — Slumber deliberately refuses these (their backing-field form " +
                    "would diverge from kotlinx). Claim it with a dedicated TypeScript mapping."

        cls.java.isInterface ->
            "plain interface — not a data class, enum, value class, polymorphic parent or object"

        cls.isAbstract ->
            "abstract class with no polymorphic marker (not sealed, no Polymorphic.Parent companion)"

        else ->
            "not a data class, enum, value class, polymorphic parent, object, or no-arg-constructor class"
    }
}

/** Convenience overload for walking a single root. */
fun TypeWalker.walk(type: KType, label: String): TypeModel = walk(listOf(TypeWalker.Root(type, label)))

/** Strips nullability, for callers that hold a nullable [KType]. */
internal fun KType.nonNull(): KType = withNullability(false)
