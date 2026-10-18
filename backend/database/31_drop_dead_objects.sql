DROP VIEW IF EXISTS v_products_full;
DROP TABLE IF EXISTS ai_cache;
DROP TABLE IF EXISTS chat_history;
DROP TABLE IF EXISTS analytics_events_daily;

DO $$
DECLARE
    v_left TEXT;
BEGIN
    SELECT string_agg(c.relname, ', ') INTO v_left
      FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
     WHERE n.nspname = current_schema()
       AND c.relname IN ('ai_cache', 'chat_history', 'analytics_events_daily', 'v_products_full');
    IF v_left IS NOT NULL THEN
        RAISE EXCEPTION '31_drop_dead_objects: these dead objects are still present: %', v_left;
    END IF;
    RAISE NOTICE '31_drop_dead_objects: dead objects removed';
END $$;

INSERT INTO schema_migrations (version) VALUES (31)
ON CONFLICT (version) DO NOTHING;