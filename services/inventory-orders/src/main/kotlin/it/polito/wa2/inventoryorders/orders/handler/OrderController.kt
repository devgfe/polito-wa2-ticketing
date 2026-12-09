package it.polito.wa2.inventoryorders.orders.handler

import it.polito.wa2.inventoryorders.common.handler.USER_HEADER
import it.polito.wa2.inventoryorders.common.handler.toCustomerId
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.service.CancelOrderResult
import it.polito.wa2.inventoryorders.orders.service.OrderService
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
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
class OrderController(
    private val orders: OrderService,
) {
    /** createOrder: 201 with Location, also when a retry with the same key gets the saved order (ADR-0005). */
    @PostMapping
    fun create(
        @RequestHeader(name = "Idempotency-Key") key: String,
        @RequestBody input: OrderInput,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<OrderResponse> {
        val order =
            orders.createOrder(
                customerId(customer),
                key.toIdempotencyKey("Idempotency-Key"),
                input.toNewOrder(),
            )
        return ResponseEntity
            .created(orderUri(order.id))
            .cacheControl(CacheControl.noStore())
            .body(order.toDto())
    }

    /** listOrders: the orders of the caller, newest first, one page at a time. */
    @GetMapping
    fun list(
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<OrderPageResponse> {
        val pageLimit = limit.toPageLimit("limit")
        val after = cursor?.toOrderCursor("cursor")
        val page = orders.listOrders(customerId(customer), after, pageLimit)
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .body(page.toDto(pageLimit))
    }

    /** getOrder: 404 also when the order belongs to another customer. */
    @GetMapping("/{orderId}")
    fun get(
        @PathVariable orderId: String,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<OrderResponse> {
        val order = orders.getOrder(customerId(customer), orderId.toOrderId("orderId"))
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.noStore())
            .body(order.toDto())
    }

    /**
     * cancelOrder: 201 with the Location of the order, which now shows the cancellation;
     * 200 when an earlier request already cancelled the order. The body is the order in both cases.
     */
    @PostMapping("/{orderId}/cancellation")
    fun cancel(
        @PathVariable orderId: String,
        @RequestBody input: CancellationInput,
        @RequestHeader(name = USER_HEADER) customer: String,
    ): ResponseEntity<OrderResponse> {
        val id = orderId.toOrderId("orderId")
        val result = orders.cancelOrder(customerId(customer), id, input.toCancellationReason())
        val response =
            when (result) {
                is CancelOrderResult.Cancelled -> ResponseEntity.created(orderUri(id))
                is CancelOrderResult.AlreadyCancelled -> ResponseEntity.ok()
            }
        return response
            .cacheControl(CacheControl.noStore())
            .body(result.order.toDto())
    }

    /** The user of the header, as a customer. */
    private fun customerId(customer: String) = customer.toCustomerId(USER_HEADER)

    /** Location of an order. */
    private fun orderUri(id: OrderId): URI =
        UriComponentsBuilder
            .fromPath("/api/v1/orders/{orderId}")
            .buildAndExpand(id.toDto())
            .toUri()
}
