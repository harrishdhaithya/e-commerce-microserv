# 04 - order-service: checkout

**Status:** Done
**Version:** 2 - see Kickoff
**Agents:** `test-writer`, `service-builder`, `convention-reviewer`

## Goal

A signed-in shopper turns their cart into an order and can read it back. This completes the
Phase 2 backend and its exit criterion: end-to-end checkout works.

It is synchronous and fragile **on purpose**. When a service does not answer halfway
through, stock stays reserved and no order exists. After a commit it is worse: the stock is
gone for good, the money may be taken, and the cart is still full. That is the failure Phase 3 is built to
solve, and the baseline it will be compared with.

## In scope

- `POST /api/orders`, `GET /api/orders` and `GET /api/orders/{id}`.
- The container, gateway route and E2E journeys for order-service.
- Two fixes in `common-web` that checkout needs; see Shared-file changes.

## Out of scope

- **Retries, circuit breakers, fallbacks, or cleaning up after a call that gave no answer.**
- **Cancelling an order.** See Decision 3.
- SSE status stream (Phase 3), admin search and manual transitions (Phase 4).
- Website pages. They are the next slices.
- Shipping cost and tax rules. Both are zero; see Decision 4.
- Any schema change.

## Contract

All three endpoints require the `CUSTOMER` role. The customer is the token's `sub`.

### `POST /api/orders`

Request: `{"addressId": "<uuid>"}`. Nothing else: lines and prices come from the cart, and the
owner and email from the token.

**Before an order exists**, in this order. Each refusal is an `ApiError`, and nothing has been
saved or reserved.

| Condition | Status |
|---|---|
| `addressId` missing, or the body is unreadable or not a UUID | `400` |
| The token has no `email`, a blank one, or one over 320 characters | `422` |
| The cart is empty | `422` |
| The cart's validation says `valid: false`. One `violations` entry per issue: `field` is the product id, `message` says what changed, with both prices for a price change, unrounded and with at least two decimals | `422` |
| A line has more than 999 units, inventory's limit. One `violations` entry per such line | `422` |
| The address does not exist or is not theirs | `422` |
| The total is below 0.01, payment's minimum. The catalog allows a price of `0.0050` | `422` |

No answer from the cart or the address lookup is a `503`, as everywhere else.

**Then, in one database transaction:**

1. Save the order as `PENDING`, before any call, so that a broken constraint cannot follow a
   reservation.
2. Reserve stock, one line after another in cart order. All reserved: `STOCK_RESERVED`.
3. Authorize the payment for the order's total: `PAID`.
4. Commit every reservation, then capture the payment: `CONFIRMED`.

**After that transaction has committed**, and only for a `CONFIRMED` order, empty the cart. If
that fails, log a warning and still answer `202`: the order is paid for and must stand.

**How the steps can end:**

| What happens | Order | Cleanup | Answer |
|---|---|---|---|
| Everything succeeds | `CONFIRMED` | - | `202` |
| Inventory refuses a line | `CANCELLED`, `STOCK_REJECTED` | Release the lines already reserved. Payment is never called | `202` |
| The payment is declined | `CANCELLED`, `PAYMENT_FAILED` | Release every line | `202` |
| Any call gives **no answer**, including a release | **None: rolled back** | **None** | `503` |
| Any call is rejected unexpectedly | **None: rolled back** | **None** | `502` |

**Checkout stops at the first call that is not answered or is rejected.** If that call is a
release, no further release is sent.

A cancelled order leaves the cart as it was, so the shopper can change it and try again.

The `202` carries `Location: /api/orders/{id}`, literally that and not an absolute URL, which
behind the gateway could expose an internal host. The body equals that of
`GET /api/orders/{id}`, **including the timestamps**: on Linux, `Instant.now()` is finer than
the microseconds H2 stores, so truncate when the order and its events are created.
Clients must read `status`, never infer success from the `202`.

### `GET /api/orders/{id}`

```json
{
  "id": "<uuid>",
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

- `reason` is null unless the order is `CANCELLED`. It is `Not enough stock for <product name>`,
  or payment-service's message as it is, such as `Payment declined: Insufficient funds`. It is
  stored as the event's `detail`. If a `402` has no readable message it is `Payment declined`,
  never text that names a service: change `PaymentClient` and the `GatewayCallsTest` cases
  that pin today's fallback.
  Inventory's own message is logged at `INFO`, never shown.
- `timeline` is ordered by event id.
- `404` if unknown, `400` if the id is not a UUID. `403` for another customer's order, unless
  the caller also has `ADMIN`.

### `GET /api/orders?page=0&size=20`

The caller's own orders, newest first and then by descending id, as a `PagedResponse` of `{id, orderNumber, status,
total, currency, itemCount, placedAt}`. `itemCount` is the sum of quantities. `size` is 1 to
100, otherwise `400`. An `ADMIN` also sees only their own here.

## Shared-file changes (main session)

- **`CorrelationIdFilter`**: replace an inbound id longer than 36 characters with a new one.
  Payment stores it in a `VARCHAR(36)`, and the failed insert is reported as a misleading
  `409` after stock has been reserved. The gateway's `CorrelationIdWebFilter` gets the same
  rule, or its log and the services' logs would show different ids.
- **`GlobalExceptionHandler`**: a malformed path variable or unreadable body becomes `400`,
  with a fixed message: Jackson's own can quote the input and name Java classes. Today both fall through to the `500`. This improves every service.
- `services/order-service/Dockerfile`, compose entry with an `order-data` volume, the
  neighbours' addresses, `KEYCLOAK_ISSUER_URI`, `KEYCLOAK_JWK_SET_URI` and
  `KEYCLOAK_TOKEN_URI` (on `keycloak:8080`, trap 3), and the gateway route `/api/orders/**` with `ORDER_SERVICE_URI`.
- The main session breaks each fix: 13 must fail for `CorrelationIdFilter`, and 3 and 10 for
  `GlobalExceptionHandler`. `CorrelationIdWebFilter` gets its own case in
  `ApiGatewayApplicationTests`, also broken once.
- After verification: counts and status in the project docs, and the demo script.

## Acceptance tests

Backend tests run order-service against stub HTTP servers for its four neighbours and
Keycloak. Do not mock the clients. Take the stub bodies from each service's real DTOs.

| # | Behaviour | Level |
|---|---|---|
| 1 | Two lines: both reserved, the total authorized once, both committed, captured, cart emptied, **in that order**. `202`, `Location`, `CONFIRMED`, and the full timeline | Integration |
| 2 | The order keeps copies of the address, email, names and prices, and `GET` returns them without calling any other service | Integration |
| 3 | Every row of the "before an order exists" table: its status, no order saved, and nothing reserved or charged. Also no answer from the cart or the address lookup: `503` | Integration |
| 4 | The second of two lines is refused: the first is released, payment is not called, and the order is `CANCELLED` with its reason. The cart is not emptied | Integration |
| 5 | A declined payment: every line released, nothing committed or captured, `CANCELLED` with its reason. The cart is not emptied. A `402` with an unreadable body gives `Payment declined` | Integration |
| 6 | **No answer** at each step in turn (reserve 1, reserve 2, authorize, commit 1, commit 2, capture, a release after a refused line, and the first of two releases after a decline): `503`, no order saved, **no cleanup call sent** beyond a release that itself failed, and every write sent at most once | Integration |
| 7 | A rejected authorize, commit, capture or release: `502`, no order saved, and no cleanup call sent | Integration |
| 8 | The cart cannot be emptied: still `202`, and the `CONFIRMED` order is saved. **When the cart receives the `DELETE`, the order is already visible as `CONFIRMED` on another database connection** | Integration |
| 9 | Without a token `401`; without `CUSTOMER` `403`, on all three endpoints. The requests are otherwise valid, and for `GET /api/orders/{id}` the caller asks for **their own** order, or another check would answer first | Integration |
| 10 | Another customer's order is `403`, an `ADMIN` may read it, an unknown one is `404`, a malformed id is `400` | Integration |
| 11 | The list shows only the caller's orders, newest first, paged; a `size` outside 1 to 100 is `400` | Integration |
| 12 | An order that cannot be inserted, such as one with a 201-character product name, reserves nothing | Integration |
| 13 | An inbound correlation id of 37 characters is replaced, and one of 36 is passed on to the other services | Integration |
| 14 | Journey: a shopper orders a product. `quantityOnHand` falls by the quantity and `quantityReserved` is 0, the payment is `CAPTURED`, the cart is empty, and the order is in their list. The `202` body equals the later `GET`, timestamps included | E2E |
| 15 | Journey: a total ending in `.01` is declined. The order is `CANCELLED`, both stock counts are as before, and the ledger shows `RESERVE` and then `RELEASE` | E2E |
| 16 | Journey: a total ending in `.03` gets no answer from payment. `503`, no new order in the list, **and `quantityReserved` still equals the quantity** | E2E |
| 17 | Journey: a product with too little stock. The order is `CANCELLED` and no stock is held | E2E |
| 18 | Journey: a customer cannot open an order placed by `admin@test.local`: `403` | E2E |

- E2E tests create their own products and stock, and use `customer@test.local`. Each starts by
  emptying the customer's cart and must not run in parallel, because the cart is shared. They
  remove the addresses they create and discontinue their products. Test 18 does the same for
  the admin.
- After a failure, watch for a short, bounded time for cleanup sent in the background.
- Read stock from the admin endpoint `/api/stock/{sku}/detail`. Public availability is the same
  whether stock is held or sold.
- Test 16 pins the Phase 2 failure. Phase 3 is expected to change it, and the test must say so.

**Verify by breaking** (`service-builder`, in its own code):

- Skip the release after a decline: 5 fails.
- Release on no answer: 6 fails.
- Save the order in its own transaction: 6 fails.
- Release on a rejection: 7 fails.
- Empty the cart inside the transaction, both letting its failure through and swallowing it: 8
  fails each time.
- Save the order only at the end: 12 fails.
- Remove the 999 check, and the minimum total check: 3 fails each time.
- Remove the handler for the new `422` exception: 3 fails (trap 1).
- Remove `@PreAuthorize` from each service method in turn: 9 fails.
- Remove the ownership check: 10 fails.

## Decisions

1. **One transaction around the remote calls, which is normally a mistake.** It is what makes
   the order vanish while its stock stays held. It also keeps a database connection for the
   whole checkout, and there are five, so a slow payment-service blocks even reading orders.
   Both effects are wanted in the baseline. The code must say why it is written this way.
2. **`202` although the work is finished.** Phase 3 makes it asynchronous, and clients written
   against `status` will not have to change. A decline is therefore a `202` with a `CANCELLED`
   order, not a `402`.
3. **Cancelling moves to Phase 3.** `PLAN.md` and the service doc list it, but in Phase 2 it
   could never succeed: an order is only ever saved as `CONFIRMED` or `CANCELLED`, and neither
   may be cancelled. For the same reason, storing reservation ids on the order lines moves to
   Phase 3 too.
4. **Shipping and tax are zero.** The columns exist. Real rules teach nothing about distributed
   systems, and a plain total lets a product's price choose the payment outcome.
5. **The money is captured after the stock is committed**, as payment-service's doc decided. Until
   then the hold could still be voided, though nothing in Phase 2 does so.
6. **Ordering twice by double-clicking is possible.** Two simultaneous requests both read the
   same cart. Preventing it needs an idempotency key, which belongs with Phase 3's idempotent
   consumers. The website will disable the button. Recorded as a known gap.
7. **A product withdrawn between validation and the order can still be bought.** See brief 03.
8. **An order-number collision is a `500`.** It is about one in 850 billion per pair, and it
   happens in step 1, before anything is reserved.
9. **A failure while the final status is being written is a `500` with the money taken.** The
   order is inserted before the first call, but its updates reach the database only at commit.
   This is the same lesson as Decision 1, seen from the other side.
10. **Lock contention and an unknown SKU also read "Not enough stock".** Inventory answers `409`
   and `404`, and the client does not tell them apart. Recorded as a known gap.
11. **Added during the build:** a cart issue without the fields checkout shows counts as no
   answer (`503`), and `page` has an upper limit, because a very large one was a `500`.

## Kickoff

- **Version 1:** all three agreed with the design and objected to gaps. Each of them found that a
  total below 0.01 would reserve stock and then always fail. `convention-reviewer`: a service
  name could reach the customer, compose lacked `KEYCLOAK_TOKEN_URI`, and tests 1, 7, 8 and 13
  could pass on broken code. `test-writer`: a failed release was undefined, and saving before
  reserving had no test. `service-builder`: absolute `Location` URLs, and timestamps that
  differ between `POST` and `GET` on Linux.
- **Version 2:** all accepted. The approved behaviour is unchanged. Tests were renumbered from 12.
  `test-writer` and `service-builder` agreed. `convention-reviewer` agreed once two lines were
  corrected: a stale test number, and a break that the ownership check would have hidden.
