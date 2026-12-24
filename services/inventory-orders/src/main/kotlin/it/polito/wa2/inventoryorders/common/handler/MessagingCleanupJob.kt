package it.polito.wa2.inventoryorders.common.handler

import it.polito.wa2.inventoryorders.common.service.Inbox
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.config.MessagingProperties
import it.polito.wa2.inventoryorders.observability.withNewCorrelationId
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Rows deleted in one transaction, at most (ADR-0008). */
private const val BATCH_SIZE = 500

/**
 * Deletes the published messages of the outbox and the applied messages of the inbox that are
 * older than the retention (ADR-0008): they served their purpose, or the message they protected
 * against was redelivered long before. At most BATCH_SIZE rows in one transaction, so a backlog
 * never keeps the database busy for long.
 * A run does not act on one purchase, so it has its own correlation id.
 */
@Component
class MessagingCleanupJob(
    private val outbox: Outbox,
    private val inbox: Inbox,
    private val props: MessagingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    fun clean() {
        withNewCorrelationId {
            val outboxPurged =
                try {
                    outbox.purge(BATCH_SIZE, props.retention)
                } catch (e: DataAccessException) {
                    log.warn("could not clean the outbox: {}", e.mostSpecificCause.message)
                    return
                }
            val inboxPurged =
                try {
                    inbox.purge(BATCH_SIZE, props.retention)
                } catch (e: DataAccessException) {
                    log.warn("could not clean the inbox: {}", e.mostSpecificCause.message)
                    return
                }
            if (outboxPurged > 0 || inboxPurged > 0) {
                log.info("deleted {} outbox row(s) and {} inbox row(s)", outboxPurged, inboxPurged)
            }
        }
    }
}
