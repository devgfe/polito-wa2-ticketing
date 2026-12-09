package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.common.handler.SeatRefDto
import it.polito.wa2.inventoryorders.common.handler.SessionRefDto
import it.polito.wa2.inventoryorders.common.handler.field
import it.polito.wa2.inventoryorders.common.handler.toDto
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import java.time.Instant
import java.util.UUID

// ---- HoldToken: a UUID in the body; an ETag, between double quotes, in the headers ----

/** If-Match → token. Anything that is not the ETag of a hold is refused. */
fun String.toHoldToken(name: String) = field(name) { HoldToken(UUID.fromString(removeSurrounding("\""))) }

fun HoldToken.toETag() = "\"$value\""

fun HoldToken.toDto(): UUID = value

// ---- A held SessionSeat ----

/** A hold in the responses: schema Hold of openapi.yaml. */
data class HoldResponse(
    val session: SessionRefDto,
    val seat: SeatRefDto,
    val token: UUID,
    val expiresAt: Instant,
)

/** Response of GET /holds: schema HoldList of openapi.yaml. */
data class HoldListResponse(
    val items: List<HoldResponse>,
)

/** HoldService returns only held seats: any other state is a bug. */
fun SessionSeat.toDto(): HoldResponse {
    val hold = state as? SeatState.Held ?: error("seat $id is not held")
    return HoldResponse(
        session = id.session.toDto(),
        seat = id.seat.toDto(),
        token = hold.token.toDto(),
        expiresAt = hold.expiresAt,
    )
}

/** The holds of the caller: schema HoldList of openapi.yaml. */
fun List<SessionSeat>.toDto() = HoldListResponse(items = map { it.toDto() })
