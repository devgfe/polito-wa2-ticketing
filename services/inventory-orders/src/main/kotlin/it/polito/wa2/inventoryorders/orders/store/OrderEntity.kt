package it.polito.wa2.inventoryorders.orders.store

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

/** The columns of event that the orders need. A read-only copy: never written here. */
@Entity
@Immutable
@Table(name = "event")
class EventEntity(
    @Id
    val id: Long,
    @Column(name = "venue_id")
    val venueId: Long,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    val currency: String,
) {
    override fun equals(other: Any?) = other is EventEntity && id == other.id
    override fun hashCode() = id.hashCode()
}

/**
 * A row of orders. val: set when the order is created, never changed.
 * var: changes with the status; null while the order is PENDING.
 */
@Entity
@Table(name = "orders")
class OrderEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,                       // null until the INSERT
    @Column(name = "event_id")
    val eventId: Long,
    @Column(name = "session_id")
    val sessionId: Long,
    @Column(name = "customer_id")
    val customerId: UUID,
    @Column(name = "customer_email")
    val customerEmail: String,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    val currency: String,
    @Column(name = "ordered_at")
    val orderedAt: Instant,
    var status: String,
    @Column(name = "payer_action_url")
    var payerActionUrl: String? = null,
    @Column(name = "paid_at")
    var paidAt: Instant? = null,
    @Column(name = "failed_at")
    var failedAt: Instant? = null,
    @Column(name = "failure_reason")
    var failureReason: String? = null,
    @Column(name = "cancelled_at")
    var cancelledAt: Instant? = null,
    @Column(name = "cancellation_reason")
    var cancellationReason: String? = null,
) {
    // Equal only when both have the same id; the hash cannot use the id, which is null before the INSERT
    override fun equals(other: Any?) = other is OrderEntity && id != null && id == other.id
    override fun hashCode() = OrderEntity::class.hashCode()
}

/** Primary key of order_item: the order and the seat of the session. */
@Embeddable
data class OrderItemId(
    @Column(name = "order_id")
    val orderId: Long,
    @Column(name = "event_id")
    val eventId: Long,
    @Column(name = "session_id")
    val sessionId: Long,
    @Column(name = "venue_id")
    val venueId: Long,
    @Column(name = "sector_id")
    val sectorId: Long,
    val row: String,
    val number: Int,
)

/** A row of order_item: one seat of an order, its holder and its price in cents. Never changed. */
@Entity
@Table(name = "order_item")
class OrderItemEntity(
    @EmbeddedId
    val id: OrderItemId,
    @Column(name = "holder_first_name")
    val holderFirstName: String,
    @Column(name = "holder_last_name")
    val holderLastName: String,
    val price: Long,
) {
    override fun equals(other: Any?) = other is OrderItemEntity && id == other.id
    override fun hashCode() = id.hashCode()
}

/** Primary key of idempotency_key: the customer and the key (ADR-0005). */
@Embeddable
data class IdempotencyKeyId(
    @Column(name = "customer_id")
    val customerId: UUID,
    val key: UUID,
)

/** A row of idempotency_key: the key, the order it created and the hash of the request (ADR-0005). Never changed. */
@Entity
@Table(name = "idempotency_key")
class IdempotencyKeyEntity(
    @EmbeddedId
    val id: IdempotencyKeyId,
    @Column(name = "order_id")
    val orderId: Long,
    @Column(name = "request_hash")
    val requestHash: String,
    @Column(name = "expires_at")
    val expiresAt: Instant,
) {
    override fun equals(other: Any?) = other is IdempotencyKeyEntity && id == other.id
    override fun hashCode() = id.hashCode()
}