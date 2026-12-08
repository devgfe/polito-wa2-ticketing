package it.polito.wa2.inventoryorders.sales.handler

import it.polito.wa2.inventoryorders.ANNA
import it.polito.wa2.inventoryorders.IntegrationTest
import it.polito.wa2.inventoryorders.ORGANIZER
import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import it.polito.wa2.inventoryorders.orders.handler.givenOrder
import it.polito.wa2.inventoryorders.orders.handler.markPaid
import it.polito.wa2.inventoryorders.sales.domain.OrganizerId
import it.polito.wa2.inventoryorders.seats.handler.givenHeld
import org.junit.jupiter.api.Test

class SalesControllerTest : IntegrationTest() {
    /** Anna is a user too: read as an organizer, she is not the one of event 1. */
    @Test
    fun `only the organizer of the event reads its sales - 403 for anyone else`() {
        getSales(OrganizerId(ANNA.value))
            .expectStatus()
            .isEqualTo(403)
            .expectBody()
            .jsonPath("$.code")
            .isEqualTo("forbidden")
    }

    /** The total is what the PAID orders paid, even if the price of the tier changed later (ADR-0005). */
    @Test
    fun `the total is what the paid orders paid - a later price change or a pending order does not count`() {
        (1..3).forEach { client.givenHeld(ANNA, it) }
        jdbc.markPaid(client.givenOrder(ANNA, 1, 2)) // paid: F1 and F2 at 45.00
        client.givenOrder(ANNA, 3) // pending: F3
        jdbc.sql("UPDATE price_tier SET price = 6000").update() // the tier now costs 60.00

        getSales(ORGANIZER)
            .expectStatus()
            .isEqualTo(200)
            .expectBody()
            .jsonPath("$.sold")
            .isEqualTo(2)
            .jsonPath("$.total.amount")
            .isEqualTo("90.00")
            .jsonPath("$.sessions[0].priceTiers[0].onSale")
            .isEqualTo(10)
            .jsonPath("$.sessions[0].priceTiers[0].sold")
            .isEqualTo(2)
            .jsonPath("$.sessions[0].priceTiers[0].total.amount")
            .isEqualTo("90.00")
    }

    private fun getSales(organizer: OrganizerId) =
        client
            .get()
            .uri("/events/1/sales")
            .header(USER_HEADER, organizer.toString())
            .exchange()
}
