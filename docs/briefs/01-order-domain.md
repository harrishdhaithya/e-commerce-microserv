# 01 - order-service: domain, state machine and schema

**Status:** Done
**Version:** 2 - see Kickoff
**Agents:** `service-builder`, `convention-reviewer`
**E2E owner:** none for this slice - approved by the user, see Decisions, item 1

## Goal

An order can be stored with its lines and history, and cannot enter an illegal state.
This teaches the explicit state machine: the same one drives the synchronous checkout in
slice 2 and the saga in Phase 3.

## In scope

- The `services/order-service` module: `pom.xml`, application class, `application.yml`,
  `application-dev.yml`, `application-test.yml`, `SecurityConfig`. Copy payment-service's
  shape. Port **8085**, database `jdbc:h2:file:./data/order`, package
  `com.ecommerce.order`.
- `V1__create_order_tables.sql`, the domain classes, and `OrderRepository` with
  `findByPublicId` only.
- The exception advice, and the tests below.
- `docs/services/order-service.md`, updated as described under Decisions, item 8.

## Out of scope

- Controllers, endpoints and DTOs; any call to another service.
- **Retries, circuit breakers, compensation, scheduled jobs.** Phase 2 is fragile on
  purpose.
- `outbox`, `processed_events`, `saga_deadline`: Phase 3, in their own migration.
- Dockerfile, compose entry, gateway route: slice 2, when there is something to call.
- Dev seed data. There is nothing to display yet.

## Contract

### States

| From | Allowed next |
|---|---|
| `PENDING` | `STOCK_RESERVED`, `CANCELLED`, `FAILED` |
| `STOCK_RESERVED` | `PAID`, `CANCELLED`, `FAILED` |
| `PAID` | `CONFIRMED` |
| `CONFIRMED` | `SHIPPED` |
| `SHIPPED` | `DELIVERED` |
| `DELIVERED`, `CANCELLED`, `FAILED` | none - terminal |

`OrderStatus` declares these itself, as `PaymentStatus` does: `allowedNext()`,
`canMoveTo()`, `isTerminal()`.

### Domain

- **`Order`** is the aggregate. Its constructor takes customer id, customer email,
  currency, `ShippingAddress`, the lines, shipping cost and tax. It computes `subtotal`
  and `total`, starts as `PENDING`, and records the creation event. It rejects
  invalid input as described below.
- **`transitionTo(next, eventType, detail)`** is the only way to change status. It throws
  `IllegalOrderTransitionException`, or changes the status **and** appends the
  `OrderEvent`. There is no setter and no other way to add an event.
- **`OrderItem`**: product id, sku, product name, unit price, quantity, line total.
- **`ShippingAddress`**: embeddable, immutable, mapped to the `ship_*` columns.
- **`OrderEvent`**: append-only, no mutators. `detail` is truncated to 1000 characters, so
  a long downstream error message cannot fail the transition it describes.
- **`OrderEventType`**: `ORDER_PLACED`, `STOCK_RESERVED`, `STOCK_REJECTED`,
  `PAYMENT_AUTHORIZED`, `PAYMENT_FAILED`, `RESERVATION_COMMITTED`,
  `CANCELLED_BY_CUSTOMER`, `TIMED_OUT`, `SHIPPED`, `DELIVERED`.
- **Order number**: `ORD-<UTC year>-<8 random characters>`, from `SecureRandom` over an
  alphabet without `0`, `O`, `1`, `I` or `L`.

Money is normalised to scale 4 without rounding. A value needing more than 4 decimal
places is rejected, not silently adjusted.

**Invalid input throws `IllegalArgumentException`**, which `GlobalExceptionHandler` already
maps to 400: no lines, the same product twice, quantity below 1, a negative price,
shipping cost or tax, a total of zero, or too many decimal places (not the raw
`ArithmeticException` from `setScale`). The database checks are the backstop, because a
violation reaching them would surface as a 500. `IllegalOrderTransitionException` must
therefore not extend `IllegalArgumentException`.

`transitionTo` does not check that the event type suits the target status; the caller is
responsible. No customer email or address appears in logs or `toString`.

### Schema

`orders`, `order_items` and `order_events` as specified in
`docs/services/order-service.md`, with these changes:

- `VARCHAR` wherever the spec says `CHAR`.
- No `saga_deadline` and no `ix_orders_saga`.
- Unique: `orders.public_id`, `orders.order_number`, and
  `order_items (order_id, product_id)`, matching the cart's one line per product.
- Checks: `quantity > 0`; `unit_price >= 0`; `line_total = unit_price * quantity`;
  `shipping_cost >= 0`; `tax_amount >= 0`; `total > 0`;
  `total = subtotal + shipping_cost + tax_amount`.
- Indexes: `orders (customer_id, placed_at)`, `order_items (order_id)`,
  `order_events (order_id)`.

### HTTP

No endpoints. Everything except health, info and API docs requires a token, as in
payment-service. Two mappings for later slices, in an advice at
`HIGHEST_PRECEDENCE + 10`:

| Exception | Status |
|---|---|
| `IllegalOrderTransitionException` | `409` |
| `OptimisticLockingFailureException` | `409` |

## Shared-file changes (main session)

- Add `<module>order-service</module>` to `services/pom.xml`.
- After verification: the phase status and test counts in `README.md`, `CLAUDE.md`,
  `PLAN.md` and `docs/README.md`.

## Acceptance tests

| # | Behaviour | Level |
|---|---|---|
| 1 | All 9 legal transitions are allowed | Unit |
| 2 | All 55 other pairs, including same-to-same, are refused | Unit |
| 3 | A refused transition changes neither the status nor the history | Unit |
| 4 | Each transition adds exactly one event with the right from, to, type and detail | Unit |
| 5 | A new order is `PENDING` with one creation event whose `from` is null | Unit |
| 6 | Totals are exact, including prices with 4 decimal places | Unit |
| 7 | Each kind of invalid input listed above throws `IllegalArgumentException` | Unit |
| 8 | Order numbers match the format and fit `VARCHAR(20)` | Unit |
| 9 | The context starts: Flyway runs and Hibernate validates the mappings | Integration |
| 10 | A saved order reloads with its lines, address and events in `id` order, even when `occurred_at` runs the opposite way | Integration |
| 11 | The database itself refuses a wrong `total`, a wrong `line_total` and a zero quantity | Integration |
| 12 | The database refuses a duplicate `public_id`, `order_number` and `(order_id, product_id)` | Integration |
| 13 | Two concurrent transitions of one order: exactly one wins and one event is added | Integration, concurrency |
| 14 | Both exceptions return `409` as an `ApiError`, through a test-only controller | Integration |
| 15 | A request without a token gets `401`; health needs no token | Integration |
| 16 | The Phase 3 tables do not exist yet | Integration |
| 17 | A `detail` over 1000 characters still transitions, and is stored as 1000 | Unit |

Tests 11 and 12 use SQL, because the domain cannot produce these rows. Start from a row
proven to insert, change only the offending value, and assert that the **named** constraint
caused the failure. Otherwise a missing `NOT NULL` column passes the test for the wrong
reason.

**Verify by breaking:**

- **Tests 11 and 12:** remove each constraint in turn from the migration. Its test must fail.
- **Test 13:** remove `@Version` from `Order`. Both threads must then succeed. Race
  `PENDING → STOCK_RESERVED` against `PENDING → CANCELLED`, each in its own transaction
  through `TransactionTemplate`, with a barrier **after** both have loaded the order, so
  the collision is certain rather than likely. Assert that the loser failed with
  `OptimisticLockingFailureException`.
- **Test 14:** remove the advice. Both must then return `500`.

## Decisions

1. **No E2E test in this slice.** `TEST.md` asks for one per slice, but this slice has no
   endpoint and so no journey. Slice 2 creates `e2e/` and covers checkout.
2. **The order owns its event history**, unlike `PaymentAttempt`, which holds a bare
   `payment_id`. An attempt may be logged without a status change; an order event *is* the
   status change, so the aggregate guarantees neither exists without the other.
3. **`public_id` is assigned in the constructor**, not at `@PrePersist` as in `Payment`.
   Checkout needs the id to reserve stock, possibly before the order is saved.
4. **No `REFUNDED` state**, though the spec has one. payment-service cannot refund, so the
   state would claim money was returned when it was not.
5. **`PAID` has no failure exit**, as in the spec. If committing the reservation fails after
   payment, the order is stuck. Phase 2 should show that problem; Phase 3 must solve it.
   Record it in the service doc as a known gap.
6. **Random order numbers** rather than a sequence, which would reveal sales volume. With
   about 850 billion values per year, a collision is left to the unique constraint.
7. **Totals are stored**, as the spec says, because they are what the customer was charged.
   The `CHECK` constraints stop a stored total from disagreeing with its parts.
8. **The service doc becomes partly built**: its banner says the domain and schema are
   implemented and the API and checkout are not. The schema section matches the migration
   exactly, Phase 3 tables are marked as planned, and departures are recorded.
9. **Left for slice 2 to decide.** Inventory commits and releases only by reservation id, and
   this schema does not store one, so a later cancel could not release the stock. A
   nullable column can be added in V2. Likewise no event type fits `FAILED` when a service
   does not answer: `TIMED_OUT` means the Phase 3 saga timeout. Record the first as a known
   gap in the service doc.

## Kickoff

- **Version 1:** `service-builder` agreed. `convention-reviewer` objected that tests 10, 11
  and 12 could pass for the wrong reason, that some rules had no test, and that invalid
  input would surface as a 500.
- **Version 2:** all four objections accepted. Scope, states and schema are unchanged.
  **Both agents agreed to this version.**
