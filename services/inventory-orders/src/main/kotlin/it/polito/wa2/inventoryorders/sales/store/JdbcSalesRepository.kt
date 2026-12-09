package it.polito.wa2.inventoryorders.sales.store

import it.polito.wa2.inventoryorders.common.domain.Cents
import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.domain.EventId
import it.polito.wa2.inventoryorders.common.domain.PriceTierId
import it.polito.wa2.inventoryorders.common.domain.SessionId
import it.polito.wa2.inventoryorders.sales.domain.OrganizerId
import it.polito.wa2.inventoryorders.sales.domain.PriceTierSales
import it.polito.wa2.inventoryorders.sales.domain.SessionSales
import it.polito.wa2.inventoryorders.sales.service.EventInfo
import it.polito.wa2.inventoryorders.sales.service.SalesRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

/** Adapter of SalesRepository on PostgreSQL, in SQL. */
@Repository
class JdbcSalesRepository(
    private val jdbc: JdbcClient,
) : SalesRepository {
    override fun findEvent(event: EventId): EventInfo? =
        jdbc
            .sql(
                """
        SELECT organizer_id, currency
        FROM event
        WHERE id = :eventId
        """,
            ).param("eventId", event.value)
            .query { rs, _ ->
                EventInfo(
                    organizer = OrganizerId(rs.getObject("organizer_id", UUID::class.java)),
                    currency = CurrencyCode(rs.getString("currency")),
                )
            }.optional()
            .orElse(null)

    /**
     * One query, so every count comes from the same instant: one row per price tier.
     * Sold seats and total come from the items of the PAID orders: the total is what the customers paid,
     * even if the price of the tier changed later. A seat is in at most one PAID order.
     */
    override fun sessionSales(event: EventId): List<SessionSales> =
        jdbc
            .sql(
                """
        SELECT pt.session_id, pt.id AS price_tier_id,
               count(ss.number) AS on_sale,
               count(oi.order_id) AS sold,
               coalesce(sum(oi.price), 0) AS total
        FROM price_tier pt
        LEFT JOIN session_seat ss
               ON ss.event_id = pt.event_id AND ss.session_id = pt.session_id AND ss.price_tier_id = pt.id
        LEFT JOIN (order_item oi JOIN orders o ON o.id = oi.order_id AND o.status = 'PAID')
               ON oi.event_id = ss.event_id AND oi.session_id = ss.session_id AND oi.venue_id = ss.venue_id
              AND oi.sector_id = ss.sector_id AND oi.row = ss.row AND oi.number = ss.number
        WHERE pt.event_id = :eventId
        GROUP BY pt.session_id, pt.id
        ORDER BY pt.session_id, pt.id
        """,
            ).param("eventId", event.value)
            .query { rs, _ -> SessionId(rs.getLong("session_id")) to rs.toPriceTierSales() }
            .list()
            .groupBy({ it.first }, { it.second }) // keeps the order of the rows
            .map { (session, tiers) -> SessionSales(session, tiers) }
}

// ---- Rows → domain types ----

private fun ResultSet.toPriceTierSales() =
    PriceTierSales(
        priceTierId = PriceTierId(getLong("price_tier_id")),
        onSale = getInt("on_sale"),
        sold = getInt("sold"),
        total = Cents(getLong("total")),
    )
