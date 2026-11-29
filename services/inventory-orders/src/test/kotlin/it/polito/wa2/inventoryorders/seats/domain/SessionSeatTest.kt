package it.polito.wa2.inventoryorders.seats.domain

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.common.SessionSeatId
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class SessionSeatTest {

    @Test
    fun `SessionSeat Free has correct id`() {
        val id = SessionSeatId(SessionRef(1L, 2L), SeatRef(3L, "A", 1))
        val freeSeat = SessionSeat.Free(id)

        assertEquals(id, freeSeat.id)
    }

    @Test
    fun `Held isHeldAt returns true if not expired`() {
        val id = SessionSeatId(SessionRef(1L, 2L), SeatRef(3L, "A", 1))
        val customer = CustomerId(UUID.randomUUID())
        val now = Instant.now()
        val expiresAt = now.plus(10, ChronoUnit.MINUTES)

        val heldSeat = SessionSeat.Held(
            id,
            Hold(customer, UUID.randomUUID(), expiresAt)
        )

        assertTrue(heldSeat.isHeldAt(now))
        assertFalse(heldSeat.isHeldAt(expiresAt))
    }

    @Test
    fun `Held heldBy returns non-null if customer holds and not expired`() {
        val id = SessionSeatId(SessionRef(1L, 2L), SeatRef(3L, "A", 1))
        val customer = CustomerId(UUID.randomUUID())
        val now = Instant.now()

        val heldSeat = SessionSeat.Held(
            id,
            Hold(customer, UUID.randomUUID(), now.plus(10, ChronoUnit.MINUTES))
        )

        assertEquals(heldSeat, heldSeat.heldBy(customer, now))
        // Different customer:
        assertEquals(null, heldSeat.heldBy(CustomerId(UUID.randomUUID()), now))
    }

    @Test
    fun `Free and Sold cannot be held by customer`() {
        val id = SessionSeatId(SessionRef(1L, 2L), SeatRef(3L, "A", 1))
        val customer = CustomerId(UUID.randomUUID())

        val freeSeat: SessionSeat = SessionSeat.Free(id)
        val soldSeat: SessionSeat = SessionSeat.Sold(id)

        assertEquals(null, freeSeat.heldBy(customer, Instant.now()))
        assertEquals(null, soldSeat.heldBy(customer, Instant.now()))
    }
}
