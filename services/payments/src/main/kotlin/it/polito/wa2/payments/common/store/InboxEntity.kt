package it.polito.wa2.payments.common.store

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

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
