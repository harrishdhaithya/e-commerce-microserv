-- Demo payments, dev profile only.
--
-- Loaded from classpath:db/seed, which only the dev profile includes, so no test can
-- accidentally pass on a demo row.
--
-- Deliberately one of each interesting status rather than many of the happy one:
-- a CAPTURED payment, a FAILED one with its decline, and a PENDING one left behind by
-- a gateway that never answered. That last row is the state the saga has to resolve,
-- and it is worth being able to look at without having to reproduce a timeout.

INSERT INTO payments (public_id, order_id, customer_id, idempotency_key, status,
                      amount, currency, amount_captured, method_type, method_last4,
                      method_brand, gateway_reference, created_at, updated_at, version)
VALUES
    ('3f1b9c40-0000-4000-8000-000000000001',
     'a1000000-0000-4000-8000-000000000001',
     'seed-customer-0001',
     'order-a1000000-authorize',
     'CAPTURED', 358.0000, 'USD', 358.0000, 'CARD', '4242', 'VISA',
     'auth_seedcaptured00000001', TIMESTAMP '2026-10-20 10:00:00', TIMESTAMP '2026-10-20 10:00:04', 0),

    ('3f1b9c40-0000-4000-8000-000000000002',
     'a1000000-0000-4000-8000-000000000002',
     'seed-customer-0001',
     'order-a2000000-authorize',
     'FAILED', 49.0100, 'USD', 0.0000, 'CARD', NULL, NULL,
     NULL, TIMESTAMP '2026-10-21 14:30:00', TIMESTAMP '2026-10-21 14:30:01', 0),

    ('3f1b9c40-0000-4000-8000-000000000003',
     'a1000000-0000-4000-8000-000000000003',
     'seed-customer-0002',
     'order-a3000000-authorize',
     'PENDING', 120.0300, 'EUR', 0.0000, 'CARD', NULL, NULL,
     NULL, TIMESTAMP '2026-10-22 09:15:00', TIMESTAMP '2026-10-22 09:15:30', 0);

INSERT INTO payment_attempts (payment_id, attempt_number, operation, outcome,
                              decline_reason, gateway_reference, correlation_id, attempted_at)
SELECT p.id, 1, 'AUTHORIZE', 'SUCCESS', NULL, 'auth_seedcaptured00000001',
       'seed-correlation-0001', TIMESTAMP '2026-10-20 10:00:01'
FROM payments p WHERE p.order_id = 'a1000000-0000-4000-8000-000000000001';

INSERT INTO payment_attempts (payment_id, attempt_number, operation, outcome,
                              decline_reason, gateway_reference, correlation_id, attempted_at)
SELECT p.id, 2, 'CAPTURE', 'SUCCESS', NULL, 'cap_seedcaptured000000001',
       'seed-correlation-0002', TIMESTAMP '2026-10-20 10:00:04'
FROM payments p WHERE p.order_id = 'a1000000-0000-4000-8000-000000000001';

INSERT INTO payment_attempts (payment_id, attempt_number, operation, outcome,
                              decline_reason, gateway_reference, correlation_id, attempted_at)
SELECT p.id, 1, 'AUTHORIZE', 'DECLINED', 'Insufficient funds', NULL,
       'seed-correlation-0003', TIMESTAMP '2026-10-21 14:30:01'
FROM payments p WHERE p.order_id = 'a1000000-0000-4000-8000-000000000002';

INSERT INTO payment_attempts (payment_id, attempt_number, operation, outcome,
                              decline_reason, gateway_reference, correlation_id, attempted_at)
SELECT p.id, 1, 'AUTHORIZE', 'TIMEOUT', NULL, NULL,
       'seed-correlation-0004', TIMESTAMP '2026-10-22 09:15:30'
FROM payments p WHERE p.order_id = 'a1000000-0000-4000-8000-000000000003';
