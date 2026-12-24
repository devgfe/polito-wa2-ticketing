package it.polito.wa2.inventoryorders.common.domain

import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/**
 * A UUID that is ordered by time (UUIDv7, RFC 9562).
 *
 * A sequence of ids can be sorted by lexicographic order and still be nearly chronological,
 * so the relay of the outbox claims the oldest messages first and the primary key of a table
 * does not fragment on a random uuid4 (ADR-0008).
 */
object Uuid7 {
    /** The 48 bits of the timestamp keep the current value for 54 more years. */
    fun next(): UUID {
        val timestamp = System.currentTimeMillis()
        val random = ThreadLocalRandom.current()
        val mostSig = (
            timestamp shl 16
        ) or VERSION or (
            random.nextLong() and RANDOM_MASK
        )
        val leastSig =
            (random.nextLong() and 0x3FFFFFFFFFFFFFFFL) or VARIANT
        return UUID(mostSig, leastSig)
    }

    /** 0111, in the version bits 48 to 51. */
    private const val VERSION = 0x7000L

    /** 10, in the variant bits 64 to 65. */
    private const val VARIANT = 0x8000_0000_0000_0000L // UUIDv7 variant bits
    // Ensure the mask is correct for 12 bits of randomness
    private const val RANDOM_MASK = 0x0FFF0000_0000_0000L
}
