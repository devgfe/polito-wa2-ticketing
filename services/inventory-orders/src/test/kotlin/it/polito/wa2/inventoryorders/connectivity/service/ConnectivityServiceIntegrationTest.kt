package it.polito.wa2.inventoryorders.connectivity.service

import com.sun.net.httpserver.HttpServer
import it.polito.wa2.inventoryorders.config.CatalogueProperties
import it.polito.wa2.inventoryorders.config.WiringConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.web.client.RestClientException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.time.Duration

/**
 * Milestone 3: the real Catalogue client against a stub of Catalogue on a free local port.
 * Only the remote side is stubbed: the client, its JSON and its timeout stay in the tested path.
 */
class ConnectivityServiceIntegrationTest {

    private val catalogue = HttpServer.create(InetSocketAddress("localhost", 0), 0)

    @Volatile
    private var receivedBody = ""

    @AfterEach
    fun stopCatalogue() = catalogue.stop(0)

    /** Starts the stub: it records the request body and answers {"value":42} after [delay]. */
    private fun startCatalogue(delay: Duration = Duration.ZERO) {
        catalogue.createContext("/api/v1/test/increment") { exchange ->
            receivedBody = exchange.requestBody.readBytes().decodeToString()
            Thread.sleep(delay.toMillis())
            val answer = """{"value":42}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        catalogue.start()
    }

    /** The service wired as in production, pointed at the stub. */
    private fun service(timeout: Duration = Duration.ofSeconds(2)): ConnectivityService {
        val props = CatalogueProperties(baseUrl = "http://localhost:${catalogue.address.port}", timeout = timeout)
        return ConnectivityService(WiringConfig().catalogueClient(props))
    }

    @Test
    fun `the value is sent to Catalogue as JSON`() {
        startCatalogue()

        service().increment(41)

        assertEquals("""{"value":41}""", receivedBody)
    }

    @Test
    fun `the answer of Catalogue is returned`() {
        startCatalogue()

        val result = service().increment(41)

        assertEquals(42L, result)
    }

    @Test
    fun `a Catalogue slower than the timeout fails the call with a read timeout`() {
        startCatalogue(delay = Duration.ofSeconds(1))

        val error = assertThrows<RestClientException> {
            service(timeout = Duration.ofMillis(200)).increment(41)
        }

        assertInstanceOf(SocketTimeoutException::class.java, error.rootCause)
    }
}
