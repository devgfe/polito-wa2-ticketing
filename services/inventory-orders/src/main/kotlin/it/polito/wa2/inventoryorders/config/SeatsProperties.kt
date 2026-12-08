package it.polito.wa2.inventoryorders.config

import it.polito.wa2.inventoryorders.common.domain.MAX_SEATS_PER_CUSTOMER
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/** Typed, validated rules of the holds. */
@Validated
@ConfigurationProperties(prefix = "seats")
data class SeatsProperties(
    /** At most MAX_SEATS_PER_CUSTOMER: an order cannot have more seats. */
    @field:Min(1) @field:Max(MAX_SEATS_PER_CUSTOMER.toLong()) val maxHoldsPerSession: Int,
    /** About ten minutes. */
    @field:DurationMin(seconds = 1) val holdTtl: Duration,
)
