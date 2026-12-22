CREATE INDEX IF NOT EXISTS idx_products_merchant
    ON products(merchant_id);
CREATE INDEX IF NOT EXISTS idx_media_assets_owner_all
    ON media_assets(owner_id);
CREATE INDEX IF NOT EXISTS idx_password_reset_lookup_active
    ON password_reset_tokens(lower(email), code_hash)
    WHERE used_at IS NULL;
DROP INDEX IF EXISTS ux_subs_active_user;
DROP INDEX IF EXISTS idx_products_active_cursor;
DROP INDEX IF EXISTS idx_products_public_feed_cursor;
DROP INDEX IF EXISTS idx_subscriptions_status;
DROP INDEX IF EXISTS idx_push_tokens_user;
DROP INDEX IF EXISTS idx_products_merchant_active_date;

INSERT INTO schema_migrations (version) VALUES (50)
ON CONFLICT (version) DO NOTHING;
