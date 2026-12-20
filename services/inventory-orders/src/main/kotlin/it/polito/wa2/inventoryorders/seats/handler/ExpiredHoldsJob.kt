package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.observability.withNewCorrelationId
import it.polito.wa2.inventoryorders.seats.service.HoldService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Seats freed in one transaction: a backlog never keeps the database busy for long. */
private const val BATCH_SIZE = 500

/**
 * Every 10 seconds, frees the seats whose hold has expired (ADR-0003). An expired hold already counts as free,
 * but only this job gives the seat map a new version and sends the change on the seat stream.
 * The query skips the seats locked by others, so several replicas can run it at the same time.
 * Every run has its own correlation id in its log records.
 */
@Component
class ExpiredHoldsJob(
    private val holds: HoldService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
    fun run() {
        withNewCorrelationId {
            val freed =
                try {
                    holds.releaseExpired(BATCH_SIZE)
                } catch (e: DataAccessException) {
                    // Database busy or unreachable: the next run tries again
                    log.warn("could not free the expired holds: {}", e.mostSpecificCause.message)
                    return
                }
            if (freed > 0) log.info("freed {} expired holds", freed)
        }
    }
}
