package it.polito.wa2.inventoryorders.orders.handler

import it.polito.wa2.inventoryorders.common.CUSTOMER_HEADER
import it.polito.wa2.inventoryorders.common.CustomerId
import it.polito.wa2.inventoryorders.common.DEFAULT_CUSTOMER_ID
import it.polito.wa2.inventoryorders.errors.FieldViolation
import it.polito.wa2.inventoryorders.errors.ValidationFailed
import it.polito.wa2.inventoryorders.orders.domain.PageLimit
import it.polito.wa2.inventoryorders.orders.service.OrderService
import jakarta.validation.Valid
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
import java.util.UUID

@RestController
@RequestMapping("/api/v1/orders")
class OrderController(private val orders: OrderService) {

    /** createOrder: 201 with Location, also when a retry with the same key gets the saved order (ADR-0005). */
    @PostMapping
    fun create(
        @RequestHeader(name = "Idempotency-Key") key: UUID,
        @Valid @RequestBody input: OrderInput,
        @RequestHeader(name = CUSTOMER_HEADER, defaultValue = DEFAULT_CUSTOMER_ID) customer: UUID,
    ): ResponseEntity<OrderResponse> {
        val order = orders.createOrder(CustomerId(customer), key, input.toNewOrder())
        return ResponseEntity.created(orderUri(order.id)).body(order.toResponse())
    }

    /** listOrders: newest first; a limit above the maximum is clamped, below 1 it is an invalid field. */
    @GetMapping
    fun list(
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
        @RequestHeader(name = CUSTOMER_HEADER, defaultValue = DEFAULT_CUSTOMER_ID) customer: UUID,
    ): OrderPageResponse {
        val requested = limit ?: PageLimit.DEFAULT
        if (requested < 1) {
            throw ValidationFailed(listOf(FieldViolation("limit", "out_of_range", "must be at least 1")))
        }
        val pageLimit = PageLimit.clamped(requested)
        val page = orders.listOrders(CustomerId(customer), cursor?.let(::decodeCursor), pageLimit)
        return page.toResponse(pageLimit)
    }

    /** Location of an order. */
    private fun orderUri(id: Long): URI =
        UriComponentsBuilder.fromPath("/api/v1/orders/{orderId}")
            .buildAndExpand(id)
            .toUri()
}