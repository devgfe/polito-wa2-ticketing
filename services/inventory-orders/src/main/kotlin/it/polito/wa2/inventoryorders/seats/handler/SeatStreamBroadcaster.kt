package it.polito.wa2.inventoryorders.seats.handler

import it.polito.wa2.inventoryorders.common.domain.SessionRef
import it.polito.wa2.inventoryorders.seats.domain.SeatChanged
import it.polito.wa2.inventoryorders.seats.service.SeatMapService
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A stream stays open at most this long; the browser then reconnects by itself and gets a new snapshot. */
private val STREAM_TIMEOUT = Duration.ofMinutes(30)

/** Comment sent on every stream, so that proxies do not close an idle one and the client can tell a dead one. */
private val HEARTBEAT_PERIOD = Duration.ofSeconds(15)

/**
 * The open seat streams of each session (SSE): it opens them and broadcasts to them every committed change of a seat.
 * The list of the streams of a session is also its lock: the snapshot of a new stream, the changes
 * and the heartbeats are sent one at a time, so every change is either in the snapshot or sent after it.
 */
@Component
class SeatStreamBroadcaster(
    private val maps: SeatMapService,
) {
    private val emitters = ConcurrentHashMap<SessionRef, MutableList<SseEmitter>>()

    private val heartbeats =
        Executors.newSingleThreadScheduledExecutor().apply {
            scheduleAtFixedRate(::sendHeartbeats, HEARTBEAT_PERIOD.toSeconds(), HEARTBEAT_PERIOD.toSeconds(), TimeUnit.SECONDS)
        }

    /**
     * A new stream of the session: the seat map is its first event, and only then the stream joins its session.
     * The stream is not yet returned to Spring, so the send is only buffered and cannot fail;
     * a session that does not exist throws NotFound, and no stream is opened.
     */
    fun subscribe(session: SessionRef): SseEmitter {
        val emitter = SseEmitter(STREAM_TIMEOUT.toMillis())
        val streams = emitters.computeIfAbsent(session) { CopyOnWriteArrayList() }
        synchronized(streams) {
            val map = maps.seatMap(session)
            emitter.send(
                SseEmitter
                    .event()
                    .id(map.version.toString())
                    .name("snapshot")
                    .data(map.toDto(), MediaType.APPLICATION_JSON),
            )
            streams.add(emitter)
        }
        emitter.onCompletion { streams.remove(emitter) } // also after a timeout or a network error
        return emitter
    }

    /**
     * Runs only after the commit: a change that is rolled back is never sent,
     * and no lock of the transaction is held while the streams are written.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onSeatChanged(event: SeatChanged) {
        val streams = emitters[event.id.session] ?: return
        val change =
            SseEmitter
                .event()
                .id(event.version.toString())
                .name("seat")
                .data(event.toDto(), MediaType.APPLICATION_JSON)
        sendToAll(streams, change)
    }

    private fun sendHeartbeats() {
        emitters.values.forEach { sendToAll(it, SseEmitter.event().comment("heartbeat")) }
    }

    /** Sends the event to every stream of a session, under its lock; a stream whose client went away is forgotten. */
    private fun sendToAll(
        streams: MutableList<SseEmitter>,
        event: SseEmitter.SseEventBuilder,
    ) {
        synchronized(streams) {
            for (emitter in streams) {
                try {
                    emitter.send(event)
                } catch (_: IOException) {
                    streams.remove(emitter)
                }
            }
        }
    }
}
