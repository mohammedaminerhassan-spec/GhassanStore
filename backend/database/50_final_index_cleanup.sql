-- 50_final_index_cleanup.sql
--
-- Final index hygiene:
--   * restore a non-partial products(merchant_id) index for the FK cascade
--     (34 dropped the only one) and a full media_assets(owner_id) index;
--   * restore the password-reset lookup index that 34 dropped while keeping
--     its email-verification twin;
--   * drop indexes that are fully covered by a wider or identical sibling.
--
-- No transaction: CONCURRENTLY cannot run inside one.

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_merchant
    ON products(merchant_id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_owner_all
    ON media_assets(owner_id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_password_reset_lookup_active
    ON password_reset_tokens(lower(email), code_hash)
    WHERE used_at IS NULL;

-- Covered by ux_one_active_subscription_per_user (same definition).
DROP INDEX CONCURRENTLY IF EXISTS ux_subs_active_user;
-- Covered by idx_products_owner_cursor (same key + predicate).
DROP INDEX CONCURRENTLY IF EXISTS idx_products_active_cursor;
-- Covered by idx_products_public_cursor (same key + predicate, with INCLUDE).
DROP INDEX CONCURRENTLY IF EXISTS idx_products_public_feed_cursor;
-- Prefix of idx_subscriptions_status_plan.
DROP INDEX CONCURRENTLY IF EXISTS idx_subscriptions_status;
-- Prefix of the UNIQUE(user_id, token) index.
DROP INDEX CONCURRENTLY IF EXISTS idx_push_tokens_user;
-- Prefix of idx_products_merchant_owner_cursor.
DROP INDEX CONCURRENTLY IF EXISTS idx_products_merchant_active_date;

INSERT INTO schema_migrations (version) VALUES (50)
ON CONFLICT (version) DO NOTHING;
