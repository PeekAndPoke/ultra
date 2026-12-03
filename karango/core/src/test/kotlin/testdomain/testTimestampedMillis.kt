package io.peekandpoke.karango.testdomain

import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.Repository.Hooks
import io.peekandpoke.ultra.vault.hooks.TimestampedMillis
import io.peekandpoke.ultra.vault.hooks.TimestampedMillisHook

val Database.testTimestampedMillis get() = getRepository<TestTimestampedMillisRepository>()

class TestTimestampedMillisRepository(
    driver: KarangoDriver,
    timestampedMillis: TimestampedMillisHook,
) : EntityRepository<TestTimestampedMillis>(
    name = "test-timestamped-millis",
    storedType = kType(),
    driver = driver,
    hooks = Hooks.of(timestampedMillis.onBeforeSave()),
)

data class TestTimestampedMillis(
    val name: String,
    override val createdMs: Long = 0L,
    override val updatedMs: Long = 0L,
) : TimestampedMillis {
    override fun withCreatedMs(ms: Long) = copy(createdMs = ms)
    override fun withUpdatedMs(ms: Long) = copy(updatedMs = ms)
}
