package it.polito.wa2.payments

import it.polito.wa2.payments.config.MessagingProperties
import it.polito.wa2.payments.paypal.PayPalProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(
    PayPalProperties::class,
    MessagingProperties::class,
)
class PaymentsApplication

fun main(args: Array<String>) {
    runApplication<PaymentsApplication>(*args)
}
