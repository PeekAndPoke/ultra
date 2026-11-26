package io.peekandpoke.karango.testdomain

import io.peekandpoke.karango.vault.EntityRepository
import io.peekandpoke.karango.vault.KarangoDriver
import io.peekandpoke.ultra.datetime.MpClosedLocalDateRange
import io.peekandpoke.ultra.datetime.MpInstantRange
import io.peekandpoke.ultra.reflection.kType
import io.peekandpoke.ultra.vault.Database
import io.peekandpoke.ultra.vault.Vault

val Database.testOpenRanges get() = getRepository<TestOpenRangesRepository>()

class TestOpenRangesRepository(
    driver: KarangoDriver,
) : EntityRepository<TestOpenRange>(
    name = "test-open-ranges",
    storedType = kType(),
    driver = driver,
)

/** A document with open ranges: a null end of [period] or [days] is no start or no end (ULTRA-00343). */
@Vault
data class TestOpenRange(
    val label: String,
    val period: MpInstantRange.Partial,
    val days: MpClosedLocalDateRange.Partial,
)
