package it.polito.wa2.inventoryorders.common.handler

import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.observability.withNewCorrelationId
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpException
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** The messages of one run of the relay, claimed at a time (ADR-0008). */
private const val BATCH_SIZE = 100

/**
 * Every 500 ms, publishes the messages that a use case wrote in the outbox, and marked them as
 * published only when the broker confirmed them (ADR-0004, ADR-0008).
 *
 * Every replica runs the job: the claim is with SKIP LOCKED, so two replicas never publish the same
 * row. If the database or the broker fails, the error is logged and the next run tries again; the
 * rows are never lost, and a duplicate is absorbed by the inbox of the consumers.
 * A run does not act on one purchase, so it has its own correlation id.
 *
 * The consumer of the messages is the handler of the feature that reacts to them (ADR-0008),
 * for example the listener of the payment events, not this relay.
 */
@Component
class OutboxRelayJob(
    private val outbox: Outbox,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 500, timeUnit = TimeUnit.MILLISECONDS)
    fun relay() {
        withNewCorrelationId {
            try {
                val published = outbox.relay(BATCH_SIZE)
                if (published > 0) log.info("published {} message(s) of the outbox", published)
            } catch (e: DataAccessException) {
                // The database is busy or unreachable: the rows stay, and the next run tries again
                log.warn("could not relay the outbox: {}", e.mostSpecificCause.message)
            } catch (e: AmqpException) {
                // The broker is unreachable: the rows stay, and the next run tries again (ADR-0008)
                log.warn("could not relay the outbox: the broker is unreachable: {}", e.message)
            }
        }
    }
}
