package it.polito.wa2.inventoryorders.common.store

import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

// Conversions of the JDBC types that need one, shared by the JDBC stores of more than one feature.

// ---- Instant: a TIMESTAMPTZ; the driver takes and gives an OffsetDateTime, not an Instant ----

/** Any offset gives the same instant: UTC is the one used everywhere. */
fun Instant.toSql(): OffsetDateTime = atOffset(ZoneOffset.UTC)

/** Reads a TIMESTAMPTZ column as an instant. */
fun ResultSet.getInstant(column: String): Instant = getObject(column, OffsetDateTime::class.java).toInstant()
