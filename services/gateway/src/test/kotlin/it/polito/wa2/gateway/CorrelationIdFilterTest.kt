package it.polito.wa2.gateway

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.client.RestTestClient

private const val REQUEST_ID_HEADER = "X-Request-Id"
private const val ID = "3f2a7c1e-9b4d-4e8a-a1f0-6c2d8e5b7a90"

class CorrelationIdFilterTest : IntegrationTest() {
    @Test
    fun `the X-Request-Id of the client reaches the service and comes back once`() {
        client
            .listOrders(ID)
            .expectStatus()
            .isEqualTo(200)
            .expectHeader()
            .valueEquals(REQUEST_ID_HEADER, ID)

        assertThat(serviceRequestId).isEqualTo(ID)
    }

    @Test
    fun `without X-Request-Id the gateway generates one and sends it to the service`() {
        val returned = client.listOrders(null).generatedId()

        assertThat(serviceRequestId).isEqualTo(returned)
    }

    @Test
    fun `an X-Request-Id that is not a UUID is replaced, also towards the service`() {
        val returned = client.listOrders("not-a-uuid").generatedId()

        assertThat(serviceRequestId).isEqualTo(returned)
    }
}

private fun RestTestClient.listOrders(correlationId: String?): RestTestClient.ResponseSpec =
    get()
        .uri("/orders")
        .apply { if (correlationId != null) header(REQUEST_ID_HEADER, correlationId) }
        .exchange()

/** Checks that the response is 200 with one generated id, and returns that id. */
private fun RestTestClient.ResponseSpec.generatedId(): String? =
    expectStatus()
        .isEqualTo(200)
        .expectHeader()
        .valueMatches(REQUEST_ID_HEADER, "[0-9a-f-]{36}")
        .returnResult()
        .responseHeaders
        .getFirst(REQUEST_ID_HEADER)
