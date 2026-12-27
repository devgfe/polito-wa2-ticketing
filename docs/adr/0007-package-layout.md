# ADR-0007: Package layout

## Context
Every service needs the same internal structure, so that anyone can find a class without knowing who wrote it, and so that the dependency rules can be checked automatically.

## Decision
We adopt a **ports and adapters** structure, split first **by feature** and then **by layer** inside each feature. Each feature contains four layers:

- `domain`: the domain types. It depends on nothing.
- `service`: the use cases, and the ports, i.e. the interfaces of what the service needs from the outside. It depends on `domain`.
- `handler`: the entry points, which call the service: the HTTP controllers with their DTOs, and the scheduled jobs. It depends on `service` and `domain`.
- `store`: the adapters that implement the ports with the database. It depends on `service` and `domain`.

`domain` and `service` are the core of the feature; `handler` and `store` are around it, and depend on it, never the opposite. Every dependency therefore points towards the core.

Configuration, error mapping and observability stay at the root of the service. The code shared by several features is in `common`, split into the same four layers.

The `orders` feature is used below as an example; every feature follows the same scheme.

### Kotlin

| Sub-package | Classes |
|---|---|
| `handler` | `OrderController`, `OrderDtos.kt` with the request and response DTOs and their conversions, `ExpiredKeysJob` |
| `service` | `OrderService`, the port `OrderRepository` (one file per port) |
| `domain` | `Order.kt` |
| `store` | `OrderRepositoryAdapter` (implements the port), `OrderJpaRepository`, `OrderEntity.kt` (the entities and their conversions) |

```
it/polito/wa2/inventoryorders/
├── InventoryOrdersApplication.kt
├── config/      OrdersProperties.kt, SeatsProperties.kt, PaymentsProperties.kt, WiringConfig.kt
├── errors/      AppException.kt, ApiExceptionHandler.kt
├── observability/  CorrelationId.kt
├── common/
│   ├── domain/   CommonTypes.kt
│   ├── handler/  CommonDtos.kt, AuthPlaceholder.kt
│   ├── service/  CustomerLock.kt
│   └── store/    JdbcCustomerLock.kt, JdbcTypes.kt
├── seats/
│   ├── domain/   SessionSeat.kt, SeatMap.kt
│   ├── handler/  HoldController.kt, HoldDtos.kt, SeatMapController.kt, SeatMapDtos.kt,
│   │             SeatStreamBroadcaster.kt, ExpiredHoldsJob.kt
│   ├── service/  HoldService.kt, SeatMapService.kt, SeatService.kt, SessionSeatRepository.kt
│   └── store/    JdbcSessionSeatRepository.kt
├── orders/
│   ├── domain/   Order.kt
│   ├── handler/  OrderController.kt, OrderDtos.kt, ExpiredKeysJob.kt
│   ├── service/  OrderService.kt, OrderRepository.kt
│   └── store/    OrderRepositoryAdapter.kt, OrderJpaRepository.kt, OrderEntity.kt
└── sales/
    ├── domain/   Sales.kt
    ├── handler/  SalesController.kt, SalesDtos.kt
    ├── service/  SalesService.kt, SalesRepository.kt
    └── store/    JdbcSalesRepository.kt
```

```mermaid
classDiagram
    namespace handler {
        class OrderController
    }
    namespace service {
        class OrderService
        class OrderRepository {
            <<interface>>
        }
    }
    namespace domain {
        class Order
    }
    namespace store {
        class OrderRepositoryAdapter
    }
    OrderController ..> OrderService : use
    OrderService ..> OrderRepository : use
    OrderService ..> Order
    OrderRepository <|.. OrderRepositoryAdapter
    OrderRepositoryAdapter ..> Order : maps to
```

### Kotlin: features
- **A feature uses another one only through a service.** `orders` changes the seats only through `SeatService`, which is the only class that writes `session_seat` (ADR-0003).
- **Reads in SQL may cross features; writes may not.** A store reads the tables it needs: the sales count the seats of `session_seat` and the items of the paid orders in one query, and every store reads the read-only copies of the catalogue (`event`, `session`, `venue`, `price_tier`), e.g. `orders` reads the start of a session to close the refund window.
- **Jobs are entry points.** A scheduled job starts a use case as a controller does, so it lives in `handler` and calls the service of its feature.

### Kotlin: types and conversions
- **A type for every value.** Every value with a rule has its own type in the `domain` of its feature, or in `common/domain/CommonTypes.kt` if more than one feature uses it. The rule is checked in `init { require(...) }`, so a value that exists is always valid. Types are `data class`, also with a single field; a single-field type returns its value from `toString()`, so messages and logs show the value. The parts of a seat are types too (`SectorId`, `Row`, `SeatNumber`), and `SeatRef` groups them.
- **Domain types depend on nothing.** No Spring, Jackson or JPA annotation, and no conversion to or from DTOs.
- **Conversions live in the handler.**
  - *From the request:* each value of the request is converted by an extension function on the type it arrives in. The function is named after the domain type it builds, and takes the name of the value, which is reported in the 422 if the value is refused. The hold token arrives in `If-Match`, so it is `String.toHoldToken("If-Match")`.
  - *To the response:* every domain type sent to the client has `toDto()`; the hold token also has `toETag()`. `Instant` and `URI` are written as they are.
  - The conversions are in the DTO file of the feature, or in `common/handler/CommonDtos.kt` for types used by more than one feature.
- **400 or 422.** Spring and Jackson only check that the request can be read (valid JSON, no unknown or missing fields, integers where integers are expected): otherwise 400. Every value is then built inside `field(name) { … }`: if its type refuses it, the answer is 422 `validation_failed`, with that name in `errors`.
- **Names in the errors.** A path parameter or a header is named as in the request (`eventId`, `Idempotency-Key`). A value of the body is named by its full path, so an object passes its own name to the conversions of its fields: `session.eventId`, `items[0].seat.row`.
- **Types of a use case or of a port** stay in `service`, in the file of the service or of the port that uses them, not in `domain` (e.g. `OrderCursor` and `CancelOrderResult` in `OrderService.kt`, `MaxRows` in `OrderRepository.kt`).
- **The store** maps rows and entities to domain types and back; entities never leave `store`. The JPA conversions are `internal` functions in `OrderEntity.kt`, next to the entities; the JDBC conversions are `private` in their adapter, except those shared by several stores, in `common/store/JdbcTypes.kt`.

### Rust

| Module | Contains |
|---|---|
| `handler.rs` | handlers and DTOs |
| `service.rs` | `OrderService` (struct), `trait OrderRepository` |
| `domain.rs` | `Order` |
| `store.rs` | `PgOrderRepository` (implements the port with sqlx), `OrderRow` |

Each box is a module, i.e. one file of `orders/` (`handler.rs`, `service.rs`, …), not a separate directory.

```
src/
├── main.rs
├── config.rs
├── error.rs
└── orders/
    ├── mod.rs
    ├── handler.rs
    ├── service.rs
    ├── domain.rs
    └── store.rs
```

```mermaid
classDiagram
    namespace handler {
        class handlers
    }
    namespace service {
        class OrderService
        class OrderRepository {
            <<trait>>
        }
    }
    namespace domain {
        class Order
    }
    namespace store {
        class PgOrderRepository
    }
    handlers ..> OrderService : use
    OrderService ..> OrderRepository : use
    OrderService ..> Order
    OrderRepository <|.. PgOrderRepository
    PgOrderRepository ..> Order : maps to
```

## Rejected
- **By layer for the whole service**: every change to a feature touches distant packages.
- **One flat package per feature**: in Kotlin the layer of a class would be visible only from its name, and rules could not be checked per package; in Rust it would mean a single file per feature, with no module boundary between layers.
- **An interface for every service**: a service has one implementation, in its own layer, and MockK can replace a class in the tests anyway. Only ports are interfaces: their implementation is in `store`, and the interface lets the service use it without depending on `store`.
- **Bean Validation annotations on the DTOs.** Each rule would be written twice, on the DTO and in the type, and a type built from several values (a seat from three path variables) has no single field to annotate.
- **`fromDto` and `toDto` inside the domain types.** The domain would depend on the DTOs of the handler, against the direction of the dependencies.
- **`Type.fromDto(…)`, an extension on the companion of the type.** Every type built from requests needed an empty `companion object` only to accept the extension. `source.toTarget(name)` needs nothing in the type, and reads in the direction of the conversion.

## Consequences
- `+` All the code of a feature lives in one directory, and the layer of each class is visible from its path (`orders/store/...`). Since the service depends only on the port, the store can be replaced by an in-memory fake in the service tests, without a database.
- `+` Adding a new type always takes the same steps: the class with its rules in `domain`, then `toTarget(name)` for the requests and `toDto()` for the responses in the handler.
- `-` A 422 reports one invalid value at a time: the first one whose type refuses it.
- `-` In Kotlin, `internal` makes a class visible to the whole Gradle module, i.e. the whole service, so it cannot stop a handler from using a store class. The dependency rules are checked by ArchUnit tests instead, which fail the build when, for example, a class in `..handler..` depends on one in `..store..`.
- `-` ArchUnit sees only the dependencies between classes, not the tables that a query reads: the rule on reads and writes across features is checked in review.
- `-` In Rust, what is not `pub` in a module is invisible to the others, so the compiler enforces most rules. One case escapes it: `main.rs` creates the store adapters (e.g. `PgOrderRepository`) to put them in the `AppState`, so they must be `pub`. A handler could then use them too, and the compiler would not stop it: this case is checked in review.
