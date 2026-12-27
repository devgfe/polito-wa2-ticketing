package it.polito.wa2.payments.common.handler

import it.polito.wa2.payments.common.service.Outbox
import it.polito.wa2.payments.observability.withNewCorrelationId
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpException
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

private const val BATCH_SIZE = 100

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
                log.warn("could not relay the outbox: {}", e.mostSpecificCause.message)
            } catch (e: AmqpException) {
                log.warn("could not relay the outbox: the broker is unreachable: {}", e.message)
            }
        }
    }
}
