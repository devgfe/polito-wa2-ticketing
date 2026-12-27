package it.polito.wa2.payments.payments.handler

import it.polito.wa2.payments.observability.CORRELATION_ID_KEY
import it.polito.wa2.payments.observability.withNewCorrelationId
import it.polito.wa2.payments.payments.service.PaymentService
import org.slf4j.MDC
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.TimeUnit

@Component
class ReconciliationJob(
    private val payments: PaymentService,
) {
    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.MINUTES)
    fun run() {
        withNewCorrelationId {
            val runId = UUID.fromString(MDC.get(CORRELATION_ID_KEY))
            payments.reconcile(runId)
        }
    }
}
