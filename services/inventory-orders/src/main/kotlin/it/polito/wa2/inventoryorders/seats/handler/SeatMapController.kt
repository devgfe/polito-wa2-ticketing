package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.common.handler.toEventId
import it.polito.wa2.inventoryorders.common.handler.toSessionId
import it.polito.wa2.inventoryorders.seats.service.SeatMapService
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/** The seat map of a session, read once or live: public, with no token and no customer (security: [] in openapi.yaml). */
@RestController
@RequestMapping("/api/v1/events/{eventId}/sessions/{sessionId}")
class SeatMapController(
    private val maps: SeatMapService,
    private val broadcaster: SeatStreamBroadcaster,
) {
    /**
     * getSeatMap: the map with its version as ETag. If-None-Match is checked against the version alone,
     * so a 304 never reads the seats; checkNotModified applies the HTTP rules (weak ETags, lists, *).
     */
    @GetMapping("/seats")
    fun map(
        @PathVariable eventId: String,
        @PathVariable sessionId: String,
        request: WebRequest,
    ): ResponseEntity<SeatMapResponse>? {
        val session = sessionRef(eventId, sessionId)
        if (request.checkNotModified(maps.version(session).toETag())) return null // Spring has already answered 304

        val map = maps.seatMap(session)
        return ResponseEntity
            .ok()
            .eTag(map.version.toETag())
            .body(map.toDto())
    }

    /** streamSeatMap: the event snapshot (the seat map) first, then one event seat for each change, and a heartbeat every 15 s. */
    @GetMapping("/seat-stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun stream(
        @PathVariable eventId: String,
        @PathVariable sessionId: String,
    ): SseEmitter = broadcaster.subscribe(sessionRef(eventId, sessionId))

    /** The session of the path, as a domain type. */
    private fun sessionRef(
        eventId: String,
        sessionId: String,
    ) = SessionRef(eventId.toEventId("eventId"), sessionId.toSessionId("sessionId"))
}
