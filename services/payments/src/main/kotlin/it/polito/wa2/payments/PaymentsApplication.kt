package it.polito.wa2.payments

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.web.client.RestTemplate

@SpringBootApplication
class PaymentsApplication

@Bean
fun restTemplate(): RestTemplate {
    return RestTemplate()
}

fun main(args: Array<String>) {
    runApplication<PaymentsApplication>(*args)
}
