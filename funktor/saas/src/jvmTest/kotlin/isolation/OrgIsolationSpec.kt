package io.peekandpoke.funktor.saas.isolation

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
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
import io.peekandpoke.ultra.security.user.UserPermissions
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.vault.Ref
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

// getChildren recurses into a childTypes cycle until the stack overflows (internal: reflection reads its companion)
internal abstract class OicCycle {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = setOf(OicCycle::class)
    }
}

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
                    errors.single() shouldContain "(doc (OrgAware subtypes of 'OicDoc': Invoice))"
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
            errors.single() shouldContain
                    "Route 'GET /c/{c}': the subtypes of params 'CycleParams' (c (StackOverflowError)) cannot be listed"
        }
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

    "guard: super-user passes caller-binding for any org" {
        val p = OwnedParams(org = org("acme"), thing = thingIn("acme"))
        guard.guard(p, UserPermissions(isSuperUser = true)) shouldBe GuardVerdict.Pass
    }

    "guard: super-user is STILL subject to org-consistency (foreign-org entity denied)" {
        // Only the ACCESS gate (caller-binding) has a super-user exception; the CONSISTENCY check
        // does not. A super-user addressing org acme with an entity that belongs to globex is an
        // inconsistent request and must be denied, exactly as for a normal caller.
        val p = OwnedParams(org = org("acme"), thing = thingIn("globex"))
        guard.guard(p, UserPermissions(isSuperUser = true)) shouldBe GuardVerdict.DenyAsNotFound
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
