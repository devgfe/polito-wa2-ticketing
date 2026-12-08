package it.polito.wa2.inventoryorders.errors

import it.polito.wa2.inventoryorders.common.domain.SeatRef
import it.polito.wa2.inventoryorders.common.domain.SessionRef

/**
 * Taxonomy of the failures of the service. Services and handlers throw them;
 * ApiExceptionHandler maps each one to a status and a problem document, in one place.
 */
sealed class AppException(
    val detail: String,
) : RuntimeException(detail)

// ---- The request is wrong (client-owned) ----

/** The request cannot be read: not JSON, unknown or missing field, missing parameter or header, a value not of its base type. → 400 malformed_request */
class MalformedRequest(
    detail: String,
) : AppException(detail)

/** A value that its type refuses; errors names it. → 422 validation_failed */
class ValidationFailed(
    val errors: List<FieldViolation>,
) : AppException("the request has invalid fields")

/** One invalid value, in the errors[] of a 422 (FieldError in openapi.yaml). */
data class FieldViolation(
    val field: String,
    val code: String,
    val detail: String,
)

/** The Idempotency-Key was already used by this customer for a different body (ADR-0005). → 422 */
class IdempotencyKeyReused : AppException("the Idempotency-Key was used for a different request")

/** → 403 forbidden */
class Forbidden(
    detail: String,
) : AppException(detail)

/** → 404 not_found */
class NotFound(
    what: String,
) : AppException("$what not found")

// ---- The current state does not allow it (business rules) ----

/** The seat is held by another customer, in an order or sold (ADR-0003). → 409 seat_taken */
class SeatTaken(
    seat: SeatRef,
) : AppException("seat $seat is not available")

/** The customer already has the maximum number of seats in the session, held or in an order (ADR-0003). → 409 hold_limit_reached */
class HoldLimitReached(
    limit: Int,
) : AppException("at most $limit seats can be held or ordered in a session")

/** Sales of the session are not open, or already closed. → 409 sales_closed */
class SalesClosed(
    session: SessionRef,
) : AppException("sales of $session are not open")

/** The caller holds the seat with another token: the If-Match is stale (ADR-0006). → 412 hold_changed */
class HoldChanged(
    seat: SeatRef,
) : AppException("seat $seat is held by the caller with another token")

/** An order names a seat that the customer does not hold (ADR-0006). → 409 seat_not_held */
class SeatNotHeld(
    seat: SeatRef,
) : AppException("seat $seat is not held by the customer")

/** The order cannot be cancelled in its current state (ADR-0005). → 409 order_not_cancellable */
class OrderNotCancellable(
    detail: String,
) : AppException(detail)

// ---- A dependency failed (server-owned) ----

/** createPayment timed out or failed; the order stays PENDING (ADR-0004). → 503 + Retry-After */
class PaymentsUnavailable(
    detail: String,
) : AppException(detail)
