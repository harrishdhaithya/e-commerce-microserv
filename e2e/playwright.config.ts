import { defineConfig } from '@playwright/test';

/**
 * Journeys against the running compose stack, through the front door only.
 *
 * Nothing here starts the stack: `cd infra && docker compose up -d --build --wait`.
 */
export default defineConfig({
  testDir: './tests',
  // A retry would hide exactly the intermittent failures a distributed system produces.
  retries: 0,
  reporter: 'list',
  use: {
    // The gateway. Never a service port.
    baseURL: 'http://localhost:8080',
  },
});
