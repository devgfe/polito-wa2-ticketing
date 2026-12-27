package it.polito.wa2.payments.config

import it.polito.wa2.payments.paypal.PayPalProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

@Configuration
class WiringConfig {
    @Bean
    fun clock(): Clock = Clock.tick(Clock.systemUTC(), Duration.of(1, ChronoUnit.MICROS))

    @Bean
    fun payPalRestClient(props: PayPalProperties): RestClient =
        RestClient
            .builder()
            .baseUrl(props.baseUrl)
            .requestFactory(
                SimpleClientHttpRequestFactory().apply {
                    setConnectTimeout(props.timeout)
                    setReadTimeout(props.timeout)
                },
            ).build()
}
