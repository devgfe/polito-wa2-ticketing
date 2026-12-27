package it.polito.wa2.payments.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties(prefix = "messaging")
data class MessagingProperties(
    val commandTypes: Set<String> = emptySet(),
    val confirmTimeout: Duration = Duration.ofSeconds(30),
    val retention: Duration = Duration.ofDays(7),
)
