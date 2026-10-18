DROP INDEX CONCURRENTLY IF EXISTS ux_messages_idempotency;

DO $$
DECLARE
    v_new_ok BOOLEAN;
    v_old_exists BOOLEAN;
BEGIN
    SELECT i.indisvalid INTO v_new_ok
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'ux_messages_conversation_idempotency';
    IF v_new_ok IS NOT TRUE THEN
        RAISE EXCEPTION '28_messages_idempotency_drop_global: ux_messages_conversation_idempotency missing, keep the legacy index';
    END IF;
    SELECT true INTO v_old_exists
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'ux_messages_idempotency';
    IF v_old_exists THEN
        RAISE EXCEPTION '28_messages_idempotency_drop_global: ux_messages_idempotency still present, aborting so the app can be updated first';
    END IF;
END $$;

INSERT INTO schema_migrations (version) VALUES (28)
ON CONFLICT (version) DO NOTHING;