DROP INDEX CONCURRENTLY IF EXISTS idx_products_likes_rank;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_popular;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_class c WHERE c.relname IN ('idx_products_likes_rank','idx_products_popular') AND c.relkind = 'i') THEN
        RAISE EXCEPTION '57_platform_drop_likes_indexes: a likes index still exists';
    END IF;
    RAISE NOTICE '57_platform_drop_likes_indexes: likes-ordering indexes removed';
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (57)
ON CONFLICT (version) DO NOTHING;
