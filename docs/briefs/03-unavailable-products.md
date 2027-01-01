# 03 - cart and catalog: products that can no longer be bought

**Status:** Done
**Version:** 2 - see Kickoff
**Agents:** `test-writer`, `service-builder`, `convention-reviewer`

## Goal

A product that is missing or discontinued is reported as unavailable, and cannot reach
checkout. Today neither works:

- **Missing:** `CatalogClient.findProduct` ignores the `404` status and parses the `ApiError`
  body as a product whose fields are all null. Validating the cart then fails with a `500`.
- **Discontinued:** `GET /api/products/{id}` still answers `200`, with nothing to say the
  product is withdrawn, so the cart treats it as buyable.

The existing cart tests miss both, because they mock `CatalogClient`. The lesson is that a
mocked boundary only proves what the author believed about the other side.

## In scope

- catalog-service: say in the product response whether the product is active.
- cart-service: make `CatalogClient` tell "not for sale" from "no answer".
- Both service docs, the known gap in `docs/services/order-service.md`, and the comment in
  order-service's `GatewayCallsTest` that says the cart fails with a `500`. Comment only.
- **The first E2E project**, `e2e/`, with this slice's journey.

## Out of scope

- Any change to cart endpoints, the `Issue` type, the database, or the frontend.
- Removing unavailable lines automatically. The shopper decides.
- Changing the `500` for a catalog outage, which an existing test pins on purpose.
- Retries, circuit breakers, caching.
- Checking stock. Inventory answers that at checkout.
- **A malformed product id.** The catalog answers a non-UUID id with a `500`, so adding one
  still gives the shopper a `500`. Record it as a known gap in the cart doc. Also correct the
  catalog doc if it claims `400`, after confirming what it really answers.
- The frontend's `Product` interface, which will lack `active`. Nothing reads it yet.

## Contract

### catalog-service

`ProductResponse` gains one field, `"active": true | false`, everywhere it is returned.
Nothing else changes: a discontinued product still answers `200` by id, because order
history needs it, and is still hidden from the list.

### cart-service: what `CatalogClient.findProduct` makes of each answer

| Catalog answers | Result |
|---|---|
| `200`, `active: true` | The product |
| `200`, `active: false` | Empty: not for sale |
| `404` | Empty: not for sale |
| Any other status, including `3xx` and a `2xx` that is not `200`; a timeout; no connection | `CatalogUnavailableException` |
| `200` with an unreadable or empty body, or with `id`, `price` or `active` absent or null | `CatalogUnavailableException` |

A missing `active` must never be read as `false`. Otherwise, deploying cart-service before
catalog-service would make every product look discontinued. With this rule the cart answers
`500` instead, so **deploy the catalog first**. `CatalogProduct` itself does not change.

### What the shopper sees, through the existing endpoints

| Request | Product missing or discontinued | Catalog gives no usable answer |
|---|---|---|
| `POST /api/cart/items` | `404`; the cart is unchanged | `500`, as today |
| `POST /api/cart/validate` | `200`, `valid: false`, with an `UNAVAILABLE` issue naming the product. The line stays in the cart | `500`, as today |

## Shared-file changes (main session)

- `.gitignore`: Playwright output. Done with the workflow change.
- After verification: test counts in the project docs.

## Acceptance tests

| # | Behaviour | Level |
|---|---|---|
| 1 | An active product has `active: true`, by id and in the list | Integration, catalog |
| 2 | A discontinued product still answers `200` by id, with `active: false` | Integration, catalog |
| 3 | Adding a missing product gives `404` and leaves the cart unchanged | Integration, cart |
| 4 | Adding a discontinued product gives `404` and leaves the cart unchanged | Integration, cart |
| 5 | Validating a cart whose product has gone missing gives `200`, `valid: false` and `UNAVAILABLE` with the product's id and name; the line stays | Integration, cart |
| 6 | The same when the product has been discontinued | Integration, cart |
| 7 | One unavailable line does not hide the others: a price change in the same cart is also reported | Integration, cart |
| 8 | Validating again still reports `UNAVAILABLE` | Integration, cart |
| 9 | A product put back on sale validates cleanly again | Integration, cart |
| 10 | Every "no usable answer" row above gives `500` on both endpoints, **caused by `CatalogUnavailableException`** | Integration, cart |
| 11 | Journey: an admin creates a product, a shopper adds it, the admin discontinues it, and validating the cart reports it as unavailable | E2E |

- Tests 3 to 10 run cart-service against a stub HTTP catalog. **Do not mock
  `CatalogClient`.** Take the stub bodies from `ProductResponse` and `ApiError`.
- **Test 10 must check the resolved exception, not only the status.** The broken code already
  gives `500` by accident, through a `NullPointerException` or a `NOT NULL` column. Include a
  `3xx` without a `Location`, an empty `204`, a `203` with a complete product, and a `4xx`
  whose body is a complete, active product. The last two are artificial, but nothing else
  isolates the status check from the field checks.
- A `3xx` with a `Location` must not be followed. `service-builder` covers it in its own
  `CatalogClientTest`.
- Tests 3 and 4 check "unchanged" on a cart that already holds another line, by reading it
  back. Test 3 uses a well-formed UUID.
- The test profile's catalog timeout is 250ms. Use a longer one except in the timeout case,
  so that a slow first call cannot look like an outage.
- Test 11 uses Playwright's `request` fixture through the gateway on `localhost:8080`. It
  creates its own product with a unique SKU and uses an anonymous cart. The admin token
  comes from Keycloak's `ecom-dev-cli` client, as in `docs/demo-script.md`. It reuses any existing category and
  creates one only if there is none: a category that is in use cannot be removed, so a new
  one per run would pile up in the storefront filter.

**Verify by breaking** (`service-builder`, in its own code):

- Ignore the `404` status again: 3 and 5 fail.
- Ignore `active`: 4 and 6 fail.
- Read a missing `active` as `false`: 10 fails.
- Remove the `id` and `price` checks: 10 fails.
- Parse the body of another `4xx`, as the old code did: 10 fails, but only in the case whose
  body is a complete product. An ordinary error body has no `id`, so the field checks hide it.
- Treat every `4xx` as `404`: 10 fails.

## Decisions

1. **One builder changes two services**, against the usual rule of one. The catalog change is
   a single field, and neither half is useful without the other.
2. **Missing and discontinued look the same to the shopper.** Neither can be bought, and the
   difference would only matter to an admin.
3. **`active` is public.** A discontinued product can already be fetched by id without a
   token, so this reveals nothing new of value.
4. **Existing tests keep their mocks.** They test the cart's own logic. The new acceptance
   tests cover the boundary that they cannot.
5. **A product withdrawn between validation and the order can still be bought.** No check
   beforehand can prevent that. It belongs in the checkout brief, together with the rule that
   checkout refuses a cart whose validation says `valid: false`.

## Kickoff

- **Version 1:** `test-writer` and `service-builder` agreed, with suggestions.
  `convention-reviewer` objected that test 10 would pass on a `500` the broken code already
  gives, and that the answer table had gaps. `test-writer` had independently planned the
  stronger check.
- **Version 2:** all accepted. The approved behaviour is unchanged.
  All three agents agreed to it. Two of them pointed out that one planned break would not fail any test, so test 10 gained a
  `4xx` with a complete product and the break list was corrected.
