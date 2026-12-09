package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.common.domain.SeatRef
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import it.polito.wa2.inventoryorders.common.handler.toCustomerId
import it.polito.wa2.inventoryorders.common.handler.toEventId
import it.polito.wa2.inventoryorders.common.handler.toRow
import it.polito.wa2.inventoryorders.common.handler.toSeatNumber
import it.polito.wa2.inventoryorders.common.handler.toSectorId
import it.polito.wa2.inventoryorders.common.handler.toSessionId
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.service.HoldService
import it.polito.wa2.inventoryorders.seats.service.PlaceHoldResult
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

/** The hold is a sub-resource of the seat of a session (ADR-0006). */
private const val HOLD_PATH = "/events/{eventId}/sessions/{sessionId}/seats/{sectorId}/{row}/{number}/hold"

@RestController
@RequestMapping("/api/v1")
class HoldController(
    private val holds: HoldService,
) {
    /** holdSeat: 201 if held now, 200 if the caller already held it (ADR-0006). */
    @PostMapping(HOLD_PATH)
    fun hold(
        @PathVariable eventId: String,
        @PathVariable sessionId: String,
        @PathVariable sectorId: String,
        @PathVariable row: String,
        @PathVariable number: Int,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<HoldResponse> {
        val id = sessionSeatId(eventId, sessionId, sectorId, row, number)
        val result = holds.placeHold(id, customerId(customer))
        val response =
            when (result) {
                is PlaceHoldResult.Placed -> ResponseEntity.created(holdUri(id))
                is PlaceHoldResult.AlreadyHeld -> ResponseEntity.ok()
            }
        val body = result.seat.toDto()
        return response
            .cacheControl(CacheControl.noStore())
            .eTag(HoldToken(body.token).toETag())
            .body(body)
    }

    /** getHold: the hold of the caller, with its token as ETag. */
    @GetMapping(HOLD_PATH)
    fun get(
        @PathVariable eventId: String,
        @PathVariable sessionId: String,
        @PathVariable sectorId: String,
        @PathVariable row: String,
        @PathVariable number: Int,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<HoldResponse> {
        val body = holds.getHold(sessionSeatId(eventId, sessionId, sectorId, row, number), customerId(customer)).toDto()
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .eTag(HoldToken(body.token).toETag())
            .body(body)
    }

    /** releaseSeat: If-Match with the token is required (ADR-0006). */
    @DeleteMapping(HOLD_PATH)
    fun release(
        @PathVariable eventId: String,
        @PathVariable sessionId: String,
        @PathVariable sectorId: String,
        @PathVariable row: String,
        @PathVariable number: Int,
        @RequestHeader(name = "If-Match") ifMatch: String,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<Void> {
        val id = sessionSeatId(eventId, sessionId, sectorId, row, number)
        val token = ifMatch.toHoldToken("If-Match")
        holds.releaseHold(id, customerId(customer), token)
        return ResponseEntity.noContent().build()
    }

    /** listHolds: the active holds of the caller, in every session. */
    @GetMapping("/holds")
    fun list(
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<HoldListResponse> =
        ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .body(holds.listHolds(customerId(customer)).toDto())

    /** The seat of the path, as domain types. */
    private fun sessionSeatId(
        eventId: String,
        sessionId: String,
        sectorId: String,
        row: String,
        number: Int,
    ) = SessionSeatId(
        SessionRef(eventId.toEventId("eventId"), sessionId.toSessionId("sessionId")),
        SeatRef(sectorId.toSectorId("sectorId"), row.toRow("row"), number.toSeatNumber("number")),
    )

    /** The user of the header, as a customer. */
    private fun customerId(customer: String) = customer.toCustomerId(USER_HEADER)

    /** Location of a new hold: the URI of the hold itself, as seen through the gateway. */
    private fun holdUri(id: SessionSeatId): URI =
        UriComponentsBuilder
            .fromPath("/api/v1$HOLD_PATH")
            .encode()
            .buildAndExpand(
                id.session.eventId.value,
                id.session.sessionId.value,
                id.seat.sectorId.value,
                id.seat.row.value,
                id.seat.number.value,
            ).toUri()
}
