#!/usr/bin/env python3
"""Integration tests for the production Redis Lua and PostgreSQL Reel-view batch path.

The Lua chunks are extracted from Cache.cc so this test executes the same scripts
used by RedisCache instead of maintaining a second copy of the queue algorithms.
"""
from __future__ import annotations

import ast
import json
import os
import re
from pathlib import Path

import psycopg
import redis


ROOT = Path(__file__).resolve().parents[2]
CACHE_SOURCE = (ROOT / "backend/src/utils/Cache.cc").read_text(encoding="utf-8")
MIGRATION_43 = (ROOT / "backend/database/43_reel_moderation_publish_intent.sql").read_text(
    encoding="utf-8"
)
MIGRATION_44 = (ROOT / "backend/database/44_reel_moderation_claim_lease.sql").read_text(
    encoding="utf-8"
)
MIGRATION_45 = (ROOT / "backend/database/45_durable_reel_view_batches.sql").read_text(
    encoding="utf-8"
)
REEL_SOURCE = (ROOT / "backend/src/controllers/ReelController.cc").read_text(encoding="utf-8")

BATCH_SQL = """
WITH deltas AS (
    SELECT reel_id, delta, batch_sequence
    FROM jsonb_to_recordset(%s::jsonb)
    AS x(reel_id text, delta bigint, batch_sequence bigint)
)
UPDATE reels AS r
SET views_count = LEAST(
        2147483647::bigint,
        COALESCE(r.views_count, 0)::bigint + d.delta
    )::integer,
    views_last_batch_seq = d.batch_sequence
FROM deltas d
WHERE r.id = d.reel_id
  AND r.is_deleted = false
  AND r.views_last_batch_seq < d.batch_sequence
"""


def extract_lua_script(method_name: str, next_method_name: str) -> str:
    start = CACHE_SOURCE.index(method_name)
    end = CACHE_SOURCE.index(next_method_name, start + len(method_name))
    method = CACHE_SOURCE[start:end]
    assignment = method.index("static const std::string script")
    lines = method[assignment:].splitlines()[1:]
    fragments: list[str] = []
    for line in lines:
        stripped = line.strip()
        match = re.fullmatch(r'("(?:\\.|[^"\\])*")\s*;?', stripped)
        if not match:
            if fragments:
                break
            continue
        fragments.append(ast.literal_eval(match.group(1)))
        if stripped.endswith(";"):
            break
    if not fragments:
        raise AssertionError(f"Could not extract Lua script for {method_name}")
    return "".join(fragments)


RECORD_LUA = extract_lua_script(
    "ReelViewRecordResult RedisCache::recordReelViewIfNew(",
    "bool RedisCache::claimPendingReelViews(",
)
CLAIM_LUA = extract_lua_script(
    "bool RedisCache::claimPendingReelViews(",
    "bool RedisCache::ensureReelViewSequenceAtLeast(",
)
ACK_LUA = extract_lua_script(
    "bool RedisCache::acknowledgePendingReelViews(",
    "long long RedisCache::pendingReelViewCount(",
)
ENSURE_SEQUENCE_LUA = extract_lua_script(
    "bool RedisCache::ensureReelViewSequenceAtLeast(",
    "bool RedisCache::acknowledgePendingReelViews(",
)
COUNT_LUA = extract_lua_script(
    "long long RedisCache::pendingReelViewCount(",
    "bool RedisCache::publish(",
)


def record_view(client: redis.Redis, viewer: str, reel_id: str) -> int:
    return int(
        client.eval(
            RECORD_LUA,
            4,
            f"view:{viewer}:{reel_id}",
            f"reel:views:pending:{reel_id}",
            "reel:views:pending:index",
            "reel:views:inflight:index",
            "86400",
            reel_id,
            "20000",
        )
    )


def run_claim_script(client: redis.Redis, limit: int = 200) -> object:
    return client.eval(
        CLAIM_LUA,
        3,
        "reel:views:pending:index",
        "reel:views:inflight:index",
        "reel:views:batch:sequence",
        str(limit),
        "reel:views:pending:",
        "reel:views:inflight:",
    )


def ensure_sequence_at_least(client: redis.Redis, minimum: int) -> int:
    return int(client.eval(
        ENSURE_SEQUENCE_LUA, 1, "reel:views:batch:sequence", str(minimum)
    ))


def claim_batch(client: redis.Redis, limit: int = 200) -> list[dict[str, object]]:
    response = run_claim_script(client, limit)
    if isinstance(response, list) and response and response[0] == "__REEL_SEQUENCE_INIT_REQUIRED__":
        raise AssertionError("test setup must initialize the sequence watermark first")
    result: list[dict[str, object]] = []
    for reel_id, sequence, delta in response:
        result.append(
            {"reel_id": str(reel_id), "batch_sequence": int(sequence), "delta": int(delta)}
        )
    return result


def acknowledge(client: redis.Redis, batch: list[dict[str, object]]) -> int:
    keys = ["reel:views:inflight:index"]
    args: list[str] = [str(len(batch))]
    for item in batch:
        reel_id = str(item["reel_id"])
        keys.append(f"reel:views:inflight:{reel_id}")
        args.extend([reel_id, str(item["batch_sequence"]), str(item["delta"])])
    return int(client.eval(ACK_LUA, len(keys), *keys, *args))


def apply_batch(conn: psycopg.Connection, batch: list[dict[str, object]]) -> int:
    if not batch:
        return 0
    with conn.cursor() as cursor:
        cursor.execute(BATCH_SQL, (json.dumps(batch),))
        affected = cursor.rowcount
    conn.commit()
    return affected


def assert_views(conn: psycopg.Connection, expected_count: int, expected_sequence: int) -> None:
    with conn.cursor() as cursor:
        cursor.execute(
            "SELECT views_count, views_last_batch_seq FROM reels WHERE id = %s",
            ("integration-reel",),
        )
        row = cursor.fetchone()
    assert row == (expected_count, expected_sequence), (
        f"expected views/sequence {(expected_count, expected_sequence)}, got {row}"
    )


def extract_cpp_sql(call_marker: str, end_marker: str, *, start_at: int = 0) -> str:
    start = REEL_SOURCE.index(call_marker, start_at)
    end = REEL_SOURCE.index(end_marker, start)
    literal_tokens = re.findall(r'"(?:\\.|[^"\\])*"', REEL_SOURCE[start:end])
    if not literal_tokens:
        raise AssertionError(f"Could not extract C++ SQL near {call_marker!r}")
    return "".join(ast.literal_eval(token) for token in literal_tokens)


def psycopg_sql(cpp_sql: str) -> str:
    # C++/libpq uses numbered $N parameters; psycopg uses %s in textual order.
    return re.sub(r"\$[0-9]+", "%s", cpp_sql)


def psycopg_params(cpp_sql: str, params: tuple[object, ...]) -> tuple[object, ...]:
    # $5 may occur before $1 (the production approve query does this). After
    # rewriting placeholders to %s, arrange values in SQL-text occurrence order.
    indexes = [int(value) for value in re.findall(r"\$([0-9]+)", cpp_sql)]
    if any(index < 1 or index > len(params) for index in indexes):
        raise AssertionError(f"SQL placeholder index exceeds provided parameters: {indexes}")
    return tuple(params[index - 1] for index in indexes)


def test_moderation_lease_and_recovery(conn: psycopg.Connection, database_url: str) -> None:
    start = REEL_SOURCE.index("void scheduleReelModeration(")
    claim_sql = psycopg_sql(extract_cpp_sql(
        "auto rows = db->execSqlSync(",
        "id, expectedTitle, expectedCategory, expectedDescription);",
        start_at=start,
    ))
    safe_start = REEL_SOURCE.index("if (safe) {", start)
    approve_sql_raw = extract_cpp_sql(
        "changed = db->execSqlSync(",
        ",\n                        id, expectedTitle, expectedCategory, expectedDescription,",
        start_at=safe_start,
    )
    approve_sql = psycopg_sql(approve_sql_raw)
    reject_start = REEL_SOURCE.index("const auto rejectMalformedFrames", start)
    reject_sql = psycopg_sql(extract_cpp_sql(
        "const auto rejected = rejectDb->execSqlSync(",
        "id, expectedTitle, expectedCategory, expectedDescription, claimToken);",
        start_at=reject_start,
    ))

    with conn.cursor() as cursor:
        cursor.execute("SELECT moderation_publish_intent FROM reels WHERE id = %s", ("legacy-pending",))
        assert cursor.fetchone()[0] is False, "legacy pending Reel must fail closed"
        cursor.execute("SELECT moderation_publish_intent FROM reels WHERE id = %s", ("legacy-approved",))
        assert cursor.fetchone()[0] is True, "legacy visible Reel must retain publish intent"

        frame_json = json.dumps([
            "https://cdn.example.invalid/frame-1.jpg",
            "https://cdn.example.invalid/frame-2.jpg",
            "https://cdn.example.invalid/frame-3.jpg",
        ])
        cursor.execute(
            "INSERT INTO reels (id, is_deleted, is_visible, moderation_status, title, category, "
            "description, moderation_publish_intent, moderation_frame_urls) "
            "VALUES (%s, false, false, 'pending', %s, %s, %s, true, %s::jsonb)",
            ("moderation-reel", "Test title", "Test category", "Test description", frame_json),
        )
    conn.commit()

    params = ("moderation-reel", "Test title", "Test category", "Test description")
    with conn.cursor() as cursor:
        cursor.execute(claim_sql, params)
        first = cursor.fetchone()
        assert first is not None, "first moderation worker should claim an eligible pending Reel"
        first_frame_json, first_token = first
    conn.commit()

    # A concurrent/overlapping worker must not get a valid lease or invoke the provider.
    second_conn = psycopg.connect(database_url, connect_timeout=5)
    try:
        with second_conn.cursor() as cursor:
            cursor.execute(claim_sql, params)
            assert cursor.fetchone() is None, "a second worker must not claim a non-expired lease"
        second_conn.commit()
    finally:
        second_conn.close()

    # Simulate an abandoned process: after the 10-minute lease expires another worker can claim.
    with conn.cursor() as cursor:
        cursor.execute(
            "UPDATE reels SET moderation_claimed_at = NOW() - INTERVAL '11 minutes' WHERE id = %s",
            ("moderation-reel",),
        )
    conn.commit()
    with conn.cursor() as cursor:
        cursor.execute(claim_sql, params)
        recovered = cursor.fetchone()
        assert recovered is not None, "expired moderation lease must be recoverable"
        recovered_frame_json, recovered_token = recovered
    conn.commit()
    assert recovered_token != first_token, "recovery must issue a new fencing token"

    # A late/stale worker cannot approve after a newer worker has reclaimed the row.
    with conn.cursor() as cursor:
        cursor.execute(
            approve_sql,
            psycopg_params(approve_sql_raw, (*params, "true", first_frame_json, first_token)),
        )
        assert cursor.rowcount == 0, "stale worker token must not finalize moderation"
    conn.commit()

    with conn.cursor() as cursor:
        cursor.execute(
            approve_sql,
            psycopg_params(approve_sql_raw, (*params, "true", recovered_frame_json, recovered_token)),
        )
        assert cursor.rowcount == 1, "current worker should finalize the row"
        cursor.execute(
            "SELECT is_visible, moderation_status, moderation_claimed_at, moderation_claim_token "
            "FROM reels WHERE id = %s",
            ("moderation-reel",),
        )
        row = cursor.fetchone()
        assert row == (True, "approved", None, None), f"unexpected approved state: {row}"
    conn.commit()

    # Content edits fence old moderation work, even if it was claimed before the edit.
    with conn.cursor() as cursor:
        cursor.execute(
            "INSERT INTO reels (id, is_deleted, is_visible, moderation_status, title, category, "
            "description, moderation_publish_intent, moderation_frame_urls) "
            "VALUES ('edited-during-moderation', false, false, 'pending', 'Before', 'Cat', "
            "'Before description', true, %s::jsonb)",
            (frame_json,),
        )
    conn.commit()
    edit_params = ("edited-during-moderation", "Before", "Cat", "Before description")
    with conn.cursor() as cursor:
        cursor.execute(claim_sql, edit_params)
        claimed = cursor.fetchone()
        assert claimed is not None
    conn.commit()
    with conn.cursor() as cursor:
        cursor.execute(
            "UPDATE reels SET description='After edit', moderation_claimed_at=NULL, "
            "moderation_claim_token=NULL WHERE id=%s",
            ("edited-during-moderation",),
        )
    conn.commit()
    with conn.cursor() as cursor:
        cursor.execute(
            approve_sql,
            psycopg_params(approve_sql_raw, (*edit_params, "true", claimed[0], claimed[1])),
        )
        assert cursor.rowcount == 0, "a worker must not approve content changed during provider work"
        cursor.execute(
            "SELECT is_visible, moderation_status, description FROM reels WHERE id=%s",
            ("edited-during-moderation",),
        )
        assert cursor.fetchone() == (False, "pending", "After edit")

    # Invalid frame metadata is terminally rejected and stays hidden, not retried forever.
    with conn.cursor() as cursor:
        cursor.execute(
            "INSERT INTO reels (id, is_deleted, is_visible, moderation_status, title, category, "
            "description, moderation_publish_intent, moderation_frame_urls) "
            "VALUES ('invalid-frames', false, false, 'pending', 'Bad', 'Cat', 'Bad frames', "
            "true, '[]'::jsonb)"
        )
    conn.commit()
    invalid_params = ("invalid-frames", "Bad", "Cat", "Bad frames")
    with conn.cursor() as cursor:
        cursor.execute(claim_sql, invalid_params)
        claimed_invalid = cursor.fetchone()
        assert claimed_invalid is not None
    conn.commit()
    with conn.cursor() as cursor:
        cursor.execute(reject_sql, (*invalid_params, claimed_invalid[1]))
        assert cursor.rowcount == 1, "malformed-frame Reel should be rejected by its current claimant"
        cursor.execute(
            "SELECT is_visible, moderation_status, moderation_claimed_at FROM reels WHERE id=%s",
            ("invalid-frames",),
        )
        assert cursor.fetchone() == (False, "rejected", None)
    conn.commit()


def main() -> None:
    redis_url = os.environ.get("REDIS_URL", "redis://localhost:6379/0")
    database_url = os.environ.get(
        "DATABASE_URL", "postgresql://ghassan:postgres@localhost:5432/ghassanstore"
    )
    client = redis.Redis.from_url(redis_url, decode_responses=True, socket_connect_timeout=5)
    client.ping()
    conn = psycopg.connect(database_url, connect_timeout=5)

    try:
        client.flushdb()
        client.set("reel:views:batch:sequence", "0")
        with conn.cursor() as cursor:
            cursor.execute("CREATE EXTENSION IF NOT EXISTS pgcrypto")
            cursor.execute("DROP TABLE IF EXISTS reels CASCADE")
            cursor.execute("DROP TABLE IF EXISTS schema_migrations CASCADE")
            cursor.execute(
                "CREATE TABLE reels ("
                "id TEXT PRIMARY KEY, views_count INTEGER NOT NULL DEFAULT 0, "
                "is_deleted BOOLEAN NOT NULL DEFAULT FALSE, "
                "is_visible BOOLEAN NOT NULL DEFAULT TRUE, "
                "moderation_status TEXT NOT NULL DEFAULT 'approved', "
                "title TEXT NOT NULL DEFAULT '', category TEXT NOT NULL DEFAULT '', "
                "description TEXT NOT NULL DEFAULT '', moderation_frame_urls JSONB NOT NULL DEFAULT '[]'::jsonb, "
                "created_at TIMESTAMPTZ NOT NULL DEFAULT NOW())"
            )
            cursor.execute(
                "INSERT INTO reels (id, views_count, is_deleted, is_visible, moderation_status) "
                "VALUES ('integration-reel', 0, FALSE, TRUE, 'approved'), "
                "('legacy-pending', 0, FALSE, FALSE, 'pending'), "
                "('legacy-approved', 0, FALSE, TRUE, 'approved')"
            )
            # Run the actual production migrations. 43 includes a DO block, so do
            # not split it on semicolons; psycopg executes the complete statement.
            cursor.execute(MIGRATION_43, prepare=False)
            cursor.execute(MIGRATION_44, prepare=False)
            cursor.execute(MIGRATION_45, prepare=False)
            cursor.execute(
                "SELECT count(*) FROM schema_migrations WHERE version IN (43,44,45)"
            )
            assert cursor.fetchone()[0] == 3
            cursor.execute(
                "SELECT count(*) FROM information_schema.columns "
                "WHERE table_name='reels' AND column_name IN "
                "('moderation_publish_intent','moderation_claimed_at','moderation_claim_token','views_last_batch_seq')"
            )
            assert cursor.fetchone()[0] == 4
        conn.commit()

        # The first unique viewers queue deltas; the same viewer/Reel pair is
        # deduplicated atomically and must not increment the pending counter.
        assert record_view(client, "viewer-a", "integration-reel") == 1
        assert record_view(client, "viewer-a", "integration-reel") == 0
        assert record_view(client, "viewer-b", "integration-reel") == 1
        assert client.get("reel:views:pending:integration-reel") == "2"
        assert client.sismember("reel:views:pending:index", "integration-reel")

        # A missing sequence watermark must be surfaced to the caller so it can
        # initialize from PostgreSQL before claiming anything. In Lua, numeric
        # zero is truthy, so EXISTS must be compared explicitly with zero.
        client.delete("reel:views:batch:sequence")
        missing_sequence = run_claim_script(client)
        assert missing_sequence == ["__REEL_SEQUENCE_INIT_REQUIRED__"], (
            f"missing sequence key must be detected, got {missing_sequence!r}"
        )
        assert client.get("reel:views:pending:integration-reel") == "2"
        assert client.get("reel:views:inflight:integration-reel") is None
        client.set("reel:views:batch:sequence", "0")

        first_batch = claim_batch(client)
        assert len(first_batch) == 1, (
            f"expected one claimed Reel, got {first_batch!r}; "
            f"pending index={sorted(client.smembers('reel:views:pending:index'))!r}; "
            f"in-flight index={sorted(client.smembers('reel:views:inflight:index'))!r}"
        )
        assert first_batch[0] == {
            "reel_id": "integration-reel",
            "batch_sequence": 1,
            "delta": 2,
        }
        assert client.get("reel:views:pending:integration-reel") is None
        assert client.get("reel:views:inflight:integration-reel") == "1|2"

        # A new view arriving while the earlier batch is in-flight is kept as
        # a separate pending delta and is not folded into the claimed batch.
        assert record_view(client, "viewer-c", "integration-reel") == 1
        assert client.get("reel:views:pending:integration-reel") == "1"
        assert client.sismember("reel:views:pending:index", "integration-reel")

        assert apply_batch(conn, first_batch) == 1
        assert_views(conn, 2, 1)

        # Simulate a lost Redis acknowledgement: replaying the SQL batch cannot
        # increment the counter a second time because of the sequence predicate.
        assert apply_batch(conn, first_batch) == 0
        assert_views(conn, 2, 1)
        assert acknowledge(client, first_batch) == 1
        assert not client.sismember("reel:views:inflight:index", "integration-reel")

        second_batch = claim_batch(client)
        assert len(second_batch) == 1
        assert second_batch[0]["batch_sequence"] == 2
        assert second_batch[0]["delta"] == 1

        # A very late acknowledgement for sequence 1 must not delete sequence 2.
        assert acknowledge(client, first_batch) == 1
        assert client.get("reel:views:inflight:integration-reel") == "2|1"
        assert client.sismember("reel:views:inflight:index", "integration-reel")

        assert apply_batch(conn, second_batch) == 1
        assert_views(conn, 3, 2)
        assert apply_batch(conn, first_batch) == 0
        assert_views(conn, 3, 2)
        assert acknowledge(client, second_batch) == 1
        assert not client.sismember("reel:views:inflight:index", "integration-reel")
        assert not client.sismember("reel:views:pending:index", "integration-reel")
        assert int(client.eval(COUNT_LUA, 2, "reel:views:pending:index", "reel:views:inflight:index")) == 0

        # Simulate Redis AOF restoring an existing but older sequence key. A
        # startup/recovery reconciliation against the actual PostgreSQL high
        # watermark must repair it before another batch is claimed.
        with conn.cursor() as cursor:
            cursor.execute(
                "UPDATE reels SET views_last_batch_seq = 41 WHERE id = %s",
                ("integration-reel",),
            )
            cursor.execute("SELECT COALESCE(MAX(views_last_batch_seq),0)::bigint FROM reels")
            database_watermark = int(cursor.fetchone()[0])
        conn.commit()
        client.set("reel:views:batch:sequence", "2")
        assert ensure_sequence_at_least(client, database_watermark) == 41
        assert client.get("reel:views:batch:sequence") == "41"
        assert record_view(client, "viewer-after-sequence-rollback", "integration-reel") == 1
        recovered_batch = claim_batch(client)
        assert recovered_batch == [{
            "reel_id": "integration-reel", "batch_sequence": 42, "delta": 1
        }]
        assert apply_batch(conn, recovered_batch) == 1
        assert_views(conn, 4, 42)
        assert acknowledge(client, recovered_batch) == 1

        # Exercise lease claim/recovery/worker-fencing using the SQL extracted
        # from the actual ReelController C++ source.
        test_moderation_lease_and_recovery(conn, database_url)

        # Queue capacity must reserve the viewer debounce key atomically so the
        # controller may safely fall back to a direct SQL write.
        with client.pipeline(transaction=False) as pipe:
            for i in range(20000):
                pipe.sadd("reel:views:pending:index", f"capacity-only-{i}")
            pipe.execute()
        assert record_view(client, "viewer-capacity", "capacity-reel") == -1
        assert client.get("view:viewer-capacity:capacity-reel") == "1"
        assert record_view(client, "viewer-capacity", "capacity-reel") == 0

        print("PASS: production Redis queue, viewer dedupe, capacity reservation, sequence rollback repair, "
              "migrations 43-45, moderation lease recovery/stale-worker fencing, malformed-frame "
              "rejection, and idempotent PostgreSQL view batches")
    finally:
        conn.close()
        client.close()


if __name__ == "__main__":
    main()
