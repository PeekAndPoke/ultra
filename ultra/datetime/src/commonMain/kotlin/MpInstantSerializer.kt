package io.peekandpoke.ultra.datetime

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

object MpInstantSerializer : KSerializer<MpInstant> {

    /** Structured, the shape of [MpDateTimeRawData] that is written, under this serializer's own serial name. */
    override val descriptor: SerialDescriptor =
        SerialDescriptor("MpInstantSerializer", MpDateTimeRawData.serializer().descriptor)

    override fun serialize(encoder: Encoder, value: MpInstant) {
        encoder.encodeSerializableValue(
            serializer = MpDateTimeRawData.serializer(),
            value = MpDateTimeRawData(
                ts = value.toEpochMillis(),
                timezone = "UTC",
                human = value.toIsoString()
            )
        )
    }

    override fun deserialize(decoder: Decoder): MpInstant {
        val v = decoder.decodeSerializableValue(MpDateTimeRawData.serializer())

        return MpInstant.fromEpochMillis(v.ts)
    }
}
