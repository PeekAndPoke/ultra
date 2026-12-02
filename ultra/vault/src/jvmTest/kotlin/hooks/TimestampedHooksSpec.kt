package io.peekandpoke.ultra.vault.hooks

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.datetime.Kronos
import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.reflection.TypeRef
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.New
import io.peekandpoke.ultra.vault.RemoveResult
import io.peekandpoke.ultra.vault.Repository
import io.peekandpoke.ultra.vault.Stored

class TimestampedHooksSpec : StringSpec({

    val now = MpInstant.fromEpochMillis(1_700_000_000_000L)
    val earlier = MpInstant.fromEpochMillis(1_600_000_000_000L)
    val kronos = lazy { Kronos.fixed(now) }

    // TimestampedHook /////////////////////////////////////////////////////////////////////////////

    "TimestampedHook stamps createdAt and updatedAt of a new entity" {
        val hook = TimestampedHook(kronos).onBeforeSave<TsThing>()

        val result = hook.onBeforeSave<TsThing>(TsRepo(), New(TsThing()))

        result.resolve() shouldBe TsThing(createdAt = now, updatedAt = now)
    }

    "TimestampedHook moves only updatedAt of a stored entity" {
        val hook = TimestampedHook(kronos).onBeforeSave<TsThing>()
        val stored = Stored(value = TsThing(createdAt = earlier, updatedAt = earlier), _id = "ts/1")

        val result = hook.onBeforeSave<TsThing>(TsRepo(), stored)

        result.resolve() shouldBe TsThing(createdAt = earlier, updatedAt = now)
        result._id shouldBe "ts/1"
    }

    "TimestampedHook refuses a withTimestamps() that returns another class" {
        val hook = TimestampedHook(kronos).onBeforeSave<Timestamped>()

        val error = shouldThrow<IllegalStateException> {
            hook.onBeforeSave<Timestamped>(AnyTsRepo(), New(TsShapeShifter()))
        }

        error.message shouldContain TsShapeShifter::class.java.name
        error.message shouldContain TsThing::class.java.name
    }

    // TimestampedMillisHook ///////////////////////////////////////////////////////////////////////

    "TimestampedMillisHook stamps createdMs and updatedMs of a new entity" {
        val hook = TimestampedMillisHook(kronos).onBeforeSave<MsThing>()

        val result = hook.onBeforeSave<MsThing>(MsRepo(), New(MsThing()))

        result.resolve() shouldBe MsThing(createdMs = now.toEpochMillis(), updatedMs = now.toEpochMillis())
    }

    "TimestampedMillisHook moves only updatedMs of a stored entity" {
        val hook = TimestampedMillisHook(kronos).onBeforeSave<MsThing>()
        val stored = Stored(
            value = MsThing(createdMs = earlier.toEpochMillis(), updatedMs = earlier.toEpochMillis()),
            _id = "ms/1",
        )

        val result = hook.onBeforeSave<MsThing>(MsRepo(), stored)

        result.resolve() shouldBe MsThing(createdMs = earlier.toEpochMillis(), updatedMs = now.toEpochMillis())
        result._id shouldBe "ms/1"
    }

    "TimestampedMillisHook refuses a withTimestamps() that returns another class" {
        val hook = TimestampedMillisHook(kronos).onBeforeSave<TimestampedMillis>()

        val error = shouldThrow<IllegalStateException> {
            hook.onBeforeSave<TimestampedMillis>(AnyMsRepo(), New(MsShapeShifter()))
        }

        error.message shouldContain MsShapeShifter::class.java.name
        error.message shouldContain MsThing::class.java.name
    }
})

// Test fixtures ///////////////////////////////////////////////////////////////////////////////////

private data class TsThing(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant) = copy(createdAt = instant)
    override fun withUpdatedAt(instant: MpInstant) = copy(updatedAt = instant)
}

/** Breaks the contract: its copies are a [TsThing]. */
private class TsShapeShifter(
    override val createdAt: MpInstant = MpInstant.Epoch,
    override val updatedAt: MpInstant = MpInstant.Epoch,
) : Timestamped {
    override fun withCreatedAt(instant: MpInstant): Timestamped = TsThing(createdAt = instant, updatedAt = updatedAt)
    override fun withUpdatedAt(instant: MpInstant): Timestamped = TsThing(createdAt = createdAt, updatedAt = instant)
}

private data class MsThing(
    override val createdMs: Long = 0L,
    override val updatedMs: Long = 0L,
) : TimestampedMillis {
    override fun withCreatedMs(ms: Long) = copy(createdMs = ms)
    override fun withUpdatedMs(ms: Long) = copy(updatedMs = ms)
}

/** Breaks the contract: its copies are a [MsThing]. */
private class MsShapeShifter(
    override val createdMs: Long = 0L,
    override val updatedMs: Long = 0L,
) : TimestampedMillis {
    override fun withCreatedMs(ms: Long): TimestampedMillis = MsThing(createdMs = ms, updatedMs = updatedMs)
    override fun withUpdatedMs(ms: Long): TimestampedMillis = MsThing(createdMs = createdMs, updatedMs = ms)
}

private abstract class HookTestRepo<T : Any>(
    override val name: String,
    override val storedType: TypeRef<T>,
) : Repository<T> {
    override val connection: String = "default"

    override suspend fun findById(id: String?): Stored<T>? = null
    override suspend fun <X : T> insert(new: New<X>): Stored<X> = error("not implemented")
    override suspend fun <X : T> save(stored: Stored<X>): Stored<X> = error("not implemented")
    override suspend fun remove(idOrKey: String): RemoveResult = RemoveResult.empty
    override suspend fun removeAll(): RemoveResult = RemoveResult.empty
}

private class TsRepo : HookTestRepo<TsThing>(name = "ts", storedType = kType())

private class AnyTsRepo : HookTestRepo<Timestamped>(name = "ts", storedType = kType())

private class MsRepo : HookTestRepo<MsThing>(name = "ms", storedType = kType())

private class AnyMsRepo : HookTestRepo<TimestampedMillis>(name = "ms", storedType = kType())
