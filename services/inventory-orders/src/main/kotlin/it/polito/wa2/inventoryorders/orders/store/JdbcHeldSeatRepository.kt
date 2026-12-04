package it.polito.wa2.inventoryorders.orders.store

import it.polito.wa2.inventoryorders.common.Cents
import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.orders.service.HeldSeat
import it.polito.wa2.inventoryorders.orders.service.HeldSeatRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset

/** Adapter of HeldSeatRepository on session_seat, in SQL like the holds (ADR-0002). */
@Repository
class JdbcHeldSeatRepository(private val jdbc: JdbcClient) : HeldSeatRepository {

    /**
     * The conditional UPDATE of ADR-0003: the seat changes only if the customer holds it and the hold
     * has not expired. Hold columns are cleared: the customer of an ORDERED seat is the one of its order.
     * FROM price_tier only reads the price; the UPDATE locks the seat, not its price tier.
     */
    override fun markOrdered(session: SessionRef, seat: SeatRef, customer: CustomerId, now: Instant): HeldSeat? =
        jdbc.sql(
            """
            UPDATE session_seat ss
            SET state = 'ORDERED', customer_id = NULL, expires_at = NULL, hold_token = NULL
            FROM price_tier pt
            WHERE ss.event_id = :eventId AND ss.session_id = :sessionId
              AND ss.venue_id = (SELECT venue_id FROM event WHERE id = :eventId)
              AND ss.sector_id = :sectorId AND ss.row = :row AND ss.number = :number
              AND ss.state = 'HELD' AND ss.customer_id = :customer AND ss.expires_at > :now
              AND pt.event_id = ss.event_id AND pt.session_id = ss.session_id AND pt.id = ss.price_tier_id
            RETURNING pt.price
            """
        )
            .seatParams(session, seat)
            .param("customer", customer.value)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { rs, _ -> HeldSeat(Cents(rs.getLong("price"))) }
            .optional().orElse(null)

    override fun isOrderedBy(session: SessionRef, seat: SeatRef, customer: CustomerId): Boolean =
        jdbc.sql(
            """
            SELECT EXISTS (
                SELECT 1
                FROM order_item oi
                JOIN orders o ON o.id = oi.order_id
                WHERE oi.event_id = :eventId AND oi.session_id = :sessionId
                  AND oi.sector_id = :sectorId AND oi.row = :row AND oi.number = :number
                  AND o.customer_id = :customer AND o.status = 'PENDING'
            )
            """
        )
            .seatParams(session, seat)
            .param("customer", customer.value)
            .query(Boolean::class.java).single()
}

/** Binds the parameters that name a seat of a session. */
private fun JdbcClient.StatementSpec.seatParams(session: SessionRef, seat: SeatRef): JdbcClient.StatementSpec =
    param("eventId", session.eventId.value)
        .param("sessionId", session.sessionId.value)
        .param("sectorId", seat.sectorId)
        .param("row", seat.row)
        .param("number", seat.number)