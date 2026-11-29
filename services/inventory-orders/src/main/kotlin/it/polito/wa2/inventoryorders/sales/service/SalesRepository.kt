package it.polito.wa2.inventoryorders.sales.service

import it.polito.wa2.inventoryorders.sales.domain.EventInfo
import it.polito.wa2.inventoryorders.sales.domain.EventSales

interface SalesRepository {
    fun findEventInfo(eventId: Long): EventInfo?
    fun findEventSales(eventId: Long, currency: String): EventSales?
}
