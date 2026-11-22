-- 46: product images + conversation sequence hardening.
--
-- 1) products.images_uris_json used to be backfilled ONCE by migration 18.
--    Any product inserted/updated afterwards kept an empty JSON array, so the
--    JSON-based feed returned products with no images. Keep both columns in
--    sync on every write and repair existing rows.
-- 2) conversations.last_seq was recalculated by a BEFORE DELETE trigger, so
--    the row being deleted was still counted and last_seq stayed too high.
--    Recalculate in an AFTER DELETE trigger instead.

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE OR REPLACE FUNCTION sync_product_images_json() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- An explicit JSON payload with an empty CSV column is legitimate.
        IF COALESCE(NEW.images_uris, '') <> '' THEN
            NEW.images_uris_json := COALESCE((
                SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
                  FROM unnest(string_to_array(NEW.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
                 WHERE btrim(t.u) <> ''
            ), '[]'::jsonb);
        END IF;
    ELSIF NEW.images_uris IS DISTINCT FROM OLD.images_uris THEN
        NEW.images_uris_json := COALESCE((
            SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
              FROM unnest(string_to_array(COALESCE(NEW.images_uris, ''), ',')) WITH ORDINALITY AS t(u, ord)
             WHERE btrim(t.u) <> ''
        ), '[]'::jsonb);
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_products_images_json_sync ON products;
CREATE TRIGGER trg_products_images_json_sync
    BEFORE INSERT OR UPDATE OF images_uris ON products
    FOR EACH ROW EXECUTE FUNCTION sync_product_images_json();

UPDATE products p
   SET images_uris_json = COALESCE((
        SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
          FROM unnest(string_to_array(p.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
         WHERE btrim(t.u) <> ''
   ), '[]'::jsonb)
 WHERE COALESCE(p.images_uris, '') <> ''
   AND COALESCE(p.images_uris_json, '[]'::jsonb) = '[]'::jsonb;

-- Sequence validation on writes (kept separate from the delete path).
CREATE OR REPLACE FUNCTION conversations_last_seq_validate() RETURNS trigger AS $$
BEGIN
    IF NEW.conversation_seq IS NULL OR NEW.conversation_seq <= 0 THEN
        RAISE EXCEPTION 'messages.conversation_seq must be a positive sequence value';
    END IF;
    IF NEW.conversation_seq > COALESCE((SELECT c.last_seq FROM conversations c WHERE c.id = NEW.conversation_id), 0) + 1000000 THEN
        RAISE EXCEPTION 'messages.conversation_seq % is implausible for conversation %', NEW.conversation_seq, NEW.conversation_id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION conversations_last_seq_after_delete() RETURNS trigger AS $$
BEGIN
    UPDATE conversations c
       SET last_seq = COALESCE((
             SELECT max(m.conversation_seq) FROM messages m WHERE m.conversation_id = OLD.conversation_id
       ), 0)
     WHERE c.id = OLD.conversation_id;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_messages_seq_guard ON messages;
DROP TRIGGER IF EXISTS trg_messages_seq_guard_update ON messages;
DROP TRIGGER IF EXISTS trg_messages_seq_recalc_after_delete ON messages;
CREATE TRIGGER trg_messages_seq_guard
    BEFORE INSERT ON messages
    FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_validate();
CREATE TRIGGER trg_messages_seq_guard_update
    BEFORE UPDATE OF conversation_seq ON messages
    FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_validate();
CREATE TRIGGER trg_messages_seq_recalc_after_delete
    AFTER DELETE ON messages
    FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_after_delete();

INSERT INTO schema_migrations (version) VALUES (46)
ON CONFLICT (version) DO NOTHING;
