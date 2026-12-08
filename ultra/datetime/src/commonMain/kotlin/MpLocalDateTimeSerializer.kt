package io.peekandpoke.ultra.datetime

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

object MpLocalDateTimeSerializer : KSerializer<MpLocalDateTime> {

    /** Structured, the shape of [MpDateTimeRawData] that is written, under this serializer's own serial name. */
    override val descriptor: SerialDescriptor =
        SerialDescriptor("MpLocalDateTimeSerializer", MpDateTimeRawData.serializer().descriptor)

    override fun serialize(encoder: Encoder, value: MpLocalDateTime) {
        encoder.encodeSerializableValue(
            serializer = MpDateTimeRawData.serializer(),
            value = MpDateTimeRawData(
                ts = value.toInstant(MpTimezone.UTC).toEpochMillis(),
                timezone = "UTC",
                human = value.toIsoString()
            )
        )
    }

    override fun deserialize(decoder: Decoder): MpLocalDateTime {
        val v = decoder.decodeSerializableValue(MpDateTimeRawData.serializer())

        val timezone = MpTimezone.of(v.timezone)

        return MpInstant.fromEpochMillis(v.ts).atZone(timezone).datetime
    }
}
