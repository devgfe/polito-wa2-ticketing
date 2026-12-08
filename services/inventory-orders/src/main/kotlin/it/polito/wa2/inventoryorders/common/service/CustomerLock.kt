package it.polito.wa2.inventoryorders.common.service

import it.polito.wa2.inventoryorders.common.domain.CustomerId

/**
 * One request of a customer at a time, for the holds and for the orders (ADR-0003, ADR-0005):
 * the other requests of the same customer wait until the end of the transaction.
 */
interface CustomerLock {
    fun lock(customer: CustomerId)
}
