package it.polito.wa2.payments.common.store

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface InboxJpaRepository : JpaRepository<InboxEntity, UUID> {
    @Modifying
    @Query(
        value = "INSERT INTO inbox (message_id, type, received_at) VALUES (:id, :type, :receivedAt) ON CONFLICT (message_id) DO NOTHING",
        nativeQuery = true,
    )
    fun register(
        @Param("id") messageId: UUID,
        @Param("type") type: String,
        @Param("receivedAt") receivedAt: Instant,
    ): Int

    @Modifying
    @Query(
        value = "DELETE FROM inbox WHERE received_at < :until ORDER BY received_at LIMIT :batch",
        nativeQuery = true,
    )
    fun deleteOldest(
        @Param("until") until: Instant,
        @Param("batch") batch: Int,
    ): Int
}
