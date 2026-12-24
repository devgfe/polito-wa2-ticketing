package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.EnvelopeCodec
import org.springframework.stereotype.Repository
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

/**
 * The JSON mapping of the envelope (ADR-0008). The document is the same in every service, and in both
 * stacks: a consumer in Rust reads what this codec writes, and vice versa.
 */
@Repository
class JsonEnvelopeCodec(
    private val mapper: JsonMapper,
) : EnvelopeCodec {

    override fun parse(raw: String): Envelope {
        val node = mapper.readTree(raw)
        return Envelope(
            messageId = UUID.fromString(node.get("messageId").asString()),
            type = node.get("type").asString(),
            version = node.get("version").intValue(),
            occurredAt = Instant.parse(node.get("occurredAt").asString()),
            correlationId = UUID.fromString(node.get("correlationId").asString()),
            causationId = UUID.fromString(node.get("causationId").asString()),
            key = node.get("key").asString(),
            payload = node.get("payload"),
        )
    }

    override fun payloadOf(json: String): JsonNode = mapper.readTree(json)

    override fun serialize(envelope: Envelope): String =
        mapper.writeValueAsString(
            mapOf(
                "messageId" to envelope.messageId.toString(),
                "type" to envelope.type,
                "version" to envelope.version,
                "occurredAt" to envelope.occurredAt.toString(),
                "correlationId" to envelope.correlationId.toString(),
                "causationId" to envelope.causationId.toString(),
                "key" to envelope.key,
                "payload" to envelope.payload,
            ),
        )
}
