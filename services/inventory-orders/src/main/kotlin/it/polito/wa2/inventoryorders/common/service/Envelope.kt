package it.polito.wa2.inventoryorders.common.service

import tools.jackson.databind.JsonNode
import java.time.Instant
import java.util.UUID

/**
 * A message on the wire, in the format every service writes and reads (ADR-0008).
 *
 * The producers and the consumers of a message live in different services, some in Kotlin and some
 * in Rust, and share no code: the envelope is the only contract between them, besides the payload,
 * which has a JSON schema of its own (contracts/messages).
 */
data class Envelope(
    /** The unique id of the message, a UUIDv7: the primary key of its row in the outbox. */
    val messageId: UUID,
    /** What the message is: an event or a command, and which version of it. */
    val type: String,
    val version: Int,
    /** When the change happened in the producer, not when the message was delivered. */
    val occurredAt: Instant,
    /** The user action the message belongs to (ADR-0009). */
    val correlationId: UUID,
    /** The request, the message, the job run or the PayPal event that produced it (ADR-0009). */
    val causationId: UUID,
    /** The id of the object the message is about. */
    val key: String,
    /** The business data, as a JSON object. */
    val payload: JsonNode,
)

/**
 * The JSON mapping of the envelope, which is in the store, like the other conversions
 * to and from the outside (ADR-0008).
 */
interface EnvelopeCodec {
    /** The envelope of a message received on the broker. */
    fun parse(raw: String): Envelope

    /** The payload of an outbox row, stored as a JSON document. */
    fun payloadOf(json: String): JsonNode

    fun serialize(envelope: Envelope): String
}
