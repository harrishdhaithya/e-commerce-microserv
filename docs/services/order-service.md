# order-service

> ✅ **Implemented: synchronous checkout, and reading orders.** The schema comes from
> `V1__create_order_tables.sql`, the rules from `Order` and `OrderStatus`, the checkout from
> `CheckoutService` and `OrderPlacement`, the calls from the `gateway` package.
>
> 🔵 **Planned: Phase 3 and 4.** The outbox, events, saga, cancelling and live status are
> Phase 3; admin search and manual transitions are Phase 4. Sections below marked 🔵 are
> still design, and details will change.

Orders and the checkout saga. **The centrepiece of the project** — the service where
distributed-transaction patterns are actually learned.

| | |
|---|---|
| **Port** | 8085 |
| **Base path** | `/api/orders` |
| **Database** | `jdbc:h2:file:./data/order` |
| **Module** | `services/order-service` |
| **Auth** | A token for everything except health, info and API docs. `CUSTOMER` on every endpoint; `ADMIN` as well to read another customer's order |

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
| No cancelling in Phase 2 | It could never succeed: an order is only ever saved as `CONFIRMED` or `CANCELLED`, and neither may be cancelled. Moved to Phase 3, with storing the reservation ids a cancel would need |
| `202` carries the finished order, without `statusUrl` | In Phase 2 the work is done by then. The live status stream is Phase 3 |
| A declined payment is a `202`, not a `402` | The order exists, as `CANCELLED`. Phase 3 will not know the outcome when it answers, and clients that read `status` will not have to change |
| `UNIQUE (order_id, product_id)` and `CHECK` constraints on the amounts | One line per product, as in the cart; a stored total cannot disagree with its parts |

Two differences from payment-service, the closest sibling:

- **The order owns its event history**, where `PaymentAttempt` holds a bare id. An attempt
  may be logged without a status change; an order event *is* the status change, so the
  aggregate creates both together.
- **`public_id` is assigned in the constructor**, not at `@PrePersist`, so an order can be
  named to other services whether or not it has been saved.

## Checkout

`CheckoutService` decides whether the cart may become an order, then `OrderPlacement` makes it
one. They are two beans because the second is one database transaction and the first must act
after it has committed.

**Refused before an order exists**, in this order, with nothing saved, reserved or charged:

| Condition | Status |
|---|---|
| `addressId` missing, not a UUID, or an unreadable body | `400` |
| No email in the token, a blank one, or one over 320 characters | `422` |
| The cart is empty | `422` |
| A price changed or a product became unavailable. One violation per product | `422` |
| More than 999 units on a line, inventory's limit. One violation per line | `422` |
| The address does not exist or is not theirs | `422` |
| A total below `0.01`, payment's minimum | `422` |

The 999 units and the minimum total are limits of other services. Left to them, their `400` would arrive after
stock had been reserved, and leave it held although nothing was broken.

**Then, in one transaction:** save the order as `PENDING`, reserve each line
(`STOCK_RESERVED`), authorize the total (`PAID`), commit each reservation and capture the
payment (`CONFIRMED`). **After the commit**, a confirmed order's cart is emptied; if that fails
it is logged as a warning, because the order is paid for and must stand.

| What happens | Order saved | Cleanup | Answer |
|---|---|---|---|
| Everything succeeds | `CONFIRMED` | - | `202` |
| Inventory refuses a line | `CANCELLED` | The lines already reserved are released | `202` |
| The payment is declined | `CANCELLED` | Every line is released | `202` |
| A call gets no answer | **None** | **None** | `503` |
| A call is rejected unexpectedly | **None** | **None** | `502` |

Checkout stops at the first failed call, even if it is a release. A cancelled order leaves the
cart as it was.

### One transaction around remote calls

Normally a mistake, and made here on purpose. A rollback undoes only this database:

| No answer from | What is left behind |
|---|---|
| A reservation, the authorization or a release | Stock held for an order that does not exist, until inventory's reservation expires (15 minutes). After the authorization, possibly money held too |
| A commit | Some or all of the stock **sold, for good**. The money is held, not taken |
| The capture | All of the stock sold, **and perhaps the money taken** |

In every case the cart is still full, so the customer is likely to order again.

The transaction also keeps one of five database connections for the whole checkout, so a slow
payment-service blocks even reading orders. Both effects belong in the Phase 2 baseline.

The order is inserted before the first call, so a row the database refuses reserves nothing.
Its later status changes are written only at commit, after the capture: a database failure at
that moment is a `500` with the money taken.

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

- **The status decides.** A `402` with an unreadable body is still a decline, with the reason
  `Payment declined`, and a commit that answered `200` happened whatever its body says.
- **`voidAuthorization` is not used yet.** Nothing in Phase 2 lets go of an authorized payment.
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

The losses described in *One transaction around remote calls* are the intended ones. Besides
them:

- **Ordering twice is possible.** Two simultaneous requests read the same cart and both
  succeed. It needs an idempotency key, which belongs with Phase 3's idempotent consumers.
- **An item added during checkout can be lost.** If another tab adds it after the cart was
  validated, the final `DELETE /api/cart` removes it although it was never ordered.
- **Every refusal by inventory reads "Not enough stock".** It answers `409` for a shortage and
  for lock contention, and `404` for an unknown SKU, and the client does not tell them apart.
  Inventory's own message is in the log, at INFO.
- **A product withdrawn between validation and the order can still be bought.**
- **An order-number collision is a `500`.** About one in 850 billion per pair, and it happens
  before anything is reserved.
- **No reservation id is stored**, so stock left held cannot be traced from this service.
  Inventory records the order id. Phase 3 stores the ids, for cancelling.
- **`PAID` has no failure exit.** In Phase 2 that state is never saved: a failure after the
  payment rolls the whole order back. Phase 3 saves each step, and must decide what happens.

## Built twice, on purpose

| Phase | Implementation |
|---|---|
| 2 | Synchronous REST calls to inventory and payment inside one request |
| 3 | Transactional outbox + event-driven saga with compensation |

Phase 2 is knowingly fragile: a timeout mid-checkout leaves stock reserved and no
order, and a later one leaves stock sold and no order. **Feeling that failure is the point** — it is what makes the outbox and
compensation logic in Phase 3 read as necessary rather than as ceremony.

## Order state machine

The states and moves are implemented. The labels name what triggers each move in Phase 3; in
Phase 2 checkout makes the same moves itself, up to `CONFIRMED` or `CANCELLED`. Only those two
are ever saved.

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

These are the aggregate's own rules. Checkout's refusals come first, so a customer should
never meet them.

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

## API endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/orders` | `CUSTOMER` | Order what is in the cart. **`202 Accepted`** |
| `GET` | `/api/orders?page=0&size=20` | `CUSTOMER` | Own orders, newest first. `size` is 1 to 100, `page` at most 21474836 |
| `GET` | `/api/orders/{id}` | `CUSTOMER` | One order with its lines and timeline |

The role checks are on the service methods. An `ADMIN` may read any order by id, but needs
`CUSTOMER` as well, and sees only their own in the list.

🔵 Planned:

| Method | Path | Auth | Phase | Purpose |
|---|---|---|---|---|
| `GET` | `/api/orders/{id}/status` | `CUSTOMER` | 3 | **SSE stream** of live status |
| `POST` | `/api/orders/{id}/cancel` | `CUSTOMER` | 3 | Cancel while cancellable |
| `GET` | `/api/orders/admin/stuck` | `ADMIN` | 3 | Non-terminal past deadline |
| `GET` | `/api/orders/admin?status=&customerId=` | `ADMIN` | 4 | Search all orders |
| `POST` | `/api/orders/{id}/transition` | `ADMIN` | 4 | Manual state override |

### `POST /api/orders` returns `202`, not `201`

The request is `{"addressId": "<uuid>"}` and nothing else: lines and prices come from the cart,
the owner and email from the token. The answer has `Location: /api/orders/{id}` and the same
body as `GET /api/orders/{id}`:

```json
{
  "id": "…",
  "orderNumber": "ORD-2027-7KQ2MXPA",
  "status": "CANCELLED",
  "reason": "Payment declined: Insufficient funds",
  "currency": "USD",
  "subtotal": 49.01, "shippingCost": 0, "taxAmount": 0, "total": 49.01,
  "items": [{"productId": "…", "sku": "…", "productName": "…",
             "unitPrice": 49.01, "quantity": 1, "lineTotal": 49.01}],
  "shippingAddress": {"recipientName": "…", "line1": "…", "line2": null, "city": "…",
                      "region": null, "postalCode": "…", "countryCode": "…"},
  "timeline": [{"status": "PENDING", "eventType": "ORDER_PLACED", "occurredAt": "…"}],
  "placedAt": "…"
}
```

**Clients must read `status`, never infer success from the `202`.** In Phase 2 it is already
final. In Phase 3 it will be `PENDING` while the saga runs, and a client written this way will
not have to change.

- `reason` is null unless the order is `CANCELLED`.
- `Location` is relative, unlike in the other services: an absolute one is built from the
  request, which behind the gateway could name an internal host.
- Times are cut to microseconds when the order is created, which is what the columns keep.
  Otherwise, on Linux, this answer would differ from reading the order back.

### 🔵 `GET /api/orders/{id}/status` (SSE)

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

All are an `ApiError`. The `409`, `422`, `502` and `503` come from an advice ahead of the shared
catch-all, which would turn them into a `500`.

| Status | Cause |
|---|---|
| `400` | Unreadable body, missing `addressId`, malformed id, `size` or `page` out of range |
| `401` | No token |
| `403` | Without `CUSTOMER`, or another customer's order without `ADMIN` |
| `404` | Unknown order |
| `409` | Illegal transition or a lost optimistic lock. No endpoint can cause either yet |
| `422` | Checkout refused; see *Checkout*. `violations` names each product at fault |
| `502` | Another service refused unexpectedly. No order was saved |
| `503` | Another service did not answer. No order was saved, and **the outcome there is unknown** |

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

## Tests — 434

| Class | Count | Covers |
|---|---|---|
| `OrderStatusTest` | 66 | All 9 legal and 55 illegal moves. No Spring |
| `OrderTest` | 78 | Every move through `transitionTo`, totals, invalid input, order numbers. No Spring |
| `OrderServiceApplicationTests` | 2 | Flyway and mapping validation; absent Phase 3 schema |
| `OrderRepositoryTest` | 3 | Round trip, history in `id` order, saving a detached order |
| `OrderSchemaConstraintTest` | 10 | Each `CHECK` and `UNIQUE` constraint, by name |
| `OrderConcurrencyTest` | 20 | Reserving stock while the customer cancels: one wins |
| `CheckoutAcceptanceTest` | 14 | The order of calls, the copies, refusals, declines, emptying the cart, correlation ids |
| `CheckoutRefusalAcceptanceTest` | 23 | Every refusal before an order exists, and each limit from both sides |
| `CheckoutFailureAcceptanceTest` | 14 | No answer and a rejection at each step: no order, no cleanup, nothing sent twice |
| `OrderReadingAcceptanceTest` | 17 | Roles, ownership, paging and order of the list |
| `CheckoutLogTest` | 3 | The warning about the cart, inventory's reason, no address, email or token |
| `CheckoutServiceTest` | 6 | How a price is shown. No Spring |
| `OrderTimestampTest` | 1 | Times cut to microseconds. No Spring |
| `OrderPagingTest` | 5 | A page beyond the limits is a `400`, the last one allowed is empty |
| `SecurityConfigTest` | 6 | `401` without a token, open health, both `409`s, the `503` and the `502` |
| `GatewayCallsTest` | 42 | What each call sends, each yes and no, the correlation id |
| `GatewayFailureTest` | 83 | No answer, wrong answer, timeouts, every write sent once |
| `GatewayIdentityTest` | 24 | Which token goes where, one shared service token, Keycloak failing |
| `GatewayLogTest` | 16 | Log levels, names of invalid fields; no credential or unreadable body is logged |
| `IndependentStartupTest` | 1 | Starts with Keycloak and every neighbour down |

The gateway tests run the real clients against stub servers on real sockets.

The constraint, concurrency, error status, identity, timeout, sent-once, logging and startup
tests were each verified by breaking what they protect and watching them fail; their javadoc records how.

The acceptance tests were written from the brief before the code. Checkout was verified by
breaking it, one change at a time:

| Break | What failed |
|---|---|
| No release after a decline | The declined payment: both `RELEASE` calls missing |
| Release when there is no answer | 7 of the 8 steps without an answer: an unexpected `RELEASE`. At the first reservation there is nothing to release |
| Release on a rejection | All 6 rejected steps, the same way |
| Order saved in its own transaction | All 14 failures: one order saved instead of none |
| Cart emptied inside the transaction | The order was not yet visible when the cart was emptied. If the failure is also let through, the `202` became a `503` or `502` |
| Order saved only at the end | The order that cannot be inserted had reserved stock and taken the payment |
| No limit of 999 | No violation for either line |
| No minimum total | A zero total became a `400`, half a cent a `502` |
| No handler for the `422` | All 11 refusals became a `500` |
| No `@PreAuthorize`, on each service method in turn | That method's test without the role: `202` or `200` instead of `403` |
| No ownership check | Another customer's order: `200` instead of `403` |
| `common-web` without its correlation id limit | The 37-character id reached the other services |
| `common-web` without its handler for unreadable requests | Bad bodies and a malformed order id: `500` instead of `400` |

The journeys across the running system are in `e2e/tests/checkout.spec.ts`. One of them pins
the Phase 2 failure: payment does not answer, no order exists, and the stock is still held.

## Decisions deferred

- **Saga deadline duration.**
- **Partial fulfilment** — currently all-or-nothing per order.
- **Tax and shipping calculation** — both are zero. The columns exist, but real rules teach
  nothing about distributed systems.
- **Whether cancellation is allowed after `CONFIRMED`** but before `SHIPPED`, and
  whether that triggers an automatic refund. The state machine currently says no.
- **SSE vs. WebSocket vs. polling** for live status. SSE is simplest and one-way,
  which fits.
