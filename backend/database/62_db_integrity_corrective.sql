-- =============================================================================
-- 62_db_integrity_corrective.sql
--
-- Corrective integrity pass for every still-open-at-61 finding from the
-- 02-30 audit that is fixable in SQL alone. Prod is at 61 (filename ledger);
-- this file is append-only history, safe to re-run (every section is
-- idempotent or data-dependent-guarded). Runs BEFORE 63 (perf shard):
-- counters reconcile for reel likes lives in 63 by design; the likes
-- TRIGGER below is installed here so counts stay correct from deploy on.
--
-- COORDINATION (app shard, same release or counts/quota misbehave):
--   * SocialController.cc likeReelBlocking currently increments/decrements
--     reels.likes_count itself (the +/-1 UPDATEs keyed off the reel_likes
--     CTE). With the trigger installed in section 8 that becomes a double
--     increment. The app increments MUST be removed in the same deploy.
--   * MediaController calls reserve_upload_bytes(uid, bytes) with the OLD
--     2-arg shape and compares the returned total to UPLOAD_DAILY_QUOTA_MB
--     afterwards (post-check race, section 14). The new 3-arg overload
--     (cap as 3rd arg, default -1 = legacy unlimited) is drop-in compatible
--     for 2-arg callers; the app must pass the cap and map SQLSTATE 53400
--     to 429 to fully close the race. Until then fail-closed behaviour is
--     unchanged for existing callers.
--   * Messages with idempotency_key='' get no dedup (section 4 note): the
--     client must always send a key; that is app-side.
--
-- Patterns deliberately copied from in-repo precedents: \gexec concurrent
-- builds (47), v2-build-then-swap in DO (53), dedup-keep-earliest/newest
-- before uniques (53), NOT VALID -> fix -> VALIDATE (30/36),
-- indisvalid verification + ledger inserts (56/61).
-- No global transaction: CREATE/DROP INDEX CONCURRENTLY cannot run in one.
-- =============================================================================

-- ---------------------------------------------------------------------------
-- 1. C-1: subscriptions.paypal_order_id was never unique (17 created a plain
--    index). One PayPal order could activate subscriptions for DIFFERENT
--    users. Dedup per order: keep the best row (active first, then pending,
--    then earliest created_at/id); loser active/pending rows are cancelled
--    (status enum verified in 36: pending/active/cancelled/expired) and
--    detached (paypal_order_id=NULL); already-cancelled/expired losers are
--    merely detached so history is preserved.
-- ---------------------------------------------------------------------------
UPDATE subscriptions s
   SET status = CASE WHEN s.status IN ('active','pending') THEN 'cancelled' ELSE s.status END,
       paypal_order_id = NULL
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY paypal_order_id
                   ORDER BY CASE status WHEN 'active' THEN 0 WHEN 'pending' THEN 1 ELSE 2 END,
                            created_at ASC, id ASC
               ) AS rn
          FROM subscriptions
         WHERE paypal_order_id IS NOT NULL
       ) r
 WHERE s.id = r.id AND r.rn > 1;

-- Rebuild our arbiter name if a previous partial run left it invalid.
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_subscriptions_paypal_order'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_subscriptions_paypal_order' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_subscriptions_paypal_order ON subscriptions(paypal_order_id) WHERE paypal_order_id IS NOT NULL'
 WHERE NOT EXISTS (SELECT 1 FROM pg_index i
                    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                   WHERE i.indrelid = 'subscriptions'::regclass AND i.indisunique AND i.indnatts = 1
                     AND a.attname = 'paypal_order_id')
   AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'ux_subscriptions_paypal_order');
\gexec

-- ---------------------------------------------------------------------------
-- 2. C-2 (dedup half): payments duplicate paypal_order_id rows. Baseline
--    inline UNIQUEs (schema.sql) prevent these on fresh DBs, but legacy DBs
--    without them may carry duplicate 'completed' captures for one order
--    (30 only warned). Keep the earliest completed row per order (else the
--    earliest row), detach losers (paypal_order_id=NULL, row preserved for
--    audit). Same treatment for paypal_event_id webhook replays (47 pair).
--    Then (re)ensure single-column partial uniques correctly (indnatts=1).
--    Runs before 63; 47's conditional creates remain valid afterwards.
-- ---------------------------------------------------------------------------
UPDATE payments p
   SET paypal_order_id = NULL
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY paypal_order_id
                   ORDER BY CASE status WHEN 'completed' THEN 0 ELSE 1 END,
                            created_at ASC, id ASC
               ) AS rn
          FROM payments
         WHERE paypal_order_id IS NOT NULL
       ) r
 WHERE p.id = r.id AND r.rn > 1;

UPDATE payments p
   SET paypal_event_id = NULL
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY paypal_event_id
                   ORDER BY created_at ASC, id ASC
               ) AS rn
          FROM payments
         WHERE paypal_event_id IS NOT NULL
       ) r
 WHERE p.id = r.id AND r.rn > 1;

SELECT 'DROP INDEX CONCURRENTLY IF EXISTS payments_paypal_order_id_ux'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'payments_paypal_order_id_ux' AND NOT i.indisvalid);
\gexec
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS payments_paypal_event_id_ux'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'payments_paypal_event_id_ux' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS payments_paypal_order_id_ux ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL'
 WHERE NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payments_paypal_order_id_key')
   AND NOT EXISTS (SELECT 1 FROM pg_index i
                    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                   WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND i.indnatts = 1
                     AND a.attname = 'paypal_order_id')
   AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'payments_paypal_order_id_ux');
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS payments_paypal_event_id_ux ON payments(paypal_event_id) WHERE paypal_event_id IS NOT NULL'
 WHERE NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payments_paypal_event_id_key')
   AND NOT EXISTS (SELECT 1 FROM pg_index i
                    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                   WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND i.indnatts = 1
                     AND a.attname = 'paypal_event_id')
   AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'payments_paypal_event_id_ux');
\gexec

-- ---------------------------------------------------------------------------
-- 3. C-11: merchants plain email UNIQUE (schema.sql:43 inline UNIQUE ->
--    constraint merchants_email_key) forbids a second phone-only merchant
--    with email='', defeating the partial CI unique (03/schema) that
--    explicitly allows ''. Drop the plain single-column UNIQUE constraint
--    on merchants(email) if present (name resolved by lookup, 56 pattern);
--    ux_merchants_email_ci (lower(email) WHERE email<>'') remains the arbiter.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT con.conname
          FROM pg_constraint con
          JOIN pg_attribute a
            ON a.attrelid = con.conrelid AND a.attnum = ANY (con.conkey)
         WHERE con.conrelid = 'merchants'::regclass
           AND con.contype = 'u'
           AND array_length(con.conkey, 1) = 1
           AND a.attname = 'email'
    LOOP
        EXECUTE format('ALTER TABLE merchants DROP CONSTRAINT %I', r.conname);
        RAISE NOTICE '62: dropped plain merchants email unique % (partial CI unique retained)', r.conname;
    END LOOP;
END $$;

-- ---------------------------------------------------------------------------
-- 4. C-4: messages idempotency. Dedup (conversation_id, sender_id,
--    idempotency_key) keeping the earliest conversation_seq (then timestamp,
--    id); later retry copies are deleted (53-style ranked DELETE). Then
--    rebuild the scoped unique if the existing index is missing/invalid
--    (27 left an invalid index wedged on any pre-existing duplicate).
--    NOTE: idempotency_key='' rows are excluded from the arbiter by design;
--    clients that omit the key get no dedup (app-side duty, shard G).
-- ---------------------------------------------------------------------------
DELETE FROM messages m
 USING (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY conversation_id, sender_id, idempotency_key
                   ORDER BY conversation_seq ASC, timestamp ASC, id ASC
               ) AS rn
          FROM messages
         WHERE idempotency_key <> ''
       ) r
 WHERE m.id = r.id AND r.rn > 1;

SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_messages_conversation_idempotency'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_messages_conversation_idempotency' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_messages_conversation_idempotency ON messages(conversation_id, sender_id, idempotency_key) WHERE idempotency_key <> '''''
 WHERE NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'ux_messages_conversation_idempotency' AND i.indisvalid AND i.indisunique);
\gexec

-- ---------------------------------------------------------------------------
-- 5. H-6: phone normalization. phone_normalized mirrors PhoneUtils.kt
--    normalizeMoroccanPhone exactly (app/src/main/java/com/example/core/
--    util/PhoneUtils.kt:7-20): strip [\s\-()], +212 passthrough, 00212 -> +212,
--    bare 212 (len 12-13) -> +212.., 06/07 len-10 -> +212 + rest, bare
--    6/7 len-9 -> +212..; anything else returned cleaned-but-unchanged.
--    GENERATED STORED so it can never drift from phone. Dedup groups keep
--    the earliest account (created_at, id); losers get phone='' (both the
--    old plain/btrim unique and the new normalized unique then ignore them).
--    STORED generation rewrites merchants once under ACCESS EXCLUSIVE;
--    merchants is a small table vs products/reels.
-- ---------------------------------------------------------------------------
ALTER TABLE merchants
    ADD COLUMN IF NOT EXISTS phone_normalized TEXT GENERATED ALWAYS AS (
        CASE
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') = '' THEN ''
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '+212%' THEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '00212%' THEN '+' || substr(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g'), 3)
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '212%' AND length(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')) BETWEEN 12 AND 13 THEN '+' || regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
            WHEN (regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '06%' OR regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '07%') AND length(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')) = 10 THEN '+212' || substr(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g'), 2)
            WHEN length(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')) = 9 AND (regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '6%' OR regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '7%') THEN '+212' || regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
            ELSE regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
        END
    ) STORED;

UPDATE merchants m
   SET phone = ''
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY phone_normalized
                   ORDER BY created_at ASC, id ASC
               ) AS rn
          FROM merchants
         WHERE phone_normalized <> ''
       ) r
 WHERE m.id = r.id AND r.rn > 1;

SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_merchants_phone_normalized'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_merchants_phone_normalized' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_merchants_phone_normalized ON merchants(phone_normalized) WHERE phone_normalized <> '''''
 WHERE NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'ux_merchants_phone_normalized' AND i.indisvalid AND i.indisunique);
\gexec

-- ---------------------------------------------------------------------------
-- 6. C-8 (CHECK half): clamp negative counters to 0 first (data-dependent),
--    then NOT VALID -> VALIDATE. Views: written app-side atomically
--    (ReelController/main.cc LEAST-capped increments) so no DB trigger is
--    possible or needed; the CHECK + clamp is the DB-side guard.
-- ---------------------------------------------------------------------------
BEGIN;

UPDATE merchants
   SET followers_count = GREATEST(COALESCE(followers_count, 0), 0),
       products_count  = GREATEST(COALESCE(products_count, 0), 0),
       reels_count     = GREATEST(COALESCE(reels_count, 0), 0)
 WHERE COALESCE(followers_count, 0) < 0 OR COALESCE(products_count, 0) < 0 OR COALESCE(reels_count, 0) < 0;

UPDATE reels
   SET views_count    = GREATEST(COALESCE(views_count, 0), 0),
       likes_count    = GREATEST(COALESCE(likes_count, 0), 0),
       comments_count = GREATEST(COALESCE(comments_count, 0), 0)
 WHERE COALESCE(views_count, 0) < 0 OR COALESCE(likes_count, 0) < 0 OR COALESCE(comments_count, 0) < 0;

UPDATE products
   SET likes = GREATEST(COALESCE(likes, 0), 0)
 WHERE COALESCE(likes, 0) < 0;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_merchants_counters_non_negative') THEN
        ALTER TABLE merchants ADD CONSTRAINT chk_merchants_counters_non_negative
            CHECK (followers_count >= 0 AND products_count >= 0 AND reels_count >= 0) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_counters_non_negative') THEN
        ALTER TABLE reels ADD CONSTRAINT chk_reels_counters_non_negative
            CHECK (views_count >= 0 AND likes_count >= 0 AND comments_count >= 0) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_products_likes_non_negative') THEN
        ALTER TABLE products ADD CONSTRAINT chk_products_likes_non_negative
            CHECK (likes >= 0) NOT VALID;
    END IF;
    ALTER TABLE merchants VALIDATE CONSTRAINT chk_merchants_counters_non_negative;
    ALTER TABLE reels VALIDATE CONSTRAINT chk_reels_counters_non_negative;
    ALTER TABLE products VALIDATE CONSTRAINT chk_products_likes_non_negative;
END $$;

COMMIT;

-- ---------------------------------------------------------------------------
-- 7. C-10 (part 1): composite-FK target. products(id) is PK-unique alone;
--    orders(product_id, merchant_id) needs a UNIQUE on exactly
--    (id, merchant_id). Build it concurrently (new name, 47 pattern).
-- ---------------------------------------------------------------------------
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_products_id_merchant'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_products_id_merchant' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_products_id_merchant ON products(id, merchant_id)'
 WHERE NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'ux_products_id_merchant');
\gexec

-- ---------------------------------------------------------------------------
-- 8. C-8 (likes trigger): DB becomes the single writer path for
--    reels.likes_count from reel_likes rows (mirrors 35 incremental fns,
--    plus UPDATE OF reel_id handling the 35 comments/followers triggers
--    lack). WARNING: SocialController must stop doing its own +/-1 in the
--    same deploy (see header coordination) or counts double. Existing
--    drifted likes_count values are reconciled by 63, not here.
-- ---------------------------------------------------------------------------
BEGIN;

CREATE OR REPLACE FUNCTION sync_reel_likes_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE reels SET likes_count = likes_count + 1 WHERE id = NEW.reel_id;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE reels SET likes_count = GREATEST(likes_count - 1, 0) WHERE id = OLD.reel_id;
    ELSE
        IF OLD.reel_id IS DISTINCT FROM NEW.reel_id THEN
            UPDATE reels SET likes_count = GREATEST(likes_count - 1, 0) WHERE id = OLD.reel_id;
            UPDATE reels SET likes_count = likes_count + 1 WHERE id = NEW.reel_id;
        END IF;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_sync_reel_likes_count ON reel_likes;
CREATE TRIGGER trg_sync_reel_likes_count
    AFTER INSERT OR DELETE OR UPDATE OF reel_id ON reel_likes
    FOR EACH ROW EXECUTE FUNCTION sync_reel_likes_count();

COMMIT;

-- ---------------------------------------------------------------------------
-- 9. C-10 (part 2): orders arithmetic + identity integrity.
--    Pre-fixes (autocommit, before any VALIDATE):
--      a) total_price := unit_price*quantity for non-cancelled rows whose
--         total disagrees (cancelled rows keep history; the CHECK exempts
--         them for exactly this reason).
--      b) merchant_id := products.merchant_id where the order's merchant
--         disagrees with the product's owning merchant (product is the
--         source of truth for the seller; makes the composite FK hold).
--    Then one BEGIN block swaps buyer/merchant FKs to ON DELETE RESTRICT
--    (financial history must survive merchant deletion), adds the composite
--    FK and both CHECKs NOT VALID, and validates. The buyer<>merchant
--    VALIDATE is sub-block-guarded (30 pattern): pre-existing self-orders
--    cannot be auto-fixed without falsifying/deleting financial rows, so
--    they leave the constraint NOT VALID (still enforced for NEW writes)
--    with a WARNING; delete those rows and VALIDATE manually. Everything
--    else in the block validates or the whole block rolls back atomically.
--    idempotency_key='' staying un-deduped is the client's duty (unchanged).
-- ---------------------------------------------------------------------------
UPDATE orders o
   SET total_price = o.unit_price * o.quantity
  FROM orders x
 WHERE o.id = x.id
   AND x.status <> 'cancelled'
   AND x.total_price IS DISTINCT FROM x.unit_price * x.quantity;

UPDATE orders o
   SET merchant_id = p.merchant_id
  FROM products p
 WHERE p.id = o.product_id
   AND p.merchant_id <> o.merchant_id;

BEGIN;

DO $$
DECLARE
    r RECORD;
BEGIN
    -- Drop existing buyer/merchant FKs whatever their legacy names (56 pattern).
    FOR r IN
        SELECT con.conname
          FROM pg_constraint con
          JOIN pg_attribute a
            ON a.attrelid = con.conrelid AND a.attnum = ANY (con.conkey)
         WHERE con.conrelid = 'orders'::regclass
           AND con.contype = 'f'
           AND a.attname IN ('buyer_id', 'merchant_id')
    LOOP
        EXECUTE format('ALTER TABLE orders DROP CONSTRAINT %I', r.conname);
    END LOOP;
END $$;

ALTER TABLE orders
    ADD CONSTRAINT orders_buyer_id_restrict_fkey
    FOREIGN KEY (buyer_id) REFERENCES merchants(id) ON DELETE RESTRICT NOT VALID;
ALTER TABLE orders
    ADD CONSTRAINT orders_merchant_id_restrict_fkey
    FOREIGN KEY (merchant_id) REFERENCES merchants(id) ON DELETE RESTRICT NOT VALID;
ALTER TABLE orders
    ADD CONSTRAINT orders_product_merchant_fkey
    FOREIGN KEY (product_id, merchant_id) REFERENCES products(id, merchant_id) ON DELETE RESTRICT NOT VALID;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_orders_total_arithmetic') THEN
        ALTER TABLE orders ADD CONSTRAINT chk_orders_total_arithmetic
            CHECK (status = 'cancelled' OR total_price = unit_price * quantity) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_orders_buyer_not_seller') THEN
        ALTER TABLE orders ADD CONSTRAINT chk_orders_buyer_not_seller
            CHECK (buyer_id <> merchant_id) NOT VALID;
    END IF;
END $$;

ALTER TABLE orders VALIDATE CONSTRAINT orders_buyer_id_restrict_fkey;
ALTER TABLE orders VALIDATE CONSTRAINT orders_merchant_id_restrict_fkey;
ALTER TABLE orders VALIDATE CONSTRAINT orders_product_merchant_fkey;
ALTER TABLE orders VALIDATE CONSTRAINT chk_orders_total_arithmetic;

DO $$
BEGIN
    BEGIN
        ALTER TABLE orders VALIDATE CONSTRAINT chk_orders_buyer_not_seller;
    EXCEPTION WHEN check_violation THEN
        RAISE WARNING '62: chk_orders_buyer_not_seller left NOT VALID (legacy self-orders exist; delete them, then VALIDATE manually)';
    END;
END $$;

COMMIT;

-- ---------------------------------------------------------------------------
-- 10. H-5: one live verification/reset code per user. Mark every code but
--     the newest (per user, used_at IS NULL) as used FIRST (the partial
--     unique predicate is used_at IS NULL, so expired-but-unused rows must
--     also be retired or the build fails), then partial uniques.
--     Columns verified identical in both tables (02:86-101).
-- ---------------------------------------------------------------------------
UPDATE email_verification_tokens t
   SET used_at = NOW()
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (PARTITION BY user_id ORDER BY created_at DESC, id DESC) AS rn
          FROM email_verification_tokens
         WHERE used_at IS NULL
       ) r
 WHERE t.id = r.id AND r.rn > 1;

UPDATE password_reset_tokens t
   SET used_at = NOW()
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (PARTITION BY user_id ORDER BY created_at DESC, id DESC) AS rn
          FROM password_reset_tokens
         WHERE used_at IS NULL
       ) r
 WHERE t.id = r.id AND r.rn > 1;

SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_email_verification_one_live_user'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_email_verification_one_live_user' AND NOT i.indisvalid);
\gexec
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_password_reset_one_live_user'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_password_reset_one_live_user' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_email_verification_one_live_user ON email_verification_tokens(user_id) WHERE used_at IS NULL'
 WHERE NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'ux_email_verification_one_live_user' AND i.indisvalid AND i.indisunique);
\gexec

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_password_reset_one_live_user ON password_reset_tokens(user_id) WHERE used_at IS NULL'
 WHERE NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'ux_password_reset_one_live_user' AND i.indisvalid AND i.indisunique);
\gexec

-- ---------------------------------------------------------------------------
-- 11. H-10: calls self-call CHECK + ring expiry defaulting.
--     Trigger sets ring_expires_at = created_at + 60s whenever a ringing
--     call lacks one (INSERT, or UPDATE that returns it to ringing with a
--     null expiry). Self-call CHECK follows the guarded-validate pattern:
--     legacy self-calls cannot be auto-fixed; constraint is enforced for
--     new writes immediately (NOT VALID still applies to INSERT/UPDATE).
-- ---------------------------------------------------------------------------
BEGIN;

CREATE OR REPLACE FUNCTION set_call_ring_expires_at() RETURNS trigger AS $$
BEGIN
    IF NEW.status = 'ringing' AND NEW.ring_expires_at IS NULL THEN
        NEW.ring_expires_at := COALESCE(NEW.created_at, NOW()) + INTERVAL '60 seconds';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_calls_ring_expiry ON calls;
CREATE TRIGGER trg_calls_ring_expiry
    BEFORE INSERT OR UPDATE OF status, ring_expires_at ON calls
    FOR EACH ROW EXECUTE FUNCTION set_call_ring_expires_at();

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_calls_no_self_call') THEN
        ALTER TABLE calls ADD CONSTRAINT chk_calls_no_self_call
            CHECK (caller_id <> callee_id) NOT VALID;
    END IF;
    BEGIN
        ALTER TABLE calls VALIDATE CONSTRAINT chk_calls_no_self_call;
    EXCEPTION WHEN check_violation THEN
        RAISE WARNING '62: chk_calls_no_self_call left NOT VALID (legacy self-calls exist; delete them, then VALIDATE manually)';
    END;
END $$;

COMMIT;

-- ---------------------------------------------------------------------------
-- 12. H-17: media identity arbiter rebuilt as a PARTIAL unique over alive
--     rows (53 v2-swap pattern, new key suffix to avoid clobbering the 53
--     live index mid-flight). First soft-delete later alive duplicates
--     (keep earliest created_at/id per the 53 identity key incl. object_key;
--     note bucket is not in the 53 key, preserved as-is). Then build
--     ux_media_assets_identity_v3 concurrently, swap only if v3 is valid:
--     drop old arbiter and rename v3 into its place inside one DO tx.
-- ---------------------------------------------------------------------------
UPDATE media_assets m
   SET deleted_at = NOW()
  FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY storage_kind, local_path, remote_public_id, ref_table, ref_id, object_key
                   ORDER BY created_at ASC, id ASC
               ) AS rn
          FROM media_assets
         WHERE deleted_at IS NULL
       ) r
 WHERE m.id = r.id AND r.rn > 1;

SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_media_assets_identity_v3'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_media_assets_identity_v3' AND NOT i.indisvalid);
\gexec

CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_media_assets_identity_v3
    ON media_assets(storage_kind, local_path, remote_public_id, ref_table, ref_id, object_key)
    WHERE deleted_at IS NULL;

DO $$
DECLARE
    v3_valid BOOLEAN;
BEGIN
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                      JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relname = 'ux_media_assets_identity_v3'), false)
      INTO v3_valid;
    IF NOT v3_valid THEN
        RAISE EXCEPTION '62: ux_media_assets_identity_v3 missing or invalid; old arbiter left in place';
    END IF;
    DROP INDEX IF EXISTS public.ux_media_assets_identity;
    ALTER INDEX public.ux_media_assets_identity_v3 RENAME TO ux_media_assets_identity;
END $$;

-- ---------------------------------------------------------------------------
-- 13. H-18: auth identities case-insensitive subject. Dedup
--     (provider, lower(provider_subject)) keeping earliest created_at/id,
--     build the expression unique concurrently FIRST (both arbiters live
--     during the build), then drop the old plain unique constraint only if
--     the new index is valid (53 swap logic). Old constraint resolved by
--     column lookup (contype 'u', exactly provider+provider_subject).
-- ---------------------------------------------------------------------------
DELETE FROM auth_identities a
 USING (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY provider, lower(provider_subject)
                   ORDER BY created_at ASC, id ASC
               ) AS rn
          FROM auth_identities
       ) r
 WHERE a.id = r.id AND r.rn > 1;

SELECT 'DROP INDEX CONCURRENTLY IF EXISTS ux_auth_identities_provider_subject_ci'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'ux_auth_identities_provider_subject_ci' AND NOT i.indisvalid);
\gexec

CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_auth_identities_provider_subject_ci
    ON auth_identities(provider, lower(provider_subject));

DO $$
DECLARE
    v_valid BOOLEAN;
    r RECORD;
BEGIN
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                      JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relname = 'ux_auth_identities_provider_subject_ci'), false)
      INTO v_valid;
    IF NOT v_valid THEN
        RAISE EXCEPTION '62: ux_auth_identities_provider_subject_ci missing or invalid; old unique left in place';
    END IF;
    FOR r IN
        SELECT con.conname
          FROM pg_constraint con
          JOIN pg_attribute a
            ON a.attrelid = con.conrelid AND a.attnum = ANY (con.conkey)
         WHERE con.conrelid = 'auth_identities'::regclass
           AND con.contype = 'u'
           AND array_length(con.conkey, 1) = 2
           AND a.attname IN ('provider', 'provider_subject')
        GROUP BY con.conname
       HAVING count(*) = 2
    LOOP
        EXECUTE format('ALTER TABLE auth_identities DROP CONSTRAINT %I', r.conname);
        RAISE NOTICE '62: dropped plain auth identity unique % (CI expression unique retained)', r.conname;
    END LOOP;
END $$;

-- ---------------------------------------------------------------------------
-- 14. M-4: reserve_upload_bytes becomes cap-enforcing AND atomic.
--     Verified callers: MediaController.cc (13 call sites, all 2-arg:
--     reserve_upload_bytes($1,$2::bigint), post-checks the returned total
--     against UPLOAD_DAILY_QUOTA_MB itself). The old 2-arg overload is
--     DROPPED and replaced by (text, bigint, bigint DEFAULT -1): 2-arg
--     calls keep working with legacy unlimited semantics, but the increment
--     is now a single conditional UPDATE..WHERE, so when the app passes
--     the cap as arg 3 the check-and-reserve is race-free (concurrent
--     uploads cannot both squeeze past the cap; the loser gets SQLSTATE
--     53400 'quota_exceeded' and NO bytes are reserved). First-row insert
--     over cap is rejected by the pre-check. Default -1 preserves the
--     current app contract until the app passes its env cap (header note).
-- ---------------------------------------------------------------------------
BEGIN;

DROP FUNCTION IF EXISTS reserve_upload_bytes(TEXT, BIGINT);

CREATE OR REPLACE FUNCTION reserve_upload_bytes(p_user TEXT, p_bytes BIGINT, p_max_bytes BIGINT DEFAULT -1)
RETURNS BIGINT AS $$
DECLARE
    v_total BIGINT;
    v_day DATE := (NOW() AT TIME ZONE 'UTC')::date;
    v_add BIGINT := GREATEST(COALESCE(p_bytes, 0), 0);
BEGIN
    IF p_max_bytes IS NOT NULL AND p_max_bytes >= 0 AND v_add > p_max_bytes THEN
        RAISE EXCEPTION 'quota_exceeded: single upload exceeds daily cap' USING ERRCODE = '53400';
    END IF;
    INSERT INTO user_upload_bytes(user_id, day, bytes)
    VALUES (p_user, v_day, v_add)
    ON CONFLICT (user_id) DO UPDATE SET
        bytes = CASE WHEN user_upload_bytes.day = v_day
                     THEN user_upload_bytes.bytes + v_add
                     ELSE v_add END,
        day = v_day,
        updated_at = NOW()
    WHERE p_max_bytes IS NULL OR p_max_bytes < 0
       OR (CASE WHEN user_upload_bytes.day = v_day
                THEN user_upload_bytes.bytes + v_add
                ELSE v_add END) <= p_max_bytes
    RETURNING bytes INTO v_total;
    IF v_total IS NULL THEN
        RAISE EXCEPTION 'quota_exceeded: daily upload cap reached' USING ERRCODE = '53400';
    END IF;
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;

COMMIT;

-- ---------------------------------------------------------------------------
-- 15. M-10 safe subset (data-dependent pre-fixes, then NOT VALID->VALIDATE):
--     a) products.rating range: out-of-range/NaN ratings -> 0 (52/61
--        precedent: unrated is 0, never fabricated).
--     b) products.latitude/longitude ranges (columns verified in schema.sql,
--        guarded by information_schema so a leaner baseline skips cleanly):
--        out-of-range/NaN -> 0 (0,0 already means "no location" in schema).
--     c) products.quantity>=0: exists since 02 (chk_quantity_non_negative);
--        re-asserted ONLY if missing, and clamped first if so.
--     d) messages.duration_seconds/file_size bounds: clamp to the schema
--        bounds ([0,86400] / [0,16777216]) then CHECK. (Columns added by the
--        03 path carry no checks on legacy DBs.)
--     e) messages.product_json object-only: '' sentinel stays; non-object
--        text -> ''. Pre-fix is exception-safe: rows not starting with '{'
--        are cleared by regex, the remainder are cast row-by-row in a DO
--        loop with per-row exception handling (25 quarantine pattern) and
--        cleared on cast failure or non-object jsonb_typeof. The CHECK
--        itself then casts safely for validated rows; a NEW invalid row is
--        rejected by the cast error (fail-closed, acceptable).
-- ---------------------------------------------------------------------------
BEGIN;

UPDATE products
   SET rating = 0
 WHERE rating < 0 OR rating > 5 OR rating::text = 'NaN';

UPDATE messages
   SET duration_seconds = LEAST(GREATEST(COALESCE(duration_seconds, 0), 0), 86400),
       file_size = LEAST(GREATEST(COALESCE(file_size, 0), 0), 16777216)
 WHERE COALESCE(duration_seconds, 0) NOT BETWEEN 0 AND 86400
    OR COALESCE(file_size, 0) NOT BETWEEN 0 AND 16777216;

DO $$
DECLARE
    r RECORD;
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'products' AND column_name = 'latitude')
       AND EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'products' AND column_name = 'longitude') THEN
        UPDATE products
           SET latitude = 0
         WHERE latitude::text = 'NaN' OR latitude < -90 OR latitude > 90;
        UPDATE products
           SET longitude = 0
         WHERE longitude::text = 'NaN' OR longitude < -180 OR longitude > 180;
        IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_products_lat_lng_range') THEN
            ALTER TABLE products ADD CONSTRAINT chk_products_lat_lng_range
                CHECK (latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180) NOT VALID;
        END IF;
        ALTER TABLE products VALIDATE CONSTRAINT chk_products_lat_lng_range;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_quantity_non_negative') THEN
        UPDATE products SET quantity = 0 WHERE quantity < 0;
        ALTER TABLE products ADD CONSTRAINT chk_quantity_non_negative
            CHECK (quantity >= 0) NOT VALID;
        ALTER TABLE products VALIDATE CONSTRAINT chk_quantity_non_negative;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_products_rating_range') THEN
        ALTER TABLE products ADD CONSTRAINT chk_products_rating_range
            CHECK (rating >= 0 AND rating <= 5) NOT VALID;
    END IF;
    ALTER TABLE products VALIDATE CONSTRAINT chk_products_rating_range;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_messages_duration_bounds') THEN
        ALTER TABLE messages ADD CONSTRAINT chk_messages_duration_bounds
            CHECK (duration_seconds BETWEEN 0 AND 86400) NOT VALID;
    END IF;
    ALTER TABLE messages VALIDATE CONSTRAINT chk_messages_duration_bounds;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_messages_file_size_bounds') THEN
        ALTER TABLE messages ADD CONSTRAINT chk_messages_file_size_bounds
            CHECK (file_size BETWEEN 0 AND 16777216) NOT VALID;
    END IF;
    ALTER TABLE messages VALIDATE CONSTRAINT chk_messages_file_size_bounds;
END $$;

-- product_json pre-fix (own sub-blocks; exception per row, 25 pattern).
UPDATE messages
   SET product_json = ''
 WHERE product_json <> '' AND product_json !~ '^\s*\{';

DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT id, product_json FROM messages WHERE product_json <> ''
    LOOP
        BEGIN
            IF jsonb_typeof(r.product_json::jsonb) <> 'object' THEN
                UPDATE messages SET product_json = '' WHERE id = r.id;
            END IF;
        EXCEPTION WHEN OTHERS THEN
            UPDATE messages SET product_json = '' WHERE id = r.id;
        END;
    END LOOP;
END $$;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_messages_product_json_object') THEN
        ALTER TABLE messages ADD CONSTRAINT chk_messages_product_json_object
            CHECK (product_json = '' OR jsonb_typeof(product_json::jsonb) = 'object') NOT VALID;
    END IF;
    ALTER TABLE messages VALIDATE CONSTRAINT chk_messages_product_json_object;
END $$;

COMMIT;

-- ---------------------------------------------------------------------------
-- 16. Ledger + verification (56/61 pattern). migration_ledger is the
--     filename ledger owned by migrate-prod.sh (its apply() inserts the
--     filename after a successful run); the guarded insert here mirrors
--     rollback-05's dual-ledger handling and is ON CONFLICT-safe if the
--     runner inserts again. Verification raises on any missing/invalid
--     arbiter index or unvalidated constraint EXCEPT the two guarded
--     legacy-row cases (chk_orders_buyer_not_seller, chk_calls_no_self_call),
--     which warn instead (see sections 9/11).
-- ---------------------------------------------------------------------------
BEGIN;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (62)
ON CONFLICT (version) DO NOTHING;

CREATE TABLE IF NOT EXISTS migration_ledger (
    filename TEXT PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO migration_ledger (filename) VALUES ('62_db_integrity_corrective.sql')
ON CONFLICT (filename) DO NOTHING;

DO $$
DECLARE
    r RECORD;
    v_missing TEXT := '';
BEGIN
    FOR r IN
        SELECT unnest(ARRAY[
            'ux_subscriptions_paypal_order',
            'ux_messages_conversation_idempotency',
            'ux_merchants_phone_normalized',
            'ux_products_id_merchant',
            'ux_email_verification_one_live_user',
            'ux_password_reset_one_live_user',
            'ux_media_assets_identity',
            'ux_auth_identities_provider_subject_ci'
        ]) AS idx
    LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_class c
              JOIN pg_index i ON i.indexrelid = c.oid
             WHERE c.relname = r.idx AND i.indisvalid AND i.indisunique
        ) THEN
            v_missing := v_missing || r.idx || ' ';
        END IF;
    END LOOP;

    -- payments arbiters: any valid single-col unique (constraint or index).
    IF NOT EXISTS (SELECT 1 FROM pg_index i
                    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                   WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND i.indisvalid
                     AND i.indnatts = 1 AND a.attname = 'paypal_order_id') THEN
        v_missing := v_missing || 'payments(paypal_order_id) unique ';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_index i
                    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                   WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND i.indisvalid
                     AND i.indnatts = 1 AND a.attname = 'paypal_event_id') THEN
        v_missing := v_missing || 'payments(paypal_event_id) unique ';
    END IF;

    -- Hard-fail constraints.
    FOR r IN
        SELECT unnest(ARRAY[
            'chk_merchants_counters_non_negative',
            'chk_reels_counters_non_negative',
            'chk_products_likes_non_negative',
            'chk_products_rating_range',
            'chk_orders_total_arithmetic',
            'orders_buyer_id_restrict_fkey',
            'orders_merchant_id_restrict_fkey',
            'orders_product_merchant_fkey',
            'chk_messages_duration_bounds',
            'chk_messages_file_size_bounds',
            'chk_messages_product_json_object'
        ]) AS con
    LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = r.con AND convalidated) THEN
            v_missing := v_missing || r.con || ' ';
        END IF;
    END LOOP;

    -- Guarded constraints: warn (legacy rows) instead of failing the chain.
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_orders_buyer_not_seller' AND NOT convalidated) THEN
        RAISE WARNING '62: chk_orders_buyer_not_seller still NOT VALID (legacy self-orders; see section 9)';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_calls_no_self_call' AND NOT convalidated) THEN
        RAISE WARNING '62: chk_calls_no_self_call still NOT VALID (legacy self-calls; see section 11)';
    END IF;

    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'products' AND column_name = 'latitude')
       AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_products_lat_lng_range' AND convalidated) THEN
        v_missing := v_missing || 'chk_products_lat_lng_range ';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'merchants' AND column_name = 'phone_normalized') THEN
        v_missing := v_missing || 'merchants.phone_normalized ';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname = 'trg_sync_reel_likes_count' AND NOT tgisinternal) THEN
        v_missing := v_missing || 'trg_sync_reel_likes_count ';
    END IF;

    IF v_missing <> '' THEN
        RAISE EXCEPTION '62_db_integrity_corrective: missing/invalid/not-validated: %', v_missing;
    END IF;
    RAISE NOTICE '62_db_integrity_corrective: all arbiters valid, constraints validated (guarded self-row checks may warn above)';
END $$;

COMMIT;
