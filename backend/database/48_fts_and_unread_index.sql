BEGIN;

CREATE OR REPLACE FUNCTION products_search_trigger() RETURNS trigger AS $$
BEGIN
  NEW.search_vector := to_tsvector('simple', COALESCE(NEW.title,'') || ' ' || COALESCE(NEW.description,'') || ' ' || COALESCE(NEW.category,''));
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_products_search ON products;
CREATE TRIGGER trg_products_search
  BEFORE INSERT OR UPDATE OF title, description, category ON products
  FOR EACH ROW EXECUTE FUNCTION products_search_trigger();

INSERT INTO schema_migrations (version) VALUES (48)
ON CONFLICT (version) DO NOTHING;

COMMIT;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_messages_unread
    ON messages(conversation_id, conversation_seq)
    INCLUDE (sender_id)
    WHERE sender_id IS NOT NULL;
