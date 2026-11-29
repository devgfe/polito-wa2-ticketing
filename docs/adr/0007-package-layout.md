# ADR-0007: Package layout

## Context
Every service needs the same internal structure, so that anyone can find a class without knowing who wrote it, and so that the dependency rules can be checked automatically.

## Decision
We adopt a **ports and adapters** structure, split first **by feature** and then **by layer** inside each feature. Each feature contains four layers:

- `domain`: the domain types. It depends on nothing.
- `service`: the use cases, and the ports, i.e. the interfaces of what the service needs from the outside. It depends on `domain`.
- `handler`: the HTTP entry points and their DTOs, which call the service. It depends on `service` and `domain`.
- `store`: the adapters that implement the ports with the database. It depends on `service` and `domain`.

`domain` and `service` are the core of the feature; `handler` and `store` are around it, and depend on it, never the opposite. Every dependency therefore points towards the core.

Configuration, error mapping and the types shared by several features stay at the root of the service.

The `orders` feature is used below as an example; every feature follows the same scheme.

### Kotlin

| Sub-package | Classes |
|---|---|
| `handler` | `OrderController`, and `OrderDtos.kt` with the request and response DTOs |
| `service` | `OrderService`, the port `OrderRepository` (one file per port) |
| `domain` | `Order` |
| `store` | `OrderRepositoryAdapter` (implements the port, maps `OrderEntity` to `Order`), `OrderJpaRepository`, `OrderEntity` |

```
it/polito/wa2/inventoryorders/
├── InventoryOrdersApplication.kt
├── config/
├── errors/
├── common/
└── orders/
    ├── handler/   OrderController.kt, OrderDtos.kt
    ├── service/   OrderService.kt, OrderRepository.kt
    ├── domain/    Order.kt
    └── store/     OrderRepositoryAdapter.kt, OrderJpaRepository.kt, OrderEntity.kt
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

### Kotlin: types and conversions

- **A type for every value.** Every value with a rule has its own type in `domain`, or in `common/DomainTypes.kt` if more than one feature uses it. The rule is checked in `init { require(...) }`, so a value that exists is always valid. Types are `data class`, also with a single field; a single-field type returns its value from `toString()`, so messages and logs show the value.
- **Domain types depend on nothing.** No Spring, Jackson or JPA annotation, and no conversion to or from DTOs.
- **Conversions live in the handler.**
  - *From the request:* the handler turns every value received from the client into its domain type by calling `Type.fromDto(…)`, for example `CustomerId.fromDto(header)` or `SeatRef.fromDto(dto)`. The function is written in the handler, as an extension on the companion of the type; this is why such a domain type contains an empty `companion object`: Kotlin needs it to accept the extension, and it has no other use.
  - *To the response:* every type sent to the client has `value.toDto()`. Types that the client never sends (e.g. `Order`, `Money`) have only this one.
  - The hold token travels in the `If-Match` and `ETag` headers, not in a DTO, so its conversions are named after them: `HoldToken.fromETag(…)` and `token.toETag()`.
  - The conversions are in the DTO file of the feature, or in `common/HandlerTypes.kt` for types used by more than one feature.
- **400 or 422.** Spring and Jackson only check that the request can be read (valid JSON, no unknown or missing fields, integers where integers are expected): otherwise 400. Every value is then built inside `field("name") { … }`: if its type refuses it, the answer is 422 `validation_failed`, with that name in `errors`.
- **Types of a use case or of a port** stay in `service`, in the file of the service or of the port that uses them, not in `domain`.
- **The store** maps rows and entities to domain types and back inside the adapter; entities never leave `store`.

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
- **An interface for every service**: a service has one implementation; only ports, which also have a test fake, are interfaces.
- **Bean Validation annotations on the DTOs.** Each rule would be written twice, on the DTO and in the type, and a type built from several values (a seat from three path variables) has no single field to annotate.
- **`fromDto` and `toDto` inside the domain types.** The domain would depend on the DTOs of the handler, against the direction of the dependencies.

## Consequences
- `+` All the code of a feature lives in one directory, and the layer of each class is visible from its path (`orders/store/...`). Since the service depends only on the port, the store can be replaced by an in-memory fake in the service tests, without a database.
- `+` A new type is always the same three steps: the class with its rules in `domain`, an empty `companion object` if it comes from requests, `fromDto`/`toDto` in the handler.
- `-` A domain type built from requests carries an empty `companion object`, only so that the handler can extend it.
- `-` A 422 reports one invalid value at a time: the first one whose type refuses it.
- `-` In Kotlin, `internal` makes a class visible to the whole Gradle module, i.e. the whole service, so it cannot stop a handler from using a store class. The dependency rules are checked by ArchUnit tests instead, which fail the build when, for example, a class in `..handler..` depends on one in `..store..`.
- `-` In Rust, what is not `pub` in a module is invisible to the others, so the compiler enforces most rules. The exception is what `main.rs` needs to build the `AppState` (e.g. `PgOrderRepository`): it must be visible in the whole crate, so a handler could use it too, and this case is checked in review.