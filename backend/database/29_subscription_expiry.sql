CREATE INDEX IF NOT EXISTS idx_merchants_has_subscription
    ON merchants(id) WHERE has_subscription;
CREATE INDEX IF NOT EXISTS idx_subscriptions_active_expiry
    ON subscriptions(expires_at) WHERE status = 'active';

CREATE OR REPLACE FUNCTION expire_stale_subscriptions(p_batch_size INTEGER DEFAULT 1000)
RETURNS bigint AS $$
DECLARE
    v_batch CONSTANT integer := GREATEST(COALESCE(p_batch_size, 1000), 1);
    v_total bigint := 0;
    v_rows bigint := 0;
BEGIN
    LOOP
        WITH cut AS (
            UPDATE subscriptions s
               SET status = 'expired'
             WHERE s.ctid IN (
                       SELECT x.ctid FROM subscriptions x
                        WHERE x.status = 'active'
                          AND x.expires_at IS NOT NULL
                          AND x.expires_at < NOW()
                        LIMIT v_batch
                   )
            RETURNING 1
        )
        SELECT count(*) INTO v_rows FROM cut;
        v_total := v_total + v_rows;
        EXIT WHEN v_rows < v_batch;
    END LOOP;
    WITH stale AS (
        SELECT m.id
          FROM merchants m
         WHERE m.has_subscription
           AND NOT EXISTS (
                   SELECT 1 FROM subscriptions s
                    WHERE s.user_id = m.id
                      AND s.status = 'active'
                      AND (s.expires_at IS NULL OR s.expires_at > NOW())
               )
    ), cleared AS (
        UPDATE merchants m
           SET has_subscription = false,
               updated_at = EXTRACT(EPOCH FROM NOW()) * 1000
          FROM stale
         WHERE m.id = stale.id
        RETURNING 1
    )
    SELECT count(*) INTO v_rows FROM cleared;
    RETURN v_total + v_rows;
END;
$$ LANGUAGE plpgsql;

DO $$
DECLARE
    v_fixed bigint := 0;
    v_stuck bigint := 0;
BEGIN
    v_fixed := expire_stale_subscriptions(1000);
    SELECT count(*) INTO v_stuck
      FROM merchants m
     WHERE m.has_subscription
       AND NOT EXISTS (
               SELECT 1 FROM subscriptions s
                WHERE s.user_id = m.id
                  AND s.status = 'active'
                  AND (s.expires_at IS NULL OR s.expires_at > NOW())
           );
    IF v_stuck > 0 THEN
        RAISE EXCEPTION '29_subscription_expiry: % merchants still flagged as subscribed without an active subscription', v_stuck;
    END IF;
    RAISE NOTICE '29_subscription_expiry: rows fixed=%', v_fixed;
END $$;

INSERT INTO schema_migrations (version) VALUES (29)
ON CONFLICT (version) DO NOTHING;