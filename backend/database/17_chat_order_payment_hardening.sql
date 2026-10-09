CREATE INDEX IF NOT EXISTS idx_messages_thumbnail_url
    ON messages(thumbnail_url)
    WHERE thumbnail_url <> '';

CREATE INDEX IF NOT EXISTS idx_messages_idempotency_lookup
    ON messages(idempotency_key)
    WHERE idempotency_key <> '';

CREATE INDEX IF NOT EXISTS idx_conversations_user1_recent
    ON conversations(user1_id, last_message_at DESC);

CREATE INDEX IF NOT EXISTS idx_conversations_user2_recent
    ON conversations(user2_id, last_message_at DESC);

CREATE INDEX IF NOT EXISTS idx_conversation_reads_conv_user
    ON conversation_reads(conversation_id, user_id);

CREATE INDEX IF NOT EXISTS idx_orders_merchant_cursor
    ON orders(merchant_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_orders_buyer_cursor
    ON orders(buyer_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_subscriptions_paypal_order
    ON subscriptions(paypal_order_id)
    WHERE paypal_order_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_subscriptions_user_status
    ON subscriptions(user_id, status);

CREATE INDEX IF NOT EXISTS idx_calls_participant_created
    ON calls(caller_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_calls_callee_only_created
    ON calls(callee_id, created_at DESC);

INSERT INTO schema_migrations (version) VALUES (17)
ON CONFLICT (version) DO NOTHING;