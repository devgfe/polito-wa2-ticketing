package it.polito.wa2.inventoryorders.common.store

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface InboxJpaRepository : JpaRepository<InboxEntity, UUID> {
    /**
     * Registers the message if it is not there yet (ADR-0008).
     * @return the number of rows inserted: one if the message is new, zero if it was already applied.
     */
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

    /** Applied messages older than the retention, at most [batch] in one transaction (ADR-0008). */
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
