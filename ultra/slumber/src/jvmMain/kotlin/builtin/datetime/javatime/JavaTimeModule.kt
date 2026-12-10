package io.peekandpoke.ultra.slumber.builtin.datetime.javatime

import io.peekandpoke.ultra.common.TypedAttributes
import io.peekandpoke.ultra.slumber.Awaker
import io.peekandpoke.ultra.slumber.SlumberModule
import io.peekandpoke.ultra.slumber.Slumberer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date
import kotlin.reflect.KClass
import kotlin.reflect.KType

/** SlumberModule for Java Time date/time types. */
object JavaTimeModule : SlumberModule {

    override fun getAwaker(type: KType, attributes: TypedAttributes): Awaker? {
        return when (type.classifier) {
            // Java util
            Date::class ->
                type.wrapIfNonNull(DateAwaker)

            // Java time
            LocalDate::class ->
                type.wrapIfNonNull(LocalDateAwaker)

            LocalDateTime::class ->
                type.wrapIfNonNull(LocalDateTimeAwaker)

            LocalTime::class ->
                type.wrapIfNonNull(LocalTimeAwaker)

            Instant::class ->
                type.wrapIfNonNull(InstantAwaker)

            ZonedDateTime::class ->
                type.wrapIfNonNull(ZonedDateTimeAwaker)

            ZoneId::class ->
                type.wrapIfNonNull(ZoneIdAwaker)

            // The slumberer below takes every ZoneId subtype; ZoneOffset is the only public one (H4).
            ZoneOffset::class ->
                type.wrapIfNonNull(ZoneOffsetAwaker)

            else -> null
        }
    }

    override fun getSlumberer(type: KType, attributes: TypedAttributes): Slumberer? {

        val cls = type.classifier

        @Suppress("IntroduceWhenSubject")
        return when {
            // Java util, with its subclasses java.sql.Date, Time and Timestamp (decision 46, P5A-5)
            cls is KClass<*> && Date::class.java.isAssignableFrom(cls.java) ->
                type.wrapIfNonNull(DateSlumberer)

            // Java time
            cls == LocalDate::class ->
                type.wrapIfNonNull(LocalDateSlumberer)

            cls == LocalDateTime::class ->
                type.wrapIfNonNull(LocalDateTimeSlumberer)

            cls == LocalTime::class ->
                type.wrapIfNonNull(LocalTimeSlumberer)

            cls == Instant::class ->
                type.wrapIfNonNull(InstantSlumberer)

            cls == ZonedDateTime::class ->
                type.wrapIfNonNull(ZonedDateTimeSlumberer)

            cls is KClass<*> && ZoneId::class.java.isAssignableFrom(cls.java) ->
                type.wrapIfNonNull(ZoneIdSlumberer)

            else -> null
        }
    }
}
