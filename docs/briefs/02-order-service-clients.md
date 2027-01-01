# 02 - order-service: calls to cart, customer, inventory and payment

**Status:** Done. The service login's `ADMIN` role was confirmed on a real Keycloak during slice 03
**Version:** 2 - see Kickoff
**Agents:** `service-builder`, `convention-reviewer`
**E2E owner:** none for this slice - approved by the user, see Decisions, item 1

Slice 2, the synchronous checkout, is split in two. This slice builds the calls; the checkout slice
builds `POST /api/orders` on top of them.

## Goal

`order-service` can call its four neighbours with the right identity, and always knows which
of three answers it got: **yes**, **no**, or **no answer**. The third is the lesson: after a
timeout, the caller cannot tell whether the work happened. Everything in Phase 3 exists
because of that case.

## In scope

- Four clients in `com.ecommerce.order.gateway`, with their result types and exceptions.
- The service login: client credentials from Keycloak.
- `OrderProperties` and the exception advice.
- Tests against a stub HTTP server, and the service doc.

## Out of scope

- `POST /api/orders`, checkout logic, any change to the order schema.
- Compose, gateway route, Dockerfile, `e2e/`: the checkout slice.
- **Retries, circuit breakers, fallbacks, caching of responses.** Do not add Resilience4j or `@EnableRetry`. Every
  `POST` and `DELETE` is sent exactly once; see *HTTP client* for the one exception on `GET`.
- Changes to any other service.

## Contract

### Identity

| Client | Token sent | Why |
|---|---|---|
| `CartClient`, `CustomerClient` | The customer's, passed in as an argument | Those services take ownership from `sub` |
| `InventoryClient`, `PaymentClient` | `order-service`'s own | Their write endpoints require `ADMIN`, which a customer lacks |

Neither token may ever reach the other group. Tokens are never logged.

**Service login:** `spring-boot-starter-oauth2-client`, `client_credentials`, client id
`order-service`, secret from `ORDER_SERVICE_CLIENT_SECRET`, defaulting to
`order-service-dev-secret`. Without a default the context starts anyway, using the literal
placeholder text as the secret, and every token request is refused.

- Set `token-uri` explicitly, from `KEYCLOAK_TOKEN_URI`, default
  `http://localhost:8180/realms/ecommerce/protocol/openid-connect/token`. Never
  `issuer-uri` on the client provider: it fetches discovery at startup (trap 2).
- Use `AuthorizedClientServiceOAuth2AuthorizedClientManager` with a **fixed principal**. The
  default would use the signed-in customer and keep a service token per customer.
- The token request needs its own connect and read timeouts; the default has none. Set them
  through `RestClientClientCredentialsTokenResponseClient.setRestClient`, which replaces the
  whole client, so restore its form and token converters and its OAuth2 error handler.
- A call that needs a new token can take both timeouts, one after the other. Simultaneous
  first calls may each fetch a token; do not add locking.

### HTTP client

- Choose the JDK client explicitly, so a later dependency cannot change it. It does not
  resend a dropped `POST` or `DELETE`.
- **It does resend a dropped `GET` once**, and that cannot be switched off per client. This
  is accepted for `findAddress`, which only reads. Record it in the service doc.
- Never follow redirects. A looping `307` would otherwise repeat a `POST` five times.

### Calls

Every call sends `X-Correlation-Id`, so one checkout can be followed across the logs.

| Method | Request | Yes | No |
|---|---|---|---|
| `CartClient.validate(token)` | `POST /api/cart/validate` | The cart, with any issues | - |
| `CartClient.clear(token)` | `DELETE /api/cart` | Done | - |
| `CustomerClient.findAddress(token, id)` | `GET /api/customers/me/addresses/{id}` | The address | `404` → empty |
| `InventoryClient.reserve(orderId, sku, quantity)` | `POST /api/reservations` | `Reserved(reservationId)` | `409` or `404` → `Refused(reason)` |
| `InventoryClient.commit(reservationId)` | `POST /api/reservations/{id}/commit` | Done | - |
| `InventoryClient.release(reservationId)` | `DELETE /api/reservations/{id}` | Done | - |
| `PaymentClient.authorize(orderId, customerId, amount, currency)` | `POST /api/payments/authorize` | `Authorized(paymentId)`, on `201` or `200` | `402` → `Declined(reason)` |
| `PaymentClient.capture(paymentId)` | `POST /api/payments/{id}/capture` | Done | - |
| `PaymentClient.voidAuthorization(paymentId)` | `POST /api/payments/{id}/void` | Done | - |

- Address, reservation and payment ids are `UUID`, in parameters and results. The services
  answer a malformed id with a `500`, which would look like an outage.
- `authorize` sends `methodType: CARD` and the idempotency key `<orderId>-auth`.
- A "no" is a **result**, from a sealed interface, not an exception: a shortage or a decline
  is expected traffic. The reason is the `message` of the returned `ApiError`.
  **The status decides**: if that body is unreadable, it is still a "no", with a generic
  reason.
- `Authorized` requires the response `status` to be `AUTHORIZED`. Any other status on a
  success is `DownstreamUnavailableException`.
- For the calls whose "yes" is just "Done", any `2xx` is enough and the body is ignored. The
  body rules apply only to `validate`, `findAddress`, `reserve` and `authorize`.
- Response records hold only the fields order-service uses, as cart-service's
  `CatalogProduct` does.

### Everything else is one of two exceptions

| Exception | When | Status | Logged |
|---|---|---|---|
| `DownstreamUnavailableException` | Connection failure, timeout, any `5xx`, any `3xx`, no service token, or a success whose body is empty, unreadable or missing a required field such as `id`. **The outcome is unknown.** | `503` | WARN |
| `DownstreamRejectedException` | Any other `4xx`, such as `401`, `400`, or a `409` from commit or capture. The service answered, and we asked wrongly or too late | `502` | ERROR for `400`, `401` and `403`, which are our defects; otherwise WARN |

Both carry the service's name. The downstream message goes to the log, not to the customer.

### Configuration

`OrderProperties`, prefix `order`: a base URL for each service, from `CART_SERVICE_URI`,
`CUSTOMER_SERVICE_URI`, `INVENTORY_SERVICE_URI` and `PAYMENT_SERVICE_URI`, each defaulting to
its localhost port; `connect-timeout` 1s; `read-timeout` 5s.

## Shared-file changes (main session)

- `infra/keycloak/import/ecommerce-realm.json`: a confidential client `order-service` with
  only service accounts enabled, and its service-account user holding the `ADMIN` role. The
  secret is `order-service-dev-secret`, a committed development value like the existing test
  passwords.
- **The main session checks the role against a real Keycloak**: request a token and confirm
  `realm_access.roles` contains `ADMIN`. This needs Docker. Done: a fresh import of the realm
  file gives the service exactly `ADMIN`, and inventory-service accepts the login.
- After verification: test counts and status in the project docs.

## Acceptance tests

Integration tests run the clients against a stub built on the JDK's `HttpServer`, so no new
test dependency is needed. Stub bodies copy the real response shapes of each service.

| # | Behaviour | Level |
|---|---|---|
| 1 | Each call in the table sends the right method, path and body, and maps "yes" correctly | Integration |
| 2 | Each "no" in the table becomes its result, with the reason | Integration |
| 3 | A cart with a changed price or an unavailable product returns those issues | Integration |
| 4 | Cart and customer receive the customer's token, and never the service token | Integration |
| 5 | Inventory and payment receive the service token, and never the customer's | Integration |
| 6 | Consecutive calls for two different customers make exactly one service token request | Integration |
| 7 | For every client: refused connection, read timeout, `500`, and a success that is unreadable, empty or missing its id give `DownstreamUnavailableException`. So does an `authorize` success whose status is not `AUTHORIZED`, such as `VOIDED` | Integration |
| 8 | The read timeout is enforced: a stub that hangs fails the call in about the configured time | Integration |
| 9 | If the token endpoint is down, hangs or refuses, inventory and payment calls give `DownstreamUnavailableException`, and the hang is bounded | Integration |
| 10 | `401`, `400`, and `409` on commit and capture give `DownstreamRejectedException` | Integration |
| 11 | **Every `POST` and `DELETE` reaches the server exactly once**, including those with no body, when the connection drops before a response and when the answer is a `307` | Integration |
| 12 | The correlation id of the current request is sent on every call | Integration |
| 13 | The two exceptions return `503` and `502` as an `ApiError` that does not reveal the downstream message | Integration |
| 14 | The context starts with Keycloak and all four services unreachable | Integration |
| 15 | Neither token appears in the logs during successful and failed calls | Integration |
| 16 | A "no" with an unreadable body is still a "no", with a generic reason | Integration |

- **6 and 9:** clear the cached service token before each test. Otherwise the token endpoint
  is never called, and the tests prove nothing.
- **15:** run with DEBUG logging and also assert that an expected log line was captured.
  Otherwise it passes when nothing is logged at all.

**Verify by breaking:**

- **4 and 5:** swap the token source of one client in each group.
- **6:** use the current user as the principal instead of the fixed one.
- **8 and 9:** remove the read timeout on the services, then on the token request. The test
  needs its own deadline, so that the broken version fails rather than hangs.
- **11:** run once with `-Djdk.httpclient.enableAllMethodRetry=true`: a dropped `POST` must
  then arrive twice. Separately, allow redirects: the `307` case must fail.
- **13:** remove the advice; both must become `500`.

Use short timeouts in the test profile, so the suite stays fast.

## Decisions

1. **No E2E test in this slice.** There is still no endpoint to call. The checkout slice creates
   `e2e/` with the checkout journeys, which exercise these clients against the real services.
2. **The service account holds `ADMIN`** rather than a narrower role. Inventory and payment
   check for `ADMIN` today, and their own comments leave service identity to Phase 3. This
   gives `order-service` more power than it needs; record it in the service doc.
3. **Any `5xx` means "unknown"**, not "failed". payment-service returns `504` when its gateway
   does not answer, and the payment may have gone through.
4. **A `409` from reserve is always `Refused`.** Inventory uses it both for a real shortage
   and for heavy contention, and only the message differs. Parsing messages would be
   fragile, so the reason is passed on as it is.
5. **The read timeout is 5s**, longer than cart's 2s for the catalog, because validating a
   cart makes one catalog call per line.
6. **Clients live in `gateway/`**, the package `CLAUDE.md` defines for outbound adapters.

## For the checkout slice

- **Fixed by slice 03:** cart-service could not report an unavailable product. Checkout must
  still refuse a cart whose validation says `valid: false`.
- **customer-service answers `500` to a login without an email**, such as this service's own.
  Checkout is unaffected, because it uses the customer's token.

- **A correlation id over 36 characters breaks payment.** `CorrelationIdFilter` accepts any
  value a client sends, but `payment_attempts.correlation_id` is `VARCHAR(36)`. The failed
  insert is reported as a `409` "payment already exists", after stock has been reserved.
  Limit the length in the filter, in `common-web`. Found by reading, not yet reproduced.
- **A cart line can exceed what inventory accepts.** Inventory allows 999 per reservation; the
  cart limits each add to 99 but not the running total. Checkout must reject such a line
  before reserving anything.
- The stubs cannot show that a service has changed its contract, that the service login has
  the right role, or that a request passes the real validation. The E2E tests are the first
  check on all three, so someone other than the builder should write them.
- Store the reservation id on each order line, so a later cancel can release the stock.
- Decide what checkout does after a "no" and after no answer, and what the customer sees.
- `POST /api/cart/validate` refreshes the cart's prices, so a second attempt passes. The
  customer must be shown the change before that.
- The user's existing Keycloak keeps its old realm, because import skips a realm that already
  exists. The new client has to be added to it, and `customer@test.local` needs its password
  reset.

## Kickoff

- **Version 1:** both agents objected. `convention-reviewer`: untyped ids, an undefined
  "unreadable body", tests 6, 9, 11 and 15 able to pass for the wrong reason, an unchecked
  realm change. `service-builder`: no default secret, `GET` resent by the JDK client,
  redirects repeating a `POST`. Both found the cart-service defect.
- **Version 2:** all accepted. The four clients, the identities and the three-way answer are
  unchanged. The cart-service fix is the user's decision and is not part of this slice.
  **Both agents agreed to this version**, and asked for the "Done" rule and the `VOIDED` case to
  be written down, which they now are.
