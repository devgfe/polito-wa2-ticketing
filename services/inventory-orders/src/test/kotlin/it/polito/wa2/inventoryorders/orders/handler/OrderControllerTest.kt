package it.polito.wa2.inventoryorders.orders.handler

import com.jayway.jsonpath.JsonPath
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.BEN
import it.polito.wa2.inventoryorders.IntegrationTest
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import it.polito.wa2.inventoryorders.seats.handler.givenHeld
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.client.RestTestClient
import java.util.UUID

class OrderControllerTest : IntegrationTest() {
    @Test
    fun `an order of held seats gives 201, and its seats become ORDERED`() {
        client.givenHeld(ANNA, 1)
        client.givenHeld(ANNA, 2)

        client
            .createOrder(ANNA, UUID.randomUUID(), 1, 2)
            .expectStatus()
            .isEqualTo(201)
            .expectHeader()
            .valueMatches("Location", ".*/api/v1/orders/1")
            .expectBody()
            .jsonPath("$.status")
            .isEqualTo("PENDING")
            .jsonPath("$.total.amount")
            .isEqualTo("90.00")

        assertThat(jdbc.seatStatus(1)).isEqualTo("ORDERED")
        assertThat(jdbc.seatStatus(2)).isEqualTo("ORDERED")
    }

    /** The client lost the first answer and retries: it gets the same 201 (ADR-0005). */
    @Test
    fun `a retry with the same key gives the same order`() {
        client.givenHeld(ANNA, 1)
        val key = UUID.randomUUID()

        val first =
            client
                .createOrder(ANNA, key, 1)
                .expectStatus()
                .isEqualTo(201)
                .returnResult()
                .responseHeaders.location
        val retry =
            client
                .createOrder(ANNA, key, 1)
                .expectStatus()
                .isEqualTo(201)
                .returnResult()
                .responseHeaders.location

        assertThat(retry).isEqualTo(first)
    }

    @Test
    fun `the same key for another request gives 422 idempotency_key_reused`() {
        client.givenHeld(ANNA, 1)
        client.givenHeld(ANNA, 2)
        val key = UUID.randomUUID()
        client.createOrder(ANNA, key, 1).expectStatus().isEqualTo(201)

        client
            .createOrder(ANNA, key, 2)
            .expectStatus()
            .isEqualTo(422)
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("idempotency_key_reused")
    }

    /** One seat not held: the whole order is refused, and the seats already ORDERED go back to HELD. */
    @Test
    fun `a seat not held by the customer gives 409 seat_not_held, and no order is saved`() {
        client.givenHeld(ANNA, 1)

        client
            .createOrder(ANNA, UUID.randomUUID(), 1, 2)
            .expectStatus()
            .isEqualTo(409)
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("seat_not_held")

        assertThat(jdbc.orderCount()).isZero()
        assertThat(jdbc.seatStatus(1)).isEqualTo("HELD")
    }

    @Test
    fun `the order of another customer is not found - 404`() {
        client.givenHeld(ANNA, 1)
        val id = client.givenOrder(ANNA, 1)

        client.getOrder(BEN, id).expectStatus().isEqualTo(404)
    }

    @Test
    fun `a paid order is cancelled and its seats freed - a second request gives 200`() {
        client.givenHeld(ANNA, 1)
        val id = client.givenOrder(ANNA, 1)
        jdbc.markPaid(id)

        client
            .cancelOrder(ANNA, id)
            .expectStatus()
            .isEqualTo(201)
            .expectBody()
            .jsonPath("$.status")
            .isEqualTo("CANCELLED")
        assertThat(jdbc.seatStatus(1)).isEqualTo("FREE")

        client.cancelOrder(ANNA, id).expectStatus().isEqualTo(200)
    }
}

// ---- Requests on the orders. Seats F1 to F10 of session 1 of event 1 (test-data.sql) ----

/** An order of the given seats, each with the same holder. */
fun RestTestClient.createOrder(
    customer: CustomerId,
    key: UUID,
    vararg numbers: Int,
): RestTestClient.ResponseSpec {
    val items =
        numbers.joinToString(",") {
            """{"seat": {"sectorId": "1", "row": "F", "number": $it}, "holder": {"firstName": "Anna", "lastName": "Rossi"}}"""
        }
    return post()
        .uri("/orders")
        .header(USER_HEADER, customer.value.toString())
        .header("Idempotency-Key", key.toString())
        .contentType(MediaType.APPLICATION_JSON)
        .body("""{"session": {"eventId": "1", "sessionId": "1"}, "customerEmail": "anna@example.com", "items": [$items]}""")
        .exchange()
}

/** Arrange: the customer orders the seats with a new key (201 checked). Returns the id of the order. */
fun RestTestClient.givenOrder(
    customer: CustomerId,
    vararg numbers: Int,
): Long {
    val body =
        createOrder(customer, UUID.randomUUID(), *numbers)
            .expectStatus()
            .isEqualTo(201)
            .returnResult(String::class.java)
            .responseBody
    return JsonPath.read<String>(body, "$.id").toLong()
}

private fun RestTestClient.getOrder(
    customer: CustomerId,
    id: Long,
): RestTestClient.ResponseSpec =
    get()
        .uri("/orders/$id")
        .header(USER_HEADER, customer.value.toString())
        .exchange()

private fun RestTestClient.cancelOrder(
    customer: CustomerId,
    id: Long,
): RestTestClient.ResponseSpec =
    post()
        .uri("/orders/$id/cancellation")
        .header(USER_HEADER, customer.value.toString())
        .contentType(MediaType.APPLICATION_JSON)
        .body("""{"reason": "Cannot attend"}""")
        .exchange()

// ---- SQL: what no endpoint shows or does yet ----

/** The order becomes PAID and its seats SOLD, as the payment would do: no endpoint does it yet. */
fun JdbcClient.markPaid(orderId: Long) {
    sql(
        """
        UPDATE orders
        SET status = 'PAID', paid_at = now(), payment_url = NULL, saga_state = 'COMPLETED', saga_deadline = NULL
        WHERE id = :id
        """,
    ).param("id", orderId)
        .update()
    sql(
        """
        UPDATE session_seat ss SET status = 'SOLD'
        FROM order_item oi
        WHERE oi.order_id = :id
          AND ss.event_id = oi.event_id AND ss.session_id = oi.session_id AND ss.venue_id = oi.venue_id
          AND ss.sector_id = oi.sector_id AND ss.row = oi.row AND ss.number = oi.number
        """,
    ).param("id", orderId)
        .update()
}

private fun JdbcClient.seatStatus(number: Int): String =
    sql("SELECT status FROM session_seat WHERE number = :number")
        .param("number", number)
        .query(String::class.java)
        .single()

private fun JdbcClient.orderCount(): Long = sql("SELECT count(*) FROM orders").query(Long::class.java).single()
