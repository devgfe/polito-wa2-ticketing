package it.polito.wa2.payments.payments.handler

import it.polito.wa2.payments.errors.FieldViolation
import it.polito.wa2.payments.errors.ValidationFailed
import it.polito.wa2.payments.payments.service.CreatePaymentResult
import it.polito.wa2.payments.payments.service.PaymentService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI

@RestController
@RequestMapping("/api/v1")
class PaymentController(
    private val payments: PaymentService,
) {
    @PostMapping("/payments")
    fun createPayment(
        @RequestBody input: PaymentInput,
    ): ResponseEntity<PspOperationResponse> {
        val validated = input.validate()
        val result =
            payments.createPayment(
                orderId = validated.orderId,
                amountCents = validated.amountCents,
                currency = validated.currency,
                expiresAt = validated.expiresAt,
            )
        return when (result) {
            is CreatePaymentResult.Created -> {
                ResponseEntity.created(operationUri(result.payment.id)).body(result.payment.toDto())
            }

            is CreatePaymentResult.Existing -> {
                ResponseEntity.ok(result.payment.toDto())
            }
        }
    }

    @GetMapping("/psp-operations")
    fun listPspOperations(
        @RequestParam orderId: String,
    ): PspOperationListResponse {
        val parsed = parsePositiveLong(orderId, "orderId")
        return PspOperationListResponse(payments.listOperations(parsed).map(OperationRecordToDto))
    }

    @GetMapping("/psp-operations/{pspOperationId}")
    fun getPspOperation(
        @PathVariable pspOperationId: String,
    ): PspOperationResponse {
        val parsed = parsePositiveLong(pspOperationId, "pspOperationId")
        return payments.getOperation(parsed).toDto()
    }

    private fun parsePositiveLong(
        raw: String,
        name: String,
    ): Long =
        raw.toLongOrNull()?.takeIf { it >= 1 }
            ?: throw ValidationFailed(listOf(FieldViolation(name, "invalid_format", "$name must be a positive integer string")))

    private fun operationUri(id: Long): URI =
        UriComponentsBuilder
            .fromPath("/api/v1/psp-operations/{id}")
            .buildAndExpand(id)
            .toUri()

    private companion object {
        val OperationRecordToDto: (it.polito.wa2.payments.payments.service.OperationRecord) -> PspOperationResponse = { it.toDto() }
    }
}
