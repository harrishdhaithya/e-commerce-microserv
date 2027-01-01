import { randomUUID } from 'node:crypto';
import { expect, test, type APIRequestContext } from '@playwright/test';

const TOKEN_URL =
  'http://localhost:8180/realms/ecommerce/protocol/openid-connect/token';

/** The dev-only client and account that docs/demo-script.md uses. */
async function adminHeaders(request: APIRequestContext): Promise<Record<string, string>> {
  const response = await request.post(TOKEN_URL, {
    form: {
      grant_type: 'password',
      client_id: 'ecom-dev-cli',
      username: 'admin@test.local',
      password: 'password',
    },
  });
  await expect(response).toBeOK();
  const { access_token } = (await response.json()) as { access_token: string };
  return { Authorization: `Bearer ${access_token}` };
}

/**
 * Any existing category, or a new one if the catalog has none. A category in use cannot
 * be deleted, so creating one per run would fill the storefront's filter.
 */
async function anyCategorySlug(
  request: APIRequestContext,
  admin: Record<string, string>,
): Promise<string> {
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

// Acceptance test 11 of docs/briefs/03-unavailable-products.md.
test('a product discontinued while in a cart is reported as unavailable', async ({ request }) => {
  const admin = await adminHeaders(request);
  const shopper = { 'X-Cart-Token': randomUUID() };
  const sku = `E2E-${randomUUID()}`;
  const name = `E2E product ${sku}`;

  const product = await test.step('an admin creates a product', async () => {
    const response = await request.post('/api/products', {
      headers: admin,
      data: { sku, name, price: 49.5, categorySlug: await anyCategorySlug(request, admin) },
    });
    expect(response.status()).toBe(201);
    return (await response.json()) as { id: string };
  });

  await test.step('a shopper adds it, and the cart is valid', async () => {
    const added = await request.post('/api/cart/items', {
      headers: shopper,
      data: { productId: product.id, quantity: 1 },
    });
    expect(added.status()).toBe(200);

    // Without this, a cart that reported everything as unavailable would pass.
    const validated = await request.post('/api/cart/validate', { headers: shopper });
    expect(validated.status()).toBe(200);
    expect(await validated.json()).toMatchObject({ valid: true, issues: [] });
  });

  await test.step('the admin discontinues it', async () => {
    const response = await request.delete(`/api/products/${product.id}`, { headers: admin });
    expect(response.status()).toBe(204);
  });

  await test.step('validating reports it as unavailable and keeps the line', async () => {
    const validated = await request.post('/api/cart/validate', { headers: shopper });
    expect(validated.status()).toBe(200);
    expect(await validated.json()).toMatchObject({
      valid: false,
      issues: [{ type: 'UNAVAILABLE', productId: product.id, productName: name }],
      cart: { items: [{ productId: product.id, quantity: 1 }] },
    });
  });
});
