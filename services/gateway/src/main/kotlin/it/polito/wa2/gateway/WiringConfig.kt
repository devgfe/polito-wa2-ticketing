package it.polito.wa2.gateway

import org.springframework.boot.restclient.RestClientCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class WiringConfig {
    /**
     * Applied to the RestClient with which the gateway forwards the requests to the services:
     * every service receives the correlation id of the request.
     */
    @Bean
    fun correlationIdPropagationCustomizer(): RestClientCustomizer =
        RestClientCustomizer { builder -> builder.requestInterceptor(correlationIdPropagation()) }
}
