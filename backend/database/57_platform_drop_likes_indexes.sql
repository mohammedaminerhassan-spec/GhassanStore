-- 57_platform_drop_likes_indexes.sql
--
-- Drops the two products.likes-ordering indexes. Evidence (audit F-05):
-- nothing in the backend ever writes products.likes (the column is
-- constant 0), so ORDER BY likes was ordering by a constant. All backend
-- queries now order by date_added DESC, id DESC instead (identical
-- observable behavior while likes is unwritten). The likes/rating columns
-- themselves stay until a product-likes/ratings feature decision lands
-- (with a writer); re-add an index together with that writer, not before.
-- Autocommit only: DROP INDEX CONCURRENTLY cannot run inside a transaction.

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
