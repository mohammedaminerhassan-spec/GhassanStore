-- =============================================================================
-- 14_fts_backfill.sql
--
-- Backfills full-text search vector for existing products and creates trigram
-- GIN indexes for fuzzy search on title and description.
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS pg_trgm;

UPDATE products
SET search_vector = to_tsvector('simple',
    COALESCE(title,'') || ' ' || COALESCE(description,'') || ' ' || COALESCE(category,''))
WHERE search_vector IS NULL;

CREATE INDEX IF NOT EXISTS idx_products_title_trgm 
    ON products USING gin (title gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_products_desc_trgm 
    ON products USING gin (description gin_trgm_ops);

INSERT INTO schema_migrations (version) VALUES (14)
ON CONFLICT (version) DO NOTHING;
