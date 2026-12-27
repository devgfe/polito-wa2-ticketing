package it.polito.wa2.inventoryorders.common.store

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The state of the messages in flight on the broker: which ids are being confirmed, and which came
 * back to the publisher (ADR-0008).
 */
class ConfirmRegistry {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val returned = ConcurrentHashMap.newKeySet<String>()

    fun start(messageId: UUID) {
        inFlight.add(messageId.toString())
        returned.remove(messageId.toString())
    }

    /** The confirm callback of the templates, when the broker confirmed the message. */
    fun confirmed(messageId: String) = inFlight.remove(messageId)

    /** The return callback: the command came back, no queue accepts it. */
    fun back(messageId: String) {
        inFlight.remove(messageId)
        returned.add(messageId)
    }

    fun returned(): Set<String> = returned.toSet()

    fun forget(ids: List<String>) = ids.forEach { inFlight.remove(it) }
}
