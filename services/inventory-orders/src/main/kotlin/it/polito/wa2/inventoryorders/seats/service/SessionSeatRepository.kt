package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SeatRef
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatMapEntry
import it.polito.wa2.inventoryorders.seats.domain.SeatMapVersion
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import java.time.Instant

/**
 * Port on session_seat and on the read-only copies of the catalogue. The only one that changes session_seat.
 */
interface SessionSeatRepository {
    /** Whether the sales of the session are open at now; null if the session does not exist. */
    fun isOnSale(
        session: SessionRef,
        now: Instant,
    ): Boolean?

    /** The version of the seat map of the session; null if the session does not exist. */
    fun versionOf(session: SessionRef): SeatMapVersion?

    /**
     * Adds one to the version of the seat map, in the same transaction as the change that made it stale,
     * and returns the new version.
     */
    fun bumpVersion(session: SessionRef): SeatMapVersion

    /** Every seat of the session in its current state, with its price tier; empty if the session has none. */
    fun seatsOf(session: SessionRef): List<SeatMapEntry>

    /** The seat in its current state; null if the session has no such seat. */
    fun find(id: SessionSeatId): SessionSeat?

    /** The seats held by the customer at now, in every session, sorted by expiry. */
    fun seatsHeldBy(
        customer: CustomerId,
        now: Instant,
    ): List<SessionSeat>

    /**
     * Counts the seats that the customer has in the session at now: seats held and not expired,
     * and seats in a PENDING order. Both count toward the limit per session (ADR-0003).
     * The seat [except] is the one of the current request: it is left out, so the customer
     * can repeat a request on a seat they already have.
     * The caller takes the CustomerLock first, so two requests of the customer never count at the same time.
     */
    fun countHeldOrOrdered(
        customer: CustomerId,
        session: SessionRef,
        except: SeatRef,
        now: Instant,
    ): Int

    /**
     * Holds the seat until expiresAt, if at now it is free or its hold has expired (ADR-0003).
     * Returns the new hold, or null if no row changed.
     */
    fun markHeld(
        id: SessionSeatId,
        customer: CustomerId,
        now: Instant,
        expiresAt: Instant,
    ): SeatState.Held?

    /** Frees the seat only if the customer holds it with this token (ADR-0006); true if a row changed. */
    fun releaseHeld(
        id: SessionSeatId,
        customer: CustomerId,
        token: HoldToken,
    ): Boolean

    /**
     * Moves the seat from HELD to ORDERED, if the customer holds it at now (ADR-0003).
     * Returns its price, in the currency of the event; null if no row changed.
     */
    fun markOrdered(
        id: SessionSeatId,
        customer: CustomerId,
        now: Instant,
    ): Cents?

    /** Moves an ORDERED seat to SOLD, when the payment is captured (ADR-0010); true if a row changed. */
    fun markSold(id: SessionSeatId): Boolean

    /** Frees an ORDERED seat, when the payment fails or expires before capture (ADR-0010); true if a row changed. */
    fun releaseOrdered(id: SessionSeatId): Boolean

    /** Frees a SOLD seat, when its order is cancelled (ADR-0005); true if a row changed. */
    fun releaseSold(id: SessionSeatId): Boolean

    /**
     * Frees at most max seats whose hold expired at now, skipping the rows locked by other transactions,
     * so several replicas never free the same seat (ADR-0003). Returns them sorted by session.
     */
    fun releaseExpired(
        now: Instant,
        max: Int,
    ): List<SessionSeatId>
}
