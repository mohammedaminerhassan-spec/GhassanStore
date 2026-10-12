CREATE TABLE IF NOT EXISTS media_assets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    storage_kind TEXT NOT NULL DEFAULT 'local',
    local_path TEXT NOT NULL DEFAULT '',
    remote_public_id TEXT NOT NULL DEFAULT '',
    owner_id TEXT REFERENCES merchants(id) ON DELETE SET NULL,
    kind TEXT NOT NULL DEFAULT 'private',
    ref_table TEXT NOT NULL DEFAULT '',
    ref_id TEXT NOT NULL DEFAULT '',
    byte_size BIGINT NOT NULL DEFAULT 0,
    mime_type TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deleted_at TIMESTAMPTZ,
    purged_at TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_media_assets_alive
    ON media_assets(deleted_at) WHERE deleted_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_media_assets_ref
    ON media_assets(ref_table, ref_id);

CREATE INDEX IF NOT EXISTS idx_media_assets_owner
    ON media_assets(owner_id) WHERE deleted_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_media_assets_sweep
    ON media_assets(deleted_at) WHERE purged_at IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS ux_media_assets_identity
    ON media_assets(storage_kind, local_path, remote_public_id, ref_table, ref_id);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_storage_kind') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_storage_kind
            CHECK (storage_kind IN ('local','cloudinary'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_kind') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_kind
            CHECK (kind IN ('product','reel','private','comment','avatar','chat'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_byte_size') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_byte_size
            CHECK (byte_size >= 0 AND byte_size <= 67108864);
    END IF;
END
$$;

ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS file_size BIGINT NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS duration_seconds INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS width INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS height INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS media_type TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS mime_type TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS title TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS category TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS language TEXT NOT NULL DEFAULT '';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_duration_seconds') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_duration_seconds
            CHECK (duration_seconds >= 0 AND duration_seconds <= 180);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_dimensions') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_dimensions
            CHECK (width >= 0 AND width <= 8192 AND height >= 0 AND height <= 8192);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_file_size') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_file_size
            CHECK (file_size >= 0 AND file_size <= 67108864);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_media_type') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_media_type
            CHECK (media_type = '' OR media_type IN ('video','image','audio'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_video_uri_len') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_video_uri_len CHECK (length(video_uri) <= 2048);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_thumbnail_uri_len') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_thumbnail_uri_len CHECK (length(thumbnail_uri) <= 2048);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_audio_uri_len') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_audio_uri_len CHECK (length(audio_uri) <= 2048);
    END IF;
END
$$;

CREATE INDEX IF NOT EXISTS idx_reels_media_metadata
    ON reels(media_type, duration_seconds)
    WHERE is_deleted = false AND is_visible = true;

ALTER TABLE IF EXISTS products ADD COLUMN IF NOT EXISTS images_uris_json JSONB NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE IF EXISTS products ADD COLUMN IF NOT EXISTS merchant_phone TEXT NOT NULL DEFAULT '';

UPDATE products p
   SET images_uris_json = COALESCE((
        SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
          FROM unnest(string_to_array(p.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
         WHERE btrim(t.u) <> ''
   ), '[]'::jsonb)
 WHERE p.images_uris IS NOT NULL
   AND p.images_uris <> ''
   AND p.images_uris_json = '[]'::jsonb;

CREATE OR REPLACE FUNCTION cascade_media_assets_on_owner_delete() RETURNS trigger AS $$
BEGIN
    UPDATE media_assets
       SET deleted_at = NOW(), purged_at = NULL
     WHERE owner_id = OLD.id AND deleted_at IS NULL;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION cascade_media_assets_on_ref_delete() RETURNS trigger AS $$
BEGIN
    UPDATE media_assets
       SET deleted_at = NOW(), purged_at = NULL
     WHERE ref_table = TG_ARGV[0] AND ref_id = OLD.id AND deleted_at IS NULL;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION cascade_media_assets_on_ref_soft_delete() RETURNS trigger AS $$
BEGIN
    UPDATE media_assets
       SET deleted_at = NOW(), purged_at = NULL
     WHERE ref_table = TG_ARGV[0] AND ref_id = NEW.id AND deleted_at IS NULL;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_media_assets_merchant_delete ON merchants;
CREATE TRIGGER trg_media_assets_merchant_delete
AFTER DELETE ON merchants
FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_owner_delete();

DROP TRIGGER IF EXISTS trg_media_assets_reel_delete ON reels;
CREATE TRIGGER trg_media_assets_reel_delete
AFTER DELETE ON reels
FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_ref_delete('reels');

DROP TRIGGER IF EXISTS trg_media_assets_product_delete ON products;
CREATE TRIGGER trg_media_assets_product_delete
AFTER DELETE ON products
FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_ref_delete('products');

DROP TRIGGER IF EXISTS trg_media_assets_reel_soft_delete ON reels;
CREATE TRIGGER trg_media_assets_reel_soft_delete
AFTER UPDATE OF is_deleted ON reels
FOR EACH ROW WHEN (NEW.is_deleted = true AND OLD.is_deleted = false)
EXECUTE FUNCTION cascade_media_assets_on_ref_soft_delete('reels');

DROP TRIGGER IF EXISTS trg_media_assets_product_soft_delete ON products;
CREATE TRIGGER trg_media_assets_product_soft_delete
AFTER UPDATE OF is_deleted ON products
FOR EACH ROW WHEN (NEW.is_deleted = true AND OLD.is_deleted = false)
EXECUTE FUNCTION cascade_media_assets_on_ref_soft_delete('products');

INSERT INTO schema_migrations (version) VALUES (18)
ON CONFLICT (version) DO NOTHING;
