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

    /** The seat, locked until the end of the transaction, if the customer holds it at now; null otherwise. */
    fun lockHeldSeat(session: SessionRef, seat: SeatRef, customer: CustomerId, now: Instant): HeldSeat?
}