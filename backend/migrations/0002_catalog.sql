-- =============================================================================
-- 0002_catalog.sql
-- Products, reels, full-text search, and merchant denormalization sync.
-- =============================================================================

CREATE TABLE products (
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

CREATE UNIQUE INDEX ux_products_id_merchant ON products (id, merchant_id);
CREATE INDEX idx_products_public_cursor ON products (date_added DESC, id DESC)
    INCLUDE (title, category, quantity, price, currency, logo_uri, merchant_id, merchant_name)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX idx_products_category_feed_cursor ON products (category, date_added DESC, id DESC)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX idx_products_merchant_owner_cursor ON products (merchant_id, date_added DESC, id DESC);
CREATE INDEX idx_products_search ON products USING GIN (search_vector);
CREATE INDEX idx_products_title_trgm ON products USING GIN (title gin_trgm_ops);
CREATE INDEX idx_products_pending_moderation ON products (created_at DESC, id DESC)
    WHERE NOT is_deleted AND moderation_status = 'pending';

CREATE TABLE reels (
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

CREATE INDEX idx_reels_public_feed_cursor ON reels (date_added DESC, id DESC)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX idx_reels_merchant_cursor ON reels (merchant_id, date_added DESC, id DESC)
    WHERE NOT is_deleted AND is_visible AND moderation_status = 'approved';
CREATE INDEX idx_reels_product ON reels (product_id) WHERE product_id IS NOT NULL;
CREATE INDEX idx_reels_pending_moderation ON reels (created_at DESC, id DESC)
    WHERE NOT is_deleted AND moderation_status = 'pending';

CREATE TRIGGER trg_products_updated
    BEFORE UPDATE ON products FOR EACH ROW EXECUTE FUNCTION update_updated_at();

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
CREATE TRIGGER trg_products_search
    BEFORE INSERT OR UPDATE OF title, description, category ON products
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

CREATE TRIGGER trg_sync_merchant_catalog_denorm
    AFTER UPDATE OF name, phone, avatar_uri ON merchants
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_catalog_denorm();
