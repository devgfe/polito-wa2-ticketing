package it.polito.wa2.payments.common.service

import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

interface Inbox {
    @Transactional
    fun firstSight(
        messageId: UUID,
        type: String,
    ): Boolean

    @Transactional
    fun purge(
        batchSize: Int,
        olderThan: Duration,
    ): Int
}
