package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SessionSeatId
import it.polito.wa2.inventoryorders.config.SeatsProperties
import it.polito.wa2.inventoryorders.errors.HoldChanged
import it.polito.wa2.inventoryorders.errors.HoldLimitReached
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.errors.SalesClosed
import it.polito.wa2.inventoryorders.errors.SeatInOrder
import it.polito.wa2.inventoryorders.errors.SeatTaken
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Result of placeHold: in both cases the caller now holds the seat. */
sealed interface PlaceHoldResult {
    val seat: SessionSeat.Held

    /** Held now: 201 (ADR-0006). */
    data class Placed(override val seat: SessionSeat.Held) : PlaceHoldResult

    /** Already held by the caller: 200, with the same token and expiry (ADR-0006). */
    data class AlreadyHeld(override val seat: SessionSeat.Held) : PlaceHoldResult
}

/** The use cases of the holds: place, read, release, list. Each one reads the clock once. */
@Service
class HoldService(
    private val seats: SessionSeatRepository,
    private val clock: Clock,
    private val props: SeatsProperties,
) {

    @Transactional
    fun placeHold(id: SessionSeatId, customer: CustomerId): PlaceHoldResult {
        val now = now()

        // 1. The session exists and its sales are open
        val onSale = seats.isOnSale(id.session, now) ?: throw NotFound("${id.session}")
        if (!onSale) throw SalesClosed(id.session)

        // 2. Limit per customer: held seats and seats in a PENDING order both count (ADR-0003).
        //    The lock makes parallel requests of this customer count one after the other;
        //    the requested seat is not counted, so repeating the POST is not refused
        seats.lockCustomer(customer)
        val limit = props.maxHoldsPerSession
        if (seats.countHeldOrOrdered(customer, id.session, id.seat, now) >= limit) {
            throw HoldLimitReached(limit)
        }

        // 3. One conditional UPDATE decides who gets the seat (ADR-0003)
        seats.tryHold(id, customer, now, now.plus(props.holdTtl))?.let { return PlaceHoldResult.Placed(it) }

        // 4. No row changed: read the seat to know why (ADR-0003)
        val current = seats.find(id) ?: throw NotFound("seat ${id.seat} of ${id.session}")
        current.heldBy(customer, now)?.let { return PlaceHoldResult.AlreadyHeld(it) }
        if (current.isOrderedBy(customer)) throw SeatInOrder(id.seat)
        throw SeatTaken(id.seat)
    }

    /** An ORDERED seat is no longer a hold: 404, the customer finds it in the order. */
    @Transactional(readOnly = true)
    fun getHold(id: SessionSeatId, customer: CustomerId): SessionSeat.Held =
        seats.find(id)?.heldBy(customer, now())
            ?: throw NotFound("hold of seat ${id.seat} of ${id.session}")

    @Transactional
    fun releaseHold(id: SessionSeatId, customer: CustomerId, token: HoldToken) {
        if (seats.release(id, customer, token)) return    // released now: 204

        val current = seats.find(id) ?: throw NotFound("seat ${id.seat} of ${id.session}")
        if (current.isOrderedBy(customer)) throw SeatInOrder(id.seat)    // in a PENDING order of the caller: 409
        if (current.isHeldAt(now())) throw HoldChanged(id.seat)          // held with another token: 412
        // Free, sold, expired or in the order of another customer: no longer held, 204 (ADR-0006)
    }

    @Transactional(readOnly = true)
    fun listHolds(customer: CustomerId): List<SessionSeat.Held> =
        seats.activeHolds(customer, now())

    /** The current time, to the microsecond: the precision that PostgreSQL keeps. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}