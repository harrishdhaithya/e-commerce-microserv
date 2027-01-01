import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext } from '@playwright/test';

/**
 * Acceptance tests 14 to 18 of docs/briefs/04-checkout.md.
 *
 * A total ending in .01 is declined and one ending in .03 gets no answer: see
 * SimulatedPaymentGateway in payment-service.
 */

const TOKEN_URL =
  'http://localhost:8180/realms/ecommerce/protocol/openid-connect/token';

type Headers = Record<string, string>;

interface Product {
  id: string;
  sku: string;
  name: string;
}

interface Order {
  id: string;
  status: string;
  reason: string | null;
  total: number;
  items: { sku: string; quantity: number }[];
}

// One file, one worker, in order: every test uses the same customer's cart.
test.describe.configure({ mode: 'default' });

/** What a test created, undone in reverse even when it fails. */
const cleanups: (() => Promise<void>)[] = [];

// All of them run, even if one fails: a product left behind would stay on sale.
test.afterEach(async () => {
  const errors: unknown[] = [];
  for (const undo of cleanups.splice(0).reverse()) {
    try {
      await undo();
    } catch (error) {
      errors.push(error);
    }
  }
  if (errors.length > 0) {
    throw errors[0];
  }
});

/** The dev-only client and accounts that docs/demo-script.md uses. */
async function signIn(request: APIRequestContext, username: string): Promise<Headers> {
  const response = await request.post(TOKEN_URL, {
    form: {
      grant_type: 'password',
      client_id: 'ecom-dev-cli',
      username,
      password: 'password',
    },
  });
  await expect(response).toBeOK();
  const { access_token } = (await response.json()) as { access_token: string };
  return { Authorization: `Bearer ${access_token}` };
}

/** Any existing category, because one in use cannot be deleted afterwards. */
async function anyCategorySlug(request: APIRequestContext, admin: Headers): Promise<string> {
  const listed = await request.get('/api/categories');
  await expect(listed).toBeOK();
  const [existing] = (await listed.json()) as { slug: string }[];
  if (existing) {
    return existing.slug;
  }
  const slug = `e2e-${randomUUID()}`;
  const created = await request.post('/api/categories', {
    headers: admin,
    data: { name: 'E2E', slug },
  });
  expect(created.status()).toBe(201);
  return slug;
}

async function createProduct(
  request: APIRequestContext,
  admin: Headers,
  price: number,
  stock: number,
): Promise<Product> {
  const sku = `E2E-${randomUUID()}`;
  const created = await request.post('/api/products', {
    headers: admin,
    data: {
      sku,
      name: `E2E product ${sku}`,
      price,
      categorySlug: await anyCategorySlug(request, admin),
    },
  });
  expect(created.status()).toBe(201);
  const product = (await created.json()) as Product;
  cleanups.push(async () => {
    const removed = await request.delete(`/api/products/${product.id}`, { headers: admin });
    expect(removed.status()).toBe(204);
  });

  const stocked = await request.put(`/api/stock/${sku}`, {
    headers: admin,
    data: { quantityOnHand: stock, reorderLevel: 0 },
  });
  await expect(stocked).toBeOK();
  return product;
}

/** Empties the cart, fills it, and returns a new address to ship to. */
async function prepareCheckout(
  request: APIRequestContext,
  shopper: Headers,
  lines: [Product, number][],
): Promise<string> {
  await expect(await request.delete('/api/cart', { headers: shopper })).toBeOK();
  for (const [product, quantity] of lines) {
    const added = await request.post('/api/cart/items', {
      headers: shopper,
      data: { productId: product.id, quantity },
    });
    await expect(added).toBeOK();
  }

  const created = await request.post('/api/customers/me/addresses', {
    headers: shopper,
    data: {
      recipientName: 'E2E Shopper',
      line1: '1 Test Street',
      city: 'London',
      postalCode: 'N1 1AA',
      countryCode: 'GB',
    },
  });
  expect(created.status()).toBe(201);
  const { id } = (await created.json()) as { id: string };
  cleanups.push(async () => {
    const removed = await request.delete(`/api/customers/me/addresses/${id}`, { headers: shopper });
    expect(removed.status()).toBe(204);
  });
  return id;
}

function checkout(request: APIRequestContext, shopper: Headers, addressId: string) {
  return request.post('/api/orders', { headers: shopper, data: { addressId } });
}

/** Polled, because a 202 promises no final status: in Phase 3 it arrives later. */
async function finalOrder(
  request: APIRequestContext,
  shopper: Headers,
  id: string,
  status: string,
): Promise<Order> {
  let order: Order | undefined;
  await expect
    .poll(async () => {
      const response = await request.get(`/api/orders/${id}`, { headers: shopper });
      await expect(response).toBeOK();
      order = (await response.json()) as Order;
      return order.status;
    })
    .toBe(status);
  return order!;
}

/** The admin's view: the public one is the same whether stock is held or sold. */
async function stockOf(request: APIRequestContext, admin: Headers, product: Product) {
  const response = await request.get(`/api/stock/${product.sku}/detail`, { headers: admin });
  await expect(response).toBeOK();
  return (await response.json()) as { quantityOnHand: number; quantityReserved: number };
}

/** Why the stock moved, oldest first. */
async function movements(
  request: APIRequestContext,
  admin: Headers,
  product: Product,
): Promise<string[]> {
  const response = await request.get(`/api/stock/${product.sku}/ledger`, { headers: admin });
  await expect(response).toBeOK();
  const { content } = (await response.json()) as { content: { reason: string }[] };
  return content.map((entry) => entry.reason).reverse();
}

async function cartQuantities(request: APIRequestContext, shopper: Headers) {
  const response = await request.get('/api/cart', { headers: shopper });
  await expect(response).toBeOK();
  const { items } = (await response.json()) as { items: { productId: string; quantity: number }[] };
  return items.map(({ productId, quantity }) => ({ productId, quantity }));
}

async function myOrders(request: APIRequestContext, shopper: Headers) {
  const response = await request.get('/api/orders', { headers: shopper });
  await expect(response).toBeOK();
  return (await response.json()) as { totalElements: number; content: { id: string }[] };
}

test('14: a shopper orders a product', async ({ request }) => {
  const admin = await signIn(request, 'admin@test.local');
  const shopper = await signIn(request, 'customer@test.local');
  const product = await createProduct(request, admin, 24.75, 10);
  const addressId = await prepareCheckout(request, shopper, [[product, 2]]);

  const placed = await checkout(request, shopper, addressId);
  expect(placed.status()).toBe(202);
  const answer = (await placed.json()) as Order;
  expect(placed.headers()['location']).toBe(`/api/orders/${answer.id}`);

  const order = await finalOrder(request, shopper, answer.id, 'CONFIRMED');
  expect(order).toMatchObject({ total: 49.5, items: [{ sku: product.sku, quantity: 2 }] });
  // Timestamps included. Only Linux, and so only this test, has finer clocks than H2.
  // Phase 3 answers before the order is finished, and will have to change this line.
  expect(answer).toEqual(order);

  expect(await stockOf(request, admin, product)).toMatchObject({
    quantityOnHand: 8,
    quantityReserved: 0,
  });

  const payment = await request.get(`/api/payments?orderId=${order.id}`, { headers: shopper });
  await expect(payment).toBeOK();
  expect(await payment.json()).toMatchObject({ status: 'CAPTURED', amount: 49.5, amountCaptured: 49.5 });

  expect(await cartQuantities(request, shopper)).toEqual([]);
  expect((await myOrders(request, shopper)).content[0]?.id).toBe(order.id);
});

test('15: a declined payment cancels the order and returns the stock', async ({ request }) => {
  const admin = await signIn(request, 'admin@test.local');
  const shopper = await signIn(request, 'customer@test.local');
  const product = await createProduct(request, admin, 16.67, 10);
  const addressId = await prepareCheckout(request, shopper, [[product, 3]]); // 50.01

  const placed = await checkout(request, shopper, addressId);
  expect(placed.status()).toBe(202);
  const { id } = (await placed.json()) as Order;

  const order = await finalOrder(request, shopper, id, 'CANCELLED');
  expect(order.reason).toBe('Payment declined: Insufficient funds');

  expect(await stockOf(request, admin, product)).toMatchObject({
    quantityOnHand: 10,
    quantityReserved: 0,
  });
  // The counts alone would look the same if nothing had ever been reserved.
  expect(await movements(request, admin, product)).toEqual(['RECEIPT', 'RESERVE', 'RELEASE']);
  expect(await cartQuantities(request, shopper)).toEqual([{ productId: product.id, quantity: 3 }]);
});

// Pins the failure that Phase 2 has on purpose: the order is gone and its stock is stranded
// until the reservation expires. Phase 3 is expected to break this test. Change it then.
test('16: no answer from payment leaves no order and the stock still held', async ({ request }) => {
  const admin = await signIn(request, 'admin@test.local');
  const shopper = await signIn(request, 'customer@test.local');
  const product = await createProduct(request, admin, 16.01, 10);
  const addressId = await prepareCheckout(request, shopper, [[product, 3]]); // 48.03
  const before = await myOrders(request, shopper);

  const placed = await checkout(request, shopper, addressId);
  expect(placed.status()).toBe(503);

  const after = await myOrders(request, shopper);
  expect(after.totalElements).toBe(before.totalElements);
  expect(after.content[0]?.id).toBe(before.content[0]?.id);
  expect(await stockOf(request, admin, product)).toMatchObject({
    quantityOnHand: 10,
    quantityReserved: 3,
  });
  expect(await movements(request, admin, product)).toEqual(['RECEIPT', 'RESERVE']);
});

test('17: too little stock cancels the order and holds nothing', async ({ request }) => {
  const admin = await signIn(request, 'admin@test.local');
  const shopper = await signIn(request, 'customer@test.local');
  // The first is reserved and has to be given back. The short one alone proves nothing.
  const plentiful = await createProduct(request, admin, 10, 10);
  const scarce = await createProduct(request, admin, 20, 1);
  const addressId = await prepareCheckout(request, shopper, [
    [plentiful, 2],
    [scarce, 2],
  ]);

  const placed = await checkout(request, shopper, addressId);
  expect(placed.status()).toBe(202);
  const { id } = (await placed.json()) as Order;

  const order = await finalOrder(request, shopper, id, 'CANCELLED');
  expect(order.reason).toBe(`Not enough stock for ${scarce.name}`);

  expect(await stockOf(request, admin, plentiful)).toMatchObject({
    quantityOnHand: 10,
    quantityReserved: 0,
  });
  expect(await stockOf(request, admin, scarce)).toMatchObject({
    quantityOnHand: 1,
    quantityReserved: 0,
  });
  expect(await movements(request, admin, plentiful)).toEqual(['RECEIPT', 'RESERVE', 'RELEASE']);
});

test('18: a customer cannot open an order placed by someone else', async ({ request }) => {
  const admin = await signIn(request, 'admin@test.local');
  const shopper = await signIn(request, 'customer@test.local');
  const product = await createProduct(request, admin, 15, 5);
  const addressId = await prepareCheckout(request, admin, [[product, 1]]);

  const placed = await checkout(request, admin, addressId);
  expect(placed.status()).toBe(202);
  const { id } = (await placed.json()) as Order;
  // Its owner can read it, so the refusal below is about who is asking.
  await finalOrder(request, admin, id, 'CONFIRMED');

  const opened = await request.get(`/api/orders/${id}`, { headers: shopper });
  expect(opened.status()).toBe(403);
});
