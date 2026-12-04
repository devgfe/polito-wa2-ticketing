package it.polito.wa2.inventoryorders.orders.service

import it.polito.wa2.inventoryorders.common.Cents
import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import java.time.Instant

/** What an order needs from a held seat: its price, in the currency of the event. */
data class HeldSeat(val price: Cents)

/** Port on session_seat for the orders. */
interface HeldSeatRepository {

    /**
     * Moves the seat from HELD to ORDERED in one UPDATE (ADR-0003), if the customer holds it at now.
     * Returns its price, or null if no row changed.
     */
    fun markOrdered(session: SessionRef, seat: SeatRef, customer: CustomerId, now: Instant): HeldSeat?

    /** Whether the seat is in a PENDING order of the customer. */
    fun isOrderedBy(session: SessionRef, seat: SeatRef, customer: CustomerId): Boolean
}