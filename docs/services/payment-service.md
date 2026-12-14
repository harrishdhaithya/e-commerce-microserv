# payment-service

> ✅ **Implemented.** This document describes running code. Schema comes from
> `V1__create_payment_tables.sql`, endpoints from `PaymentController`.
>
> Two things in the original specification are **not** built, by decision rather than
> omission — refunds and the saga plumbing. Both are marked below, and
> `PaymentServiceApplicationTests` asserts their tables are absent so the gap stays
> deliberate.

Payment authorization and capture — against a **simulated gateway**.

| | |
|---|---|
| **Port** | 8086 |
| **Base path** | `/api/payments` |
| **Database** | `jdbc:h2:file:./data/payment` |
| **Module** | `services/payment-service` |
| **Auth** | `ADMIN` for writes (service-to-service); `CUSTOMER` reads own only |

## Scope: simulated, and that is deliberate

**No real money moves. No card data is ever stored, logged or transmitted.**

Real payment processing means PCI DSS compliance, which is an enormous topic with
nothing to teach about microservices. The simulated gateway gives something more
useful for this project: **controllable failure**. Payments can be made to fail on
demand, which is the only practical way to exercise saga compensation.

If this ever became real, the integration pattern would be a hosted
checkout/payment-intent flow where card details go from the browser straight to the
provider and this service only ever sees a token — the same shape as below, which is
why the design is worth getting right even simulated.

### Failure triggers

Selected by the **minor units of the amount**, so a scenario can be chosen from
`curl` or a test without a restart or a fixture:

| Amount ends | Outcome | HTTP |
|---|---|---|
| `.01` | Declined — insufficient funds | `402` |
| `.02` | Declined — card expired | `402` |
| `.03` | Gateway timeout — outcome unknown | `504` |
| `.04` | Gateway error | `504` |
| anything else | Authorized | `201` |

`payment.gateway-delay` adds artificial latency to every call. Zero in dev and in
tests so the suite stays in milliseconds; raise it to exercise timeouts and, in
Phase 3, circuit breakers.

**Only authorization inspects the amount.** Capture and void answer about an
authorization that already exists, so failing them on the same suffix would describe a
payment no real provider can produce: one that was declined and is nonetheless sitting
there authorized.

## Responsibilities

**Owns:** payments, every attempt against the gateway, and the simulated gateway's
decisions.

**Does not own:** order state (order-service), stock (inventory-service). It reports
outcomes; it does not decide what an order means.

**Authorize then capture**, not a single charge. Authorization holds funds; capture
takes them once the order is confirmed. This mirrors how real gateways work and gives
the saga a clean compensation step — voiding an authorization is cheap and invisible
to the customer, whereas refunding a capture is neither.

That choice is what makes `void` meaningful. Capturing at authorization time would
leave void as dead code and make every compensation a refund.

## Two deviations from the original specification

Worth recording, because both are cases where guidance written for a customer-facing
endpoint does not survive contact with orchestration.

**1. The amount is trusted.** The specification required it to be re-derived from the
order rather than taken from the caller. It cannot be: deriving it means calling
order-service, which is the service calling this one. That is a cycle.

What holds instead: `/authorize` is service-to-service, requires `ADMIN`, and is not
routed to browsers at all (see *Gateway routing* below). The amount is trusted because
the caller is.

**2. `customerId` arrives in the request body**, not from the JWT. When the caller is
order-service, the token belongs to order-service and carries no customer.

The underlying guidance is still right. Making service identity mean something — so
this service can tell order-service from a leaked admin token — is Phase 3 work.

## The idempotency model

Three guards, each doing a different job:

| Guard | Stops |
|---|---|
| `order_id` **UNIQUE** | Two payments for one order, even when requests interleave |
| `idempotency_key` **UNIQUE** | A retry being treated as a new authorization |
| `PaymentStatus` state machine | Double capture, voiding a capture, reviving a failure |

A repeated idempotency key **never reaches the gateway**. It returns the original
outcome — including the original 402 — so a caller that lost the response to a timeout
can safely ask again. A *different* key for an order that already has a payment is not
a retry but a second attempt to pay, and gets `409`.

Fresh authorizations answer `201`; replays answer `200`, because a retry created
nothing.

### A timeout leaves the payment `PENDING`

Not `FAILED`. Nobody refused anything, so the outcome is genuinely unknown and the
issuer may be holding funds — marking it failed is a guess, and the guess that loses
money if it is wrong.

So `PENDING` is a **persisted, visible state**, and a stuck `PENDING` payment is
exactly the orphan the saga has to resolve. Capture refuses it with `409`: the
authorization outcome has to be settled first.

Nothing in this service sweeps those rows. That is order-service's saga timeout, and a
scheduled job here would be a second component racing to repair the same order from a
position of less knowledge.

## Database schema

### `payments`

One row per order. The aggregate.

| Column | Type | Constraints |
|---|---|---|
| `id` | `BIGINT` | PK, identity |
| `public_id` | `VARCHAR(36)` | `NOT NULL`, unique |
| `order_id` | `VARCHAR(36)` | `NOT NULL`, **unique** |
| `customer_id` | `VARCHAR(36)` | `NOT NULL` — Keycloak `sub` |
| `idempotency_key` | `VARCHAR(100)` | `NOT NULL`, **unique** |
| `status` | `VARCHAR(20)` | `NOT NULL` — `PENDING`, `AUTHORIZED`, `CAPTURED`, `FAILED`, `VOIDED` |
| `amount` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK > 0` |
| `currency` | `VARCHAR(3)` | `NOT NULL` |
| `amount_captured` | `NUMERIC(19,4)` | `NOT NULL`, default `0`, `CHECK 0 <= captured <= amount` |
| `method_type` | `VARCHAR(20)` | `NOT NULL` — `CARD`, `WALLET` |
| `method_last4` | `VARCHAR(4)` | nullable — **display only** |
| `method_brand` | `VARCHAR(20)` | nullable — `VISA`, `MASTERCARD` |
| `gateway_reference` | `VARCHAR(64)` | nullable — simulated provider id |
| `created_at` | `TIMESTAMP` | `NOT NULL` |
| `updated_at` | `TIMESTAMP` | `NOT NULL` |
| `version` | `INTEGER` | `NOT NULL`, default `0` |

**What is not here, and never will be:** full card number, CVV, expiry, cardholder
name, or any token that could be replayed. `method_last4` and `method_brand` exist
solely so the UI can say "Visa ending 4242".

`currency` and `method_last4` are `VARCHAR`, not the `CHAR` this document originally
specified. Fixed-width `CHAR` buys nothing here and costs two things: H2 returns the
value space-padded, and Hibernate's schema validation rejects the mapping outright —
which is how the mistake was caught.

`REFUNDED` and `PARTIALLY_REFUNDED` are **not** in the status enum, following the
refunds cut below.

### `payment_attempts`

Append-only. Every interaction with the gateway, successful or not.

| Column | Type | Constraints |
|---|---|---|
| `id` | `BIGINT` | PK, identity |
| `payment_id` | `BIGINT` | `NOT NULL`, FK → `payments(id)` |
| `attempt_number` | `INTEGER` | `NOT NULL`, `CHECK > 0` |
| `operation` | `VARCHAR(20)` | `NOT NULL` — `AUTHORIZE`, `CAPTURE`, `VOID` |
| `outcome` | `VARCHAR(20)` | `NOT NULL` — `SUCCESS`, `DECLINED`, `ERROR`, `TIMEOUT` |
| `decline_reason` | `VARCHAR(100)` | nullable |
| `gateway_reference` | `VARCHAR(64)` | nullable |
| `correlation_id` | `VARCHAR(36)` | nullable |
| `attempted_at` | `TIMESTAMP` | `NOT NULL` |

**Indexes:** `ix_attempts_payment (payment_id, attempted_at)`.

A payment is the thing you are most often asked to explain after the fact, and an
aggregate-only view is actively misleading once retries exist: status `CAPTURED` tells
you nothing about the two declines that preceded it.

Read back ordered by `id`, not `attempted_at` — two attempts can share a millisecond,
and timestamp order is then undefined, so the log would read differently on each query.

**`DECLINED` and `ERROR` are deliberately distinct.** A decline is the issuer saying
no: expected, final, and pointless to retry. An error is the gateway failing to
answer: worth retrying, and a different conversation with whoever is on call.

### Keeping the attempt log alive

A subtlety that shaped the design. If the service threw on a decline, Spring would
mark the transaction rollback-only and the `payment_attempts` row explaining *why*
would be discarded with it — losing the one piece of evidence anyone ever asks for.

So `PaymentService` returns a `PaymentOutcome` value and commits; `PaymentController`
turns it into `402` or `504` **after** that commit. The alternative is a
`REQUIRES_NEW` transaction around every attempt write, which works but puts a second
transaction on the hot path purely for logging.

### Not built yet

| Table | Why not |
|---|---|
| `refunds`, `amount_refunded` | Refunds are not on the checkout path. Void is the saga's compensation step; refunds only matter after capture, which Phase 2 never needs to undo. |
| `outbox`, `processed_events` | Phase 3, with the code that fills them. Empty tables ahead of their consumers are speculative schema. |

`PaymentServiceApplicationTests.refundTablesAreDeliberatelyAbsent` asserts all three
are missing. When refunds land, that test is the one to delete on purpose.

## API endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/payments/authorize` | `ADMIN` | Hold funds for an order |
| `POST` | `/api/payments/{id}/capture` | `ADMIN` | Take funds previously held |
| `POST` | `/api/payments/{id}/void` | `ADMIN` | Release the hold — the saga's compensation step |
| `GET` | `/api/payments/{id}` | `CUSTOMER` | Own payment detail |
| `GET` | `/api/payments?orderId=` | `CUSTOMER` | Payment for an order |
| `GET` | `/api/payments/{id}/attempts` | `ADMIN` | Attempt log, oldest first |

Admin search (`GET /api/payments/admin?status=`) and the refund endpoints from the
original specification are not built.

### Gateway routing

`api-gateway` routes **`GET /api/payments/**` only** — a `Method=GET` predicate
alongside the path. A customer reading their own payment is legitimate browser
traffic; authorize, capture and void belong to the checkout saga, and a client able to
call them could take money or release a hold on someone else's order.

They already require `ADMIN`, so this is defence in depth: a misconfigured role cannot
be exploited from a browser at all. Same reasoning as `/api/reservations`, applied per
method rather than per path, because reads and writes share the `/api/payments` prefix.

### Authorize request

```json
{
  "orderId": "a1000000-0000-4000-8000-000000000001",
  "customerId": "2f5a…",
  "amount": 358.00,
  "currency": "USD",
  "methodType": "CARD",
  "idempotencyKey": "order-a1000000-authorize"
}
```

`idempotencyKey` is mandatory. It is the only safe answer to a response the caller
never saw.

## Error responses

| Status | Cause |
|---|---|
| `400` | Unsupported currency, non-positive amount, missing idempotency key |
| `401` | No token |
| `402` | **Payment declined** — a business outcome, not a defect |
| `403` | Another customer's payment, or a customer calling a write endpoint |
| `404` | Unknown payment or order |
| `409` | Payment exists under a different key; illegal status transition; concurrent modification |
| `504` | Gateway timed out or errored — outcome unknown |

A `402` is expected traffic and is logged at INFO. The saga's job is to compensate, not
to treat it as an incident — logging declines at ERROR is how a payment service ends up
with an alert channel everyone mutes.

A `409` from concurrent modification is **not** retried here, unlike inventory's
contended reserve. A contended reserve is worth retrying because the caller wants *any*
unit of stock and a fresh read may find one. Two concurrent captures of one payment are
not like that: the winner already took the money, so retrying the loser would either
take it twice or do nothing.

## Events

Not implemented — Phase 3, with Kafka and the outbox. The intended contract:

**Publishes:** `PaymentAuthorized`, `PaymentFailed`, `PaymentCaptured`, `PaymentVoided`.

**Consumes:** `StockReserved` → authorize; `OrderCancelled` → void.

Every handler will need to be idempotent via `processed_events`. Kafka redelivers, and
a non-idempotent authorize handler would double-charge — which the `order_id` and
`idempotency_key` unique constraints already prevent at the database level today.

## Tests — 83

| Suite | Count | What it covers |
|---|---|---|
| `PaymentStatusTest` | 11 | Every legal and illegal transition. No Spring |
| `SimulatedPaymentGatewayTest` | 18 | Every trigger, rounding, large amounts, delay. No Spring |
| `PaymentServiceApplicationTests` | 4 | Flyway + mapping validation; absent tables |
| `PaymentApiTest` | 29 | All six endpoints, idempotency, ownership, status codes |
| `PaymentConcurrencyTest` | 21 | Double capture under contention |

### The test this service exists to pass

`PaymentConcurrencyTest` fires two concurrent captures at one authorization,
`@RepeatedTest(20)`. Exactly one must succeed and `amount_captured` must equal the
authorized amount exactly once. Double capture is to a payment service what overselling
is to inventory: the failure that costs real money and produces no error in any log.

**Verified by breaking it.** With `@Version` removed from `Payment`, both threads
capture and all 21 tests fail. A concurrency test that still passes without the
mechanism it is testing is decoration.

Three details make it a real race rather than a sequential loop in costume: the test
method is not `@Transactional`, each thread calls through the Spring bean so every
attempt gets its own transaction and its own read, and a latch lines the threads up.

### The 402-not-500 regression test

`declineIs402NotAServerError` guards a bug this project has had three times: a domain
exception reaching `GlobalExceptionHandler`'s catch-all `@ExceptionHandler(Exception.class)`
and coming back as `500`. The fix is the same each time — a `@RestControllerAdvice` at
`HIGHEST_PRECEDENCE + 10` — and without the assertion the shadowing is invisible.

## Decisions deferred

Settled since this document was written:

- **Capture timing** — on order confirmation, not at authorization, so void stays the
  compensation step and refunds stay out of scope.
- **Failure injection** — the amount-suffix trick, kept over a config-driven rule set
  because it needs no restart to change a scenario. Confined to
  `SimulatedPaymentGateway`, behind the `PaymentGateway` interface.
- **Partial captures** — out of scope. The order total is known at authorization and
  does not change, so every capture is for the whole amount.

Still deferred:

- **Refunds** — table, endpoints, and the `REFUNDED` statuses. Needs an authorization
  policy (which admin roles, whether approval is required) before it is worth building.
- **Whether to model a hosted-checkout redirect flow**, which is more realistic but
  harder to drive from tests.
- **Service-to-service identity**, which would let this service distinguish
  order-service from a leaked admin token and remove both deviations above.
