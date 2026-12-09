package it.polito.wa2.inventoryorders.sales.handler

import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import it.polito.wa2.inventoryorders.common.handler.toEventId
import it.polito.wa2.inventoryorders.sales.service.SalesService
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/events/{eventId}/sales")
class SalesController(
    private val sales: SalesService,
) {
    /** getEventSales: only the organizer of the event can read them. */
    @GetMapping
    fun get(
        @PathVariable eventId: String,
        @RequestHeader(name = USER_HEADER) organizer: String,
    ): ResponseEntity<EventSalesResponse> {
        val result = sales.getEventSales(eventId.toEventId("eventId"), organizer.toOrganizerId(USER_HEADER))
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .body(result.toDto())
    }
}
