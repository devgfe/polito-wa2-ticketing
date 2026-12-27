package it.polito.wa2.payments.common.store

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "outbox")
data class OutboxEntity(
    @Id
    val id: UUID,
    val type: String,
    val version: Int,
    @Column(name = "key")
    val key: String,
    @Column(name = "correlation_id")
    val correlationId: UUID,
    @Column(name = "causation_id")
    val causationId: UUID,
    val payload: String,
    @Column(name = "occurred_at")
    val occurredAt: Instant,
    @Column(name = "published_at")
    var publishedAt: Instant? = null,
)
