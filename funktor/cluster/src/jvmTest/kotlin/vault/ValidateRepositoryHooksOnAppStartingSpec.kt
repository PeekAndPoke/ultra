package io.peekandpoke.funktor.cluster.vault

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.funktor.core.lifecycle.AppStartFindings
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.hooks.HookMarkerPair
import io.peekandpoke.ultra.vault.hooks.HookMarkers
import org.slf4j.helpers.NOPLogger

class ValidateRepositoryHooksOnAppStartingSpec : StringSpec({

    fun findingsOf(database: Database) = AppStartFindings().also {
        ValidateRepositoryHooksOnAppStarting(database, it).validate(NOPLogger.NOP_LOGGER)
    }

    "a check that cannot run is an error (fail closed)" {
        val findings = findingsOf(Database.of(hookMarkers = listOf(ThrowingHookMarkers())) { listOf(VrhThingsRepo()) })

        findings.errors shouldBe listOf(
            AppStartFindings.Finding(
                source = ValidateRepositoryHooksOnAppStarting.SOURCE,
                message = "The check could not run (IllegalStateException), see the log",
            )
        )
    }

    "an error found by the check is reported" {
        val findings = findingsOf(Database.of(hookMarkers = listOf(VrhMarkers())) { listOf(VrhThingsRepo()) })

        findings.errors.single().message shouldContain "VrhHook"
    }

    "a clean check reports nothing" {
        val findings = findingsOf(Database.of(hookMarkers = listOf(VrhMarkers())) { listOf(VrhPlainRepo()) })

        findings.errors.shouldBeEmpty()
        findings.warnings.shouldBeEmpty()
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private interface VrhMarker

private data class VrhThing(val name: String = "") : VrhMarker

private data class VrhPlain(val name: String = "")

/** Some hook, so the check has something to look at. */
private class VrhOtherHook<T : Any> : Hooks.OnAfterSave<T> {
    override suspend fun <X : T> onAfterSave(repo: Repository<T>, stored: Stored<X>) {}
}

private class VrhMarkers : HookMarkers {
    override val pairs = listOf(HookMarkerPair(marker = VrhMarker::class, hookName = "VrhHook") { false })
}

/** A contributor whose hook test breaks. */
private class ThrowingHookMarkers : HookMarkers {
    override val pairs = listOf(
        HookMarkerPair(marker = VrhMarker::class, hookName = "VrhHook") { error("broken isHook") }
    )
}

private abstract class VrhRepo<T : Any>(
    override val name: String,
    override val storedType: TypeRef<T>,
) : Repository<T> {
    override val connection: String = "default"

    override fun getHooks(): Hooks<T> = Hooks.of(VrhOtherHook())

    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

private class VrhThingsRepo : VrhRepo<VrhThing>("vrh_things", kType())

private class VrhPlainRepo : VrhRepo<VrhPlain>("vrh_plain", kType())
