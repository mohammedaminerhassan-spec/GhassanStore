CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_messages_conversation_idempotency
    ON messages(conversation_id, sender_id, idempotency_key)
    WHERE idempotency_key <> '';

DO $$
DECLARE
    v_valid BOOLEAN;
    v_old_exists BOOLEAN;
BEGIN
    SELECT i.indisvalid INTO v_valid
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'ux_messages_conversation_idempotency';
    IF v_valid IS NOT TRUE THEN
        RAISE EXCEPTION '27_messages_idempotency_scope: ux_messages_conversation_idempotency is missing or invalid';
    END IF;
    SELECT true INTO v_old_exists
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'ux_messages_idempotency' AND i.indisvalid;
    RAISE NOTICE '27_messages_idempotency_scope: new scoped index ready, legacy ux_messages_idempotency present=%', COALESCE(v_old_exists, FALSE);
END $$;

INSERT INTO schema_migrations (version) VALUES (27)
ON CONFLICT (version) DO NOTHING;