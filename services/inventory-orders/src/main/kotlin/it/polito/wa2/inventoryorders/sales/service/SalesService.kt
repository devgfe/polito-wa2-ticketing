package it.polito.wa2.inventoryorders.sales.service

import it.polito.wa2.inventoryorders.common.domain.EventId
import it.polito.wa2.inventoryorders.errors.Forbidden
import it.polito.wa2.inventoryorders.errors.NotFound
import it.polito.wa2.inventoryorders.sales.domain.EventSales
import it.polito.wa2.inventoryorders.sales.domain.OrganizerId
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** The use case of the sales: the seats sold by an event, and their total. */
@Service
class SalesService(
    private val sales: SalesRepository,
) {
    /** The sales of an event; 404 if it does not exist, 403 if it belongs to another organizer. */
    @Transactional(readOnly = true)
    fun getEventSales(
        event: EventId,
        organizer: OrganizerId,
    ): EventSales {
        val info = sales.findEvent(event) ?: throw NotFound("event $event")
        if (info.organizer != organizer) throw Forbidden("event $event belongs to another organizer")
        return EventSales(info.currency, sales.sessionSales(event))
    }
}
