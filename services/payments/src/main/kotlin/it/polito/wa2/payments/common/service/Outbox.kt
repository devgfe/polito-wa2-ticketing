package it.polito.wa2.payments.common.service

import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

data class OutgoingMessage(
    val type: String,
    val key: String,
    val occurredAt: Instant,
    val payload: Map<String, Any?>,
)

interface Outbox {
    fun write(message: OutgoingMessage)

    @Transactional
    fun relay(batchSize: Int): Int

    @Transactional
    fun purge(
        batchSize: Int,
        olderThan: Duration,
    ): Int
}
