package it.polito.wa2.inventoryorders.common.domain

import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/**
 * A UUID that is ordered by time (UUIDv7, RFC 9562).
 *
 * A sequence of ids can be sorted by lexicographic order and still be nearly chronological,
 * so the relay of the outbox claims the oldest messages first and the primary key of a table
 * does not fragment on a random uuid4 (ADR-0008).
 *
 * The layout of the 128 bits: 48 bits of unix timestamp, 4 bits of version, 12 bits of
 * rand_a in the high 64; 62 bits of rand_b and the variant in the low 64.
 */
object Uuid7 {
    /** The 48 bits of the timestamp keep the current value for 54 more years. */
    fun next(): UUID {
        val timestamp = System.currentTimeMillis()
        val random = ThreadLocalRandom.current()
        val mostSig =
            (timestamp shl 16) or VERSION or (random.nextLong() and RANDOM_A_MASK)
        val leastSig =
            (random.nextLong() and RANDOM_B_MASK) or VARIANT
        return UUID(mostSig, leastSig)
    }

    /** 0111, in the version bits 12 to 15 of the high 64 (after the timestamp is shifted by 16). */
    private const val VERSION = 0x7000L

    /** The 12 bits of rand_a, in bits 0 to 11 of the high 64. */
    private const val RANDOM_A_MASK = 0x0FFFL

    /** The 62 bits of rand_b, in bits 0 to 61 of the low 64. */
    private const val RANDOM_B_MASK = 0x3FFFFFFFFFFFFFFFL

    /** 10, in the variant bits 62 to 63 of the low 64: the top bit of a Long. */
    private val VARIANT: Long = 1L shl 63
}
