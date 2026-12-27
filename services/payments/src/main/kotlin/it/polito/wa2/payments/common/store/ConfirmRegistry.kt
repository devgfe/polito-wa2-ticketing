package it.polito.wa2.payments.common.store

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ConfirmRegistry {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val returned = ConcurrentHashMap.newKeySet<String>()

    fun start(messageId: UUID) {
        inFlight.add(messageId.toString())
        returned.remove(messageId.toString())
    }

    fun confirmed(messageId: String) = inFlight.remove(messageId)

    fun back(messageId: String) {
        inFlight.remove(messageId)
        returned.add(messageId)
    }

    fun returned(): Set<String> = returned.toSet()

    fun forget(ids: List<String>) = ids.forEach { inFlight.remove(it) }
}
