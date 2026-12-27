package it.polito.wa2.inventoryorders.saga

import it.polito.wa2.inventoryorders.common.domain.Money
import it.polito.wa2.inventoryorders.common.domain.SessionSeatId
import it.polito.wa2.inventoryorders.common.service.Envelope
import it.polito.wa2.inventoryorders.common.service.Inbox
import it.polito.wa2.inventoryorders.common.service.Outbox
import it.polito.wa2.inventoryorders.common.service.OutgoingMessage
import it.polito.wa2.inventoryorders.observability.withCorrelation
import it.polito.wa2.inventoryorders.orders.domain.FailureReason
import it.polito.wa2.inventoryorders.orders.domain.Order
import it.polito.wa2.inventoryorders.orders.domain.OrderId
import it.polito.wa2.inventoryorders.orders.domain.SagaState
import it.polito.wa2.inventoryorders.orders.service.OrderRepository
import it.polito.wa2.inventoryorders.seats.service.SeatService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val COMMAND_RETRY_DELAY: Duration = Duration.ofMinutes(1)
private val ALERT_RETRY_DELAY: Duration = Duration.ofMinutes(10)
private const val ALERT_AFTER_ATTEMPTS = 5

/**
 * The reactions of Inventory & orders to the events of Payments and to saga deadlines (ADR-0010).
 *
 * Inventory & orders drives the purchase: it locks the order row (`SELECT ... FOR UPDATE`), checks
 * its `saga_state`, updates state and seats, and writes commands/events to the outbox in the same
 * local transaction. A duplicate is absorbed by the inbox (ADR-0008); an event that arrives too
 * early throws so the transaction rolls back (including the inbox row) and the consumer retries it.
 */
@Component
class PaymentSagaManager(
    private val orders: OrderRepository,
    private val seats: SeatService,
    private val outbox: Outbox,
    private val inbox: Inbox,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Applies a broker event in the transaction of the consumer: the first sight of the inbox and
     * the saga transition commit together (ADR-0008, ADR-0010).
     */
    @Transactional
    fun handleEvent(envelope: Envelope) {
        if (!inbox.firstSight(envelope.messageId, envelope.type)) return
        when (envelope.type) {
            "payment.authorized" -> onPaymentAuthorized(envelope)
            "payment.captured" -> onPaymentCaptured(envelope)
            "payment.voided" -> onPaymentVoided(envelope)
            "payment.failed" -> onPaymentFailed(envelope)
            else -> log.warn("unknown event type {}: no effect is applied", envelope.type)
        }
    }

    /**
     * Applies the deadline action for one order in its own transaction (ADR-0010).
     * Re-checks the deadline under FOR UPDATE so concurrent replicas never act twice.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun handleDeadline(
        orderId: OrderId,
        runId: UUID,
    ) {
        val sagaOrder = orders.findByIdForUpdate(orderId) ?: return
        val order = sagaOrder.order
        val now = clock.instant()
        val deadline = order.sagaDeadline ?: return
        if (order.sagaState == SagaState.COMPLETED || order.sagaState == SagaState.FAILED) return
        if (deadline.isAfter(now)) return

        withCorrelation(sagaOrder.correlationId, runId) {
            when (order.sagaState) {
                SagaState.CREATED, SagaState.PENDING_PAYMENT -> {
                    compensate(order, now, FailureReason.PAYMENT_EXPIRED, cause = "deadline_expired")
                }

                SagaState.CONFIRMED -> {
                    val attempts = order.sagaAttempts + 1
                    val nextDeadline = nextCommandDeadline(order.id, "payment.capture", attempts, now)
                    orders.markConfirmed(order.id, nextDeadline, attempts)
                    writeCaptureCommand(order, now)
                    logTransition(order.id, order.sagaState, SagaState.CONFIRMED, "deadline_retry_capture")
                }

                SagaState.COMPENSATING -> {
                    val attempts = order.sagaAttempts + 1
                    val nextDeadline = nextCommandDeadline(order.id, "payment.void", attempts, now)
                    orders.markCompensating(order.id, now, FailureReason.PAYMENT_EXPIRED, nextDeadline, attempts)
                    writeVoidCommand(order.id, now)
                    logTransition(order.id, order.sagaState, SagaState.COMPENSATING, "deadline_retry_void")
                }

                SagaState.COMPLETED, SagaState.FAILED -> Unit
            }
        }
    }

    private fun onPaymentAuthorized(envelope: Envelope) {
        val orderId = orderIdOf(envelope)
        val order = lockOrder(orderId, envelope.type) ?: return
        val now = clock.instant()
        val amount = moneyOf(envelope) ?: error("payment.authorized for order $orderId without an amount")

        when (order.sagaState) {
            SagaState.CREATED, SagaState.PENDING_PAYMENT -> {
                val windowOpen = order.sagaDeadline?.let { !now.isAfter(it) } ?: true
                val amountMatches = amount == order.total.toWireMap()
                if (windowOpen && amountMatches) {
                    orders.markConfirmed(order.id, now.plus(COMMAND_RETRY_DELAY), attempts = 1)
                    writeCaptureCommand(order, now)
                    logTransition(order.id, order.sagaState, SagaState.CONFIRMED, envelope.type)
                } else {
                    val reason = if (!windowOpen) FailureReason.PAYMENT_EXPIRED else FailureReason.PAYMENT_DECLINED
                    compensate(order, now, reason, cause = envelope.type)
                }
            }

            SagaState.CONFIRMED, SagaState.COMPLETED -> {
                log.debug("payment.authorized for order {} already applied in state {}", order.id, order.sagaState)
            }

            SagaState.COMPENSATING -> {
                writeVoidCommand(order.id, now)
                logTransition(order.id, order.sagaState, SagaState.COMPENSATING, envelope.type)
            }

            SagaState.FAILED -> {
                orders.markCompensating(order.id, now, FailureReason.PAYMENT_DECLINED, now.plus(COMMAND_RETRY_DELAY), attempts = 1)
                writeVoidCommand(order.id, now)
                logTransition(order.id, order.sagaState, SagaState.COMPENSATING, envelope.type)
            }
        }
    }

    private fun onPaymentCaptured(envelope: Envelope) {
        val orderId = orderIdOf(envelope)
        val order = lockOrder(orderId, envelope.type) ?: return
        val now = clock.instant()
        val paidAt =
            envelope.payload
                .get("capturedAt")
                ?.asString()
                ?.let(Instant::parse) ?: now

        when (order.sagaState) {
            SagaState.CREATED, SagaState.PENDING_PAYMENT -> {
                error("payment.captured arrived too early for order ${order.id} in state ${order.sagaState}")
            }

            SagaState.CONFIRMED -> {
                val seatIds = order.items.map { SessionSeatId(order.session, it.seat) }
                check(seats.markSold(seatIds)) { "a seat of confirmed order ${order.id} is not ORDERED" }
                orders.markPaid(order.id, paidAt)
                outbox.write(orderPaidMessage(order, paidAt, now))
                logTransition(order.id, order.sagaState, SagaState.COMPLETED, envelope.type)
            }

            SagaState.COMPLETED -> {
                log.debug("payment.captured for order {} already applied", order.id)
            }

            SagaState.COMPENSATING, SagaState.FAILED -> {
                log.error(
                    "payment.captured cannot happen for order {} in state {}: manual repair needed",
                    order.id,
                    order.sagaState,
                )
            }
        }
    }

    private fun onPaymentFailed(envelope: Envelope) {
        val orderId = orderIdOf(envelope)
        val order = lockOrder(orderId, envelope.type) ?: return
        val now = clock.instant()
        val reason = failureReasonOf(envelope)

        when (order.sagaState) {
            SagaState.CREATED, SagaState.PENDING_PAYMENT -> {
                freeOrderedSeats(order, now)
                orders.markFailed(order.id, now, reason)
                logTransition(order.id, order.sagaState, SagaState.FAILED, envelope.type)
            }

            SagaState.CONFIRMED -> {
                freeOrderedSeats(order, now)
                orders.markFailed(order.id, now, FailureReason.PAYMENT_DECLINED)
                logTransition(order.id, order.sagaState, SagaState.FAILED, envelope.type)
            }

            SagaState.COMPLETED -> {
                log.error("payment.failed cannot happen for order {} in state COMPLETED", order.id)
            }

            SagaState.COMPENSATING -> {
                orders.markFailed(order.id, now, reason)
                logTransition(order.id, order.sagaState, SagaState.FAILED, envelope.type)
            }

            SagaState.FAILED -> {
                log.debug("payment.failed for order {} already applied", order.id)
            }
        }
    }

    private fun onPaymentVoided(envelope: Envelope) {
        val orderId = orderIdOf(envelope)
        val order = lockOrder(orderId, envelope.type) ?: return
        val now = clock.instant()

        when (order.sagaState) {
            SagaState.CREATED, SagaState.PENDING_PAYMENT -> {
                error("payment.voided arrived too early for order ${order.id} in state ${order.sagaState}")
            }

            SagaState.CONFIRMED, SagaState.COMPLETED -> {
                log.error("payment.voided cannot happen for order {} in state {}", order.id, order.sagaState)
            }

            SagaState.COMPENSATING -> {
                orders.markFailed(order.id, now, FailureReason.PAYMENT_EXPIRED)
                logTransition(order.id, order.sagaState, SagaState.FAILED, envelope.type)
            }

            SagaState.FAILED -> {
                log.debug("payment.voided for order {} already applied", order.id)
            }
        }
    }

    private fun compensate(
        order: Order,
        now: Instant,
        reason: FailureReason,
        cause: String,
    ) {
        freeOrderedSeats(order, now)
        orders.markCompensating(order.id, now, reason, now.plus(COMMAND_RETRY_DELAY), attempts = 1)
        writeVoidCommand(order.id, now)
        logTransition(order.id, order.sagaState, SagaState.COMPENSATING, cause)
    }

    private fun freeOrderedSeats(
        order: Order,
        now: Instant,
    ) {
        val seatIds = order.items.map { SessionSeatId(order.session, it.seat) }
        check(seats.releaseOrdered(seatIds, now)) { "a seat of order ${order.id} is not ORDERED" }
    }

    private fun writeCaptureCommand(
        order: Order,
        occurredAt: Instant,
    ) {
        outbox.write(
            OutgoingMessage(
                type = "payment.capture",
                key = order.id.toString(),
                occurredAt = occurredAt,
                payload =
                    mapOf(
                        "orderId" to order.id.toString(),
                        "amount" to order.total.toWireMap(),
                    ),
            ),
        )
    }

    private fun writeVoidCommand(
        orderId: OrderId,
        occurredAt: Instant,
    ) {
        outbox.write(
            OutgoingMessage(
                type = "payment.void",
                key = orderId.toString(),
                occurredAt = occurredAt,
                payload = mapOf("orderId" to orderId.toString()),
            ),
        )
    }

    private fun orderPaidMessage(
        order: Order,
        paidAt: Instant,
        occurredAt: Instant,
    ) = OutgoingMessage(
        type = "order.paid",
        key = order.id.toString(),
        occurredAt = occurredAt,
        payload =
            mapOf(
                "orderId" to order.id.toString(),
                "session" to
                    mapOf(
                        "eventId" to
                            order.session.eventId.value
                                .toString(),
                        "sessionId" to
                            order.session.sessionId.value
                                .toString(),
                    ),
                "customer" to order.customer.value.toString(),
                "customerEmail" to order.customerEmail.value,
                "currency" to order.currency.value,
                "total" to order.total.toWireMap(),
                "items" to
                    order.items.map { item ->
                        mapOf(
                            "seat" to
                                mapOf(
                                    "sectorId" to
                                        item.seat.sectorId.value
                                            .toString(),
                                    "row" to item.seat.row.value,
                                    "number" to item.seat.number.value,
                                ),
                            "holder" to
                                mapOf(
                                    "firstName" to item.holder.firstName,
                                    "lastName" to item.holder.lastName,
                                ),
                            "price" to
                                mapOf(
                                    "amount" to BigDecimal.valueOf(item.price.value, 2).toPlainString(),
                                    "currency" to order.currency.value,
                                ),
                        )
                    },
                "paidAt" to paidAt.toString(),
            ),
    )

    private fun nextCommandDeadline(
        orderId: OrderId,
        command: String,
        attempts: Int,
        now: Instant,
    ): Instant {
        if (attempts >= ALERT_AFTER_ATTEMPTS) {
            log.error(
                "command {} for order {} still unanswered after {} attempts: retrying in {}",
                command,
                orderId,
                attempts,
                ALERT_RETRY_DELAY,
            )
            return now.plus(ALERT_RETRY_DELAY)
        }
        return now.plus(COMMAND_RETRY_DELAY)
    }

    private fun lockOrder(
        orderId: OrderId,
        eventType: String,
    ): Order? {
        val order = orders.findByIdForUpdate(orderId)?.order
        if (order == null) {
            log.error("received {} for unknown order {}: confirming message", eventType, orderId)
        }
        return order
    }

    private fun logTransition(
        orderId: OrderId,
        from: SagaState,
        to: SagaState,
        cause: String,
    ) {
        log.info("saga_transition order_id={} from={} to={} cause={}", orderId, from, to, cause)
    }

    private fun orderIdOf(envelope: Envelope): OrderId = OrderId(envelope.key.toLong())

    private fun moneyOf(envelope: Envelope): Map<String, String>? {
        val money = envelope.payload.get("amount") ?: return null
        val amount = money.get("amount")?.asString() ?: return null
        val currency = money.get("currency")?.asString() ?: return null
        return mapOf("amount" to amount, "currency" to currency)
    }

    private fun failureReasonOf(envelope: Envelope): FailureReason {
        val raw = envelope.payload.get("reason")?.asString()
        return raw?.let { runCatching { FailureReason.valueOf(it) }.getOrNull() } ?: FailureReason.PAYMENT_DECLINED
    }

    private fun Money.toWireMap(): Map<String, String> =
        mapOf(
            "amount" to BigDecimal.valueOf(cents.value, 2).toPlainString(),
            "currency" to currency.value,
        )
}
