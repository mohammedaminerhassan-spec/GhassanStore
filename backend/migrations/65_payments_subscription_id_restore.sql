-- Migration 56 dropped payments.subscription_id as a "dead column", but
-- routes/payments.rs actively writes/reads it when creating orders and
-- activating subscriptions. Restore it (idempotent) with its index.
ALTER TABLE payments ADD COLUMN IF NOT EXISTS subscription_id TEXT;

CREATE INDEX IF NOT EXISTS idx_payments_subscription
    ON payments(subscription_id) WHERE subscription_id IS NOT NULL;

INSERT INTO schema_migrations (version) VALUES (65)
ON CONFLICT (version) DO NOTHING;
