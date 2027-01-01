# order-service

> ✅ **Implemented: the domain, the state machine, the schema, and the calls to other
> services.** The schema comes from `V1__create_order_tables.sql`, the rules from `Order`
> and `OrderStatus`, the calls from the `gateway` package.
>
> 🔵 **Planned: everything else.** There are no endpoints and no checkout yet, so nothing
> uses the calls. The API and synchronous checkout are the next slice of Phase 2; the outbox, events and saga are
> Phase 3. Sections below marked 🔵 are still design, and details will change.

Orders and the checkout saga. **The centrepiece of the project** — the service where
distributed-transaction patterns are actually learned.

| | |
|---|---|
| **Port** | 8085 |
| **Base path** | `/api/orders` (planned) |
| **Database** | `jdbc:h2:file:./data/order` |
| **Module** | `services/order-service` |
| **Auth** | A token for everything except health, info and API docs. Planned: `CUSTOMER` for own orders, `ADMIN` for all |

## Responsibilities

**Owns:** orders, order lines, the order state machine, and **orchestration of the
checkout saga**.

**Does not own:** stock (inventory-service), payment execution (payment-service),
customer profile (customer-service).

**Orchestration over choreography** — deliberately. `order-service` tells the other
services what to do rather than everyone reacting to everyone. Choreography is more
decoupled in theory; orchestration gives one place to look when an order is stuck,
and one state machine to reason about. For a learning project where the goal is
*understanding* distributed transactions, that visibility is worth more than the
purity.

## Departures from the original specification

| Departure | Why |
|---|---|
| No `REFUNDED` state | payment-service cannot refund, so the state would claim money was returned when it was not |
| `VARCHAR` for `currency` and `ship_country_code`, not `CHAR` | H2 returns `CHAR` space-padded and Hibernate rejects the mapping |
| No `saga_deadline` and no `ix_orders_saga` | Phase 3, in their own migration, with the code that uses them |
| `ix_orders_customer` is ascending, not `placed_at DESC` | The index can be scanned backwards for newest-first |
| Random order numbers, e.g. `ORD-2026-7KQ2MXPA` | A sequence reveals how many orders are placed |
| `UNIQUE (order_id, product_id)` and `CHECK` constraints on the amounts | One line per product, as in the cart; a stored total cannot disagree with its parts |

Two differences from payment-service, the closest sibling:

- **The order owns its event history**, where `PaymentAttempt` holds a bare id. An attempt
  may be logged without a status change; an order event *is* the status change, so the
  aggregate creates both together.
- **`public_id` is assigned in the constructor**, not at `@PrePersist`. Checkout needs it
  to reserve stock, possibly before the order is saved.

## Calls to other services

Each call ends in one of three ways: **yes**, **no**, or **no answer**. The third is the
lesson. After a timeout, nobody can tell whether the work happened, and everything in
Phase 3 exists because of that.

| Method | Request | Token | No, as a result |
|---|---|---|---|
| `CartClient.validate` | `POST /api/cart/validate` | Customer's | - |
| `CartClient.clear` | `DELETE /api/cart` | Customer's | - |
| `CustomerClient.findAddress` | `GET /api/customers/me/addresses/{id}` | Customer's | `404`: empty |
| `InventoryClient.reserve` | `POST /api/reservations` | Service's | `409`, `404`: `Refused` |
| `InventoryClient.commit` | `POST /api/reservations/{id}/commit` | Service's | - |
| `InventoryClient.release` | `DELETE /api/reservations/{id}` | Service's | - |
| `PaymentClient.authorize` | `POST /api/payments/authorize` | Service's | `402`: `Declined` |
| `PaymentClient.capture` | `POST /api/payments/{id}/capture` | Service's | - |
| `PaymentClient.voidAuthorization` | `POST /api/payments/{id}/void` | Service's | - |

Anything else is an exception. Both are logged where the call failed; the customer gets a
fixed message that names neither the service nor its error.

| Exception | When | Customer sees |
|---|---|---|
| `DownstreamUnavailableException` | No connection, timeout, `5xx`, `3xx`, no service token, or a success whose body is unreadable or incomplete. **The outcome is unknown** | `503` |
| `DownstreamRejectedException` | Any other `4xx`, such as committing a reservation that has expired | `502` |

- **The status decides.** A `402` with an unreadable body is still a decline, and a commit
  that answered `200` happened whatever its body says.
- **`authorize` must come back `AUTHORIZED`.** A repeated idempotency key also succeeds for a
  payment that has since been voided, and that one holds no money.
- **A `409` from `authorize` is a rejection, not a decline.** The order already has a payment,
  which may be holding money.
- **Logs carry an error's message, never the rest of the response.** An unreadable body may
  hold an address, so only the kind of error is logged. Keycloak's response may hold a token,
  so a failed login logs the OAuth2 error code with the status or kind of error. A validation
  error logs the names of the fields, not their values.
- **No retries, circuit breakers or fallbacks**, on purpose. Every `POST` and `DELETE` is
  sent exactly once, and redirects are not followed, because a looping `307` repeated a
  `POST` five times. The one exception is `findAddress`: the JDK HTTP client resends a
  dropped `GET` once, and that cannot be switched off for one client. It only reads.
- **Every call carries `X-Correlation-Id`.** The request to Keycloak for a token does not.

### Two identities

cart-service and customer-service find the owner from the token's `sub`, so they get the
customer's token. Inventory and payment require `ADMIN`, which a customer lacks, so they get
this service's own, obtained from Keycloak with `client_credentials`. It is cached under one
fixed principal and shared by all customers. Simultaneous first calls may each fetch one.

**The service account holds `ADMIN`, which is more than it needs.** Inventory and payment
check for nothing narrower today. Proper service identity is Phase 3 work.

### Configuration

| Variable | Default |
|---|---|
| `CART_SERVICE_URI`, `CUSTOMER_SERVICE_URI`, `INVENTORY_SERVICE_URI`, `PAYMENT_SERVICE_URI` | The service's port on `localhost` |
| `KEYCLOAK_TOKEN_URI` | The realm's token endpoint on `localhost:8180` |
| `ORDER_SERVICE_CLIENT_SECRET` | `order-service-dev-secret`, a development value |

`order.connect-timeout` is 1s and `order.read-timeout` 5s, for the services and for the token
request. A call that needs a new token can take both, one after the other.

## Known gaps

- **An unavailable product reaches this service as a `503`.** When the catalog answers `404`,
  cart-service reads that body as a product with no fields, and validation then fails with a
  `500`. A discontinued product raises no issue at all. The fix belongs in cart-service; the
  test here pins the agreed contract, not today's behaviour.
- **The service login has not run against a real Keycloak in these tests.** They use a stub.

- **`PAID` has no failure exit.** If committing the reservation fails after payment, the
  order is stuck: paid for, not confirmed, and not cancellable. Phase 2 is meant to show
  this problem; Phase 3 must solve it.
- **No reservation id is stored.** Inventory commits and releases only by reservation id,
  so a later cancel could not release the stock. To be decided in the checkout slice; a
  nullable column can be added in `V2`.

## Built twice, on purpose

| Phase | Implementation |
|---|---|
| 2 | Synchronous REST calls to inventory and payment inside one request |
| 3 | Transactional outbox + event-driven saga with compensation |

Phase 2 is knowingly fragile: a timeout mid-checkout leaves stock reserved and no
order. **Feeling that failure is the point** — it is what makes the outbox and
compensation logic in Phase 3 read as necessary rather than as ceremony.

## Order state machine

The states and moves are implemented. The labels name what will trigger each move.

```mermaid
stateDiagram-v2
    [*] --> PENDING: POST /api/orders
    PENDING --> STOCK_RESERVED: StockReserved
    PENDING --> CANCELLED: StockRejected
    STOCK_RESERVED --> PAID: PaymentAuthorized
    STOCK_RESERVED --> CANCELLED: PaymentFailed
    PAID --> CONFIRMED: reservation committed
    CONFIRMED --> SHIPPED: admin action
    SHIPPED --> DELIVERED: admin action
    PENDING --> FAILED: saga timeout
    STOCK_RESERVED --> FAILED: saga timeout
    CANCELLED --> [*]
    DELIVERED --> [*]
    FAILED --> [*]
```

`Order.transitionTo(next, eventType, detail)` is the only way to change the status. It
throws `IllegalOrderTransitionException` and changes nothing, or it changes the status and
appends the matching `order_events` row. It does not check that the event type suits the
status; the caller is responsible.

Event types: `ORDER_PLACED`, `STOCK_RESERVED`, `STOCK_REJECTED`, `PAYMENT_AUTHORIZED`,
`PAYMENT_FAILED`, `RESERVATION_COMMITTED`, `CANCELLED_BY_CUSTOMER`, `TIMED_OUT`,
`SHIPPED`, `DELIVERED`.

Two transactions can both read `PENDING` and both make a legal move. The `version` column
settles that: the second one fails with an optimistic-lock error and nothing is retried.

🔵 **Saga timeout is mandatory in Phase 3.** A scheduled job moves orders stuck in `PENDING` or
`STOCK_RESERVED` past a deadline to `FAILED` and triggers compensation. Without it,
one dropped Kafka message leaves an order hung forever and stock reserved forever.

## Rules for placing an order

The `Order` and `OrderItem` constructors throw `IllegalArgumentException`, which maps to
`400`, for: no lines, the same product twice, a quantity below 1, a negative price,
shipping cost or tax, a total of zero, or more than 4 decimal places. Amounts are never
rounded. The database checks are the backstop, since a violation that reaches them would
surface as a `500`.

## Database schema

### `orders`

| Column | Type | Constraints |
|---|---|---|
| `id` | `BIGINT` | PK, identity |
| `public_id` | `VARCHAR(36)` | `NOT NULL`, unique |
| `order_number` | `VARCHAR(20)` | `NOT NULL`, unique — human-readable, `ORD-<UTC year>-<8 random characters>`, without `0`, `O`, `1`, `I`, `L` |
| `customer_id` | `VARCHAR(36)` | `NOT NULL` — Keycloak `sub` |
| `customer_email` | `VARCHAR(320)` | `NOT NULL` — **copied** at checkout |
| `status` | `VARCHAR(20)` | `NOT NULL` |
| `currency` | `VARCHAR(3)` | `NOT NULL` |
| `subtotal` | `NUMERIC(19,4)` | `NOT NULL` |
| `shipping_cost` | `NUMERIC(19,4)` | `NOT NULL`, default `0`, `CHECK >= 0` |
| `tax_amount` | `NUMERIC(19,4)` | `NOT NULL`, default `0`, `CHECK >= 0` |
| `total` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK > 0`, `CHECK = subtotal + shipping_cost + tax_amount` |
| `ship_recipient_name` | `VARCHAR(200)` | `NOT NULL` |
| `ship_line1` | `VARCHAR(200)` | `NOT NULL` |
| `ship_line2` | `VARCHAR(200)` | nullable |
| `ship_city` | `VARCHAR(120)` | `NOT NULL` |
| `ship_region` | `VARCHAR(120)` | nullable |
| `ship_postal_code` | `VARCHAR(20)` | `NOT NULL` |
| `ship_country_code` | `VARCHAR(2)` | `NOT NULL` |
| `placed_at` | `TIMESTAMP` | `NOT NULL` |
| `updated_at` | `TIMESTAMP` | `NOT NULL` |
| `version` | `INTEGER` | `NOT NULL`, default `0` |

**Index:** `ix_orders_customer (customer_id, placed_at)`.

**The shipping address is copied, not referenced.** The single most important
modelling decision here: an order records what was agreed at a point in time. If it
held a foreign key to `addresses`, editing your address next month would silently
rewrite last month's orders. The same reasoning applies to `customer_email` and to
every price on every line.

`total` is stored rather than computed, because it is the number the customer was
charged — it must survive any later change to tax or shipping rules.

### `order_items`

| Column | Type | Constraints |
|---|---|---|
| `id` | `BIGINT` | PK, identity |
| `order_id` | `BIGINT` | `NOT NULL`, FK → `orders(id)` |
| `product_id` | `VARCHAR(36)` | `NOT NULL` |
| `sku` | `VARCHAR(64)` | `NOT NULL` |
| `product_name` | `VARCHAR(200)` | `NOT NULL` — copied |
| `unit_price` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK >= 0` — copied |
| `quantity` | `INTEGER` | `NOT NULL`, `CHECK > 0` |
| `line_total` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK = unit_price * quantity` |

**Unique:** `(order_id, product_id)`. **Index:** `ix_order_items_order (order_id)`.

No foreign key to catalog-service. A product renamed or discontinued must not change
what an old order says was bought.

### `order_events`

Append-only audit trail and the primary debugging tool.

| Column | Type | Constraints |
|---|---|---|
| `id` | `BIGINT` | PK, identity |
| `order_id` | `BIGINT` | `NOT NULL`, FK → `orders(id)` |
| `from_status` | `VARCHAR(20)` | nullable — null for creation |
| `to_status` | `VARCHAR(20)` | `NOT NULL` |
| `event_type` | `VARCHAR(50)` | `NOT NULL` |
| `detail` | `VARCHAR(1000)` | nullable — failure reason, correlation id |
| `occurred_at` | `TIMESTAMP` | `NOT NULL` |

**Index:** `ix_order_events_order (order_id)`. Read back by `id`, never by `occurred_at`:
two events can share a timestamp. `detail` is cut to 1000 characters, so a long error
message from another service cannot fail the transition it describes.

"Why is order 42 stuck?" is answered by one query against this table. It is also the
best thing to show when demonstrating the project.

### 🔵 Saga plumbing — Phase 3, not built

`OrderServiceApplicationTests` asserts that none of this exists yet, so its absence stays
deliberate.

| Table | Columns | Purpose |
|---|---|---|
| `outbox` | `id`, `aggregate_id`, `event_type`, `payload`, `created_at`, `published_at` | Business change and event written in one transaction; a poller publishes |
| `processed_events` | `event_id` (PK) | Idempotency guard against Kafka redelivery |

Also planned: `orders.saga_deadline` (`TIMESTAMP`, null once terminal), with indexes
`ix_orders_saga (status, saga_deadline)` and `ix_outbox_unpublished (published_at)`.

### Diagram, as built

```mermaid
erDiagram
    ORDERS ||--o{ ORDER_ITEMS : contains
    ORDERS ||--o{ ORDER_EVENTS : "audited by"
    ORDERS {
        bigint id PK
        varchar(36) public_id UK
        varchar(20) order_number UK
        varchar(36) customer_id
        varchar(20) status
        numeric total
        varchar(200) ship_line1
    }
    ORDER_ITEMS {
        bigint id PK
        bigint order_id FK
        varchar(64) sku
        varchar(200) product_name
        numeric unit_price
        integer quantity
    }
    ORDER_EVENTS {
        bigint id PK
        bigint order_id FK
        varchar(20) from_status
        varchar(20) to_status
        varchar(50) event_type
        timestamp occurred_at
    }
```

## 🔵 API endpoints — planned

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/orders` | `CUSTOMER` | Place an order. **`202 Accepted`** |
| `GET` | `/api/orders` | `CUSTOMER` | Own order history, paginated |
| `GET` | `/api/orders/{id}` | `CUSTOMER` | One order with items and timeline |
| `GET` | `/api/orders/{id}/status` | `CUSTOMER` | **SSE stream** of live status |
| `POST` | `/api/orders/{id}/cancel` | `CUSTOMER` | Cancel while cancellable |
| `GET` | `/api/orders/admin?status=&customerId=` | `ADMIN` | Search all orders |
| `POST` | `/api/orders/{id}/transition` | `ADMIN` | Manual state override |
| `GET` | `/api/orders/admin/stuck` | `ADMIN` | Non-terminal past deadline |

### `POST /api/orders` returns `202`, not `201`

The order exists, but the saga has not finished. Returning `201` with a `CONFIRMED`
status would be a lie, and returning `200` only after the saga completes would make
checkout as slow as its slowest participant.

```json
{
  "id": "…",
  "orderNumber": "ORD-2026-7KQ2MXPA",
  "status": "PENDING",
  "total": 358.0,
  "statusUrl": "/api/orders/…/status"
}
```

**This shapes the frontend.** Checkout shows "order received, processing" and then
resolves — don't build UI that assumes a synchronous success or failure.

### `GET /api/orders/{id}/status` (SSE)

Streams transitions as they happen, so the saga is visible in the UI while it runs.
Per PLAN.md, the single best demo feature in the project — the abstract becomes
watchable.

```
event: status
data: {"status":"STOCK_RESERVED","at":"2026-09-19T12:00:01Z"}

event: status
data: {"status":"CONFIRMED","at":"2026-09-19T12:00:03Z"}
```

## Error responses

Built, in an advice ahead of the shared catch-all: `409` for
`IllegalOrderTransitionException` and for a lost optimistic lock, and `503` and `502` for the
two exceptions in *Calls to other services*. No endpoint can trigger them yet, so the tests
use a controller of their own. The rest of this table is planned.

| Status | Cause |
|---|---|
| `400` | Empty order, invalid address, unparseable ids |
| `403` | Another customer's order without `ADMIN` |
| `404` | Unknown order |
| `409` | Illegal state transition, e.g. cancelling a `SHIPPED` order |
| `422` | Cart validation failed — price moved or stock insufficient |

## 🔵 Events — Phase 3, planned

**Publishes** (all via outbox):

| Event | When | Consumers |
|---|---|---|
| `OrderCreated` | Order persisted as `PENDING` | inventory-service |
| `OrderConfirmed` | Payment committed | notification, cart |
| `OrderCancelled` | Compensation ran | inventory, payment, notification |
| `OrderFailed` | Saga timed out | inventory, notification |
| `OrderShipped` | Admin marked shipped | notification |

**Consumes:**

| Event | Action |
|---|---|
| `StockReserved` | → `STOCK_RESERVED`, request payment |
| `StockRejected` | → `CANCELLED` |
| `PaymentAuthorized` | → `PAID`, commit reservation |
| `PaymentFailed` | → compensate, `CANCELLED` |

## Tests — 350

| Class | Count | Covers |
|---|---|---|
| `OrderStatusTest` | 66 | All 9 legal and 55 illegal moves. No Spring |
| `OrderTest` | 78 | Every move through `transitionTo`, totals, invalid input, order numbers. No Spring |
| `OrderServiceApplicationTests` | 2 | Flyway and mapping validation; absent Phase 3 schema |
| `OrderRepositoryTest` | 3 | Round trip, history in `id` order, saving a detached order |
| `OrderSchemaConstraintTest` | 10 | Each `CHECK` and `UNIQUE` constraint, by name |
| `OrderConcurrencyTest` | 20 | Reserving stock while the customer cancels: one wins |
| `SecurityConfigTest` | 6 | `401` without a token, open health, both `409`s, the `503` and the `502` |
| `GatewayCallsTest` | 42 | What each call sends, each yes and no, the correlation id |
| `GatewayFailureTest` | 82 | No answer, wrong answer, timeouts, every write sent once |
| `GatewayIdentityTest` | 24 | Which token goes where, one shared service token, Keycloak failing |
| `GatewayLogTest` | 16 | Log levels, names of invalid fields; no credential or unreadable body is logged |
| `IndependentStartupTest` | 1 | Starts with Keycloak and every neighbour down |

The gateway tests run the real clients against stub servers on real sockets.

The constraint, concurrency, error status, identity, timeout, sent-once, logging and startup
tests were each verified by breaking what they protect and watching them fail; their javadoc records how.

There is no end-to-end test yet, because there is no endpoint to call. The checkout slice
adds the first one.

## Decisions deferred

- **Saga deadline duration.**
- **Partial fulfilment** — currently all-or-nothing per order.
- **Tax and shipping calculation** — flat rate first; a rules engine is scope creep.
- **Whether cancellation is allowed after `CONFIRMED`** but before `SHIPPED`, and
  whether that triggers an automatic refund. The state machine currently says no.
- **SSE vs. WebSocket vs. polling** for live status. SSE is simplest and one-way,
  which fits.
