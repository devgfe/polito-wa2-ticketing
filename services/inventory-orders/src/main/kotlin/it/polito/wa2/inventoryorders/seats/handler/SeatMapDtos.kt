package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.common.handler.SeatRefDto
import it.polito.wa2.inventoryorders.common.handler.toDto
import it.polito.wa2.inventoryorders.seats.domain.SeatChanged
import it.polito.wa2.inventoryorders.seats.domain.SeatMap
import it.polito.wa2.inventoryorders.seats.domain.SeatMapEntry
import it.polito.wa2.inventoryorders.seats.domain.SeatMapVersion
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import java.time.Instant

// ---- SeatMapVersion: the ETag of getSeatMap, between double quotes ----

fun SeatMapVersion.toETag() = "\"$value\""

// ---- SeatState: FREE, HELD or SOLD on the wire (schema SeatStatus of openapi.yaml) ----

/**
 * The state that the other customers see at now: an expired hold is free (ADR-0003),
 * and a seat in an order is held, because it is taken either way.
 */
fun SeatState.toDto(now: Instant): String =
    when (this) {
        SeatState.Free -> "FREE"
        is SeatState.Held -> if (isActiveAt(now)) "HELD" else "FREE"
        SeatState.Ordered -> "HELD"
        SeatState.Sold -> "SOLD"
    }

// ---- SeatMapEntry: schema SeatMapEntry of openapi.yaml, only in the responses ----

data class SeatMapEntryResponse(
    val seat: SeatRefDto,
    val priceTierId: String,
    val status: String,
)

/** The seat with its state as it was at now. */
fun SeatMapEntry.toDto(now: Instant) =
    SeatMapEntryResponse(
        seat = seat.id.seat.toDto(),
        priceTierId = priceTierId.toDto(),
        status = seat.state.toDto(now),
    )

// ---- SeatMap: schema SeatMap of openapi.yaml, only in the responses ----

data class SeatMapResponse(
    val seats: List<SeatMapEntryResponse>,
)

/** Every seat as it was at readAt, the moment the map was read. */
fun SeatMap.toDto() = SeatMapResponse(seats = seats.map { it.toDto(readAt) })

// ---- SeatChanged: schema SeatChange of openapi.yaml, one event of the seat stream ----

data class SeatChangeResponse(
    val seat: SeatRefDto,
    val status: String,
)

/** The state just written, as it was at the instant of the change. */
fun SeatChanged.toDto() = SeatChangeResponse(seat = id.seat.toDto(), status = state.toDto(at))
