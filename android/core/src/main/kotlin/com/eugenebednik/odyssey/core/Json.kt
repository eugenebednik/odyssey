package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/**
 * The one JSON configuration for the wire, matching what OdysseyKit's Codable does:
 * fields this client does not know are ignored, an absent optional is null, and a null is left
 * out of what we send rather than written as `null`.
 */
val OdysseyJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * Accepts both `2026-09-20T15:20:00Z` and the fractional-second form Laravel can emit, and
 * writes the plain form.
 */
object InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(DateTimeFormatter.ISO_INSTANT.format(value))
    }

    override fun deserialize(decoder: Decoder): Instant {
        val text = decoder.decodeString()
        return parseIso8601(text) ?: throw SerializationException("Not an ISO 8601 date: $text")
    }

    fun parseIso8601(text: String): Instant? = try {
        OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
}

/**
 * An enum written as a string on the wire. With a [fallback], a value this client does not
 * know decodes as the fallback instead of failing the whole response: a new status on the
 * server must not break an installed app.
 */
open class WireEnumSerializer<T : Enum<T>>(
    name: String,
    private val values: List<T>,
    private val wire: (T) -> String,
    private val fallback: T? = null,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: T) = encoder.encodeString(wire(value))

    override fun deserialize(decoder: Decoder): T {
        val raw = decoder.decodeString()
        return values.firstOrNull { wire(it) == raw }
            ?: fallback
            ?: throw SerializationException("Unknown value '$raw' for $descriptor")
    }

    fun fromWire(raw: String?): T? = values.firstOrNull { wire(it) == raw }
}
