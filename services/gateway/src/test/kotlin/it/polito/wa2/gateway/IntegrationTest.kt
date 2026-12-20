package it.polito.wa2.gateway

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Tag
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference

private const val REQUEST_ID_HEADER = "X-Request-Id"

/**
 * Base of the integration tests: the whole gateway on a random port, in front of a stub of the services. Holds no test.
 * Every route of the gateway leads to the stub, which answers 200 and returns the X-Request-Id it receives, as the services do.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("integration")
abstract class IntegrationTest {
    // ---- The gateway under test ----

    @LocalServerPort
    private var port = 0

    protected val client: RestTestClient by lazy {
        RestTestClient.bindToServer().baseUrl("http://localhost:$port/api/v1").build()
    }

    /** The X-Request-Id that the services received in the last request. */
    protected val serviceRequestId: String?
        get() = received.get()

    // ---- The services behind it ----

    /** One stub for the whole suite: Spring caches the context, and the stub with it. */
    companion object {
        private val received = AtomicReference<String?>()

        private val stub =
            HttpServer.create(InetSocketAddress(0), 0).apply {
                createContext("/") { exchange ->
                    val id = exchange.requestHeaders.getFirst(REQUEST_ID_HEADER)
                    received.set(id)
                    if (id != null) exchange.responseHeaders.add(REQUEST_ID_HEADER, id)
                    exchange.sendResponseHeaders(200, -1)
                    exchange.close()
                }
                start()
            }

        @JvmStatic
        @DynamicPropertySource
        fun services(registry: DynamicPropertyRegistry) {
            val url = "http://localhost:${stub.address.port}"
            listOf("CATALOGUE_URL", "INVENTORY_ORDERS_URL", "TICKETING_URL", "PAYMENTS_URL").forEach { registry.add(it) { url } }
        }
    }
}
