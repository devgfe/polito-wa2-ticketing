package it.polito.wa2.inventoryorders.sales.service

import it.polito.wa2.inventoryorders.common.domain.CurrencyCode
import it.polito.wa2.inventoryorders.common.domain.EventId
import it.polito.wa2.inventoryorders.sales.domain.OrganizerId
import it.polito.wa2.inventoryorders.sales.domain.SessionSales

/** The organizer of an event and its currency. */
data class EventInfo(
    val organizer: OrganizerId,
    val currency: CurrencyCode,
)

/** Port on the read-only copies of the catalogue and on session_seat, for the sales. */
interface SalesRepository {
    /** The organizer and the currency of the event; null if the event does not exist. */
    fun findEvent(event: EventId): EventInfo?

    /**
     * The sales of every session of the event, sorted by id, each with its price tiers sorted by id;
     * all read at the same instant.
     */
    fun sessionSales(event: EventId): List<SessionSales>
}
