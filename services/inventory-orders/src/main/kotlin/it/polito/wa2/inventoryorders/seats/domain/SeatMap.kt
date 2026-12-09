package it.polito.wa2.inventoryorders.seats.domain

import it.polito.wa2.inventoryorders.common.domain.PriceTierId
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import java.time.Instant

/** Version of the seat map of a session: 0 when the session is created, one more at every change (ETag of getSeatMap). */
data class SeatMapVersion(
    val value: Long,
) {
    init {
        require(value >= 0) { "a seat map version cannot be negative" }
    }

    override fun toString() = value.toString()
}

/** One seat of the seat map: the seat in its current state, and its price tier (schema SeatMapEntry of openapi.yaml). */
data class SeatMapEntry(
    val seat: SessionSeat,
    val priceTierId: PriceTierId,
)

/** The seat map of a session as read at readAt, with its version. */
data class SeatMap(
    val version: SeatMapVersion,
    val readAt: Instant,
    val seats: List<SeatMapEntry>,
)

/**
 * A seat changed state at the instant at, and the seat map reached this version.
 * Published by the services in the transaction of the change; the seat stream sends it after the commit.
 */
data class SeatChanged(
    val id: SessionSeatId,
    val state: SeatState,
    val at: Instant,
    val version: SeatMapVersion,
)
