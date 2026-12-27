package it.polito.wa2.inventoryorders.saga

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.EnumMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Exposes the saga observability gauges required by ADR-0010:
 * - `orders.saga.count{state="<saga_state>"}`: number of orders in each saga state;
 * - `orders.saga.oldest.unfinished.age.seconds`: age of the oldest non-final order (0 when none).
 */
@Component
class SagaMetrics(
    private val orders: OrderRepository,
    private val clock: Clock,
    registry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val counts = EnumMap<SagaState, AtomicLong>(SagaState::class.java)
    private val oldestUnfinishedAgeSeconds = AtomicLong(0L)

    init {
        SagaState.entries.forEach { state ->
            val counter = AtomicLong(0L)
            counts[state] = counter
            Gauge
                .builder("orders.saga.count", counter) { it.get().toDouble() }
                .tag("state", state.name)
                .description("Number of orders in each saga state")
                .register(registry)
        }
        Gauge
            .builder("orders.saga.oldest.unfinished.age.seconds", oldestUnfinishedAgeSeconds) { it.get().toDouble() }
            .description("Age in seconds of the oldest order not in COMPLETED or FAILED")
            .register(registry)
    }

    @Scheduled(fixedDelay = 15, timeUnit = TimeUnit.SECONDS)
    fun refresh() {
        try {
            val byState = orders.countBySagaState()
            SagaState.entries.forEach { state ->
                counts.getValue(state).set(byState[state] ?: 0L)
            }
            val oldest = orders.oldestUnfinishedOrderedAt()
            val age =
                if (oldest == null) {
                    0L
                } else {
                    Duration.between(oldest, clock.instant()).seconds.coerceAtLeast(0L)
                }
            oldestUnfinishedAgeSeconds.set(age)
        } catch (e: DataAccessException) {
            log.warn("could not refresh saga metrics: {}", e.mostSpecificCause.message)
        }
    }
}
