SET TIME ZONE 'UTC';

DO $$
BEGIN
    EXECUTE format('ALTER DATABASE %I SET timezone TO %L', current_database(), 'UTC');
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE '26_maintenance_jobs: could not pin database timezone (%); set it manually', SQLERRM;
END $$;

CREATE TABLE IF NOT EXISTS maintenance_jobs (
    job_name TEXT PRIMARY KEY,
    interval_seconds INTEGER NOT NULL CHECK (interval_seconds >= 60),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_started_at TIMESTAMPTZ,
    last_finished_at TIMESTAMPTZ,
    last_duration_ms INTEGER NOT NULL DEFAULT 0,
    last_rows_affected BIGINT NOT NULL DEFAULT 0,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    last_error TEXT NOT NULL DEFAULT ''
);

CREATE OR REPLACE FUNCTION maintenance_job_claim(p_name TEXT)
RETURNS BOOLEAN AS $$
DECLARE
    v_claimed BOOLEAN;
BEGIN
    UPDATE maintenance_jobs m
       SET last_started_at = NOW()
     WHERE m.job_name = p_name
       AND m.enabled
       AND (m.last_started_at IS NULL
            OR m.last_started_at < NOW() - make_interval(secs => m.interval_seconds))
    RETURNING TRUE INTO v_claimed;
    RETURN COALESCE(v_claimed, FALSE);
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION maintenance_job_finish(p_name TEXT, p_rows BIGINT DEFAULT 0, p_error TEXT DEFAULT '')
RETURNS VOID AS $$
BEGIN
    UPDATE maintenance_jobs m
       SET last_finished_at = NOW(),
           last_duration_ms = GREATEST(EXTRACT(EPOCH FROM (clock_timestamp() - COALESCE(m.last_started_at, clock_timestamp()))) * 1000, 0)::INTEGER,
           last_rows_affected = COALESCE(p_rows, 0),
           last_error = COALESCE(p_error, ''),
           consecutive_failures = CASE WHEN COALESCE(p_error, '') = '' THEN 0 ELSE m.consecutive_failures + 1 END
     WHERE m.job_name = p_name;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION cleanup_expired_refresh_tokens(p_batch_size INTEGER DEFAULT 5000)
RETURNS bigint AS $$
DECLARE
    v_batch CONSTANT integer := GREATEST(COALESCE(p_batch_size, 5000), 1);
    v_total bigint := 0;
    v_rows bigint := 0;
BEGIN
    LOOP
        WITH cut AS (
            DELETE FROM refresh_tokens t
             WHERE t.ctid IN (
                       SELECT s.ctid FROM refresh_tokens s
                        WHERE s.expires_at < NOW() - INTERVAL '30 days'
                        LIMIT v_batch
                   )
            RETURNING 1
        )
        SELECT count(*) INTO v_rows FROM cut;
        v_total := v_total + v_rows;
        EXIT WHEN v_rows < v_batch;
    END LOOP;
    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'refresh_token_reuse') THEN
        LOOP
            WITH cut AS (
                DELETE FROM refresh_token_reuse r
                 WHERE r.ctid IN (
                           SELECT s.ctid FROM refresh_token_reuse s
                            WHERE s.consumed_at < NOW() - INTERVAL '30 days'
                            LIMIT v_batch
                       )
                RETURNING 1
            )
            SELECT count(*) INTO v_rows FROM cut;
            v_total := v_total + v_rows;
            EXIT WHEN v_rows < v_batch;
        END LOOP;
    END IF;
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;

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

CREATE OR REPLACE FUNCTION run_due_maintenance_jobs()
RETURNS TABLE(job TEXT, rows_affected BIGINT, duration_ms INTEGER, outcome TEXT) AS $$
DECLARE
    r RECORD;
    v_start TIMESTAMPTZ;
    v_rows BIGINT := 0;
    v_error TEXT := '';
    v_out TEXT;
BEGIN
    FOR r IN
        SELECT m.job_name AS job_name
          FROM maintenance_jobs m
         WHERE m.enabled
           AND (m.last_started_at IS NULL
                OR m.last_started_at < NOW() - make_interval(secs => m.interval_seconds))
         ORDER BY m.job_name
    LOOP
        IF NOT maintenance_job_claim(r.job_name) THEN
            CONTINUE;
        END IF;
        v_start := clock_timestamp();
        v_rows := 0;
        v_error := '';
        v_out := 'ok';
        BEGIN
            CASE r.job_name
                WHEN 'cleanup_expired_refresh_tokens' THEN
                    IF to_regprocedure('cleanup_expired_refresh_tokens(integer)') IS NULL THEN
                        v_error := 'handler missing';
                    ELSE
                        v_rows := cleanup_expired_refresh_tokens(5000);
                    END IF;
                WHEN 'expire_stale_subscriptions' THEN
                    IF to_regprocedure('expire_stale_subscriptions(integer)') IS NULL THEN
                        v_error := 'handler missing';
                    ELSE
                        v_rows := expire_stale_subscriptions();
                    END IF;
                WHEN 'reconcile_denormalized_counters' THEN
                    IF to_regprocedure('reconcile_denormalized_counters(integer)') IS NULL THEN
                        v_error := 'handler missing';
                    ELSE
                        v_rows := reconcile_denormalized_counters();
                    END IF;
                ELSE
                    v_error := 'no handler registered for ' || r.job_name;
            END CASE;
        EXCEPTION WHEN OTHERS THEN
            v_error := SQLERRM;
        END;
        IF v_error <> '' THEN
            v_out := 'error';
        ELSE
            v_out := 'ok';
        END IF;
        PERFORM maintenance_job_finish(r.job_name, v_rows, v_error);
        job := r.job_name;
        rows_affected := v_rows;
        duration_ms := GREATEST(EXTRACT(EPOCH FROM (clock_timestamp() - v_start)) * 1000, 0)::INTEGER;
        outcome := v_out;
        RETURN NEXT;
    END LOOP;
END;
$$ LANGUAGE plpgsql;

INSERT INTO maintenance_jobs (job_name, interval_seconds, enabled) VALUES
    ('cleanup_expired_refresh_tokens', 900, TRUE),
    ('expire_stale_subscriptions', 21600, TRUE),
    ('reconcile_denormalized_counters', 3600, TRUE)
ON CONFLICT (job_name) DO UPDATE
    SET interval_seconds = EXCLUDED.interval_seconds,
        enabled = TRUE;

INSERT INTO schema_migrations (version) VALUES (26)
ON CONFLICT (version) DO NOTHING;