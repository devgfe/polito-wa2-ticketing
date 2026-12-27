package it.polito.wa2.payments

import it.polito.wa2.payments.payments.service.PaymentService
import it.polito.wa2.payments.paypal.PayPalAuthorizationResult
import it.polito.wa2.payments.paypal.PayPalCaptureResult
import it.polito.wa2.payments.paypal.PayPalGateway
import it.polito.wa2.payments.paypal.PayPalOrderCreated
import it.polito.wa2.payments.paypal.PayPalRefundResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.client.RestTestClient
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Duration
import java.time.Instant
import java.util.UUID

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.rabbitmq.listener.simple.auto-startup=false"],
)
@Import(PaymentsIntegrationTest.Config::class)
@Tag("integration")
class PaymentsIntegrationTest {
    @LocalServerPort
    private var port = 0

    private val client: RestTestClient by lazy {
        RestTestClient.bindToServer().baseUrl("http://localhost:$port/api/v1").build()
    }

    @Autowired
    private lateinit var jdbc: JdbcClient

    @Autowired
    private lateinit var payments: PaymentService

    @BeforeEach
    fun clean() {
        jdbc.sql("TRUNCATE paypal_payment, paypal_refund, psp_operation, outbox, inbox, webhook_inbox RESTART IDENTITY CASCADE").update()
    }

    @Test
    fun `full payment lifecycle persists VOIDED check correlation id and outbox events`() {
        val expiresAt = Instant.now().plus(Duration.ofMinutes(15))
        val corr = UUID.randomUUID()

        client
            .post()
            .uri("/payments")
            .header("X-Request-Id", corr.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .body("""{"orderId":"70412","amount":{"amount":"45.00","currency":"EUR"},"expiresAt":"$expiresAt"}""")
            .exchange()
            .expectStatus()
            .isEqualTo(201)
            .expectBody()
            .jsonPath("$.status")
            .isEqualTo("CREATED")
            .jsonPath("$.paymentUrl")
            .isEqualTo("https://www.sandbox.paypal.com/checkoutnow?token=PP-70412")

        // Same request returns 200 idempotently
        client
            .post()
            .uri("/payments")
            .contentType(MediaType.APPLICATION_JSON)
            .body("""{"orderId":"70412","amount":{"amount":"45.00","currency":"EUR"},"expiresAt":"$expiresAt"}""")
            .exchange()
            .expectStatus()
            .isEqualTo(200)

        val savedCorr =
            jdbc
                .sql("SELECT correlation_id FROM psp_operation WHERE order_id = 70412")
                .query(UUID::class.java)
                .single()
        assertThat(savedCorr).isEqualTo(corr)

        // Webhook approval authorizes, capture command captures
        payments.recordWebhook("WH-1", "CHECKOUT.ORDER.APPROVED", """{"id":"PP-70412"}""")
        assertThat(payments.recordWebhook("WH-1", "CHECKOUT.ORDER.APPROVED", """{"id":"PP-70412"}""")).isFalse()
        payments.processPendingWebhooks(10)

        payments.handleCaptureCommand(70412L, UUID.randomUUID())

        val types =
            jdbc
                .sql("SELECT type FROM outbox ORDER BY id")
                .query(String::class.java)
                .list()
                .filterNotNull()
        assertThat(types).containsExactly("payment.authorized", "payment.captured")
    }

    @Test
    fun `void command transitions CREATED payment to VOIDED and writes payment voided`() {
        val expiresAt = Instant.now().plus(Duration.ofMinutes(15))
        payments.createPayment(70413L, 4500L, "EUR", expiresAt)
        payments.handleVoidCommand(70413L, UUID.randomUUID())

        val status =
            jdbc
                .sql("SELECT status FROM psp_operation WHERE order_id = 70413")
                .query(String::class.java)
                .single()
        val types =
            jdbc
                .sql("SELECT type FROM outbox ORDER BY id")
                .query(String::class.java)
                .list()
                .filterNotNull()
        assertThat(status).isEqualTo("VOIDED")
        assertThat(types).containsExactly("payment.voided")
    }

    @TestConfiguration(proxyBeanMethods = false)
    class Config {
        @Bean
        @ServiceConnection
        fun postgres() = PostgreSQLContainer("postgres:18")

        @Bean
        @Primary
        fun stubPayPalGateway(): PayPalGateway =
            object : PayPalGateway {
                override fun createOrder(
                    paymentId: Long,
                    orderId: Long,
                    amountCents: Long,
                    currency: String,
                ) = PayPalOrderCreated("PP-$orderId", "https://www.sandbox.paypal.com/checkoutnow?token=PP-$orderId")

                override fun authorizeOrder(
                    paymentId: Long,
                    paypalOrderId: String,
                ) = PayPalAuthorizationResult.Authorized("AUTH-$paymentId")

                override fun captureAuthorization(
                    paymentId: Long,
                    authorizationId: String,
                    amountCents: Long,
                    currency: String,
                ) = PayPalCaptureResult.Completed("CAP-$paymentId")

                override fun voidAuthorization(
                    paymentId: Long,
                    authorizationId: String,
                ) = Unit

                override fun refundCapture(
                    refundId: Long,
                    captureId: String,
                    amountCents: Long,
                    currency: String,
                ) = PayPalRefundResult.Completed("REF-$refundId")

                override fun getOrderStatus(paypalOrderId: String) = "APPROVED"

                override fun getCaptureStatus(captureId: String) = "COMPLETED"

                override fun getRefundStatus(refundId: String) = "COMPLETED"
            }
    }
}
