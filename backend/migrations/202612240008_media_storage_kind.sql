-- 0073_media_storage_kind.sql
-- Legacy databases carry chk_media_assets_storage_kind from the pre-S3
-- schema, which rejects storage_kind='s3'. Replace it with a constraint
-- that allows both local and s3 rows (NOT VALID: existing rows untouched).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_storage_kind') THEN
        ALTER TABLE media_assets DROP CONSTRAINT chk_media_assets_storage_kind;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_storage_kind_v2') THEN
        ALTER TABLE media_assets ADD CONSTRAINT chk_media_assets_storage_kind_v2
            CHECK (storage_kind IN ('local', 's3')) NOT VALID;
    END IF;
END $$;
