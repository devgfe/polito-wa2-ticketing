package it.polito.wa2.inventoryorders

import it.polito.wa2.inventoryorders.orders.service.PaymentCreated
import it.polito.wa2.inventoryorders.orders.service.PaymentsGateway
import org.junit.jupiter.api.Tag
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.client.RestTestClient
import org.testcontainers.postgresql.PostgreSQLContainer
import java.net.URI

/**
 * Base of the integration tests: the whole service on a random port, on a real PostgreSQL. Holds no test.
 * Before every test, test-data.sql empties the tables and writes the same data.
 * The requests of each feature are extension functions of RestTestClient, in the test package of that feature.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.rabbitmq.listener.simple.auto-startup=false"],
)
@Import(IntegrationTest.Database::class)
@Sql("/test-data.sql")
@Tag("integration")
abstract class IntegrationTest {
    // ---- The service under test ----

    @LocalServerPort
    private var port = 0

    protected val client: RestTestClient by lazy {
        RestTestClient.bindToServer().baseUrl("http://localhost:$port/api/v1").build()
    }

    /** To prepare or check data that no endpoint shows. */
    @Autowired
    protected lateinit var jdbc: JdbcClient

    // ---- The database ----

    /** One PostgreSQL container for the whole suite: Spring caches the context, and the container with it. */
    @TestConfiguration(proxyBeanMethods = false)
    class Database {
        @Bean
        @ServiceConnection
        fun postgres() = PostgreSQLContainer("postgres:18")

        @Bean
        @Primary
        fun stubPaymentsGateway(): PaymentsGateway =
            object : PaymentsGateway {
                override fun createPayment(
                    order: it.polito.wa2.inventoryorders.orders.domain.Order,
                    expiresAt: java.time.Instant,
                ) = PaymentCreated(URI.create("https://www.sandbox.paypal.com/checkoutnow?token=test-${order.id}"))
            }
    }
}
