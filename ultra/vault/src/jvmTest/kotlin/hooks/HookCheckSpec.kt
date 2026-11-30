package io.peekandpoke.ultra.vault.hooks

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.kontainer.kontainer
import io.peekandpoke.ultra.log.ultraLogging
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.Stored
import io.peekandpoke.ultra.vault.VaultConfig
import io.peekandpoke.ultra.vault.ultraVault

class HookCheckSpec : StringSpec({

    val timestamped = TimestampedHook(lazy { Kronos.systemUtc })
    val timestampedMillis = TimestampedMillisHook(lazy { Kronos.systemUtc })
    val builtIn = VaultHookMarkers().pairs

    fun check(vararg repos: Repository<*>) = HookCheck.check(repositories = repos.toList(), pairs = builtIn)

    "a marker without its hook is an error naming the repository, the stored type and the hook" {
        val report = check(HcTestRepo("stamped_things", kType<HcStampedThing>(), Hooks.empty()))

        report.errors shouldHaveSize 1
        report.errors[0] shouldContain "'stamped_things'"
        report.errors[0] shouldContain HcStampedThing::class.qualifiedName!!
        report.errors[0] shouldContain "TimestampedHook"
        report.warnings.shouldBeEmpty()
    }

    "an unrelated hook does not count as the marker's hook" {
        val report = check(
            HcTestRepo("stamped_things", kType<HcStampedThing>(), Hooks.of(HcAuditHook<HcStampedThing>()))
        )

        report.errors shouldHaveSize 1
        report.errors[0] shouldContain "TimestampedHook"
    }

    "the TimestampedMillis pair is checked as well" {
        val report = check(HcTestRepo("millis_things", kType<MillisThing>(), Hooks.empty()))

        report.errors shouldHaveSize 1
        report.errors[0] shouldContain "'millis_things'"
        report.errors[0] shouldContain MillisThing::class.qualifiedName!!
        report.errors[0] shouldContain "TimestampedMillisHook"
    }

    "marker and hook both present is clean" {
        val report = check(
            HcTestRepo("stamped_things", kType<HcStampedThing>(), Hooks.of(timestamped.onBeforeSave())),
            HcTestRepo("millis_things", kType<MillisThing>(), Hooks.of(timestampedMillis.onBeforeSave())),
            HcTestRepo("plain_things", kType<PlainThing>(), Hooks.empty()),
        )

        report.errors.shouldBeEmpty()
        report.warnings.shouldBeEmpty()
        report.skipped.shouldBeEmpty()
    }

    "the marker inherited through an interface counts" {
        val report = check(HcTestRepo("via_interface", kType<ViaInterface>(), Hooks.empty()))

        report.errors shouldHaveSize 1
        report.errors[0] shouldContain ViaInterface::class.qualifiedName!!
        report.errors[0] shouldContain "TimestampedHook"
    }

    "the marker inherited through a super class counts" {
        val report = check(HcTestRepo("via_parent", kType<ViaParent>(), Hooks.empty()))

        report.errors shouldHaveSize 1
        report.errors[0] shouldContain ViaParent::class.qualifiedName!!
        report.errors[0] shouldContain "TimestampedHook"
    }

    "a hook without its marker is a warning, not an error" {
        @Suppress("UNCHECKED_CAST")
        val castHook = timestamped.onBeforeSave<HcStampedThing>() as Hooks.Hook<PlainThing>

        val report = check(HcTestRepo("plain_things", kType<PlainThing>(), Hooks.of(castHook)))

        report.errors.shouldBeEmpty()
        report.warnings shouldHaveSize 1
        report.warnings[0] shouldContain "'plain_things'"
        report.warnings[0] shouldContain PlainThing::class.qualifiedName!!
        report.warnings[0] shouldContain "TimestampedHook"
    }

    "a repository that does not expose its hooks is skipped, not failed" {
        val report = check(HcTestRepo("opaque_things", kType<PlainThing>(), hooks = null))

        report.errors.shouldBeEmpty()
        report.warnings.shouldBeEmpty()
        report.skipped shouldHaveSize 1
        report.skipped[0] shouldContain "'opaque_things'"
    }

    "a repository that does not expose its hooks but stores a marker is a warning: the hook cannot be verified" {
        val report = check(HcTestRepo("opaque_stamped", kType<HcStampedThing>(), hooks = null))

        report.errors.shouldBeEmpty()
        report.skipped.shouldBeEmpty()
        report.warnings shouldHaveSize 1
        report.warnings[0] shouldContain "'opaque_stamped'"
        report.warnings[0] shouldContain "${HcStampedThing::class.qualifiedName} (Timestamped)"
        report.warnings[0] shouldContain "does not expose its hooks; cannot verify TimestampedHook"
    }

    "Database.of checks against the pairs vault ships" {
        val database = Database.of { listOf(HcTestRepo("stamped_things", kType<HcStampedThing>(), Hooks.empty())) }

        database.validateHooks().errors shouldHaveSize 1
    }

    "the same pair registered twice gives one error, not two" {
        val database = Database.of(hookMarkers = listOf(VaultHookMarkers(), VaultHookMarkers())) {
            listOf(HcTestRepo("stamped_things", kType<HcStampedThing>(), Hooks.empty()))
        }

        database.validateHooks().errors shouldHaveSize 1
    }

    "a pair registered in the kontainer joins the check, next to the built-in ones" {
        val blueprint = kontainer {
            singleton(Kronos::class) { Kronos.systemUtc }
            ultraLogging()
            ultraVault(VaultConfig())

            singleton(HcAuditHookMarkers::class)
            dynamic(HcAuditedRepo::class)
            dynamic(HcUnstampedRepo::class)
            dynamic(HcAuditedWithHookRepo::class)
        }

        val report = blueprint.create().get(Database::class).validateHooks()

        report.errors shouldHaveSize 2
        report.errors.single { it.contains("'audited'") } shouldContain "AuditHook"
        report.errors.single { it.contains("'unstamped'") } shouldContain "TimestampedHook"
        report.warnings.shouldBeEmpty()
    }

    "a custom hook mounted on a repository without its marker is a warning" {
        val report = HookCheck.check(
            repositories = listOf(HcTestRepo("plain_things", kType<PlainThing>(), Hooks.of(HcAuditHook<PlainThing>()))),
            pairs = HcAuditHookMarkers().pairs,
        )

        report.errors.shouldBeEmpty()
        report.warnings shouldHaveSize 1
        report.warnings[0] shouldContain "AuditHook"
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

internal data class HcStampedThing(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

private data class MillisThing(
    override val createdMs: Long = 0,
    override val updatedMs: Long = 0,
) : TimestampedMillis {
    override fun withCreatedMs(ms: Long) = copy(createdMs = ms)
    override fun withUpdatedMs(ms: Long) = copy(updatedMs = ms)
}

/** Inherits the marker through an interface of its own. */
private interface StampedBase : Timestamped

private data class ViaInterface(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : StampedBase {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

/** Inherits the marker through a super class. */
private abstract class StampedParent : Timestamped

private class ViaParent(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : StampedParent() {
    override fun withCreatedAt(instant: MpInstant) = ViaParent(instant, updatedAt)
    override fun withUpdatedAt(instant: MpInstant) = ViaParent(createdAt, instant)
}

private data class PlainThing(val name: String = "")

/** An app's own marker. */
internal interface HcAudited

internal data class HcAuditedThing(val name: String = "") : HcAudited

/** An app's own hook, as an after-save hook. */
internal class HcAuditHook<T : Any> : Hooks.OnAfterSave<T> {
    override suspend fun <X : T> onAfterSave(repo: Repository<T>, stored: Stored<X>) {}
}

internal class HcAuditHookMarkers : HookMarkers {
    override val pairs = listOf(
        HookMarkerPair(marker = HcAudited::class, hookName = "AuditHook") { it is HcAuditHook<*> }
    )
}

internal open class HcTestRepo<T : Any>(
    override val name: String,
    override val storedType: TypeRef<T>,
    private val hooks: Hooks<T>?,
) : Repository<T> {
    override val connection: String = "default"

    override fun getHooks(): Hooks<T>? = hooks

    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

// Internal, not private: the kontainer constructs these by reflection. One class per repository: it keys them by class.

internal class HcAuditedRepo : HcTestRepo<HcAuditedThing>("audited", kType(), Hooks.empty())

internal class HcUnstampedRepo : HcTestRepo<HcStampedThing>("unstamped", kType(), Hooks.empty())

internal class HcAuditedWithHookRepo : HcTestRepo<HcAuditedThing>("audited_with_hook", kType(), Hooks.of(HcAuditHook()))
