package io.peekandpoke.funktor.saas.isolation

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.peekandpoke.funktor.core.broker.TypedRoute
import io.peekandpoke.funktor.core.broker.UriPattern
import io.peekandpoke.funktor.rest.ApiRoute
import io.peekandpoke.funktor.saas.domain.Organisation
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.slumber.Polymorphic
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.Ref
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Storable
import io.peekandpoke.ultra.vault.Stored
import kotlin.reflect.KClass

internal data class BbThing(override val org: Ref<Organisation>) : OrgAware
private data class BbPlain(val text: String)

private data class BbIds(val thingId: String, val otherIds: List<String>)
private data class BbRefBody(val thing: Ref<BbThing>, val note: String)
private data class BbInner(val s: Stored<BbThing>)
private data class BbOuter(val inner: BbInner)
private data class BbLines(val lines: List<Ref<BbThing>>)
private data class BbMap(val things: Map<String, Storable<BbThing>>)
private data class BbPlainRef(val plain: Ref<BbPlain>)
private data class BbNode(val label: String, val next: BbNode?)
private data class BbStar(val any: Ref<*>)
private data class BbBase(val root: Stored<OicRoot>)

private data class BbRefHolder(val r: Ref<BbThing>)
private data class BbStoredListHolder(val l: List<Stored<BbThing>>)
private data class BbGeneric<T : Ref<BbThing>>(val t: T)
private data class BbGenericStored<T>(val s: Stored<T>)
private data class BbStarList(val l: List<*>)

// Reached through the default-type arm only: no child types
internal abstract class BbDefaulted {
    companion object : Polymorphic.Parent {
        override val childTypes: Set<KClass<*>> get() = emptySet()
        override val defaultType: KClass<*> get() = BbDefaultedImpl::class
    }
}

internal data class BbDefaultedImpl(val s: Stored<BbThing>) : BbDefaulted()

private abstract class BbRepo<T : Any>(override val name: String, override val storedType: TypeRef<T>) : Repository<T> {
    override val connection: String = "default"

    override suspend fun ensureRepository() {}
    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

private class BbThingRepo : BbRepo<BbThing>("bb_things", kType())
private class BbPlainRepo : BbRepo<BbPlain>("bb_plains", kType())

private sealed interface BbCmd {
    data class Move(val t: Stored<BbThing>) : BbCmd
    data class Noop(val x: String) : BbCmd
}

class OrgAwareBodyBootCheckSpec : StringSpec({

    val check = OrgAwareBodyBootCheck()

    fun bodyRoute(body: TypeRef<*>, uri: String = "/b") = ApiRoute.WithBody(
        method = HttpMethod.Post,
        route = TypedRoute.Plain(pattern = UriPattern(uri)),
        bodyType = body,
        responseType = kType<Unit>(),
    )

    fun errorsFor(body: TypeRef<*>) = check.validate(bodyRoute(body))

    "a body of plain ids starts" {
        errorsFor(kType<BbIds>()) shouldBe emptyList()
    }

    "a Ref of an OrgAware type in a body refuses the start, with the full message" {
        check.validate(bodyRoute(kType<BbRefBody>(), "/move")) shouldBe listOf(
            "Route 'POST /move': body 'BbRefBody' carries org-owned (OrgAware) entities (thing: Ref<BbThing>), but " +
                    "an entity in a request body is never org-checked: a Ref loads the row its id names, in any " +
                    "collection and any org; a Stored or New is built from the client's JSON. Fix: carry the id (a " +
                    "String) and load it in the handler with ApiMapper.load(repo, id)."
        )
    }

    "nested properties, type arguments and the body's own type arguments are walked" {
        errorsFor(kType<BbOuter>()).single() shouldContain "(inner.s: Stored<BbThing>)"
        errorsFor(kType<BbLines>()).single() shouldContain "(lines[]: Ref<BbThing>)"
        errorsFor(kType<BbMap>()).single() shouldContain "(things[]: Storable<BbThing>)"
        errorsFor(kType<List<New<BbThing>>>()).single() shouldContain
                "body 'List<New<BbThing>>' carries org-owned (OrgAware) entities (body[]: New<BbThing>)"
    }

    "the children of a polymorphic body are walked" {
        errorsFor(kType<BbCmd>()).single() shouldContain "(body(Move).t: Stored<BbThing>)"
    }

    "a base type that can be an OrgAware row counts (the params rule)" {
        errorsFor(kType<BbBase>()).single() shouldContain
                "(root: Stored<OicRoot> (the hierarchy of 'OicRoot' also returns OrgAware OicRootInvoice))"
    }

    "a self-referencing body starts" {
        errorsFor(kType<BbNode>()) shouldBe emptyList()
    }

    "a Ref of a type that is not org-owned counts when any repository returns OrgAware: its id names the collection" {
        withClue("no Database: fail closed") {
            errorsFor(kType<BbPlainRef>()).single() shouldContain "(plain: Ref<BbPlain> (a Ref id names its own " +
                    "collection, and without a Database every collection counts))"
        }
        withClue("an OrgAware repository") {
            OrgAwareBodyBootCheck(Database.of { listOf(BbPlainRepo(), BbThingRepo()) })
                .validate(bodyRoute(kType<BbPlainRef>())).single() shouldContain "(plain: Ref<BbPlain> (a Ref id " +
                    "names its own collection, and repositories 'bb_things' return OrgAware))"
        }
        withClue("no OrgAware repository") {
            OrgAwareBodyBootCheck(Database.of { listOf(BbPlainRepo()) })
                .validate(bodyRoute(kType<BbPlainRef>())) shouldBe emptyList()
        }
    }

    "the value of a New or Stored is walked: its refs are client-chosen too" {
        errorsFor(kType<New<BbRefHolder>>()).single() shouldContain "(r: Ref<BbThing>)"
        errorsFor(kType<Stored<BbStoredListHolder>>()).single() shouldContain "(l[]: Stored<BbThing>)"
    }

    "type parameters are walked through their upper bounds; a generic entity cannot be listed" {
        errorsFor(kType<BbGeneric<Ref<BbThing>>>()).single() shouldContain "t: Ref<BbThing>"
        // The type argument BbThing is walked too: its `org` Ref counts without a Database, a second error
        errorsFor(kType<BbGenericStored<BbThing>>()).last() shouldContain
                "cannot be listed (s: 'Stored<T>' names no entity class)"
    }

    "a star projection on any class cannot be listed" {
        errorsFor(kType<BbStarList>()).single() shouldContain "(l: 'List<*>' has a star projection)"
    }

    "the default type of a polymorphic body is walked" {
        errorsFor(kType<BbDefaulted>()).single() shouldContain "(body(BbDefaultedImpl).s: Stored<BbThing>)"
    }

    "what cannot be listed refuses the start: a star projection, a childTypes cycle" {
        errorsFor(kType<BbStar>()).single() shouldContain
                "what body 'BbStar' can carry cannot be listed (any: 'Ref<*>' names no entity class)"
        errorsFor(kType<OicCycle>()) shouldHaveSize 1
        errorsFor(kType<OicCycle>()).single() shouldContain "StackOverflowError"
    }

    "a route without a body is not checked" {
        val route = ApiRoute.Plain(
            method = HttpMethod.Get,
            route = TypedRoute.Plain(pattern = UriPattern("/plain")),
            responseType = kType<Unit>(),
        )

        check.validate(route) shouldBe emptyList()
    }
})
