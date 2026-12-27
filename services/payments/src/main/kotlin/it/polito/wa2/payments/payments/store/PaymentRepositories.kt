package it.polito.wa2.payments.payments.store

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface PspOperationJpaRepository : JpaRepository<PspOperationEntity, Long> {
    fun findByOrderIdOrderByCreatedAtAscIdAsc(orderId: Long): List<PspOperationEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT o
        FROM PspOperationEntity o
        WHERE o.orderId = :orderId AND o.kind = 'PAYMENT' AND o.status <> 'FAILED'
        """,
    )
    fun findActivePaymentForUpdate(
        @Param("orderId") orderId: Long,
    ): PspOperationEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT o
        FROM PspOperationEntity o
        WHERE o.orderId = :orderId AND o.kind = 'PAYMENT'
        ORDER BY o.id DESC
        """,
    )
    fun findPaymentsByOrderIdForUpdate(
        @Param("orderId") orderId: Long,
    ): List<PspOperationEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT o
        FROM PspOperationEntity o
        WHERE o.orderId = :orderId AND o.kind = 'REFUND' AND o.status <> 'FAILED'
        """,
    )
    fun findActiveRefundForUpdate(
        @Param("orderId") orderId: Long,
    ): PspOperationEntity?

    @Query(
        """
        SELECT o
        FROM PspOperationEntity o
        WHERE o.kind = 'PAYMENT' AND o.status IN ('CREATED', 'AUTHORIZED', 'PROCESSING')
        ORDER BY o.createdAt ASC
        """,
    )
    fun findNonFinalPayments(): List<PspOperationEntity>

    @Query(
        """
        SELECT o
        FROM PspOperationEntity o
        WHERE o.kind = 'REFUND' AND o.status = 'PENDING'
        ORDER BY o.createdAt ASC
        """,
    )
    fun findPendingRefunds(): List<PspOperationEntity>
}

interface PayPalPaymentJpaRepository : JpaRepository<PayPalPaymentEntity, Long> {
    fun findByPaypalOrderId(paypalOrderId: String): PayPalPaymentEntity?

    fun findByPaypalAuthorizationId(authorizationId: String): PayPalPaymentEntity?

    fun findByPaypalCaptureId(captureId: String): PayPalPaymentEntity?
}

interface PayPalRefundJpaRepository : JpaRepository<PayPalRefundEntity, Long> {
    fun findByPaypalRefundId(refundId: String): PayPalRefundEntity?
}

interface WebhookInboxJpaRepository : JpaRepository<WebhookInboxEntity, String> {
    @Modifying
    @Query(
        value = """
            INSERT INTO webhook_inbox (event_id, event_type, resource, received_at)
            VALUES (:eventId, :eventType, :resource, :receivedAt)
            ON CONFLICT (event_id) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun recordIfAbsent(
        @Param("eventId") eventId: String,
        @Param("eventType") eventType: String,
        @Param("resource") resource: String,
        @Param("receivedAt") receivedAt: Instant,
    ): Int

    @Query(
        value = """
            SELECT *
            FROM webhook_inbox
            WHERE processed_at IS NULL
            ORDER BY received_at
            LIMIT :batch
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun claimUnprocessed(
        @Param("batch") batch: Int,
    ): List<WebhookInboxEntity>
}
