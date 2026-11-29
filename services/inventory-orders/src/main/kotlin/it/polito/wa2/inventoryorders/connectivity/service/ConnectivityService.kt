package it.polito.wa2.inventoryorders.connectivity.service

import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import org.springframework.web.client.body

/** Sends the number to Catalogue and returns Catalogue's answer. */
@Service
class ConnectivityService(private val catalogueClient: RestClient) {

    fun increment(value: Long): Long {
        val response = catalogueClient.post()
            .uri("/api/v1/test/increment")   // the Catalogue base URL has no /api/v1
            .contentType(MediaType.APPLICATION_JSON)
            .body(CatalogueIncrement(value))
            .retrieve()
            .body<CatalogueIncrement>()
        return response?.value ?: error("Catalogue returned an empty body")
    }
}

/** Body sent to and received from Catalogue: same shape both ways. */
data class CatalogueIncrement(val value: Long)
