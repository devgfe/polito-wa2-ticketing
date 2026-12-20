package it.polito.wa2.inventoryorders.orders.handler

import it.polito.wa2.inventoryorders.observability.withNewCorrelationId
import it.polito.wa2.inventoryorders.orders.service.OrderService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Keys deleted in one transaction: a backlog never keeps the database busy for long. */
private const val BATCH_SIZE = 500

/**
 * Every 10 minutes, deletes the Idempotency-Keys that have expired (ADR-0005), so the table stays small.
 * The query skips the keys locked by others, so several replicas can run it at the same time.
 * Every run has its own correlation id in its log records.
 */
@Component
class ExpiredKeysJob(
    private val orders: OrderService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    fun run() {
        withNewCorrelationId {
            val deleted =
                try {
                    orders.deleteExpiredKeys(BATCH_SIZE)
                } catch (e: DataAccessException) {
                    // Database busy or unreachable: the next run tries again
                    log.warn("could not delete the expired Idempotency-Keys: {}", e.mostSpecificCause.message)
                    return
                }
            if (deleted > 0) log.info("deleted {} expired Idempotency-Keys", deleted)
        }
    }
}
