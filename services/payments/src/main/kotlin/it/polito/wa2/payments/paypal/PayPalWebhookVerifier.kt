package it.polito.wa2.payments.paypal

import it.polito.wa2.payments.errors.InvalidSignature
import org.springframework.stereotype.Component
import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

private val MAX_TRANSMISSION_AGE: Duration = Duration.ofMinutes(10)

data class PayPalWebhookHeaders(
    val transmissionId: String,
    val transmissionTime: String,
    val transmissionSig: String,
    val certUrl: String,
    val authAlgo: String,
)

/**
 * Verifies PayPal webhook deliveries according to ADR-0010:
 * - certificate URL must be HTTPS on a PayPal domain, cached in memory;
 * - transmission time must be within 10 minutes of our clock;
 * - signature checked against `<transmissionId>|<transmissionTime>|<webhookId>|<crc32(rawBody)>`.
 */
@Component
class PayPalWebhookVerifier(
    private val properties: PayPalProperties,
    private val clock: Clock,
) {
    private val certCache = ConcurrentHashMap<String, X509Certificate>()

    fun verify(
        headers: PayPalWebhookHeaders,
        rawBody: ByteArray,
    ) {
        if (properties.webhookId.isBlank()) {
            throw InvalidSignature("paypal webhook id is not configured")
        }
        val transmittedAt =
            try {
                Instant.parse(headers.transmissionTime)
            } catch (_: RuntimeException) {
                throw InvalidSignature("invalid PAYPAL-TRANSMISSION-TIME header")
            }
        val age = Duration.between(transmittedAt, clock.instant()).abs()
        if (age > MAX_TRANSMISSION_AGE) {
            throw InvalidSignature("webhook transmission time is outside the 10-minute window")
        }

        val certUri = validateCertUrl(headers.certUrl)
        val cert = certCache.computeIfAbsent(certUri.toString()) { downloadCertificate(certUri) }
        val algorithm = jcaAlgorithm(headers.authAlgo)

        val crc = CRC32().apply { update(rawBody) }.value
        val signedMessage = "${headers.transmissionId}|${headers.transmissionTime}|${properties.webhookId}|$crc"
        val signatureBytes =
            try {
                Base64.getDecoder().decode(headers.transmissionSig)
            } catch (_: IllegalArgumentException) {
                throw InvalidSignature("invalid base64 in PAYPAL-TRANSMISSION-SIG")
            }
        val valid =
            try {
                Signature.getInstance(algorithm).run {
                    initVerify(cert.publicKey)
                    update(signedMessage.toByteArray(StandardCharsets.UTF_8))
                    verify(signatureBytes)
                }
            } catch (_: Exception) {
                false
            }
        if (!valid) throw InvalidSignature("webhook signature verification failed")
    }

    internal fun validateCertUrl(raw: String): URI {
        val uri =
            try {
                URI.create(raw)
            } catch (_: IllegalArgumentException) {
                throw InvalidSignature("invalid PAYPAL-CERT-URL")
            }
        val host = uri.host?.lowercase() ?: throw InvalidSignature("PAYPAL-CERT-URL missing host")
        if (uri.scheme?.lowercase() != "https") {
            throw InvalidSignature("PAYPAL-CERT-URL must use HTTPS")
        }
        if (host != "paypal.com" && !host.endsWith(".paypal.com")) {
            throw InvalidSignature("PAYPAL-CERT-URL must belong to a PayPal domain")
        }
        return uri
    }

    private fun downloadCertificate(uri: URI): X509Certificate {
        val bytes =
            try {
                uri.toURL().openStream().use { it.readBytes() }
            } catch (_: Exception) {
                throw InvalidSignature("could not download PayPal signing certificate")
            }
        return try {
            CertificateFactory
                .getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
        } catch (_: Exception) {
            throw InvalidSignature("invalid PayPal X.509 certificate")
        }
    }

    private fun jcaAlgorithm(authAlgo: String): String =
        when (authAlgo.uppercase()) {
            "SHA256WITHRSA" -> "SHA256withRSA"
            "SHA1WITHRSA" -> "SHA1withRSA"
            else -> throw InvalidSignature("unsupported PAYPAL-AUTH-ALGO: $authAlgo")
        }
}
