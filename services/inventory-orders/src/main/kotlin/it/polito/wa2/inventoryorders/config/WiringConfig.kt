package it.polito.wa2.inventoryorders.config

import it.polito.wa2.inventoryorders.observability.correlationIdPropagation
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

@Configuration
class WiringConfig {
    /**
     * Injectable time: the services never call Instant.now() themselves; tests pass a fixed clock.
     * It ticks in microseconds, the precision that PostgreSQL keeps, so a time read back equals the one written.
     */
    @Bean
    fun clock(): Clock = Clock.tick(Clock.systemUTC(), Duration.of(1, ChronoUnit.MICROS))

    /** The client of Payments, for the synchronous call createPayment (ADR-0004). Payments receives the correlation id. */
    @Bean
    fun paymentsClient(props: PaymentsProperties): RestClient =
        RestClient
            .builder()
            .baseUrl(props.baseUrl)
            .requestFactory(
                SimpleClientHttpRequestFactory().apply {
                    setConnectTimeout(props.timeout) // time to open the connection
                    setReadTimeout(props.timeout) // time to wait for the answer
                },
            ).requestInterceptor(correlationIdPropagation())
            .build()
}
