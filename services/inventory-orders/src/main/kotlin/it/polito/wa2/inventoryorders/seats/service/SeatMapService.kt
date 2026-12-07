package it.polito.wa2.inventoryorders.seats.service

import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.seats.domain.SeatMap
import it.polito.wa2.inventoryorders.seats.domain.SeatMapVersion
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/** The use case of the seat map: every seat of a session, with the version of the map. */
@Service
class SeatMapService(
    private val seats: SessionSeatRepository,
    private val clock: Clock,
) {
    
    /** The version of the seat map of the session, to answer If-None-Match without reading its seats; 404 if the session does not exist. */
    @Transactional(readOnly = true)
    fun version(session: SessionRef): SeatMapVersion =
        seats.versionOf(session) ?: throw NotFound("$session")

    /**
     * The seat map of the session; 404 if the session does not exist.
     * The version is read before the seats: a change committed in between makes the seats newer than the version,
     * never older, so a client never keeps old seats under a new ETag.
     */
    @Transactional(readOnly = true)
    fun seatMap(session: SessionRef): SeatMap {
        val version = seats.versionOf(session) ?: throw NotFound("$session")
        return SeatMap(version, clock.instant(), seats.seatsOf(session))
    }
}