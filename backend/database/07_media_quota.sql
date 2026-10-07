CREATE TABLE IF NOT EXISTS user_upload_bytes (
    user_id TEXT PRIMARY KEY REFERENCES merchants(id) ON DELETE CASCADE,
    day DATE NOT NULL DEFAULT CURRENT_DATE,
    bytes BIGINT NOT NULL DEFAULT 0 CHECK (bytes >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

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

CREATE OR REPLACE FUNCTION release_upload_bytes(p_user TEXT, p_bytes BIGINT)
RETURNS VOID AS $$
BEGIN
    UPDATE user_upload_bytes
    SET bytes = GREATEST(0, bytes - p_bytes), updated_at = NOW()
    WHERE user_id = p_user AND day = CURRENT_DATE;
END;
$$ LANGUAGE plpgsql;
