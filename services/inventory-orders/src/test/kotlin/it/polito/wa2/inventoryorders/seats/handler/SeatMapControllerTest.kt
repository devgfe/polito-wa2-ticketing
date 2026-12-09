package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.client.RestTestClient

class SeatMapControllerTest : IntegrationTest() {
    @Test
    fun `the map shows held and ordered seats as HELD, sold seats as SOLD`() {
        client.givenHeld(ANNA, 1)
        jdbc.sql("UPDATE session_seat SET status = 'ORDERED' WHERE number = 2").update()
        jdbc.sql("UPDATE session_seat SET status = 'SOLD' WHERE number = 3").update()

        client
            .getSeatMap()
            .expectStatus()
            .isEqualTo(200)
            .expectBody()
            .jsonPath("$.seats[0].status")
            .isEqualTo("HELD") // F1
            .jsonPath("$.seats[1].status")
            .isEqualTo("HELD") // F2
            .jsonPath("$.seats[2].status")
            .isEqualTo("SOLD") // F3
            .jsonPath("$.seats[3].status")
            .isEqualTo("FREE") // F4
    }

    @Test
    fun `If-None-Match gives 304 until a seat changes`() {
        val etag =
            client
                .getSeatMap()
                .returnResult()
                .responseHeaders.eTag!!

        client.getSeatMap(ifNoneMatch = etag).expectStatus().isEqualTo(304)

        client.givenHeld(ANNA, 1)

        client.getSeatMap(ifNoneMatch = etag).expectStatus().isEqualTo(200)
    }
}

// ---- Requests on the seat map: only these tests use them ----

private fun RestTestClient.getSeatMap(ifNoneMatch: String? = null): RestTestClient.ResponseSpec =
    get()
        .uri("/events/1/sessions/1/seats")
        .apply { if (ifNoneMatch != null) header("If-None-Match", ifNoneMatch) }
        .exchange()
