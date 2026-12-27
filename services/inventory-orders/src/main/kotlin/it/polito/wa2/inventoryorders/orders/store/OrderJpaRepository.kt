package it.polito.wa2.inventoryorders.orders.store

import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/** The queries on orders, written in JPQL and run by Spring Data. */
interface OrderJpaRepository : JpaRepository<OrderEntity, Long> {
    /** Locks the order row for a saga transition (ADR-0010). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT o
        FROM OrderEntity o
        WHERE o.id = :id
        """,
    )
    fun findByIdForUpdate(
        @Param("id") id: Long,
    ): OrderEntity?

    /**
     * Claims up to [batch] non-final orders whose saga deadline has passed, on orders_saga_deadline_pending
     * (ADR-0010). Callers re-check the deadline under FOR UPDATE in each per-order transaction.
     */
    @Query(
        value = """
            SELECT id
            FROM orders
            WHERE saga_state NOT IN ('COMPLETED', 'FAILED')
              AND saga_deadline IS NOT NULL
              AND saga_deadline <= :now
            ORDER BY saga_deadline, id
            LIMIT :batch
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun claimExpiredSagaIds(
        @Param("now") now: Instant,
        @Param("batch") batch: Int,
    ): List<Long>

    @Query(
        value = "SELECT saga_state, count(*) FROM orders GROUP BY saga_state",
        nativeQuery = true,
    )
    fun countGroupedBySagaState(): List<Array<Any>>

    @Query(
        value = "SELECT min(ordered_at) FROM orders WHERE saga_state NOT IN ('COMPLETED', 'FAILED')",
        nativeQuery = true,
    )
    fun oldestUnfinishedOrderedAt(): Instant?

    /** The first page of the orders of a customer, newest first. */
    @Query(
        """
        SELECT o
        FROM OrderEntity o
        WHERE o.customerId = :customerId
        ORDER BY o.orderedAt DESC, o.id DESC
        """,
    )
    fun firstPage(
        customerId: UUID,
        limit: Limit,
    ): List<OrderEntity>

    /** The orders older than the cursor (orderedAt, id), newest first: one seek on orders_by_customer. */
    @Query(
        """
        SELECT o
        FROM OrderEntity o
        WHERE o.customerId = :customerId AND (o.orderedAt, o.id) < (:orderedAt, :id)
        ORDER BY o.orderedAt DESC, o.id DESC
        """,
    )
    fun pageAfter(
        customerId: UUID,
        orderedAt: Instant,
        id: Long,
        limit: Limit,
    ): List<OrderEntity>
}

/** The queries on order_item. */
interface OrderItemJpaRepository : JpaRepository<OrderItemEntity, OrderItemId> {
    /** The items of all these orders in one query, instead of one query per order. */
    @Query(
        """
        SELECT i
        FROM OrderItemEntity i
        WHERE i.id.orderId IN :orderIds
        """,
    )
    fun findByOrderIds(orderIds: Collection<Long>): List<OrderItemEntity>
}

/** idempotency_key is only read by primary key: findById of JpaRepository is enough. */
interface IdempotencyKeyJpaRepository : JpaRepository<IdempotencyKeyEntity, IdempotencyKeyId>
