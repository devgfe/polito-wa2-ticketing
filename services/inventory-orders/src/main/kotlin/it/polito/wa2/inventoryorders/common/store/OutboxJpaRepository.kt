package it.polito.wa2.inventoryorders.common.store

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface OutboxJpaRepository : JpaRepository<OutboxEntity, UUID> {
    /**
     * A batch claimed with SKIP LOCKED (ADR-0008): two replicas never claim the same rows.
     * The rows are in the order of their id, and the id is ordered by time (UUIDv7).
     */
    @Query(
        value = "SELECT * FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT :batch FOR UPDATE SKIP LOCKED",
        nativeQuery = true,
    )
    fun claim(
        @Param("batch") batch: Int,
    ): List<OutboxEntity>

    /** The rows the broker confirmed, in one statement. */
    @Modifying
    @Query(
        value = "UPDATE outbox SET published_at = :publishedAt WHERE id = ANY(CAST(:ids AS uuid[])) AND published_at IS NULL",
        nativeQuery = true,
    )
    fun markPublished(
        @Param("ids") ids: List<UUID>,
        @Param("publishedAt") publishedAt: Instant,
    ): Int

    /** Published rows older than the retention, at most [batch] in one transaction (ADR-0008). */
    @Modifying
    @Query(
        value = "DELETE FROM outbox WHERE published_at IS NOT NULL AND published_at < :until ORDER BY published_at LIMIT :batch",
        nativeQuery = true,
    )
    fun deleteOldestPublished(
        @Param("until") until: Instant,
        @Param("batch") batch: Int,
    ): Int
}
