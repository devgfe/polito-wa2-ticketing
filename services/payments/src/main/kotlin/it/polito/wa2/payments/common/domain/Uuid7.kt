package it.polito.wa2.payments.common.domain

import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

object Uuid7 {
    fun next(): UUID {
        val timestamp = System.currentTimeMillis()
        val random = ThreadLocalRandom.current()
        val mostSig = (timestamp shl 16) or VERSION or (random.nextLong() and RANDOM_A_MASK)
        val leastSig = (random.nextLong() and RANDOM_B_MASK) or VARIANT
        return UUID(mostSig, leastSig)
    }

    private const val VERSION = 0x7000L
    private const val RANDOM_A_MASK = 0x0FFFL
    private const val RANDOM_B_MASK = 0x3FFFFFFFFFFFFFFFL
    private val VARIANT: Long = 1L shl 63
}
