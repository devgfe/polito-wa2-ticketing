package it.polito.wa2.inventoryorders.orders.handler

import com.jayway.jsonpath.JsonPath
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.BEN
import it.polito.wa2.inventoryorders.IntegrationTest
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import it.polito.wa2.inventoryorders.seats.handler.holdAndGetETag
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.client.RestTestClient
import java.util.UUID

class OrderControllerTest : IntegrationTest() {

    @Test
    fun `an order of held seats gives 201, and its seats become ORDERED`() {
        client.holdAndGetETag(ANNA, 1)
        client.holdAndGetETag(ANNA, 2)

        client.createOrder(ANNA, UUID.randomUUID(), 1, 2)
            .expectStatus().isEqualTo(201)
            .expectHeader().valueMatches("Location", ".*/api/v1/orders/1")
            .expectBody()
            .jsonPath("$.status").isEqualTo("PENDING")
            .jsonPath("$.total.amount").isEqualTo("90.00")

        assertThat(seatStatus(1)).isEqualTo("ORDERED")
        assertThat(seatStatus(2)).isEqualTo("ORDERED")
    }

    /** The client lost the first answer and retries: it gets the same 201 (ADR-0005). */
    @Test
    fun `a retry with the same key gives the same order`() {
        client.holdAndGetETag(ANNA, 1)
        val key = UUID.randomUUID()

        val first = client.createOrder(ANNA, key, 1).expectStatus().isEqualTo(201).returnResult().responseHeaders.location
        val retry = client.createOrder(ANNA, key, 1).expectStatus().isEqualTo(201).returnResult().responseHeaders.location

        assertThat(retry).isEqualTo(first)
    }

    @Test
    fun `the same key for another request gives 422 idempotency_key_reused`() {
        client.holdAndGetETag(ANNA, 1)
        client.holdAndGetETag(ANNA, 2)
        val key = UUID.randomUUID()
        client.createOrder(ANNA, key, 1).expectStatus().isEqualTo(201)

        client.createOrder(ANNA, key, 2)
            .expectStatus().isEqualTo(422)
            .expectBody().jsonPath("$.code").isEqualTo("idempotency_key_reused")
    }

    /** One seat not held: the whole order is refused, and the seats already ORDERED go back to HELD. */
    @Test
    fun `a seat not held by the customer gives 409 seat_not_held, and no order is saved`() {
        client.holdAndGetETag(ANNA, 1)

        client.createOrder(ANNA, UUID.randomUUID(), 1, 2)
            .expectStatus().isEqualTo(409)
            .expectBody().jsonPath("$.code").isEqualTo("seat_not_held")

        assertThat(jdbc.sql("SELECT count(*) FROM orders").query(Long::class.java).single()).isZero()
        assertThat(seatStatus(1)).isEqualTo("HELD")
    }

    @Test
    fun `the order of another customer is not found - 404`() {
        client.holdAndGetETag(ANNA, 1)
        val id = client.createOrderAndGetId(ANNA, 1)

        client.get().uri("/orders/$id").header(USER_HEADER, BEN.toString()).exchange()
            .expectStatus().isEqualTo(404)
    }

    @Test
    fun `a paid order is cancelled and its seats freed - a second request gives 200`() {
        client.holdAndGetETag(ANNA, 1)
        val id = client.createOrderAndGetId(ANNA, 1)
        jdbc.markPaid(id)

        cancel(id)
            .expectStatus().isEqualTo(201)
            .expectBody().jsonPath("$.status").isEqualTo("CANCELLED")
        assertThat(seatStatus(1)).isEqualTo("FREE")

        cancel(id).expectStatus().isEqualTo(200)
    }

    private fun cancel(id: Long) =
        client.post().uri("/orders/$id/cancellation")
            .header(USER_HEADER, ANNA.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .body("""{"reason": "Cannot attend"}""")
            .exchange()

    private fun seatStatus(number: Int): String =
        jdbc.sql("SELECT status FROM session_seat WHERE number = :number")
            .param("number", number)
            .query(String::class.java)
            .single()
}

// ---- Requests on the orders, also used by other tests. Seats F1 to F10 of session 1 of event 1 (test-data.sql) ----

/** An order of the given seats, each with the same holder. */
fun RestTestClient.createOrder(customer: CustomerId, key: UUID, vararg numbers: Int): RestTestClient.ResponseSpec {
    val items = numbers.joinToString(",") {
        """{"seat": {"sectorId": "1", "row": "F", "number": $it}, "holder": {"firstName": "Anna", "lastName": "Rossi"}}"""
    }
    return post().uri("/orders")
        .header(USER_HEADER, customer.toString())
        .header("Idempotency-Key", key.toString())
        .contentType(MediaType.APPLICATION_JSON)
        .body("""{"session": {"eventId": "1", "sessionId": "1"}, "customerEmail": "anna@example.com", "items": [$items]}""")
        .exchange()
}

/** Orders the seats with a new key, checks the 201, and returns the id of the new order. */
fun RestTestClient.createOrderAndGetId(customer: CustomerId, vararg numbers: Int): Long {
    val body = createOrder(customer, UUID.randomUUID(), *numbers)
        .expectStatus().isEqualTo(201)
        .returnResult(String::class.java).responseBody
    return JsonPath.read<String>(body, "$.id").toLong()
}

/** The order becomes PAID and its seats SOLD, as the payment would do: no endpoint does it yet. */
fun JdbcClient.markPaid(orderId: Long) {
    sql("UPDATE orders SET status = 'PAID', paid_at = now() WHERE id = :id")
        .param("id", orderId)
        .update()
    sql(
        """
        UPDATE session_seat ss SET status = 'SOLD'
        FROM order_item oi
        WHERE oi.order_id = :id
          AND ss.event_id = oi.event_id AND ss.session_id = oi.session_id AND ss.venue_id = oi.venue_id
          AND ss.sector_id = oi.sector_id AND ss.row = oi.row AND ss.number = oi.number
        """
    )
        .param("id", orderId)
        .update()
}