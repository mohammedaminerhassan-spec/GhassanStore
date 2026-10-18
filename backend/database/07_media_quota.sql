CREATE TABLE IF NOT EXISTS user_upload_bytes (
    user_id TEXT PRIMARY KEY REFERENCES merchants(id) ON DELETE CASCADE,
    day DATE NOT NULL DEFAULT ((NOW() AT TIME ZONE 'UTC')::date),
    bytes BIGINT NOT NULL DEFAULT 0 CHECK (bytes >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE OR REPLACE FUNCTION reserve_upload_bytes(p_user TEXT, p_bytes BIGINT)
RETURNS BIGINT AS $$
DECLARE
    v_total BIGINT;
    v_day DATE := (NOW() AT TIME ZONE 'UTC')::date;
BEGIN
    INSERT INTO user_upload_bytes(user_id, day, bytes)
    VALUES (p_user, v_day, GREATEST(p_bytes, 0))
    ON CONFLICT (user_id) DO UPDATE SET
        bytes = CASE WHEN user_upload_bytes.day = v_day
                     THEN user_upload_bytes.bytes + GREATEST(EXCLUDED.bytes, 0)
                     ELSE GREATEST(EXCLUDED.bytes, 0) END,
        day = v_day,
        updated_at = NOW()
    RETURNING bytes INTO v_total;
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION release_upload_bytes(p_user TEXT, p_bytes BIGINT)
RETURNS VOID AS $$
DECLARE
    v_day DATE := (NOW() AT TIME ZONE 'UTC')::date;
BEGIN
    UPDATE user_upload_bytes
    SET bytes = GREATEST(0, bytes - GREATEST(p_bytes, 0)), updated_at = NOW()
    WHERE user_id = p_user AND day = v_day;
END;
$$ LANGUAGE plpgsql;
