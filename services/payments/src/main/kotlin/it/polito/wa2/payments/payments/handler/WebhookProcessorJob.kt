package it.polito.wa2.payments.payments.handler

import it.polito.wa2.payments.observability.withNewCorrelationId
import it.polito.wa2.payments.payments.service.PaymentService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

private const val BATCH_SIZE = 50

@Component
class WebhookProcessorJob(
    private val payments: PaymentService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 1_000, timeUnit = TimeUnit.MILLISECONDS)
    fun process() {
        withNewCorrelationId {
            try {
                payments.processPendingWebhooks(BATCH_SIZE)
            } catch (e: DataAccessException) {
                log.warn("could not process webhooks: {}", e.mostSpecificCause.message)
            }
        }
    }
}
