package it.polito.wa2.inventoryorders.connectivity.handler

import it.polito.wa2.inventoryorders.connectivity.service.ConnectivityService
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Milestone 3 test: checks that inventory-orders (Kotlin) can call Catalogue (Rust).
 * POST /api/v1/test/increment  {"value": 41}  ->  {"value": 42}, computed by Catalogue.
 * No database, no business logic.
 */
@RestController
@RequestMapping("/api/v1/test")
class ConnectivityController(private val service: ConnectivityService) {

    @PostMapping("/increment")
    fun increment(@RequestBody request: IncrementRequest): IncrementResponse =
        IncrementResponse(service.increment(request.value))
}

/** The number to increment. */
data class IncrementRequest(val value: Long)

/** The number plus one, as returned by Catalogue. */
data class IncrementResponse(val value: Long)
