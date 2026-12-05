package it.polito.wa2.inventoryorders.seats.store

import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.EventId
import it.polito.wa2.inventoryorders.common.SeatRef
import it.polito.wa2.inventoryorders.common.SessionId
import it.polito.wa2.inventoryorders.common.SessionRef
import it.polito.wa2.inventoryorders.common.SessionSeatId
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import it.polito.wa2.inventoryorders.seats.service.SessionSeatRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** The full primary key of a row of session_seat. The venue is not in the API: it comes from the event (ADR-0003). */
private const val SEAT_KEY = """
    event_id = :eventId AND session_id = :sessionId
    AND venue_id = (SELECT venue_id FROM event WHERE id = :eventId)
    AND sector_id = :sectorId AND row = :row AND number = :number"""

/** Adapter of SessionSeatRepository on PostgreSQL, in SQL. */
@Repository
class JdbcSessionSeatRepository(private val jdbc: JdbcClient) : SessionSeatRepository {

    override fun isOnSale(session: SessionRef, now: Instant): Boolean? = jdbc.sql(
        """
        SELECT :now >= (e.sale_start AT TIME ZONE v.time_zone)
           AND :now <  (s.sale_end   AT TIME ZONE v.time_zone) AS on_sale
        FROM session s
        JOIN event e ON e.id = s.event_id
        JOIN venue v ON v.id = e.venue_id
        WHERE s.event_id = :eventId AND s.id = :sessionId
        """
    )
        .param("eventId", session.eventId.value)
        .param("sessionId", session.sessionId.value)
        .param("now", now.atOffset(ZoneOffset.UTC))
        .query { rs, _ -> rs.getBoolean("on_sale") }
        .optional().orElse(null)

    override fun find(id: SessionSeatId): SessionSeat? = jdbc.sql(
        """
        SELECT status, customer_id, hold_token, expires_at
        FROM session_seat
        WHERE $SEAT_KEY
        """
    )
        .seatParams(id)
        .query { rs, _ -> SessionSeat(id, rs.toSeatState()) }
        .optional().orElse(null)

    /** An advisory lock on the customer: PostgreSQL releases it by itself at commit or rollback. */
    override fun lockCustomer(customer: CustomerId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:customer))")
            .param("customer", customer.value.toString())
            .query { _, _ -> }
            .list()
    }

    /** Held seats on session_seat, plus the seats of the PENDING orders, which are ORDERED (ADR-0003). */
    override fun countHeldOrOrdered(customer: CustomerId, session: SessionRef, except: SeatRef, now: Instant): Int =
        jdbc.sql(
            """
            SELECT
                (SELECT count(*)
                 FROM session_seat
                 WHERE event_id = :eventId AND session_id = :sessionId
                   AND status = 'HELD' AND customer_id = :customer AND expires_at > :now
                   AND NOT (sector_id = :sectorId AND row = :row AND number = :number))
              + (SELECT count(*)
                 FROM order_item oi
                 JOIN orders o ON o.id = oi.order_id
                 WHERE oi.event_id = :eventId AND oi.session_id = :sessionId
                   AND o.customer_id = :customer AND o.status = 'PENDING'
                   AND NOT (oi.sector_id = :sectorId AND oi.row = :row AND oi.number = :number))
            """
        )
            .seatParams(SessionSeatId(session, except))
            .param("customer", customer.value)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query(Long::class.java).single().toInt()

    /** The UPDATE of ADR-0003, at the time given by the service; RETURNING gives back the new token and expiry. */
    override fun tryHold(id: SessionSeatId, customer: CustomerId, now: Instant, expiresAt: Instant): SeatState.Held? = jdbc.sql(
        """
        UPDATE session_seat
        SET status = 'HELD',
            customer_id = :customer,
            expires_at = :expiresAt,
            hold_token = gen_random_uuid()
        WHERE $SEAT_KEY
          AND (status = 'FREE' OR (status = 'HELD' AND expires_at <= :now))
        RETURNING customer_id, hold_token, expires_at
        """
    )
        .seatParams(id)
        .param("customer", customer.value)
        .param("now", now.atOffset(ZoneOffset.UTC))
        .param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC))
        .query { rs, _ -> rs.toHeld() }
        .optional().orElse(null)

    /** Frees the seat only if this customer holds it with this token (ADR-0006). */
    override fun release(id: SessionSeatId, customer: CustomerId, token: HoldToken): Boolean = jdbc.sql(
        """
        UPDATE session_seat
        SET status = 'FREE', customer_id = NULL, expires_at = NULL, hold_token = NULL
        WHERE $SEAT_KEY
          AND status = 'HELD' AND hold_token = :token AND customer_id = :customer
        """
    )
        .seatParams(id)
        .param("token", token.value)
        .param("customer", customer.value)
        .update() == 1

    override fun activeHolds(customer: CustomerId, now: Instant): List<SessionSeat> = jdbc.sql(
        """
        SELECT event_id, session_id, sector_id, row, number, customer_id, hold_token, expires_at
        FROM session_seat
        WHERE customer_id = :customer AND status = 'HELD' AND expires_at > :now
        ORDER BY expires_at
        """
    )
        .param("customer", customer.value)
        .param("now", now.atOffset(ZoneOffset.UTC))
        .query { rs, _ -> SessionSeat(rs.toSessionSeatId(), rs.toHeld()) }
        .list()
}

// ---- Helpers: parameters and rows ↔ domain types ----

/** Binds the parameters of SEAT_KEY. */
private fun JdbcClient.StatementSpec.seatParams(id: SessionSeatId): JdbcClient.StatementSpec =
    param("eventId", id.session.eventId.value)
        .param("sessionId", id.session.sessionId.value)
        .param("sectorId", id.seat.sectorId)
        .param("row", id.seat.row)
        .param("number", id.seat.number)

/** The CHECK of the table allows only these four states, and guarantees the hold columns when HELD. */
private fun ResultSet.toSeatState(): SeatState = when (val status = getString("status")) {
    "FREE" -> SeatState.Free
    "HELD" -> toHeld()
    "ORDERED" -> SeatState.Ordered
    "SOLD" -> SeatState.Sold
    else -> error("unknown status of session_seat: $status")
}

private fun ResultSet.toHeld(): SeatState.Held = SeatState.Held(
    customer = CustomerId(getObject("customer_id", UUID::class.java)),
    token = HoldToken(getObject("hold_token", UUID::class.java)),
    expiresAt = getObject("expires_at", OffsetDateTime::class.java).toInstant(),
)

private fun ResultSet.toSessionSeatId(): SessionSeatId = SessionSeatId(
    SessionRef(EventId(getLong("event_id")), SessionId(getLong("session_id"))),
    SeatRef(getLong("sector_id"), getString("row"), getInt("number")),
)