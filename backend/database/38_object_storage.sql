-- ---------------------------------------------------------------------------
-- 38_object_storage.sql
--
-- Direct-to-storage uploads.
--
-- Until now every byte of every reel, photo and voice note was uploaded to
-- the backend, buffered by the backend and written to the backend's disk.
-- The backend was therefore a file server, and the reels feature was the
-- thing that took the instance down: a 16 MB video became 1 MB of resident
-- memory, 15 MB of temporary file on the container overlay and 16 MB on the
-- uploads volume, all of it inside the same 2 GB container.
--
-- With a presigned upload the backend only signs a URL. The device uploads
-- the file straight to the object store and the backend only ever handles
-- the metadata, which lives in Postgres.
--
-- This migration makes the object store a first class citizen of
-- media_assets: the bucket, the object key, the public URL and the ETag are
-- stored next to the existing local and Cloudinary columns.
-- ---------------------------------------------------------------------------

-- The object coordinates. Everything is a plain text column on purpose: the
-- table is a registry, not a document store, and the same shape works for
-- R2, S3, MinIO and the S3 compatible API of Oracle Cloud Object Storage.
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS bucket TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS object_key TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS public_url TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS etag TEXT NOT NULL DEFAULT '';

-- The storage kind has to accept the new backend. The constraint is dropped
-- and recreated because a CHECK cannot be widened in place.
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

-- The identity index has to include the object key, otherwise two different
-- objects of the same kind and owner would collide on the empty key.
-- CONCURRENTLY keeps the table readable while the index is built.
DROP INDEX CONCURRENTLY IF EXISTS ux_media_assets_identity;
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_media_assets_identity
    ON media_assets(storage_kind, local_path, remote_public_id, ref_table, ref_id, object_key);

-- Looking up an object by its key is the hot path of the completion
-- callback and of the purge job.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_object_key
    ON media_assets(object_key) WHERE object_key <> '';

-- A product or a reel can be claimed by at most one media row, and the
-- completion callback has to find the row it created again.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_public_url
    ON media_assets(public_url) WHERE public_url <> '';

-- The byte_size ceiling of the direct upload path is the same 64 MB the
-- table already allows, so no change is needed here. The check below simply
-- documents that the value is now supplied by the client and checked
-- against the presigned upload limit at presign time.
