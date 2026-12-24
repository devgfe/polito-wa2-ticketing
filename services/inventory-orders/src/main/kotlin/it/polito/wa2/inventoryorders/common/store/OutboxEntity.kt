package it.polito.wa2.inventoryorders.common.store

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A row of the outbox: a message that was written with a change and not yet sent to the broker
 * (ADR-0004, ADR-0008).
 */
@Entity
@Table(name = "outbox")
data class OutboxEntity(
    /** The id of the message, a UUIDv7: the oldest messages come first, and the consumers recognise a duplicate by it. */
    @Id
    val id: UUID,
    /** What the message is: an event or a command, and which version of it. */
    val type: String,
    val version: Int,
    /** The id of the object the message is about. */
    @Column(name = "key")
    val key: String,
    /** The identifiers of the request, the message, the job run or the PayPal event that produced it (ADR-0009). */
    @Column(name = "correlation_id")
    val correlationId: UUID,
    @Column(name = "causation_id")
    val causationId: UUID,
    /** The business data, a JSON object with the conventions of the API. */
    val payload: String,
    /** When the change happened in the producer, not when the message was delivered. */
    @Column(name = "occurred_at")
    val occurredAt: Instant,
    /** When the broker confirmed the message; null while it is waiting to be published. */
    @Column(name = "published_at")
    var publishedAt: Instant? = null,
)
