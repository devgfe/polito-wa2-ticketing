package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatChanged
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Every change of state of a seat, for the holds and for the orders. When the public can see the change,
 * it also makes a new version of the seat map and an event for the seat stream, so the callers cannot forget them.
 * MANDATORY: it runs only in the transaction of the caller, so the change, the version and the event commit together.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class SeatService(
    private val seats: SessionSeatRepository,
    private val events: ApplicationEventPublisher,
) {
    /** The new hold, or null if the seat is not free and its hold has not expired. */
    fun markHeld(
        id: SessionSeatId,
        customer: CustomerId,
        now: Instant,
        expiresAt: Instant,
    ): SeatState.Held? {
        val held = seats.markHeld(id, customer, now, expiresAt) ?: return null
        publishChange(id, held, now)
        return held
    }

    /** True if the customer held the seat with this token and it is free now. */
    fun releaseHeld(
        id: SessionSeatId,
        customer: CustomerId,
        token: HoldToken,
        now: Instant,
    ): Boolean {
        if (!seats.releaseHeld(id, customer, token)) return false
        publishChange(id, SeatState.Free, now)
        return true
    }

    /**
     * The price of the seat, or null if the customer does not hold it at now.
     * No new version: the public sees an ORDERED seat as HELD, as it was before.
     */
    fun markOrdered(
        id: SessionSeatId,
        customer: CustomerId,
        now: Instant,
    ): Cents? = seats.markOrdered(id, customer, now)

    /**
     * Marks every seat of a confirmed order as SOLD (ADR-0010).
     * On false the caller must fail, so that the rollback brings back the seats already changed.
     */
    fun markSold(ids: List<SessionSeatId>): Boolean = ids.all { seats.markSold(it) }

    /**
     * Frees every ORDERED seat of an order that failed or expired before capture (ADR-0010).
     * Each freed seat gets a new version and an event for the seat stream.
     */
    fun releaseOrdered(
        ids: List<SessionSeatId>,
        now: Instant,
    ): Boolean {
        if (!ids.all { seats.releaseOrdered(it) }) return false
        ids.forEach { publishChange(it, SeatState.Free, now) }
        return true
    }

    /**
     * True if every seat was SOLD and is free now.
     * On false the caller must fail, so that the rollback brings back the seats already freed.
     */
    fun releaseSold(
        ids: List<SessionSeatId>,
        now: Instant,
    ): Boolean {
        if (!ids.all { seats.releaseSold(it) }) return false
        ids.forEach { publishChange(it, SeatState.Free, now) }
        return true
    }

    /** Frees the seats whose hold expired at now, at most max; each one gets a new version and an event. */
    fun releaseExpired(
        now: Instant,
        max: Int,
    ): List<SessionSeatId> {
        val freed = seats.releaseExpired(now, max)
        freed.forEach { publishChange(it, SeatState.Free, now) }
        return freed
    }

    /** The seat stream sends the event only after the commit. */
    private fun publishChange(
        id: SessionSeatId,
        state: SeatState,
        now: Instant,
    ) {
        events.publishEvent(SeatChanged(id, state, now, seats.bumpVersion(id.session)))
    }
}
