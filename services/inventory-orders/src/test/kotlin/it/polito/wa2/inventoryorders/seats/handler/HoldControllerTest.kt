package it.polito.wa2.inventoryorders.seats.handler

import com.jayway.jsonpath.JsonPath
import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.BEN
import it.polito.wa2.inventoryorders.IntegrationTest
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.client.RestTestClient
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class HoldControllerTest : IntegrationTest() {
    @Test
    fun `holding a free seat gives 201, repeating it gives 200 with the same token`() {
        val etag = client.givenHeld(ANNA, 1)

        client
            .holdSeat(ANNA, 1)
            .expectStatus()
            .isEqualTo(200)
            .expectHeader()
            .valueEquals("ETag", etag)
    }

    @Test
    fun `a seat held by another customer gives 409 seat_taken`() {
        client.givenHeld(ANNA, 1)

        client
            .holdSeat(BEN, 1)
            .expectStatus()
            .isEqualTo(409)
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("seat_taken")
    }

    @Test
    fun `releasing needs the current token - 412 with an old one, 204 with the current one`() {
        val old = client.givenHeld(ANNA, 1)
        client.releaseSeat(ANNA, 1, old).expectStatus().isEqualTo(204)
        val current = client.givenHeld(ANNA, 1)

        client.releaseSeat(ANNA, 1, old).expectStatus().isEqualTo(412)
        client.releaseSeat(ANNA, 1, current).expectStatus().isEqualTo(204)
        client.givenHeld(BEN, 1) // free again: another customer gets it
    }

    /** The overselling test: one seat, many customers at the same time, only one wins (ADR-0003). */
    @Test
    fun `parallel holds of one seat - exactly one customer gets it`() {
        val customers = List(10) { CustomerId(UUID.randomUUID()) }

        val statuses =
            Executors.newVirtualThreadPerTaskExecutor().use { pool ->
                customers
                    .map {
                        pool.submit<Int> {
                            client
                                .holdSeat(it, 1)
                                .returnResult()
                                .status
                                .value()
                        }
                    }.map { it.get() }
            }

        assertThat(statuses.count { it == 201 }).isEqualTo(1)
        assertThat(statuses.count { it == 409 }).isEqualTo(9)
    }

    /** The limit holds under concurrency: the requests of one customer are counted one at a time (ADR-0003). */
    @Test
    fun `parallel holds of one customer on five seats - four succeed, one gets hold_limit_reached`() {
        val results =
            Executors.newVirtualThreadPerTaskExecutor().use { pool ->
                (1..5)
                    .map { number -> pool.submit(Callable { client.holdSeat(ANNA, number).returnResult(String::class.java) }) }
                    .map { it.get() }
            }

        assertThat(results.count { it.status.value() == 201 }).isEqualTo(4)
        assertThat(results.filter { it.status.value() == 409 }.map { JsonPath.read<String>(it.responseBody, "$.code") })
            .containsExactly("hold_limit_reached")
    }
}

// ---- Requests on the holds, also used by other tests. Seats F1 to F10 of session 1 of event 1 (test-data.sql) ----

private fun holdPath(number: Int) = "/events/1/sessions/1/seats/1/F/$number/hold"

fun RestTestClient.holdSeat(
    customer: CustomerId,
    number: Int,
): RestTestClient.ResponseSpec =
    post()
        .uri(holdPath(number))
        .header(USER_HEADER, customer.toString())
        .exchange()

/** Holds the seat, checks the 201 and its ETag, and returns the ETag of the new hold. */
fun RestTestClient.givenHeld(
    customer: CustomerId,
    number: Int,
): String =
    holdSeat(customer, number)
        .expectStatus()
        .isEqualTo(201)
        .expectHeader()
        .exists("ETag")
        .returnResult()
        .responseHeaders.eTag!!

fun RestTestClient.releaseSeat(
    customer: CustomerId,
    number: Int,
    etag: String,
): RestTestClient.ResponseSpec =
    delete()
        .uri(holdPath(number))
        .header(USER_HEADER, customer.toString())
        .header("If-Match", etag)
        .exchange()
