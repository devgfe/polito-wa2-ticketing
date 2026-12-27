package it.polito.wa2.payments.common.handler

import it.polito.wa2.payments.common.service.Inbox
import it.polito.wa2.payments.common.service.Outbox
import it.polito.wa2.payments.config.MessagingProperties
import it.polito.wa2.payments.observability.withNewCorrelationId
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

private const val BATCH_SIZE = 500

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
                    return@withNewCorrelationId
                }
            val inboxPurged =
                try {
                    inbox.purge(BATCH_SIZE, props.retention)
                } catch (e: DataAccessException) {
                    log.warn("could not clean the inbox: {}", e.mostSpecificCause.message)
                    return@withNewCorrelationId
                }
            if (outboxPurged > 0 || inboxPurged > 0) {
                log.info("deleted {} outbox row(s) and {} inbox row(s)", outboxPurged, inboxPurged)
            }
        }
    }
}
