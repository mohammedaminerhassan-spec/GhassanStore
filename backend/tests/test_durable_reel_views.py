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
MIGRATION_45 = (ROOT / "backend/database/45_durable_reel_view_batches.sql").read_text(
    encoding="utf-8"
)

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
            cursor.execute("DROP TABLE IF EXISTS reels")
            cursor.execute("DROP TABLE IF EXISTS schema_migrations")
            cursor.execute(
                "CREATE TABLE reels ("
                "id TEXT PRIMARY KEY, views_count INTEGER NOT NULL DEFAULT 0, "
                "is_deleted BOOLEAN NOT NULL DEFAULT FALSE)"
            )
            cursor.execute(
                "INSERT INTO reels (id, views_count, is_deleted) "
                "VALUES (%s, 0, FALSE)",
                ("integration-reel",),
            )
            for statement in MIGRATION_45.split(';'):
                if statement.strip():
                    cursor.execute(statement)
            cursor.execute(
                "SELECT count(*) FROM schema_migrations WHERE version = 45"
            )
            assert cursor.fetchone()[0] == 1
            cursor.execute(
                "SELECT count(*) FROM information_schema.columns "
                "WHERE table_name='reels' AND column_name='views_last_batch_seq' "
                "AND data_type='bigint'"
            )
            assert cursor.fetchone()[0] == 1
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

        print("PASS: production Redis Lua scripts, viewer dedupe, pending/in-flight replay, "
              "late acknowledgement safety, migration 45, and idempotent PostgreSQL batches")
    finally:
        conn.close()
        client.close()


if __name__ == "__main__":
    main()
