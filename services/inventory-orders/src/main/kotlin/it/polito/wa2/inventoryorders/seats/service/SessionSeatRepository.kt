package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.common.SessionSeatId
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import java.time.Instant

/** Port on session_seat and on the read-only copies of the catalogue. */
interface SessionSeatRepository {

    /** Whether the sales of the session are open at now; null if the session does not exist. */
    fun isOnSale(session: SessionRef, now: Instant): Boolean?

    /** The seat in its current state; null if the session has no such seat. */
    fun find(id: SessionSeatId): SessionSeat?

    /**
     * Makes the other requests of this customer wait until the end of the transaction,
     * so that two of them never count the seats of the customer at the same time (ADR-0003).
     */
    fun lockCustomer(customer: CustomerId)

    /**
     * Counts the seats that the customer has in the session at now: seats held and not expired,
     * and seats in a PENDING order. Both count toward the limit per session (ADR-0003).
     * The seat [except] is the one of the current request: it is left out, so the customer
     * can repeat a request on a seat they already have.
     */
    fun countHeldOrOrdered(customer: CustomerId, session: SessionRef, except: SeatRef, now: Instant): Int

    /**
     * Holds the seat until expiresAt, if at now it is free or its hold has expired, in one UPDATE (ADR-0003).
     * Returns the new hold, or null if no row changed.
     */
    fun tryHold(id: SessionSeatId, customer: CustomerId, now: Instant, expiresAt: Instant): SeatState.Held?

    /** Frees the seat only if the customer holds it with this token (ADR-0006); true if a row changed. */
    fun release(id: SessionSeatId, customer: CustomerId, token: HoldToken): Boolean

    /** The seats held by the customer at now, in every session, sorted by expiry. */
    fun activeHolds(customer: CustomerId, now: Instant): List<SessionSeat>
}