package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.common.service.CustomerLock
import it.polito.wa2.inventoryorders.config.SeatsProperties
import it.polito.wa2.inventoryorders.errors.HoldChanged
import it.polito.wa2.inventoryorders.errors.HoldLimitReached
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.errors.SalesClosed
import it.polito.wa2.inventoryorders.errors.SeatTaken
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/** Result of placeHold: in both cases the caller now holds the seat. */
sealed interface PlaceHoldResult {
    val seat: SessionSeat

    /** Held now: 201 (ADR-0006). */
    data class Placed(
        override val seat: SessionSeat,
    ) : PlaceHoldResult

    /** Already held by the caller: 200, with the same token and expiry (ADR-0006). */
    data class AlreadyHeld(
        override val seat: SessionSeat,
    ) : PlaceHoldResult
}

/**
 * The use cases of the holds: place, read, release, list. Each one reads the clock once.
 * Reads go to the repository; changes go through SeatService, which also publishes them.
 */
@Service
class HoldService(
    private val seats: SessionSeatRepository,
    private val seatService: SeatService,
    private val customerLock: CustomerLock,
    private val clock: Clock,
    private val props: SeatsProperties,
) {
    @Transactional
    fun placeHold(
        id: SessionSeatId,
        customer: CustomerId,
    ): PlaceHoldResult {
        val now = clock.instant()

        // 1. The session exists and its sales are open
        val onSale = seats.isOnSale(id.session, now) ?: throw NotFound("${id.session}")
        if (!onSale) throw SalesClosed(id.session)

        // 2. Limit per customer: held seats and seats in a PENDING order both count (ADR-0003).
        //    The lock makes parallel requests of this customer count one after the other;
        //    the requested seat is not counted, so repeating the POST is not refused
        customerLock.lock(customer)
        val limit = props.maxHoldsPerSession
        if (seats.countHeldOrOrdered(customer, id.session, id.seat, now) >= limit) {
            throw HoldLimitReached(limit)
        }

        // 3. One conditional UPDATE decides who gets the seat (ADR-0003)
        seatService.markHeld(id, customer, now, now.plus(props.holdTtl))?.let {
            return PlaceHoldResult.Placed(SessionSeat(id, it))
        }

        // 4. No row changed: read the seat to know why (ADR-0003)
        val current = seats.find(id) ?: throw NotFound("seat ${id.seat} of ${id.session}")
        if (current.isHeldBy(customer, now)) return PlaceHoldResult.AlreadyHeld(current)
        throw SeatTaken(id.seat) // held by another customer, in an order or sold
    }

    /** An ORDERED seat is no longer a hold: 404, the customer finds it in the order. */
    @Transactional(readOnly = true)
    fun getHold(
        id: SessionSeatId,
        customer: CustomerId,
    ): SessionSeat =
        seats.find(id)?.takeIf { it.isHeldBy(customer, clock.instant()) }
            ?: throw NotFound("hold of seat ${id.seat} of ${id.session}")

    @Transactional
    fun releaseHold(
        id: SessionSeatId,
        customer: CustomerId,
        token: HoldToken,
    ) {
        val now = clock.instant()
        if (seatService.releaseHeld(id, customer, token, now)) return // released now: 204

        val current = seats.find(id) ?: throw NotFound("seat ${id.seat} of ${id.session}")
        if (current.isHeldWithOtherToken(customer, token, now)) throw HoldChanged(id.seat) // stale If-Match: 412
        // No longer held by the caller (free, expired, held by another, ordered or sold): 204 (ADR-0006)
    }

    @Transactional(readOnly = true)
    fun listHolds(customer: CustomerId): List<SessionSeat> = seats.seatsHeldBy(customer, clock.instant())
    
    /** Frees the seats whose hold has expired, at most max in one transaction (ADR-0003); returns how many. */
    @Transactional
    fun releaseExpired(max: Int): Int = seatService.releaseExpired(clock.instant(), max).size
}
