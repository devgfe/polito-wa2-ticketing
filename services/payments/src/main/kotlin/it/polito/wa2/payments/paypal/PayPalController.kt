package it.polito.wa2.payments.paypal

import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/payments")
class PayPalController(private val payPalClient: PayPalClient) {
    // PayPal controller endpoints will go here
}