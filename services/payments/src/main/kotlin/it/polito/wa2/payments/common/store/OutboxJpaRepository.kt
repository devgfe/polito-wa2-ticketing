package it.polito.wa2.payments.common.store

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface OutboxJpaRepository : JpaRepository<OutboxEntity, UUID> {
    @Query(
        value = "SELECT * FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT :batch FOR UPDATE SKIP LOCKED",
        nativeQuery = true,
    )
    fun claim(
        @Param("batch") batch: Int,
    ): List<OutboxEntity>

    @Modifying
    @Query(
        value = "UPDATE outbox SET published_at = :publishedAt WHERE id = ANY(CAST(:ids AS uuid[])) AND published_at IS NULL",
        nativeQuery = true,
    )
    fun markPublished(
        @Param("ids") ids: List<UUID>,
        @Param("publishedAt") publishedAt: Instant,
    ): Int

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
