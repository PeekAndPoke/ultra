package io.peekandpoke.ultra.codegen.contributors

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.string.shouldContain
import io.peekandpoke.ultra.codegen.model.TsTypeClaims
import io.peekandpoke.ultra.codegen.model.TypeWalker
import io.peekandpoke.ultra.codegen.ts.TsModelEmitter
import io.peekandpoke.ultra.datetime.MpClosedLocalDateRange
import io.peekandpoke.ultra.datetime.MpInstantRange
import io.peekandpoke.ultra.datetime.MpLocalDateRange
import io.peekandpoke.ultra.datetime.MpLocalTimeSlot
import io.peekandpoke.ultra.datetime.MpZonedDateTimeRange
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * ULTRA-00343 batch B: `from` and `to` of every datetime `Partial` default to null, so the generated TypeScript marks
 * both ends optional (a client may leave a key out) and nullable.
 */
class MpDateTimePartialTsSpec : FreeSpec() {

    private fun emit(type: KType): String {
        val claims = TsTypeClaims().apply { MpDateTimeTsContributor().claimTypes(scopeFor("datetime")) }
        val model = TypeWalker(claims).walk(listOf(TypeWalker.Root(type, "root")))

        return TsModelEmitter(model, header = "").emit()
    }

    init {
        listOf(
            typeOf<MpInstantRange.Partial>() to "MpInstant",
            typeOf<MpZonedDateTimeRange.Partial>() to "MpZonedDateTime",
            typeOf<MpLocalDateRange.Partial>() to "MpLocalDate",
            typeOf<MpClosedLocalDateRange.Partial>() to "MpLocalDate",
            typeOf<MpLocalTimeSlot.Partial>() to "MpLocalTime",
        ).forEach { (type, point) ->
            "$type: from and to are optional and nullable" {
                val out = emit(type)

                out shouldContain "    from: $point.nullable().optional(),\n"
                out shouldContain "    to: $point.nullable().optional(),\n"
            }
        }
    }
}
