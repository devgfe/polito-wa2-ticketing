package it.polito.wa2.inventoryorders.common.store

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A message received from the broker, applied or to be applied (ADR-0008).
 * The primary key is the id of the message: a message delivered twice is recognised by it.
 */
@Entity
@Table(name = "inbox")
data class InboxEntity(
    @Id
    @Column(name = "message_id")
    val messageId: UUID,
    val type: String,
    @Column(name = "received_at")
    val receivedAt: Instant,
)
