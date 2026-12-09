package it.polito.wa2.inventoryorders.common.store

import it.polito.wa2.inventoryorders.common.domain.CustomerId
import it.polito.wa2.inventoryorders.common.service.CustomerLock
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component

/** An advisory lock on the customer: PostgreSQL releases it by itself at commit or rollback. */
@Component
class JdbcCustomerLock(
    private val jdbc: JdbcClient,
) : CustomerLock {
    override fun lock(customer: CustomerId) {
        jdbc
            .sql("SELECT pg_advisory_xact_lock(hashtext(:customer))")
            .param("customer", customer.value.toString())
            .query { _, _ -> }
            .list()
    }
}
