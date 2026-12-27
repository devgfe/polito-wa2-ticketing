package it.polito.wa2.payments.payments.handler

import it.polito.wa2.payments.errors.MalformedRequest
import it.polito.wa2.payments.payments.service.PaymentService
import it.polito.wa2.payments.paypal.PayPalWebhookHeaders
import it.polito.wa2.payments.paypal.PayPalWebhookVerifier
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper

/**
 * PayPal webhook endpoint (ADR-0010):
 * 1. keep raw body bytes;
 * 2. verify signature before any business work (401 invalid_signature on failure);
 * 3. record event in webhook_inbox keyed by PayPal event id;
 * 4. reply 204 immediately (processing runs asynchronously in WebhookProcessorJob).
 */
@RestController
@RequestMapping("/api/v1/paypal/webhooks")
class PayPalWebhookController(
    private val verifier: PayPalWebhookVerifier,
    private val payments: PaymentService,
    private val mapper: JsonMapper,
) {
    @PostMapping
    fun receive(
        @RequestHeader("PAYPAL-TRANSMISSION-ID") transmissionId: String,
        @RequestHeader("PAYPAL-TRANSMISSION-TIME") transmissionTime: String,
        @RequestHeader("PAYPAL-TRANSMISSION-SIG") transmissionSig: String,
        @RequestHeader("PAYPAL-CERT-URL") certUrl: String,
        @RequestHeader("PAYPAL-AUTH-ALGO") authAlgo: String,
        @RequestBody rawBody: ByteArray,
    ): ResponseEntity<Void> {
        verifier.verify(
            PayPalWebhookHeaders(
                transmissionId = transmissionId,
                transmissionTime = transmissionTime,
                transmissionSig = transmissionSig,
                certUrl = certUrl,
                authAlgo = authAlgo,
            ),
            rawBody,
        )
        val node =
            try {
                mapper.readTree(rawBody)
            } catch (e: RuntimeException) {
                throw MalformedRequest("invalid webhook JSON body")
            }
        val eventId = node.get("id")?.asString() ?: throw MalformedRequest("webhook missing id")
        val eventType = node.get("event_type")?.asString() ?: throw MalformedRequest("webhook missing event_type")
        val resource = node.get("resource") ?: throw MalformedRequest("webhook missing resource")
        payments.recordWebhook(eventId, eventType, resource.toString())
        return ResponseEntity.noContent().build()
    }
}
