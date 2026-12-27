package it.polito.wa2.inventoryorders.config

import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/** Typed, validated rules of the orders. */
@Validated
@ConfigurationProperties(prefix = "orders")
data class OrdersProperties(
    /** How long an Idempotency-Key protects against a second order (24 hours). */
    @field:DurationMin(seconds = 1) val idempotencyKeyTtl: Duration,
    /**
     * How long before the start of its session a paid order can still be cancelled (48 hours).
     * Example: with 48h and a session at 21:00 on Friday, the last moment to cancel is 21:00 on Wednesday.
     * With 0, an order can be cancelled until the session starts.
     */
    @field:DurationMin(seconds = 0) val refundWindow: Duration,
    /** How long a customer has to authorise the payment after orderedAt (ADR-0010). */
    @field:DurationMin(seconds = 1) val paymentWindow: Duration = Duration.ofMinutes(15),
)
