package it.polito.wa2.payments.common.service

const val COMMANDS_QUEUE = "payments.commands"
const val COMMANDS_DLQ = "$COMMANDS_QUEUE.dlq"
const val EVENTS_QUEUE = "payments.events"
const val EVENTS_DLQ = "$EVENTS_QUEUE.dlq"
