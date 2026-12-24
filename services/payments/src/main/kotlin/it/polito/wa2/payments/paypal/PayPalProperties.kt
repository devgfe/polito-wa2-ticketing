package it.polito.wa2.payments.paypal

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration
@ConfigurationProperties(prefix = "paypal")
class PayPalProperties {
    lateinit var clientId: String
    lateinit var clientSecret: String
    lateinit var sandboxUrl: String
    lateinit var mode: String
}