ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS bucket TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS object_key TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS public_url TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS etag TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets DROP CONSTRAINT IF EXISTS chk_media_assets_storage_kind;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_storage_kind') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_storage_kind
            CHECK (storage_kind IN ('local','cloudinary','object'));
    END IF;
END
$$;
DROP INDEX CONCURRENTLY IF EXISTS ux_media_assets_identity;
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_media_assets_identity
    ON media_assets(storage_kind, local_path, remote_public_id, ref_table, ref_id, object_key);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_object_key
    ON media_assets(object_key) WHERE object_key <> '';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_public_url
    ON media_assets(public_url) WHERE public_url <> '';
