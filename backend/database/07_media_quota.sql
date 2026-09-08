-- ══════════════════════════════════════════════════════════════
-- 07_media_quota.sql — P3: per-user daily upload quota (disk-exhaustion guard).
-- The 16MB/file cap + 512MB free-space guard stop single huge files and a
-- full disk, but one authenticated user could still hoard 16MB×∞. This table
-- tracks admitted bytes per user per UTC day; MediaController reserves before
-- writing and releases on failure. All statements idempotent (IF NOT EXISTS).
-- Mounted as 07-quota.sql in docker-compose (after 06-cleanup).
-- Applied on Neon via migrate-prod.sh step 7/7.
-- ══════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS user_upload_bytes (
    user_id TEXT PRIMARY KEY REFERENCES merchants(id) ON DELETE CASCADE,
    day DATE NOT NULL DEFAULT CURRENT_DATE,
    bytes BIGINT NOT NULL DEFAULT 0 CHECK (bytes >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Atomic daily reservation: rolls the window on day change, then adds.
-- Returns the new total for the current day.
CREATE OR REPLACE FUNCTION reserve_upload_bytes(p_user TEXT, p_bytes BIGINT)
RETURNS BIGINT AS $$
DECLARE
    v_total BIGINT;
BEGIN
    INSERT INTO user_upload_bytes(user_id, day, bytes)
    VALUES (p_user, CURRENT_DATE, p_bytes)
    ON CONFLICT (user_id) DO UPDATE SET
        bytes = CASE WHEN user_upload_bytes.day = CURRENT_DATE
                     THEN user_upload_bytes.bytes + EXCLUDED.bytes
                     ELSE EXCLUDED.bytes END,
        day = CURRENT_DATE,
        updated_at = NOW()
    RETURNING bytes INTO v_total;
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;

-- Best-effort release (file write / magic-byte validation failed afterwards).
CREATE OR REPLACE FUNCTION release_upload_bytes(p_user TEXT, p_bytes BIGINT)
RETURNS VOID AS $$
BEGIN
    UPDATE user_upload_bytes
    SET bytes = GREATEST(0, bytes - p_bytes), updated_at = NOW()
    WHERE user_id = p_user;
END;
$$ LANGUAGE plpgsql;
