package it.polito.wa2.inventoryorders.observability

import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.IntegrationTest
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.client.RestTestClient

private const val ID = "3f2a7c1e-9b4d-4e8a-a1f0-6c2d8e5b7a90"

class CorrelationIdTest : IntegrationTest() {
    @Test
    fun `the X-Request-Id of the caller comes back in a successful response`() {
        client
            .listOrders(ANNA, ID)
            .expectStatus()
            .isEqualTo(200)
            .expectHeader()
            .valueEquals(REQUEST_ID_HEADER, ID)
    }

    @Test
    fun `on failure the X-Request-Id of the caller is also in the problem document`() {
        client
            .getOrder(ANNA, 999, ID)
            .expectStatus()
            .isEqualTo(404)
            .expectHeader()
            .valueEquals(REQUEST_ID_HEADER, ID)
            .expectBody()
            .jsonPath("$.correlationId")
            .isEqualTo(ID)
    }

    @Test
    fun `an X-Request-Id that is not a UUID is replaced by a new one`() {
        client
            .getOrder(ANNA, 999, "not-a-uuid")
            .expectStatus()
            .isEqualTo(404)
            .expectHeader()
            .valueMatches(REQUEST_ID_HEADER, "[0-9a-f-]{36}")
    }
}

private fun RestTestClient.listOrders(
    customer: CustomerId,
    correlationId: String,
): RestTestClient.ResponseSpec =
    get()
        .uri("/orders")
        .header(USER_HEADER, customer.value.toString())
        .header(REQUEST_ID_HEADER, correlationId)
        .exchange()

private fun RestTestClient.getOrder(
    customer: CustomerId,
    id: Long,
    correlationId: String?,
): RestTestClient.ResponseSpec =
    get()
        .uri("/orders/$id")
        .header(USER_HEADER, customer.value.toString())
        .apply { if (correlationId != null) header(REQUEST_ID_HEADER, correlationId) }
        .exchange()
