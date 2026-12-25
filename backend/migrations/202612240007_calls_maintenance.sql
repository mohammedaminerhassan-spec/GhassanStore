-- 0072_calls_maintenance.sql
-- Expire ringing calls whose ring window has passed (status -> 'missed'),
-- and register the job in the maintenance scheduler. Safe to re-run.

CREATE OR REPLACE FUNCTION expire_ringing_calls(p_batch_size INTEGER DEFAULT 1000)
RETURNS BIGINT AS $$
DECLARE v_batch INTEGER:=GREATEST(COALESCE(p_batch_size,500),1); v_rows BIGINT; v_total BIGINT:=0;
BEGIN
  LOOP
    WITH expired AS (
      UPDATE calls SET status='missed', ended_at=NOW()
       WHERE id IN (
         SELECT id FROM calls
          WHERE status='ringing' AND ring_expires_at IS NOT NULL AND ring_expires_at<NOW()
          ORDER BY ring_expires_at LIMIT v_batch
       ) RETURNING 1
    ) SELECT COUNT(*) INTO v_rows FROM expired;
    v_total:=v_total+v_rows;
    EXIT WHEN v_rows<v_batch;
  END LOOP;
  RETURN v_total;
END;
$$ LANGUAGE plpgsql;

-- Re-create the dispatcher with the new handler (identical signature/return).
CREATE OR REPLACE FUNCTION run_due_maintenance_jobs()
RETURNS TABLE(job TEXT,rows_affected BIGINT,outcome TEXT) AS $$
DECLARE r RECORD; v_rows BIGINT; v_error TEXT;
BEGIN
    FOR r IN SELECT job_name FROM maintenance_jobs
              WHERE enabled AND (last_started_at IS NULL OR last_started_at<NOW()-make_interval(secs=>interval_seconds))
              ORDER BY job_name
    LOOP
        IF NOT maintenance_job_claim(r.job_name) THEN CONTINUE; END IF;
        v_rows:=0; v_error:='';
        BEGIN
            CASE r.job_name
                WHEN 'expire_stale_subscriptions' THEN v_rows:=expire_stale_subscriptions(1000);
                WHEN 'cleanup_expired_refresh_tokens' THEN v_rows:=cleanup_expired_refresh_tokens(5000);
                WHEN 'reconcile_denormalized_counters' THEN v_rows:=reconcile_denormalized_counters(500);
                WHEN 'expire_ringing_calls' THEN v_rows:=expire_ringing_calls(1000);
                ELSE v_error:='unknown maintenance handler';
            END CASE;
        EXCEPTION WHEN OTHERS THEN v_error:=SQLERRM;
        END;
        PERFORM maintenance_job_finish(r.job_name,v_rows,v_error);
        job:=r.job_name; rows_affected:=v_rows;
        outcome:=CASE WHEN v_error='' THEN 'ok' ELSE 'error' END;
        RETURN NEXT;
    END LOOP;
END;
$$ LANGUAGE plpgsql;

INSERT INTO maintenance_jobs(job_name,interval_seconds,enabled) VALUES
 ('expire_ringing_calls',60,TRUE)
ON CONFLICT (job_name) DO UPDATE SET interval_seconds=EXCLUDED.interval_seconds,enabled=TRUE;
