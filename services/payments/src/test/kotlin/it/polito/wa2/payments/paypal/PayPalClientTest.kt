package it.polito.wa2.payments.paypal

import it.polito.wa2.payments.errors.InvalidSignature
import it.polito.wa2.payments.errors.PayPalUnavailable
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent
import org.springframework.test.web.client.response.MockRestResponseCreators.withServerError
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@Tag("unit")
class PayPalClientTest {
    private val now = Instant.parse("2026-12-18T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val mapper = JsonMapper.builder().build()
    private val props =
        PayPalProperties(
            clientId = "test-id",
            clientSecret = "test-secret",
            baseUrl = "https://api-m.sandbox.paypal.com",
            webhookId = "WH-123",
        )

    private fun setup(): Pair<PayPalClient, MockRestServiceServer> {
        val builder = RestClient.builder().baseUrl(props.baseUrl)
        val server = MockRestServiceServer.bindTo(builder).build()
        val client = PayPalClient(builder.build(), props, mapper, clock)
        return client to server
    }

    @Test
    fun `createOrder uses intent AUTHORIZE deterministic request id and decimal amount`() {
        val (client, server) = setup()
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v1/oauth2/token"))
            .andRespond(withSuccess("""{"access_token":"tok","expires_in":3600}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v2/checkout/orders"))
            .andExpect(method(org.springframework.http.HttpMethod.POST))
            .andExpect(header("PayPal-Request-Id", "create-42"))
            .andExpect(jsonPath("$.intent").value("AUTHORIZE"))
            .andExpect(jsonPath("$.purchase_units[0].amount.value").value("45.00"))
            .andExpect(jsonPath("$.purchase_units[0].amount.currency_code").value("EUR"))
            .andRespond(
                withSuccess(
                    """{"id":"PP-ORDER-1","links":[{"rel":"approve","href":"https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-1"}]}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val result = client.createOrder(paymentId = 42, orderId = 70412, amountCents = 4500, currency = "EUR")

        assertThat(result.paypalOrderId).isEqualTo("PP-ORDER-1")
        assertThat(result.approvalUrl).isEqualTo("https://www.sandbox.paypal.com/checkoutnow?token=PP-ORDER-1")
        server.verify()
    }

    @Test
    fun `captureAuthorization uses authorization endpoint and deterministic request id`() {
        val (client, server) = setup()
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v1/oauth2/token"))
            .andRespond(withSuccess("""{"access_token":"tok","expires_in":3600}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v2/payments/authorizations/AUTH-1/capture"))
            .andExpect(header("PayPal-Request-Id", "capture-42"))
            .andExpect(jsonPath("$.amount.value").value("45.00"))
            .andExpect(jsonPath("$.amount.currency_code").value("EUR"))
            .andRespond(withSuccess("""{"id":"CAP-1","status":"COMPLETED"}""", MediaType.APPLICATION_JSON))

        val result = client.captureAuthorization(paymentId = 42, authorizationId = "AUTH-1", amountCents = 4500, currency = "EUR")

        assertThat(result).isEqualTo(PayPalCaptureResult.Completed("CAP-1"))
        server.verify()
    }

    @Test
    fun `voidAuthorization uses deterministic request id`() {
        val (client, server) = setup()
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v1/oauth2/token"))
            .andRespond(withSuccess("""{"access_token":"tok","expires_in":3600}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v2/payments/authorizations/AUTH-1/void"))
            .andExpect(header("PayPal-Request-Id", "void-42"))
            .andRespond(withNoContent())

        client.voidAuthorization(paymentId = 42, authorizationId = "AUTH-1")
        server.verify()
    }

    @Test
    fun `server error maps to PayPalUnavailable`() {
        val (client, server) = setup()
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v1/oauth2/token"))
            .andRespond(withSuccess("""{"access_token":"tok","expires_in":3600}""", MediaType.APPLICATION_JSON))
        server
            .expect(requestTo("https://api-m.sandbox.paypal.com/v2/checkout/orders"))
            .andRespond(withServerError())

        assertThatThrownBy { client.createOrder(42, 70412, 4500, "EUR") }
            .isInstanceOf(PayPalUnavailable::class.java)
    }

    @Test
    fun `webhook verifier rejects non-PayPal cert host and stale timestamps`() {
        val verifier = PayPalWebhookVerifier(props, clock)

        assertThatThrownBy { verifier.validateCertUrl("https://evil.example.com/cert.pem") }
            .isInstanceOf(InvalidSignature::class.java)
        assertThatThrownBy { verifier.validateCertUrl("http://api.sandbox.paypal.com/cert.pem") }
            .isInstanceOf(InvalidSignature::class.java)
        assertThat(verifier.validateCertUrl("https://api.sandbox.paypal.com/v1/notifications/certs/CERT-1").host)
            .isEqualTo("api.sandbox.paypal.com")

        assertThatThrownBy {
            verifier.verify(
                PayPalWebhookHeaders(
                    transmissionId = "tx-1",
                    transmissionTime = now.minusSeconds(601).toString(),
                    transmissionSig = "AAAA",
                    certUrl = "https://api.sandbox.paypal.com/cert.pem",
                    authAlgo = "SHA256withRSA",
                ),
                "{}".toByteArray(),
            )
        }.isInstanceOf(InvalidSignature::class.java)
    }
}
