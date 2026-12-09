package it.polito.wa2.inventoryorders.config

import jakarta.validation.constraints.NotBlank
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/**
 * Typed, validated configuration of the client of Payments.
 */
@Validated
@ConfigurationProperties(prefix = "payments")
data class PaymentsProperties(
    @field:NotBlank val baseUrl: String,
    @field:DurationMin(millis = 1) val timeout: Duration,
)
