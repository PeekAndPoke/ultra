package io.peekandpoke.funktor.saas.isolation

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.broker.TypedRoute
import io.peekandpoke.funktor.core.broker.UriPattern
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.funktor.rest.ApiFeature
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.rest.ApiRoutes
import io.peekandpoke.funktor.rest.GuardVerdict
import io.peekandpoke.funktor.rest.ValidateRoutesOnAppStarting
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.remote.ApiResponse
import io.peekandpoke.ultra.security.user.OrgId
import io.peekandpoke.ultra.security.user.User
import io.peekandpoke.ultra.security.user.UserId
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.security.user.UserRecord
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import kotlin.reflect.KClass

// An org-owned entity + params over it.
private data class OwnedThing(override val org: Ref<Organisation>) : OrgAware
private data class OwnedParams(override val org: Stored<Organisation>, val thing: Stored<OwnedThing>) : OrgAwareParam

// Same entity resolved, but the params FORGET to declare OrgAwareParam — the boot-forced hole.
private data class UnboundParams(val orgRef: Stored<Organisation>, val thing: Stored<OwnedThing>)

// No org-owned entity at all.
private data class PlainParams(val id: String)

// ULTRA-00094 decision 1: a base that is not OrgAware, over a subtype that is (two levels down)
private sealed interface OicDoc {
    sealed interface Billing : OicDoc

    data class Invoice(override val org: Ref<Organisation>) : Billing, OrgAware

    data class Memo(val text: String) : OicDoc
}

// A base whose subtypes are none of them OrgAware
private sealed interface OicNote {
    data class Text(val text: String) : OicNote
}

// A childTypes cycle: Slumber's getChildren refuses it (internal: reflection reads its companion)
internal abstract class OicCycle {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicCycle::class)
    }
}

// Round 3, scenario A: an open intermediate (no companion of its own) under a Parent root
internal abstract class OicRoot {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicRootInvoice::class, OicRootMemo::class)
    }
}

internal abstract class OicRootBilling : OicRoot()

internal data class OicRootInvoice(override val org: Ref<Organisation>) : OicRootBilling(), OrgAware

// Round 3, scenario B: a sibling of the OrgAware type in the same repository
internal data class OicRootMemo(val text: String) : OicRoot()

// A part of a hierarchy kept in a repository of its own: no OrgAware row there
internal sealed class OicPlainPart : OicRoot() {
    data class Note(val text: String) : OicPlainPart()
}

// An OrgAware default type that is not among the childTypes
internal abstract class OicDefaulted {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicDefaultedPlain::class)
        override val defaultType: KClass<*> get() = OicDefaultedOwned::class
    }
}

internal data class OicDefaultedPlain(val text: String) : OicDefaulted()

internal data class OicDefaultedOwned(override val org: Ref<Organisation>) : OicDefaulted(), OrgAware

// Reflection cannot read the companion of a private class: listing fails with an IllegalAccessException
private abstract class OicHidden {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = emptySet()
    }
}

// Round 4: a sealed default over an OrgAware subtype, outside the childTypes
internal abstract class OicDefDoc {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicDefMemo::class)
        override val defaultType: KClass<*> get() = OicLegacy::class
    }
}

internal data class OicDefMemo(val text: String) : OicDefDoc()

internal sealed class OicLegacy : OicDefDoc() {
    data class Invoice(override val org: Ref<Organisation>) : OicLegacy(), OrgAware
}

// A default that names itself: the closure must end
internal abstract class OicSelfDefault {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicSelfDefaultPlain::class)
        override val defaultType: KClass<*> get() = OicSelfDefault::class
    }
}

internal data class OicSelfDefaultPlain(val text: String) : OicSelfDefault()

// Round 4: a non-sealed top whose companion does not list a lower Parent's subtree
internal abstract class OicTop {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicTopPlain::class)
    }
}

internal data class OicTopPlain(val text: String) : OicTop()

internal abstract class OicMid : OicTop() {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicMidOwned::class, OicMidPlain::class)
    }
}

internal data class OicMidOwned(override val org: Ref<Organisation>) : OicMid(), OrgAware

internal data class OicMidPlain(val text: String) : OicMid()

private data class DefDocParams(val d: Stored<OicDefDoc>)
private data class SelfDefaultParams(val d: Stored<OicSelfDefault>)
private data class MidPlainParams(val p: Stored<OicMidPlain>)

private data class BillingParams(val doc: Stored<OicRootBilling>)
private data class MemoParams(val memo: Stored<OicRootMemo>)
private data class PlainPartParams(val note: Stored<OicPlainPart>)
private data class DefaultedParams(val d: Stored<OicDefaulted>)
private data class HiddenParams(val h: Stored<OicHidden>)

private data class DocParams(val doc: Stored<OicDoc>)
private data class DocStorableParams(val doc: Storable<OicDoc>)
private data class OrgDocParams(override val org: Stored<Organisation>, val doc: Stored<OicDoc>) : OrgAwareParam
private data class NoteParams(val note: Stored<OicNote>)
private data class CycleParams(val c: Stored<OicCycle>)

// A hand-written (non-data) params where the loaded entity `w` is a NON-`val` ctor param aliased to
// a differently-named readable property. The guard must still check it — regression guard for the
// round-3→4 narrowing (a ctor-param-NAME filter would have dropped `thing`).
private class AliasedParams(override val org: Stored<Organisation>, w: Stored<OwnedThing>) : OrgAwareParam {
    @Suppress("unused")
    val thing: Stored<OwnedThing> = w
}

private class OicRootRepo : OicRepo<OicRoot>("oic_root", kType())

private class OicPlainPartRepo : OicRepo<OicPlainPart>("oic_plain_part", kType())

private abstract class OicRepo<T : Any>(override val name: String, override val storedType: TypeRef<T>) :
    Repository<T> {
    override val connection: String = "default"

    override suspend fun ensureRepository() {}
    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

class OrgIsolationSpec : StringSpec({

    fun <P : Any> paramRoute(paramsType: TypeRef<P>, pattern: String) =
        ApiRoute.WithParams<P, Unit>(
            method = HttpMethod.Get,
            route = TypedRoute.WithParams(paramsType, UriPattern(pattern)),
            responseType = kType<Unit>(),
            authRules = emptyList(),
        )

    //  OrgIsolationBootCheck  /////////////////////////////////////////////////////////////////////

    "boot: params resolving an OrgAware entity without OrgAwareParam fail with the fix" {
        val route = paramRoute(kType<UnboundParams>(), "/o/{orgRef}/{thing}")

        OrgIsolationBootCheck().validate(route).let { errors ->
            errors.size shouldBe 1
            errors.first() shouldContain "does not implement OrgAwareParam"
            errors.first() shouldContain "thing"
        }
    }

    "boot: params resolving an OrgAware entity WITH OrgAwareParam pass" {
        OrgIsolationBootCheck().validate(paramRoute(kType<OwnedParams>(), "/o/{org}/{thing}")) shouldBe emptyList()
    }

    "boot: params with no org-owned entity are not forced" {
        OrgIsolationBootCheck().validate(paramRoute(kType<PlainParams>(), "/p/{id}")) shouldBe emptyList()
    }

    "boot: a base-typed param over an OrgAware subtype, without OrgAwareParam, fails naming route, param, subtype" {
        listOf(kType<DocParams>(), kType<DocStorableParams>()).forEach { type ->
            OrgIsolationBootCheck().validate(paramRoute(type, "/d/{doc}")).let { errors ->
                withClue("$type: $errors") {
                    errors.size shouldBe 1
                    errors.single() shouldContain "Route 'GET /d/{doc}'"
                    errors.single() shouldContain "(doc (the hierarchy of 'OicDoc' also returns OrgAware Invoice))"
                    errors.single() shouldContain "does not implement OrgAwareParam"
                }
            }
        }
    }

    "boot: a base-typed param over an OrgAware subtype WITH OrgAwareParam passes; one with no OrgAware subtype too" {
        OrgIsolationBootCheck().validate(paramRoute(kType<OrgDocParams>(), "/o/{org}/{doc}")) shouldBe emptyList()
        OrgIsolationBootCheck().validate(paramRoute(kType<NoteParams>(), "/n/{note}")) shouldBe emptyList()
    }

    "boot: a param whose subtypes cannot be listed (childTypes cycle) refuses the start, explained" {
        OrgIsolationBootCheck().validate(paramRoute(kType<CycleParams>(), "/c/{c}")).let { errors ->
            errors.size shouldBe 1
            // Slumber refuses the cycle when it lists the children, before the stack overflows (ULTRA-00340).
            errors.single() shouldContain "Route 'GET /c/{c}': what params 'CycleParams' can resolve cannot be " +
                    "listed (c: IllegalStateException: The childTypes of io.peekandpoke.funktor.saas.isolation." +
                    "OicCycle list io.peekandpoke.funktor.saas.isolation.OicCycle, which is not a proper subclass of it)"
        }
    }

    "boot: any other listing failure refuses the start too, naming the exception, not a cycle" {
        OrgIsolationBootCheck().validate(paramRoute(kType<HiddenParams>(), "/h/{h}")).let { errors ->
            errors.size shouldBe 1
            errors.single() shouldContain "(h: IllegalAccessException: "
            errors.single() shouldNotContain "childTypes lead back"
        }
    }

    // Round 3, MAJOR: the converter loads ANY row of the repository storing X
    "boot: an open intermediate (A) and a sibling (B) of an OrgAware type are refused, by repository and without one" {
        val database = Database.of { listOf(OicRootRepo()) }

        listOf(
            OrgIsolationBootCheck(database) to "repository 'oic_root'",
            OrgIsolationBootCheck() to "the hierarchy of 'OicRoot'",
        ).forEach { (check, source) ->
            listOf(kType<BillingParams>() to "doc", kType<MemoParams>() to "memo").forEach { (type, field) ->
                check.validate(paramRoute(type, "/x/{$field}")).let { errors ->
                    withClue("$source, $type: $errors") {
                        errors.size shouldBe 1
                        errors.single() shouldContain "($field ($source also returns OrgAware OicRootInvoice))"
                    }
                }
            }
        }
    }

    "boot: with a Database the repository decides: a part of a hierarchy kept apart without OrgAware rows passes" {
        val database = Database.of { listOf(OicPlainPartRepo()) }

        OrgIsolationBootCheck(database).validate(paramRoute(kType<PlainPartParams>(), "/n/{note}")) shouldBe
                emptyList()

        withClue("without one the whole hierarchy counts") {
            OrgIsolationBootCheck().validate(paramRoute(kType<PlainPartParams>(), "/n/{note}")) shouldHaveSize 1
        }
    }

    "boot: a default type is closed over its children: a sealed default over an OrgAware subtype counts" {
        OrgIsolationBootCheck().validate(paramRoute(kType<DefDocParams>(), "/d/{d}")).single() shouldContain
                "(d (the hierarchy of 'OicDefDoc' also returns OrgAware Invoice))"
    }

    "boot: a default that names itself ends the closure" {
        OrgIsolationBootCheck().validate(paramRoute(kType<SelfDefaultParams>(), "/d/{d}")) shouldBe emptyList()
    }

    "boot: without a repository every polymorphic ancestor counts, not only the topmost" {
        OrgIsolationBootCheck().validate(paramRoute(kType<MidPlainParams>(), "/m/{p}")).single() shouldContain
                "also returns OrgAware OicMidOwned"

        withClue("with a Database but no repository for the type, the error says so") {
            OrgIsolationBootCheck(Database.of { listOf(OicRootRepo()) })
                .validate(paramRoute(kType<MidPlainParams>(), "/m/{p}")).single().let {
                    it shouldContain "(p (no repository stores 'OicMidPlain'; the hierarchy of "
                    it shouldContain "holds OrgAware OicMidOwned)"
                }
        }
    }

    "boot: an OrgAware default type outside the childTypes counts" {
        OrgIsolationBootCheck().validate(paramRoute(kType<DefaultedParams>(), "/d/{d}")).single() shouldContain
                "(d (the hierarchy of 'OicDefaulted' also returns OrgAware OicDefaultedOwned))"
    }

    "boot: the runner + OrgIsolationBootCheck reports an unbound OrgAware route" {
        // End-to-end composition: a real ValidateRoutesOnAppStarting runner fed the boot check plus a
        // feature whose route resolves an OrgAware entity without OrgAwareParam → a start-up error.
        val group = object : ApiRoutes("bad", authFloor = { authenticated() }) {
            val r = route {
                get<UnboundParams, ApiResponse<String>>("/o/{orgRef}/{thing}").handle { ApiResponse.ok("x") }
            }
        }
        val feature = object : ApiFeature {
            override val name = "bad-feature"
            override val description = "d"
            override fun getRouteGroups() = listOf(group)
        }
        val runner = ValidateRoutesOnAppStarting(
            checks = lazy { listOf(OrgIsolationBootCheck()) },
            features = lazy { listOf(feature) },
            findings = AppStartFindings(),
        )

        runner.validate().joinToString("\n") shouldContain "OrgAwareParam"
    }

    //  OrgIsolationGuard  /////////////////////////////////////////////////////////////////////////

    val guard = OrgIsolationGuard()
    val operatorGuard = OrgIsolationGuard(operatorAccess = SaasOperatorAccess(userType = "Operator"))

    fun caller(permissions: UserPermissions, type: String? = "Tenant") =
        User(record = UserRecord.LoggedIn(userId = UserId("u1"), type = type), permissions = permissions)

    /** A caller of user type "Tenant" with [permissions]. */
    fun OrgIsolationGuard.guard(params: Any, permissions: UserPermissions) = guard(params, caller(permissions))

    fun org(key: String) = Stored(value = Organisation(slug = key, name = key), _id = "organisation/$key", _key = key)

    // The session's selected org is the org's full `_id` — same basis the guard compares on, and
    // what `OrgMemberships.sessionMembershipsOf` produces. A bare `_key` here would not even
    // construct, which is exactly the mismatch OrgId is meant to make impossible.
    fun selected(key: String) = OrgId("organisation/$key")
    fun thingIn(orgKey: String) =
        Stored(value = OwnedThing(org = Ref("organisation/$orgKey") { error("not resolved in test") }), _id = "owned/x", _key = "x")

    "guard: matching selected org + consistent entity → Pass" {
        val p = OwnedParams(org = org("acme"), thing = thingIn("acme"))
        guard.guard(p, UserPermissions(org = selected("acme"))) shouldBe GuardVerdict.Pass
    }

    "guard: caller selected a DIFFERENT org → DenyAsNotFound (caller-binding)" {
        val p = OwnedParams(org = org("acme"), thing = thingIn("acme"))
        // Even a multi-org member: accessibleOrgs lists acme, but the SELECTED org is globex.
        guard.guard(
            p,
            UserPermissions(org = selected("globex"), accessibleOrgs = setOf(selected("acme"), selected("globex"))),
        ) shouldBe GuardVerdict.DenyAsNotFound
    }

    "guard: entity belongs to a foreign org → DenyAsNotFound (org-consistency)" {
        val p = OwnedParams(org = org("acme"), thing = thingIn("globex"))
        guard.guard(p, UserPermissions(org = selected("acme"))) shouldBe GuardVerdict.DenyAsNotFound
    }

    "guard: an operator (super-user of the configured type) passes caller-binding for any org (ULTRA-00044)" {
        val p = OwnedParams(org = org("acme"), thing = thingIn("acme"))
        operatorGuard.guard(p, caller(UserPermissions(isSuperUser = true), type = "Operator")) shouldBe GuardVerdict.Pass
        operatorGuard.guard(
            p,
            caller(UserPermissions(isSuperUser = true, org = selected("globex")), type = "Operator"),
        ) shouldBe GuardVerdict.Pass
    }

    "guard: only an operator crosses orgs; everyone else is bound to the selected org (ULTRA-00044)" {
        val p = OwnedParams(org = org("acme"), thing = thingIn("acme"))

        listOf(
            // a super-user of another user type
            operatorGuard to caller(UserPermissions(isSuperUser = true, org = selected("globex")), type = "Tenant"),
            // a super-user without a user type
            operatorGuard to caller(UserPermissions(isSuperUser = true, org = selected("globex")), type = null),
            // the operator type without super-user rights
            operatorGuard to caller(UserPermissions(org = selected("globex")), type = "Operator"),
            // no operatorAccess configured: not even a super-user of the "operator" type
            guard to caller(UserPermissions(isSuperUser = true, org = selected("globex")), type = "Operator"),
            // no operatorAccess configured, a super-user with no selected org
            guard to caller(UserPermissions(isSuperUser = true)),
        ).forEachIndexed { idx, (g, c) ->
            withClue("case $idx: type ${c.record.type}, ${c.permissions}") {
                g.guard(p, c) shouldBe GuardVerdict.DenyAsNotFound
            }
        }

        // A super-user that is not an operator still works inside its selected org
        guard.guard(p, caller(UserPermissions(isSuperUser = true, org = selected("acme")))) shouldBe GuardVerdict.Pass
    }

    "guard: an operator is STILL subject to org-consistency (foreign-org entity denied)" {
        // Only the ACCESS gate (caller-binding) has an operator exception; the CONSISTENCY check does not.
        val p = OwnedParams(org = org("acme"), thing = thingIn("globex"))
        operatorGuard.guard(
            p,
            caller(UserPermissions(isSuperUser = true), type = "Operator"),
        ) shouldBe GuardVerdict.DenyAsNotFound
    }

    "guard: non-OrgAwareParam params abstain (Pass)" {
        guard.guard(PlainParams("x"), UserPermissions(org = selected("acme"))) shouldBe GuardVerdict.Pass
    }

    "guard: an aliased (non-val ctor) OrgAware entity is still checked — foreign org denied" {
        guard.guard(
            AliasedParams(org = org("acme"), w = thingIn("globex")),
            UserPermissions(org = selected("acme")),
        ) shouldBe GuardVerdict.DenyAsNotFound
    }

    "guard: an aliased consistent entity passes" {
        guard.guard(
            AliasedParams(org = org("acme"), w = thingIn("acme")),
            UserPermissions(org = selected("acme")),
        ) shouldBe GuardVerdict.Pass
    }
})
