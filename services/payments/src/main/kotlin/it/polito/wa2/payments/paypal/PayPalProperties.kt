package it.polito.wa2.payments.paypal

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "paypal")
data class PayPalProperties(
    val clientId: String = "",
    val clientSecret: String = "",
    val baseUrl: String = "https://api-m.sandbox.paypal.com",
    val webhookId: String = "",
    val returnUrl: String = "http://localhost:5173/orders",
    val cancelUrl: String = "http://localhost:5173/orders",
    val timeout: Duration = Duration.ofSeconds(10),
)
