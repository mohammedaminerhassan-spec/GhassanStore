-- 0067_catalog.sql
-- Consolidated forward-only schema. Safe on fresh databases and legacy SQLx 1..65 deployments.
-- =============================================================================
-- 0002_catalog.sql
-- Products, reels, full-text search, and merchant denormalization sync.
-- =============================================================================

CREATE TABLE IF NOT EXISTS products (
    id                TEXT PRIMARY KEY,
    title             TEXT NOT NULL,
    description       TEXT NOT NULL DEFAULT '',
    category          TEXT NOT NULL,
    quantity          INTEGER NOT NULL DEFAULT 0 CHECK (quantity >= 0),
    price             NUMERIC(12,2) NOT NULL CHECK (price >= 0),
    currency          TEXT NOT NULL DEFAULT 'MAD',
    logo_uri          TEXT NOT NULL DEFAULT '',
    images_uris       TEXT NOT NULL DEFAULT '',
    images_uris_json  JSONB NOT NULL DEFAULT '[]'::jsonb,
    reels_uri         TEXT NOT NULL DEFAULT '',
    merchant_id       TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name     TEXT NOT NULL,
    merchant_phone    TEXT NOT NULL DEFAULT '',
    likes             INTEGER NOT NULL DEFAULT 0 CHECK (likes >= 0),
    rating            REAL NOT NULL DEFAULT 0,
    date_added        BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    latitude          DOUBLE PRECISION NOT NULL DEFAULT 0,
    longitude         DOUBLE PRECISION NOT NULL DEFAULT 0,
    address           TEXT NOT NULL DEFAULT '',
    commercial_zone   TEXT NOT NULL DEFAULT '',
    facebook_link     TEXT NOT NULL DEFAULT '',
    instagram_link    TEXT NOT NULL DEFAULT '',
    whatsapp_number   TEXT NOT NULL DEFAULT '',
    barcode_value     TEXT NOT NULL DEFAULT '',
    barcode_image_uri TEXT NOT NULL DEFAULT '',
    barcode_type      TEXT NOT NULL DEFAULT '',
    is_deleted        BOOLEAN NOT NULL DEFAULT FALSE,
    is_visible        BOOLEAN NOT NULL DEFAULT TRUE,
    moderation_status TEXT NOT NULL DEFAULT 'approved'
        CHECK (moderation_status IN ('pending', 'approved', 'rejected')),
    search_vector     TSVECTOR,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_products_id_merchant ON products (id, merchant_id);
CREATE INDEX IF NOT EXISTS idx_products_public_cursor ON products (date_added DESC, id DESC)
    INCLUDE (title, category, quantity, price, currency, logo_uri, merchant_id, merchant_name)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX IF NOT EXISTS idx_products_category_feed_cursor ON products (category, date_added DESC, id DESC)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX IF NOT EXISTS idx_products_merchant_owner_cursor ON products (merchant_id, date_added DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_products_search ON products USING GIN (search_vector);
CREATE INDEX IF NOT EXISTS idx_products_title_trgm ON products USING GIN (title gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_pending_moderation ON products (created_at DESC, id DESC)
    WHERE NOT is_deleted AND moderation_status = 'pending';

CREATE TABLE IF NOT EXISTS reels (
    id                    TEXT PRIMARY KEY,
    product_id            TEXT REFERENCES products(id) ON DELETE SET NULL,
    video_uri             TEXT NOT NULL CHECK (length(video_uri) <= 2048),
    thumbnail_uri         TEXT NOT NULL DEFAULT '' CHECK (length(thumbnail_uri) <= 2048),
    moderation_frame_urls JSONB NOT NULL DEFAULT '[]'::jsonb,
    audio_uri             TEXT NOT NULL DEFAULT '' CHECK (length(audio_uri) <= 2048),
    description           TEXT NOT NULL DEFAULT '',
    title                 TEXT NOT NULL DEFAULT '',
    category              TEXT NOT NULL DEFAULT '',
    language              TEXT NOT NULL DEFAULT '',
    media_type            TEXT NOT NULL DEFAULT '' CHECK (media_type = '' OR media_type IN ('video', 'image', 'audio')),
    mime_type             TEXT NOT NULL DEFAULT '',
    file_size             BIGINT NOT NULL DEFAULT 0 CHECK (file_size BETWEEN 0 AND 67108864),
    duration_seconds      INTEGER NOT NULL DEFAULT 0 CHECK (duration_seconds BETWEEN 0 AND 180),
    width                 INTEGER NOT NULL DEFAULT 0 CHECK (width BETWEEN 0 AND 8192),
    height                INTEGER NOT NULL DEFAULT 0 CHECK (height BETWEEN 0 AND 8192),
    views_count           INTEGER NOT NULL DEFAULT 0 CHECK (views_count >= 0),
    likes_count           INTEGER NOT NULL DEFAULT 0 CHECK (likes_count >= 0),
    comments_count        INTEGER NOT NULL DEFAULT 0 CHECK (comments_count >= 0),
    merchant_id           TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name         TEXT NOT NULL,
    merchant_avatar       TEXT NOT NULL DEFAULT '',
    is_deleted            BOOLEAN NOT NULL DEFAULT FALSE,
    is_visible            BOOLEAN NOT NULL DEFAULT TRUE,
    moderation_status     TEXT NOT NULL DEFAULT 'approved'
        CHECK (moderation_status IN ('pending', 'approved', 'rejected')),
    date_added            BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_reels_public_feed_cursor ON reels (date_added DESC, id DESC)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX IF NOT EXISTS idx_reels_merchant_cursor ON reels (merchant_id, date_added DESC, id DESC)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX IF NOT EXISTS idx_reels_product ON reels (product_id) WHERE product_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_reels_pending_moderation ON reels (created_at DESC, id DESC)
    WHERE NOT is_deleted AND moderation_status = 'pending';

DROP TRIGGER IF EXISTS trg_products_updated ON products;
CREATE TRIGGER trg_products_updated BEFORE UPDATE ON products FOR EACH ROW EXECUTE FUNCTION update_updated_at();

CREATE OR REPLACE FUNCTION products_search_trigger() RETURNS trigger AS $$
BEGIN
    NEW.search_vector := to_tsvector(
        'simple',
        COALESCE(NEW.title, '') || ' ' || COALESCE(NEW.description, '') || ' ' || COALESCE(NEW.category, '')
    );
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- Only rebuild tsvector when searchable text changes (never on stock/likes updates).
DROP TRIGGER IF EXISTS trg_products_search ON products;
CREATE TRIGGER trg_products_search BEFORE INSERT OR UPDATE OF title, description, category ON products
    FOR EACH ROW EXECUTE FUNCTION products_search_trigger();

CREATE OR REPLACE FUNCTION sync_merchant_catalog_denorm() RETURNS trigger AS $$
BEGIN
    IF NEW.name IS DISTINCT FROM OLD.name OR NEW.phone IS DISTINCT FROM OLD.phone THEN
        UPDATE products
           SET merchant_name = NEW.name,
               merchant_phone = COALESCE(NEW.phone, '')
         WHERE merchant_id = NEW.id;
    END IF;
    IF NEW.name IS DISTINCT FROM OLD.name OR NEW.avatar_uri IS DISTINCT FROM OLD.avatar_uri THEN
        UPDATE reels
           SET merchant_name = NEW.name,
               merchant_avatar = COALESCE(NEW.avatar_uri, '')
         WHERE merchant_id = NEW.id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_sync_merchant_catalog_denorm ON merchants;
CREATE TRIGGER trg_sync_merchant_catalog_denorm AFTER UPDATE OF name, phone, avatar_uri ON merchants
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_catalog_denorm();

ALTER TABLE products ADD COLUMN IF NOT EXISTS images_uris_json JSONB NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE products ADD COLUMN IF NOT EXISTS merchant_phone TEXT NOT NULL DEFAULT '';
ALTER TABLE products ADD COLUMN IF NOT EXISTS is_deleted BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE products ADD COLUMN IF NOT EXISTS is_visible BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE products ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';
ALTER TABLE products ADD COLUMN IF NOT EXISTS search_vector TSVECTOR;
ALTER TABLE products ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
ALTER TABLE products ADD COLUMN IF NOT EXISTS barcode_value TEXT NOT NULL DEFAULT '';
ALTER TABLE products ADD COLUMN IF NOT EXISTS barcode_image_uri TEXT NOT NULL DEFAULT '';
ALTER TABLE products ADD COLUMN IF NOT EXISTS barcode_type TEXT NOT NULL DEFAULT '';
ALTER TABLE products ADD COLUMN IF NOT EXISTS moderation_claimed_at TIMESTAMPTZ;

ALTER TABLE reels ADD COLUMN IF NOT EXISTS title TEXT NOT NULL DEFAULT '';
ALTER TABLE reels ADD COLUMN IF NOT EXISTS category TEXT NOT NULL DEFAULT '';
ALTER TABLE reels ADD COLUMN IF NOT EXISTS language TEXT NOT NULL DEFAULT '';
ALTER TABLE reels ADD COLUMN IF NOT EXISTS media_type TEXT NOT NULL DEFAULT '';
ALTER TABLE reels ADD COLUMN IF NOT EXISTS mime_type TEXT NOT NULL DEFAULT '';
ALTER TABLE reels ADD COLUMN IF NOT EXISTS file_size BIGINT NOT NULL DEFAULT 0;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS duration_seconds INTEGER NOT NULL DEFAULT 0;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS width INTEGER NOT NULL DEFAULT 0;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS height INTEGER NOT NULL DEFAULT 0;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS comments_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS is_deleted BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS is_visible BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';
ALTER TABLE reels ADD COLUMN IF NOT EXISTS moderation_frame_urls JSONB NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS moderation_publish_intent BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS moderation_claimed_at TIMESTAMPTZ;
ALTER TABLE reels ADD COLUMN IF NOT EXISTS moderation_claim_token UUID;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_products_moderation_status') THEN
        ALTER TABLE products ADD CONSTRAINT chk_products_moderation_status
            CHECK (moderation_status IN ('pending','approved','rejected')) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_moderation_status') THEN
        ALTER TABLE reels ADD CONSTRAINT chk_reels_moderation_status
            CHECK (moderation_status IN ('pending','approved','rejected')) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_moderation_frames_array') THEN
        ALTER TABLE reels ADD CONSTRAINT chk_reels_moderation_frames_array
            CHECK (jsonb_typeof(moderation_frame_urls) = 'array') NOT VALID;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_products_pending_moderation
    ON products (created_at DESC, id DESC) WHERE NOT is_deleted AND moderation_status = 'pending';
CREATE INDEX IF NOT EXISTS idx_reels_pending_moderation
    ON reels (created_at DESC, id DESC) WHERE NOT is_deleted AND moderation_status = 'pending';
CREATE INDEX IF NOT EXISTS idx_reels_pending_moderation_lease
    ON reels (moderation_claimed_at, created_at, id)
    WHERE NOT is_deleted AND NOT is_visible AND moderation_status = 'pending';
CREATE INDEX IF NOT EXISTS idx_products_pending_moderation_lease
    ON products (moderation_claimed_at, created_at, id)
    WHERE NOT is_deleted AND NOT is_visible AND moderation_status = 'pending';

CREATE OR REPLACE FUNCTION sync_product_images_json() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF COALESCE(NEW.images_uris, '') <> '' THEN
            NEW.images_uris_json := COALESCE((
                SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
                FROM unnest(string_to_array(NEW.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
                WHERE btrim(t.u) <> ''
            ), '[]'::jsonb);
        END IF;
    ELSIF NEW.images_uris IS DISTINCT FROM OLD.images_uris THEN
        NEW.images_uris_json := COALESCE((
            SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
            FROM unnest(string_to_array(COALESCE(NEW.images_uris, ''), ',')) WITH ORDINALITY AS t(u, ord)
            WHERE btrim(t.u) <> ''
        ), '[]'::jsonb);
    ELSIF NEW.images_uris_json IS DISTINCT FROM OLD.images_uris_json THEN
        NEW.images_uris := COALESCE((
            SELECT string_agg(btrim(e.v), ',' ORDER BY e.ord)
            FROM jsonb_array_elements_text(
                CASE WHEN jsonb_typeof(COALESCE(NEW.images_uris_json, '[]'::jsonb)) = 'array'
                     THEN NEW.images_uris_json ELSE '[]'::jsonb END
            ) WITH ORDINALITY AS e(v, ord)
            WHERE btrim(e.v) <> ''
        ), '');
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_products_images_json_sync ON products;
CREATE TRIGGER trg_products_images_json_sync
    BEFORE INSERT OR UPDATE OF images_uris, images_uris_json ON products
    FOR EACH ROW EXECUTE FUNCTION sync_product_images_json();

UPDATE products
SET search_vector = to_tsvector('simple', COALESCE(title,'') || ' ' || COALESCE(description,'') || ' ' || COALESCE(category,''))
WHERE search_vector IS NULL;
