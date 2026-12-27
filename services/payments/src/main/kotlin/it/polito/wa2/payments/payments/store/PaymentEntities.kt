package it.polito.wa2.payments.payments.store

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "psp_operation")
class PspOperationEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,
    val kind: String,
    @Column(name = "order_id")
    val orderId: Long,
    var status: String,
    val amount: Long,
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    val currency: String,
    @Column(name = "created_at")
    val createdAt: Instant,
    @Column(name = "failure_reason")
    var failureReason: String? = null,
    @Column(name = "correlation_id")
    val correlationId: UUID,
)

@Entity
@Table(name = "paypal_payment")
class PayPalPaymentEntity(
    @Id
    @Column(name = "operation_id")
    val operationId: Long,
    @Column(name = "expires_at")
    val expiresAt: Instant,
    @Column(name = "paypal_order_id")
    var paypalOrderId: String? = null,
    @Column(name = "payment_url")
    var paymentUrl: String? = null,
    @Column(name = "paypal_authorization_id")
    var paypalAuthorizationId: String? = null,
    @Column(name = "paypal_capture_id")
    var paypalCaptureId: String? = null,
)

@Entity
@Table(name = "paypal_refund")
class PayPalRefundEntity(
    @Id
    @Column(name = "operation_id")
    val operationId: Long,
    @Column(name = "paypal_refund_id")
    var paypalRefundId: String? = null,
)

@Entity
@Table(name = "webhook_inbox")
class WebhookInboxEntity(
    @Id
    @Column(name = "event_id")
    val eventId: String,
    @Column(name = "event_type")
    val eventType: String,
    val resource: String,
    @Column(name = "received_at")
    val receivedAt: Instant,
    @Column(name = "processed_at")
    var processedAt: Instant? = null,
)
