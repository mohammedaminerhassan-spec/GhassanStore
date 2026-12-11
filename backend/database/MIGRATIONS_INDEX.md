# Migration chain index (02–64)

> **DO NOT rename, delete, or reorder any file in this directory.**
> The production runner (`migrate-prod.sh`) records applied files **by filename**
> in `migration_ledger` / `schema_migrations`. Renaming a file makes the runner
> treat it as never-applied (or wedges the chain). "Superseded" below means the
> *objects* a file created were later dropped/replaced — the file itself is
> still required in the chain for fresh installs, in numeric order.
> `schema.sql` is a fossil baseline snapshot (pre-creates some objects so very
> old chains boot); it is not the source of truth — this chain is.

Status key: **LIVE** = objects still in force · **PARTIAL** = partly superseded ·
**HISTORICAL** = fully superseded, kept only for chain order.

| File | Purpose | Status |
|---|---|---|
| `02_hardening.sql` | Self-follow/self-conversation/price CHECKs, `auth_identities`, email/reset token tables, `conversation_reads`, `analytics_events`, trigram | LIVE (foundations) |
| `03_audit_hardening.sql` | `push_tokens` reshape, calls CHECKs, `ux_merchants_email_ci`, duplicate payments amount CHECK (dropped in 61) | PARTIAL |
| `04_repair.sql` | Comment-length + call-duration CHECKs, zero-arg cleanup fn + `v_products_full` (both dropped later: 56/61 and 31) | HISTORICAL |
| `05_orders.sql` | `orders` table + idempotency unique — born DOUBLE money, integrity completed in 62 | LIVE |
| `06_cleanup.sql` | Drops `push_devices`, pair-unique expressions, conversation merge (read-state merged un-offset — one-shot historical damage) | HISTORICAL |
| `07_media_quota.sql` | `user_upload_bytes` + reserve/release fns (cap enforcement added in 62 §14) | LIVE |
| `08_money_type.sql` | Money columns → `NUMERIC(12,2)` (guarded; legacy `subscriptions.price` orphaned, never dropped) | LIVE |
| `09_comment_images.sql` | `comments.image_url` + `(reel_id,timestamp)` index (tiebreak completed in 63) | LIVE |
| `10_architecture_fixes.sql` | `firebase` provider widening, `sync_product_merchant_name` trigger | LIVE |
| `11_analytics_dashboard.sql` | Analytics time indexes (mostly dropped as duplicates in 34) | HISTORICAL |
| `12_backend_p0_indexes.sql` | Early index batch (several dropped in 34/50) | PARTIAL |
| `13_refresh_family.sql` | `refresh_tokens.family_id/used_at/replaced_by` (used_at/replaced_by dropped in 56; arbiter completed in 53) | PARTIAL |
| `14_fts_backfill.sql` | FTS backfill for baseline `search_vector` trigger (trigger restricted in 48) | LIVE |
| `15_reels_feed.sql` | First feed indexes (replaced by 33/39/40; dropped in 34) | HISTORICAL |
| `16_denormalized_counters.sql` | Counter triggers (recompute form) + reconcile (cursor bug — replaced in 35) | HISTORICAL |
| `17_chat_order_payment_hardening.sql` | Order buyer/merchant cursors (still exact), `subscriptions.paypal_order_id` non-unique index (**fixed in 62**) | PARTIAL |
| `18_media_assets.sql` | `media_assets` table + identity unique + cascade triggers (cascade AFTER→BEFORE fixed in 47; identity → partial v3 in 62) | LIVE |
| `19_refresh_reuse_family.sql` | `refresh_token_reuse.family_id` | LIVE |
| `20_merchants_phone_unique.sql` | Exact-string phone unique (normalized unique added in 62) | PARTIAL |
| `21_performance_and_correctness.sql` | Likes rank indexes (dropped 57), `analytics_events_daily` (dropped 31), incremental counter triggers (superseded by 35) | HISTORICAL |
| `22_p1_fixes.sql` | `calls.ring_expires_at` (app-maintained; trigger default added in 62), `reels.moderation_status` DEFAULT `'approved'` | LIVE |
| `23_p1_product_moderation.sql` | `products.is_visible` + `moderation_status` | LIVE |
| `24_conversation_seq_backfill.sql` | Conversation seq allocation + unique (`ux_messages_conv_seq_unique` still live; delete-recalc fixed in 63) | LIVE |
| `25_notifications_jsonb_safety.sql` | `metadata_json` TEXT→JSONB + quarantine (quarantine dropped in 56) | LIVE |
| `26_maintenance_jobs.sql` | `maintenance_jobs` framework (dispatcher scheduled by app loops; pg_cron entry removed in 61) | LIVE |
| `27_messages_idempotency_scope.sql` | Scoped messages idempotency unique (rebuilt/verified in 62) | LIVE |
| `28_messages_idempotency_drop_global.sql` | Drops legacy global idempotency unique | LIVE |
| `29_subscription_expiry.sql` | `expire_stale_subscriptions()` sweep; `has_subscription` flag is app-maintained | LIVE |
| `30_payments_refund_integrity.sql` | `chk_payments_status` (force-validated in 61); duplicate PayPal orders only warned (deduped in 62) | PARTIAL |
| `31_drop_dead_objects.sql` | Drops `v_products_full`, `ai_cache`, `chat_history`, `analytics_events_daily` | LIVE |
| `32_missing_indexes.sql` | Index batch with indisvalid verification pattern | LIVE |
| `33_public_feed_covering_index.sql` | Public feed covering indexes (reels one dropped in 63; products INCLUDE trimmed in 63) | PARTIAL |
| `34_drop_duplicate_indexes.sql` | Duplicate-index purge | LIVE |
| `35_denormalized_counters.sql` | Incremental counter functions (TG_OP branches hardened in 63) | LIVE |
| `36_constraints_hardening.sql` | Enum CHECKs NOT VALID (validated in 61), one-active-subscription unique (deduped in 63) | LIVE |
| `37_query_shaping_indexes.sql` | Merchant cursor + pending-review indexes (owner cursor replaced by non-partial in 63) | PARTIAL |
| `38_object_storage.sql` | Media identity v2 (swap pattern proven in 53; partial v3 in 62) | PARTIAL |
| `39_public_feed_cursor.sql` | Public products cursor refinement | LIVE |
| `40_reels_feed_cursor.sql` | `idx_reels_public_feed_cursor` (exact moderation predicate — the surviving reels cursor) | LIVE |
| `41_drop_dead_delivery_tables.sql` | Drops `product_deliveries`, `delivery_companies` | LIVE |
| `42_reel_moderation_frames.sql` | Reel moderation frame storage | LIVE |
| `43_reel_moderation_publish_intent.sql` | Publish intent column — **guard reads legacy ledger**; migrate-prod now reverse-syncs ledgers before reruns | LIVE |
| `44_reel_moderation_claim_lease.sql` | Reel claim lease columns/indexes (rebuilt concurrently in 63) | LIVE |
| `45_durable_reel_view_batches.sql` | Global reel-view batch sequence (index on it added in 64) | LIVE |
| `46_product_images_and_seq_hardening.sql` | Images JSON sync trigger (widened in 63) + seq AFTER-DELETE recalc (GREATEST guard in 63) | LIVE |
| `47_index_and_integrity_safety.sql` | Payments PayPal uniques (conditional; arbiter guard corrected in 63), media cascade BEFORE DELETE | LIVE |
| `48_fts_and_unread_index.sql` | Messages unread index; FTS trigger limited to title/description/category | LIVE |
| `49_professional_mode.sql` | Store-info columns + merchants directory index (id tiebreak added in 63) | LIVE |
| `50_final_index_cleanup.sql` | Index cleanup (plain products-merchant index replaced in 63) | PARTIAL |
| `51_product_moderation_claim_lease.sql` | Product claim lease (rebuilt concurrently in 63) | LIVE |
| `52_rating_default_zero.sql` | Rating sweep to 0 (ratings feature has no writer — decision pending) | HISTORICAL |
| `53_audit_hardening.sql` | `ux_refresh_tokens_token_hash`, one-pending-subscription unique, media identity v2 swap | LIVE |
| `54_perf_indexes_cleanup.sql` | Category feed cursor index | LIVE |
| `55_platform_drop_duplicate_indexes.sql` | Duplicate-index purge | LIVE |
| `56_platform_drop_dead_columns.sql` | Drops dead columns/tables/functions (refresh tombstone leftovers, quarantine, `fcm_*`, …) | LIVE |
| `57_platform_drop_likes_indexes.sql` | Drops products likes indexes (**`products.likes` column kept, no writer** — owner decision pending) | LIVE |
| `58_catalog_sync_denormalized_merchant_fields.sql` | Phone/name/avatar denorm sync triggers + backfill | LIVE |
| `59_chat_drop_conversation_presence_columns.sql` | Drops `is_online`/`other_user_*` presence columns | LIVE |
| `60_identity_add_store_info_fields.sql` | `store_description/address/payment_info/response_time` | LIVE |
| `61_platform_corrective_cleanup.sql` | Force-validate named constraints, drop dead indexes, unschedule pg_cron, drop zero-arg cleanup | LIVE |
| `62_db_integrity_corrective.sql` | **Fix phase:** PayPal order uniques (dedup first), orders arithmetic/FK/RESTRICT, email-'' constraint drop, `phone_normalized` generated column + unique, counter ≥0 CHECKs, `reel_likes`→`likes_count` trigger, single-live-code token uniques, self-call CHECK + ring-expiry trigger, media identity partial v3, CI auth subjects, quota-cap reserve fn, rating/lat-lng/product_json CHECKs | LIVE — apply before new backend |
| `63_perf_counters_corrective.sql` | **Fix phase:** duplicate-index drops/rebuilds (v2 concurrent swaps), notifications/comments/stores indexes, `likes_count` reconcile, TG_OP-hardened counter fns, images trigger widen + stale backfill, seq GREATEST guard, concurrent lease-index rebuilds, active-subscription dedup | LIVE — after 62 |
| `64_comments_moderation_and_seq_index.sql` | **Fix phase:** `comments.moderation_status` + enum CHECK + pending queue index, `reels(views_last_batch_seq)` index | LIVE — after 63 |
| `rollback-05.sql` | Utility script (not a migration): recreates empty `orders` pre-05 shape; wrapped in BEGIN/COMMIT by fix phase | UTILITY |
| `schema.sql` | Fossil baseline snapshot for very old chains/fresh compose init — **not** authoritative, do not edit for new features | BASELINE |

## Deploy order (from 61 onward)

Migrations apply in numeric order via `migrate-prod.sh` (advisory flock +
`lock_timeout` since shard E fix). Current corrective wave must run
**62 → 63 → 64 before deploying the new backend image**: the backend calls the
3-arg `reserve_upload_bytes` (62 §14) and reads `likes_count` maintained by
62's trigger. Fresh local DBs get the same order from `docker-compose.yml`
initdb mounts (61…64).
