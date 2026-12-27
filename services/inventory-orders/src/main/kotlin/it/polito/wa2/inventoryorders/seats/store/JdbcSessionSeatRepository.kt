package it.polito.wa2.inventoryorders.seats.store

import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.domain.EventId
import it.polito.wa2.inventoryorders.common.domain.PriceTierId
import it.polito.wa2.inventoryorders.common.domain.Row
import it.polito.wa2.inventoryorders.common.domain.SeatNumber
import it.polito.wa2.inventoryorders.common.domain.SeatRef
import it.polito.wa2.inventoryorders.common.domain.SectorId
import it.polito.wa2.inventoryorders.common.domain.SessionId
import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.common.store.getInstant
import it.polito.wa2.inventoryorders.common.store.toSql
import it.polito.wa2.inventoryorders.seats.domain.HoldToken
import it.polito.wa2.inventoryorders.seats.domain.SeatMapEntry
import it.polito.wa2.inventoryorders.seats.domain.SeatMapVersion
import it.polito.wa2.inventoryorders.seats.domain.SeatState
import it.polito.wa2.inventoryorders.seats.domain.SessionSeat
import it.polito.wa2.inventoryorders.seats.service.SessionSeatRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

/** The full primary key of a row of session_seat. The venue is not in the API: it comes from the event (ADR-0003). */
private const val SEAT_KEY = """
    event_id = :eventId AND session_id = :sessionId
    AND venue_id = (SELECT venue_id FROM event WHERE id = :eventId)
    AND sector_id = :sectorId AND row = :row AND number = :number"""

/** Adapter of SessionSeatRepository on PostgreSQL, in SQL. */
@Repository
class JdbcSessionSeatRepository(
    private val jdbc: JdbcClient,
) : SessionSeatRepository {
    override fun isOnSale(
        session: SessionRef,
        now: Instant,
    ): Boolean? =
        jdbc
            .sql(
                """
        SELECT :now >= (e.sale_start AT TIME ZONE v.time_zone)
           AND :now <  (s.sale_end   AT TIME ZONE v.time_zone) AS on_sale
        FROM session s
        JOIN event e ON e.id = s.event_id
        JOIN venue v ON v.id = e.venue_id
        WHERE s.event_id = :eventId AND s.id = :sessionId
        """,
            ).param("eventId", session.eventId.value)
            .param("sessionId", session.sessionId.value)
            .param("now", now.toSql())
            .query { rs, _ -> rs.getBoolean("on_sale") }
            .optional()
            .orElse(null)

    override fun versionOf(session: SessionRef): SeatMapVersion? =
        jdbc
            .sql(
                """
        SELECT version
        FROM session
        WHERE event_id = :eventId AND id = :sessionId
        """,
            ).param("eventId", session.eventId.value)
            .param("sessionId", session.sessionId.value)
            .query { rs, _ -> SeatMapVersion(rs.getLong("version")) }
            .optional()
            .orElse(null)

    /**
     * One UPDATE, which RETURNING gives back the new version. It locks the row of the session until the commit,
     * so the versions follow the order of the commits.
     */
    override fun bumpVersion(session: SessionRef): SeatMapVersion =
        jdbc
            .sql(
                """
        UPDATE session SET version = version + 1
        WHERE event_id = :eventId AND id = :sessionId
        RETURNING version
        """,
            ).param("eventId", session.eventId.value)
            .param("sessionId", session.sessionId.value)
            .query { rs, _ -> SeatMapVersion(rs.getLong("version")) }
            .single()

    override fun seatsOf(session: SessionRef): List<SeatMapEntry> =
        jdbc
            .sql(
                """
        SELECT event_id, session_id, sector_id, row, number, price_tier_id, status, customer_id, hold_token, expires_at
        FROM session_seat
        WHERE event_id = :eventId AND session_id = :sessionId
        ORDER BY sector_id, row, number
        """,
            ).param("eventId", session.eventId.value)
            .param("sessionId", session.sessionId.value)
            .query { rs, _ ->
                SeatMapEntry(SessionSeat(rs.toSessionSeatId(), rs.toSeatState()), PriceTierId(rs.getLong("price_tier_id")))
            }.list()

    override fun find(id: SessionSeatId): SessionSeat? =
        jdbc
            .sql(
                """
        SELECT status, customer_id, hold_token, expires_at
        FROM session_seat
        WHERE $SEAT_KEY
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .query { rs, _ -> SessionSeat(id, rs.toSeatState()) }
            .optional()
            .orElse(null)

    override fun seatsHeldBy(
        customer: CustomerId,
        now: Instant,
    ): List<SessionSeat> =
        jdbc
            .sql(
                """
        SELECT event_id, session_id, sector_id, row, number, customer_id, hold_token, expires_at
        FROM session_seat
        WHERE customer_id = :customer AND status = 'HELD' AND expires_at > :now
        ORDER BY expires_at
        """,
            ).param("customer", customer.value)
            .param("now", now.toSql())
            .query { rs, _ -> SessionSeat(rs.toSessionSeatId(), rs.toHeld()) }
            .list()

    /** Held seats on session_seat, plus the seats of the PENDING orders, which are ORDERED (ADR-0003). */
    override fun countHeldOrOrdered(
        customer: CustomerId,
        session: SessionRef,
        except: SeatRef,
        now: Instant,
    ): Int =
        jdbc
            .sql(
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
            """,
            ).param("eventId", session.eventId.value)
            .param("sessionId", session.sessionId.value)
            .param("sectorId", except.sectorId.value)
            .param("row", except.row.value)
            .param("number", except.number.value)
            .param("customer", customer.value)
            .param("now", now.toSql())
            .query(Long::class.java)
            .single()
            .toInt()

    /** The UPDATE of ADR-0003, at the time given by the service; RETURNING gives back the new token and expiry. */
    override fun markHeld(
        id: SessionSeatId,
        customer: CustomerId,
        now: Instant,
        expiresAt: Instant,
    ): SeatState.Held? =
        jdbc
            .sql(
                """
        UPDATE session_seat
        SET status = 'HELD',
            customer_id = :customer,
            expires_at = :expiresAt,
            hold_token = gen_random_uuid()
        WHERE $SEAT_KEY
          AND (status = 'FREE' OR (status = 'HELD' AND expires_at <= :now))
        RETURNING customer_id, hold_token, expires_at
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .param("customer", customer.value)
            .param("now", now.toSql())
            .param("expiresAt", expiresAt.toSql())
            .query { rs, _ -> rs.toHeld() }
            .optional()
            .orElse(null)

    /** Frees the seat only if this customer holds it with this token (ADR-0006). */
    override fun releaseHeld(
        id: SessionSeatId,
        customer: CustomerId,
        token: HoldToken,
    ): Boolean =
        jdbc
            .sql(
                """
        UPDATE session_seat
        SET status = 'FREE', customer_id = NULL, expires_at = NULL, hold_token = NULL
        WHERE $SEAT_KEY
          AND status = 'HELD' AND hold_token = :token AND customer_id = :customer
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .param("token", token.value)
            .param("customer", customer.value)
            .update() == 1

    /**
     * The seat changes only if the customer holds it and the hold has not expired (ADR-0003).
     * The hold columns are cleared: the customer of an ORDERED seat is the one of its order.
     * RETURNING reads the price of the price tier of the seat; the foreign key guarantees that it exists.
     */
    override fun markOrdered(
        id: SessionSeatId,
        customer: CustomerId,
        now: Instant,
    ): Cents? =
        jdbc
            .sql(
                """
        UPDATE session_seat
        SET status = 'ORDERED', customer_id = NULL, expires_at = NULL, hold_token = NULL
        WHERE $SEAT_KEY
          AND status = 'HELD' AND customer_id = :customer AND expires_at > :now
        RETURNING (SELECT price
                   FROM price_tier
                   WHERE event_id = session_seat.event_id AND session_id = session_seat.session_id
                     AND id = session_seat.price_tier_id) AS price
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .param("customer", customer.value)
            .param("now", now.toSql())
            .query { rs, _ -> Cents(rs.getLong("price")) }
            .optional()
            .orElse(null)

    override fun markSold(id: SessionSeatId): Boolean =
        jdbc
            .sql(
                """
        UPDATE session_seat
        SET status = 'SOLD'
        WHERE $SEAT_KEY
          AND status = 'ORDERED'
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .update() == 1

    override fun releaseOrdered(id: SessionSeatId): Boolean =
        jdbc
            .sql(
                """
        UPDATE session_seat
        SET status = 'FREE'
        WHERE $SEAT_KEY
          AND status = 'ORDERED'
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .update() == 1

    override fun releaseSold(id: SessionSeatId): Boolean =
        jdbc
            .sql(
                """
        UPDATE session_seat
        SET status = 'FREE'
        WHERE $SEAT_KEY
          AND status = 'SOLD'
        """,
            ).param("eventId", id.session.eventId.value)
            .param("sessionId", id.session.sessionId.value)
            .param("sectorId", id.seat.sectorId.value)
            .param("row", id.seat.row.value)
            .param("number", id.seat.number.value)
            .update() == 1

    /**
     * Claims a batch of expired holds with SKIP LOCKED and frees them in the same statement.
     * Sorted by session: the caller bumps the versions in this order, so two batches never wait for each other.
     */
    override fun releaseExpired(
        now: Instant,
        max: Int,
    ): List<SessionSeatId> =
        jdbc
            .sql(
                """
        WITH expired AS (
            SELECT event_id, session_id, venue_id, sector_id, row, number
            FROM session_seat
            WHERE status = 'HELD' AND expires_at <= :now
            ORDER BY expires_at, event_id, session_id, sector_id, row, number
            LIMIT :max
            FOR UPDATE SKIP LOCKED
        ), freed AS (
            UPDATE session_seat s
            SET status = 'FREE', customer_id = NULL, expires_at = NULL, hold_token = NULL
            FROM expired e
            WHERE s.event_id = e.event_id AND s.session_id = e.session_id AND s.venue_id = e.venue_id
              AND s.sector_id = e.sector_id AND s.row = e.row AND s.number = e.number
            RETURNING s.event_id, s.session_id, s.sector_id, s.row, s.number
        )
        SELECT * FROM freed
        ORDER BY event_id, session_id, sector_id, row, number
        """,
            ).param("now", now.toSql())
            .param("max", max)
            .query { rs, _ -> rs.toSessionSeatId() }
            .list()
}

// ---- Rows → domain types ----

/** The CHECK of the table allows only these four states, and guarantees the hold columns when HELD. */
private fun ResultSet.toSeatState(): SeatState =
    when (val status = getString("status")) {
        "FREE" -> SeatState.Free
        "HELD" -> toHeld()
        "ORDERED" -> SeatState.Ordered
        "SOLD" -> SeatState.Sold
        else -> error("unknown status of session_seat: $status")
    }

private fun ResultSet.toHeld(): SeatState.Held =
    SeatState.Held(
        customer = CustomerId(getObject("customer_id", UUID::class.java)),
        token = HoldToken(getObject("hold_token", UUID::class.java)),
        expiresAt = getInstant("expires_at"),
    )

private fun ResultSet.toSessionSeatId(): SessionSeatId =
    SessionSeatId(
        SessionRef(EventId(getLong("event_id")), SessionId(getLong("session_id"))),
        SeatRef(SectorId(getLong("sector_id")), Row(getString("row")), SeatNumber(getInt("number"))),
    )
