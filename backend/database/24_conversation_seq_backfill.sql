CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE OR REPLACE FUNCTION repair_conversation_sequence_state(p_batch_size INTEGER DEFAULT 1000)
RETURNS bigint AS $$
DECLARE
    v_batch_size CONSTANT integer := GREATEST(COALESCE(p_batch_size, 1000), 1);
    v_last_id TEXT := '';
    v_next_id TEXT;
    v_batch_rows integer;
    v_renumbered bigint := 0;
    v_moved bigint := 0;
BEGIN
    CREATE TEMP TABLE IF NOT EXISTS gs_conversation_seq_batch (id TEXT PRIMARY KEY) ON COMMIT DROP;
    LOOP
        TRUNCATE gs_conversation_seq_batch;
        INSERT INTO gs_conversation_seq_batch (id)
        SELECT c.id FROM conversations c
         WHERE c.id > v_last_id
         ORDER BY c.id
         LIMIT v_batch_size;
        GET DIAGNOSTICS v_batch_rows = ROW_COUNT;
        EXIT WHEN v_batch_rows = 0;
        SELECT max(b.id) INTO v_next_id FROM gs_conversation_seq_batch b;
        WITH base AS (
            SELECT m.conversation_id, max(m.conversation_seq) AS max_seq
              FROM messages m
              JOIN gs_conversation_seq_batch b ON b.id = m.conversation_id
             WHERE m.conversation_seq > 0
             GROUP BY m.conversation_id
        ), ranked AS (
            SELECT m.id,
                   ROW_NUMBER() OVER (PARTITION BY m.conversation_id ORDER BY m.timestamp, m.id)
                     + COALESCE(base.max_seq, 0) AS new_seq
              FROM messages m
              JOIN gs_conversation_seq_batch b ON b.id = m.conversation_id
              LEFT JOIN base ON base.conversation_id = m.conversation_id
             WHERE m.conversation_seq IS NULL OR m.conversation_seq <= 0
        ), upd AS (
            UPDATE messages m
               SET conversation_seq = r.new_seq
              FROM ranked r
             WHERE m.id = r.id
            RETURNING 1
        )
        SELECT count(*) INTO v_batch_rows FROM upd;
        v_renumbered := v_renumbered + v_batch_rows;
        WITH moved AS (
            UPDATE conversations c
               SET last_seq = COALESCE(mx.max_seq, 0)
              FROM gs_conversation_seq_batch b
              LEFT JOIN LATERAL (
                    SELECT max(m.conversation_seq) AS max_seq
                      FROM messages m
                     WHERE m.conversation_id = b.id
              ) mx ON TRUE
             WHERE c.id = b.id
               AND c.last_seq IS DISTINCT FROM COALESCE(mx.max_seq, 0)
            RETURNING 1
        )
        SELECT count(*) INTO v_batch_rows FROM moved;
        v_moved := v_moved + v_batch_rows;
        v_last_id := v_next_id;
    END LOOP;
    RAISE NOTICE 'repair_conversation_sequence_state: renumbered=% last_seq_moved=%', v_renumbered, v_moved;
    RETURN v_renumbered + v_moved;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION conversations_last_seq_guard() RETURNS trigger AS $$
DECLARE
    v_max bigint;
BEGIN
    IF TG_OP = 'DELETE' THEN
        SELECT COALESCE(max(m.conversation_seq), 0) INTO v_max
          FROM messages m WHERE m.conversation_id = OLD.conversation_id;
        UPDATE conversations SET last_seq = v_max WHERE id = OLD.conversation_id;
        RETURN OLD;
    END IF;
    IF NEW.conversation_seq IS NULL OR NEW.conversation_seq <= 0 THEN
        RAISE EXCEPTION 'messages.conversation_seq must be a positive sequence value';
    END IF;
    IF NEW.conversation_seq > COALESCE((SELECT c.last_seq FROM conversations c WHERE c.id = NEW.conversation_id), 0) + 1000000 THEN
        RAISE EXCEPTION 'messages.conversation_seq % is implausible for conversation %', NEW.conversation_seq, NEW.conversation_id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DO $$
DECLARE
    v_fixed bigint := 0;
    v_moved bigint := 0;
    v_lag   bigint := 0;
BEGIN
    v_fixed := repair_conversation_sequence_state(1000);
    UPDATE conversations c
       SET last_seq = COALESCE(mx.max_seq, 0)
      FROM conversations c2
      LEFT JOIN LATERAL (
            SELECT max(m.conversation_seq) AS max_seq
              FROM messages m
             WHERE m.conversation_id = c2.id
      ) mx ON TRUE
     WHERE c.id = c2.id
       AND c.last_seq IS DISTINCT FROM COALESCE(mx.max_seq, 0);
    GET DIAGNOSTICS v_moved = ROW_COUNT;
    SELECT count(*) INTO v_lag
      FROM conversations c
     WHERE c.last_seq < COALESCE((SELECT max(m.conversation_seq) FROM messages m WHERE m.conversation_id = c.id), 0);
    IF v_lag > 0 THEN
        RAISE EXCEPTION '24_conversation_seq_backfill: % conversations still behind max(conversation_seq)', v_lag;
    END IF;
    RAISE NOTICE '24_conversation_seq_backfill: batched=% final_moves=% remaining_lag=%', v_fixed, v_moved, v_lag;
END $$;

-- Renumber positive sequence numbers that collide within a conversation (a
-- legacy writer could issue the same conversation_seq twice); otherwise the
-- unique index below aborts and the whole migration chain stops.
DO $$
BEGIN
  WITH colliding AS (
    SELECT conversation_id, conversation_seq
    FROM messages
    WHERE conversation_seq IS NOT NULL AND conversation_seq <> 0
    GROUP BY conversation_id, conversation_seq
    HAVING count(*) > 1
  ), ranked AS (
    SELECT m.id,
           m.conversation_id,
           ROW_NUMBER() OVER (PARTITION BY m.conversation_id ORDER BY m.timestamp, m.id) AS rn,
           (SELECT COALESCE(MAX(m2.conversation_seq), 0) FROM messages m2
             WHERE m2.conversation_id = m.conversation_id) AS max_seq
    FROM messages m
    JOIN colliding c
      ON c.conversation_id = m.conversation_id AND c.conversation_seq = m.conversation_seq
  )
  UPDATE messages m
  SET conversation_seq = r.max_seq + r.rn
  FROM ranked r
  WHERE m.id = r.id;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conv_seq_unique
    ON messages(conversation_id, conversation_seq)
    WHERE conversation_seq IS NOT NULL AND conversation_seq <> 0;

DROP TRIGGER IF EXISTS trg_messages_seq_guard ON messages;
CREATE TRIGGER trg_messages_seq_guard
    BEFORE INSERT OR DELETE ON messages
    FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_guard();
DROP TRIGGER IF EXISTS trg_messages_seq_guard_update ON messages;
CREATE TRIGGER trg_messages_seq_guard_update
    BEFORE UPDATE OF conversation_seq ON messages
    FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_guard();

INSERT INTO schema_migrations (version) VALUES (24)
ON CONFLICT (version) DO NOTHING;