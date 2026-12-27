package it.polito.wa2.inventoryorders.common.service

/**
 * The queue of the service on the events of the broker, and its dead-letter queue (ADR-0008):
 * a message that always fails is dead-lettered through ticketing.dlx, with its original envelope.
 */
const val EVENTS_QUEUE = "inventory_orders.events"

const val EVENTS_DLQ = "$EVENTS_QUEUE.dlq"
