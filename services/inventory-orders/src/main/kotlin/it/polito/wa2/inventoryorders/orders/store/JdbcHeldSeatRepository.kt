package it.polito.wa2.inventoryorders.orders.store

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.orders.domain.Cents
import it.polito.wa2.inventoryorders.orders.service.HeldSeat
import it.polito.wa2.inventoryorders.orders.service.HeldSeatRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset

/** Adapter of HeldSeatRepository on session_seat, with visible SQL like the holds (ADR-0002). */
@Repository
class JdbcHeldSeatRepository(private val jdbc: JdbcClient) : HeldSeatRepository {

    /**
     * Locks the record of session_seat until commit, only if the customer holds it and the hold is not expired at `now`.
     * FOR NO KEY UPDATE OF ss locks the seat alone, not its price tier.
     */
    override fun lockHeldSeat(session: SessionRef, seat: SeatRef, customer: CustomerId, now: Instant): HeldSeat? =
        jdbc.sql(
            """
            SELECT pt.price
            FROM session_seat ss
            JOIN price_tier pt ON pt.event_id = ss.event_id AND pt.session_id = ss.session_id AND pt.id = ss.price_tier_id
            WHERE ss.event_id = :eventId AND ss.session_id = :sessionId
              AND ss.venue_id = (SELECT venue_id FROM event WHERE id = :eventId)
              AND ss.sector_id = :sectorId AND ss.row = :row AND ss.number = :number
              AND ss.state = 'HELD' AND ss.customer_id = :customer AND ss.expires_at > :now
            FOR NO KEY UPDATE OF ss
            """
        )
            .param("eventId", session.eventId)
            .param("sessionId", session.sessionId)
            .param("sectorId", seat.sectorId)
            .param("row", seat.row)
            .param("number", seat.number)
            .param("customer", customer.value)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { rs, _ -> HeldSeat(Cents(rs.getLong("price"))) }
            .optional().orElse(null)
}