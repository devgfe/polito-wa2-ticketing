package it.polito.wa2.inventoryorders.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

/**
 * Typed, validated configuration of the messages of the service (ADR-0008).
 */
@Validated
@ConfigurationProperties(prefix = "messaging")
data class MessagingProperties(
    /** The types that are commands: they go on the direct exchange, published with mandatory. */
    val commandTypes: Set<String> = emptySet(),
    /** How long the relay waits for the broker to confirm a batch, before keeping the rows. */
    val confirmTimeout: Duration = Duration.ofSeconds(30),
    /** Published and applied messages are kept this long, then a job deletes them (ADR-0008). */
    val retention: Duration = Duration.ofDays(7),
)
