-- Disposable integration-test fixtures. Never run against production.
INSERT INTO merchants (
    id, name, phone, email, avatar_uri, cover_uri,
    is_admin, is_banned, is_verified, has_subscription
) VALUES
    ('ci-admin', 'CI Admin', '+15550001000', 'ci-admin@example.invalid', '', '', TRUE, FALSE, TRUE, FALSE),
    ('ci-user', 'CI User', '+15550001001', 'ci-user@example.invalid', '', '', FALSE, FALSE, TRUE, FALSE)
ON CONFLICT (id) DO UPDATE SET
    is_admin = EXCLUDED.is_admin,
    is_banned = FALSE,
    is_verified = TRUE;

INSERT INTO products (
    id, title, description, category, quantity, price, currency,
    merchant_id, merchant_name, is_deleted, is_visible, moderation_status
) VALUES (
    'ci-product', 'CI Benchmark Product', 'Disposable CI fixture', 'test', 10, 1.00, 'USD',
    'ci-admin', 'CI Admin', FALSE, TRUE, 'approved'
)
ON CONFLICT (id) DO UPDATE SET
    is_deleted = FALSE, is_visible = TRUE, moderation_status = 'approved';

INSERT INTO reels (
    id, product_id, video_uri, thumbnail_uri, description, title, category,
    views_count, likes_count, comments_count, merchant_id, merchant_name,
    is_deleted, is_visible, moderation_status, moderation_publish_intent,
    moderation_frame_urls
) VALUES (
    'ci-reel', 'ci-product', 'https://cdn.example.invalid/ci-video.mp4',
    'https://cdn.example.invalid/ci-thumbnail.jpg', 'Disposable CI fixture',
    'CI Benchmark Reel', 'test', 0, 0, 0, 'ci-admin', 'CI Admin',
    FALSE, TRUE, 'approved', TRUE, '[]'::jsonb
)
ON CONFLICT (id) DO UPDATE SET
    views_count = 0, is_deleted = FALSE, is_visible = TRUE,
    moderation_status = 'approved', moderation_publish_intent = TRUE,
    moderation_claimed_at = NULL, moderation_claim_token = NULL;

INSERT INTO notifications (
    id, user_id, title, body, type, is_read, metadata_json
) VALUES (
    'ci-notification', 'ci-user', 'CI notification', 'Disposable notification fixture',
    'INFO', FALSE, '{}'::jsonb
)
ON CONFLICT (id) DO UPDATE SET
    user_id = EXCLUDED.user_id,
    title = EXCLUDED.title,
    body = EXCLUDED.body,
    type = EXCLUDED.type,
    is_read = FALSE,
    metadata_json = '{}'::jsonb;

INSERT INTO products (
    id, title, description, category, quantity, price, currency,
    merchant_id, merchant_name, is_deleted, is_visible, moderation_status
) VALUES (
    'ci-hidden-product', 'CI Hidden Product', 'Must not be orderable while pending',
    'test', 7, 3.25, 'USD', 'ci-admin', 'CI Admin', FALSE, FALSE, 'pending'
)
ON CONFLICT (id) DO UPDATE SET
    quantity = 7, is_deleted = FALSE, is_visible = FALSE, moderation_status = 'pending';

INSERT INTO calls (channel, caller_id, callee_id, call_type, status, ring_expires_at)
VALUES ('ci-agora-channel', 'ci-user', 'ci-admin', 'voice', 'ringing', NOW() + INTERVAL '10 minutes')
ON CONFLICT (channel) DO UPDATE SET
    caller_id = EXCLUDED.caller_id,
    callee_id = EXCLUDED.callee_id,
    call_type = EXCLUDED.call_type,
    status = 'ringing',
    accepted_at = NULL,
    ended_at = NULL,
    ring_expires_at = EXCLUDED.ring_expires_at;
