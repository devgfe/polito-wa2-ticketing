package it.polito.wa2.inventoryorders.orders.handler

import it.polito.wa2.inventoryorders.common.CUSTOMER_HEADER
import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.DEFAULT_CUSTOMER_ID
import it.polito.wa2.inventoryorders.common.field
import it.polito.wa2.inventoryorders.common.fromDto
import it.polito.wa2.inventoryorders.orders.domain.IdempotencyKey
import it.polito.wa2.inventoryorders.orders.domain.NewOrder
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.service.OrderCursor
import it.polito.wa2.inventoryorders.orders.service.OrderService
import it.polito.wa2.inventoryorders.orders.service.PageLimit
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

@RestController
@RequestMapping("/api/v1/orders")
class OrderController(private val orders: OrderService) {

    /** createOrder: 201 with Location, also when a retry with the same key gets the saved order (ADR-0005). */
    @PostMapping
    fun create(
        @RequestHeader(name = "Idempotency-Key") key: String,
        @RequestBody input: OrderInput,
        @RequestHeader(name = CUSTOMER_HEADER, defaultValue = DEFAULT_CUSTOMER_ID) customer: String,
    ): ResponseEntity<OrderResponse> {
        val order = orders.createOrder(
            customerId(customer),
            field("Idempotency-Key") { IdempotencyKey.fromDto(key) },
            NewOrder.fromDto(input),
        )
        return ResponseEntity.created(orderUri(order.id))
            .cacheControl(CacheControl.noStore())
            .body(order.toDto())
    }

    /** listOrders: the orders of the caller, newest first, one page at a time. */
    @GetMapping
    fun list(
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
        @RequestHeader(name = CUSTOMER_HEADER, defaultValue = DEFAULT_CUSTOMER_ID) customer: String,
    ): ResponseEntity<OrderPageResponse> {
        val pageLimit = field("limit") { PageLimit.fromDto(limit) }
        val after = cursor?.let { field("cursor") { OrderCursor.fromDto(it) } }
        val page = orders.listOrders(customerId(customer), after, pageLimit)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(page.toDto(pageLimit))
    }

    /** The customer of the header, as a domain type. */
    private fun customerId(customer: String) = field(CUSTOMER_HEADER) { CustomerId.fromDto(customer) }

    /** Location of an order. */
    private fun orderUri(id: OrderId): URI =
        UriComponentsBuilder.fromPath("/api/v1/orders/{orderId}")
            .buildAndExpand(id.value)
            .toUri()
}