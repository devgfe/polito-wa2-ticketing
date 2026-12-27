package it.polito.wa2.payments.common.service

import tools.jackson.databind.JsonNode
import java.time.Instant
import java.util.UUID

data class Envelope(
    val messageId: UUID,
    val type: String,
    val version: Int,
    val occurredAt: Instant,
    val correlationId: UUID,
    val causationId: UUID,
    val key: String,
    val payload: JsonNode,
)

interface EnvelopeCodec {
    fun parse(raw: String): Envelope

    fun payloadOf(json: String): JsonNode

    fun serialize(envelope: Envelope): String
}
