package it.polito.wa2.inventoryorders.saga

import io.micrometer.core.instrument.MeterRegistry
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.IntegrationTest
import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.observability.withCorrelation
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.handler.givenOrder
import it.polito.wa2.inventoryorders.seats.handler.givenHeld
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

class SagaIntegrationTest : IntegrationTest() {
    @Autowired
    private lateinit var saga: PaymentSagaManager

    @Autowired
    private lateinit var metrics: SagaMetrics

    @Autowired
    private lateinit var registry: MeterRegistry

    @Autowired
    private lateinit var mapper: JsonMapper

    @BeforeEach
    fun cleanMessaging() {
        jdbc.sql("TRUNCATE outbox, inbox").update()
    }

    @Test
    fun `happy path completes order marks seat sold writes order paid and ignores duplicates`() {
        client.givenHeld(ANNA, 1)
        val orderId = client.givenOrder(ANNA, 1)

        assertThat(sagaStateOf(orderId)).isEqualTo("PENDING_PAYMENT")
        assertThat(seatStatus(1)).isEqualTo("ORDERED")

        val corr = UUID.randomUUID()
        val authEnv =
            envelope(
                type = "payment.authorized",
                key = orderId.toString(),
                correlationId = corr,
                payload =
                    """{"orderId":"$orderId","paymentId":"10","amount":{"amount":"45.00","currency":"EUR"},"authorizedAt":"${Instant.now()}"}""",
            )
        withCorrelation(corr, authEnv.messageId) { saga.handleEvent(authEnv) }
        assertThat(sagaStateOf(orderId)).isEqualTo("CONFIRMED")
        assertThat(outboxTypes()).containsExactly("payment.capture")

        val capEnv =
            envelope(
                type = "payment.captured",
                key = orderId.toString(),
                correlationId = corr,
                payload =
                    """{"orderId":"$orderId","paymentId":"10","amount":{"amount":"45.00","currency":"EUR"},"capturedAt":"${Instant.now()}"}""",
            )
        withCorrelation(corr, capEnv.messageId) { saga.handleEvent(capEnv) }
        assertThat(sagaStateOf(orderId)).isEqualTo("COMPLETED")
        assertThat(orderStatusOf(orderId)).isEqualTo("PAID")
        assertThat(seatStatus(1)).isEqualTo("SOLD")
        assertThat(outboxTypes()).containsExactly("payment.capture", "order.paid")

        // Duplicate delivery is ignored by inbox
        withCorrelation(corr, capEnv.messageId) { saga.handleEvent(capEnv) }
        assertThat(outboxTypes()).containsExactly("payment.capture", "order.paid")
    }

    @Test
    fun `expired deadline compensates frees seat sends payment void and voided closes order as failed`() {
        client.givenHeld(ANNA, 2)
        val orderId = client.givenOrder(ANNA, 2)

        jdbc
            .sql("UPDATE orders SET saga_deadline = now() - interval '1 minute' WHERE id = :id")
            .param("id", orderId)
            .update()

        saga.handleDeadline(OrderId(orderId), UUID.randomUUID())

        assertThat(sagaStateOf(orderId)).isEqualTo("COMPENSATING")
        assertThat(orderStatusOf(orderId)).isEqualTo("FAILED")
        assertThat(seatStatus(2)).isEqualTo("FREE")
        assertThat(outboxTypes()).containsExactly("payment.void")

        val voidEnv =
            envelope(
                type = "payment.voided",
                key = orderId.toString(),
                correlationId = UUID.randomUUID(),
                payload = """{"orderId":"$orderId","paymentId":"11"}""",
            )
        withCorrelation(voidEnv.correlationId, voidEnv.messageId) { saga.handleEvent(voidEnv) }

        assertThat(sagaStateOf(orderId)).isEqualTo("FAILED")
        assertThat(outboxTypes()).containsExactly("payment.void")
    }

    @Test
    fun `saga metrics expose counts per state and oldest unfinished age`() {
        client.givenHeld(ANNA, 3)
        client.givenOrder(ANNA, 3)

        metrics.refresh()

        val pendingCount =
            registry
                .get("orders.saga.count")
                .tag("state", "PENDING_PAYMENT")
                .gauge()
                .value()
        val ageSeconds = registry.get("orders.saga.oldest.unfinished.age.seconds").gauge().value()
        assertThat(pendingCount).isEqualTo(1.0)
        assertThat(ageSeconds).isGreaterThanOrEqualTo(0.0)
    }

    private fun envelope(
        type: String,
        key: String,
        correlationId: UUID,
        payload: String,
    ) = Envelope(
        messageId = UUID.randomUUID(),
        type = type,
        version = 1,
        occurredAt = Instant.now(),
        correlationId = correlationId,
        causationId = UUID.randomUUID(),
        key = key,
        payload = mapper.readTree(payload),
    )

    private fun sagaStateOf(orderId: Long): String =
        jdbc
            .sql("SELECT saga_state FROM orders WHERE id = :id")
            .param("id", orderId)
            .query(String::class.java)
            .single()

    private fun orderStatusOf(orderId: Long): String =
        jdbc
            .sql("SELECT status FROM orders WHERE id = :id")
            .param("id", orderId)
            .query(String::class.java)
            .single()

    private fun seatStatus(number: Int): String =
        jdbc
            .sql("SELECT status FROM session_seat WHERE number = :n")
            .param("n", number)
            .query(String::class.java)
            .single()

    private fun outboxTypes(): List<String> =
        jdbc
            .sql("SELECT type FROM outbox ORDER BY id")
            .query(String::class.java)
            .list()
            .filterNotNull()
}
