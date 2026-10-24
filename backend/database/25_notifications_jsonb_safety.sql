CREATE TABLE IF NOT EXISTS notifications_metadata_json_quarantine (
    notification_id TEXT PRIMARY KEY,
    user_id TEXT,
    raw_metadata_json TEXT NOT NULL,
    quarantined_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE OR REPLACE FUNCTION quarantine_invalid_notification_metadata(p_batch_size INTEGER DEFAULT 500)
RETURNS bigint AS $$
DECLARE
    v_batch_size CONSTANT integer := GREATEST(COALESCE(p_batch_size, 500), 1);
    r RECORD;
    v_cursor TEXT := NULL;
    v_seen integer := 0;
    v_bad bigint := 0;
    v_pass integer := 0;
BEGIN
    LOOP
        v_pass := v_pass + 1;
        EXIT WHEN v_pass > 1000000;
        v_seen := 0;
        -- Keep the last ctid across batches; resetting it repeats the first batch forever.
        FOR r IN
            SELECT n.id AS notification_id, n.user_id AS user_id, n.metadata_json AS metadata_json
              FROM notifications n
             WHERE n.metadata_json IS NOT NULL
               AND n.metadata_json <> ''
               AND (v_cursor IS NULL OR n.id > v_cursor)
             ORDER BY n.id
             LIMIT v_batch_size
        LOOP
            BEGIN
                PERFORM r.metadata_json::jsonb;
            EXCEPTION WHEN others THEN
                INSERT INTO notifications_metadata_json_quarantine (notification_id, user_id, raw_metadata_json)
                VALUES (r.notification_id, r.user_id, r.metadata_json)
                ON CONFLICT (notification_id) DO UPDATE
                    SET raw_metadata_json = EXCLUDED.raw_metadata_json,
                        quarantined_at = NOW();
                UPDATE notifications n
                   SET metadata_json = '{}'
                 WHERE n.id = r.notification_id;
                v_bad := v_bad + 1;
            END;
            v_cursor := r.notification_id;
            v_seen := v_seen + 1;
        END LOOP;
        EXIT WHEN v_seen < v_batch_size;
    END LOOP;
    RAISE NOTICE 'quarantine_invalid_notification_metadata: repaired % invalid row(s)', v_bad;
    RETURN v_bad;
END;
$$ LANGUAGE plpgsql;

DO $$
DECLARE
    v_bad     bigint := 0;
    v_current TEXT;
BEGIN
    SELECT data_type INTO v_current
      FROM information_schema.columns
     WHERE table_name = 'notifications' AND column_name = 'metadata_json';
    IF v_current IS DISTINCT FROM 'jsonb' THEN
        v_bad := quarantine_invalid_notification_metadata(500);
        ALTER TABLE notifications ALTER COLUMN metadata_json DROP DEFAULT;
        ALTER TABLE notifications ALTER COLUMN metadata_json TYPE jsonb
            USING COALESCE(NULLIF(metadata_json, ''), '{}')::jsonb;
        ALTER TABLE notifications ALTER COLUMN metadata_json SET DEFAULT '{}'::jsonb;
        RAISE NOTICE '25_notifications_jsonb_safety: metadata_json is now jsonb, repaired=%', v_bad;
    ELSE
        RAISE NOTICE '25_notifications_jsonb_safety: notifications.metadata_json already jsonb';
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_notifications_actor
    ON notifications USING gin (metadata_json jsonb_ops)
    WHERE type = 'follow';

INSERT INTO schema_migrations (version) VALUES (25)
ON CONFLICT (version) DO NOTHING;