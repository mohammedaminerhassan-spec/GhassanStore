#!/usr/bin/env python3
"""Prove Reel view recording fails closed while Redis is unavailable."""
from __future__ import annotations

import json
import os
import subprocess
import time
from pathlib import Path

import psycopg
from api_endpoint_benchmark import BASE_URL, DATABASE_URL, make_token, read_request

REEL_ID = "ci-reel"
REDIS_CONTAINER = os.environ.get("CI_REDIS_CONTAINER", "")
REPORT_PATH = Path(os.environ.get(
    "REDIS_OUTAGE_REPORT_PATH", str(Path(__file__).resolve().parents[2] / "backend-redis-outage.json")
))


def views_count() -> int:
    with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
        with conn.cursor() as cursor:
            cursor.execute("SELECT views_count FROM reels WHERE id=%s", (REEL_ID,))
            row = cursor.fetchone()
            if row is None:
                raise AssertionError(f"disposable fixture {REEL_ID} missing")
            return int(row[0])


def main() -> None:
    if not REDIS_CONTAINER:
        raise RuntimeError("CI_REDIS_CONTAINER must identify the disposable Redis container")
    token = make_token("ci-admin", "ci-admin@example.invalid")
    # Warm the auth/ban cache and create a real Redis viewer/Reel debounce marker
    # before the outage. The following retry must not fall back to local-only dedupe.
    initial_count = views_count()
    initial_status, _, _, initial_text = read_request(
        "POST", f"/api/v1/reels/{REEL_ID}/view", token
    )
    try:
        initial = json.loads(initial_text)
    except Exception:
        initial = {}
    if initial_status != 200 or initial.get("deduped") is not False:
        raise AssertionError(
            "pre-outage view must be recorded once before Redis is stopped; "
            f"status={initial_status}, body={initial_text[:500]}"
        )
    deadline = time.monotonic() + 15
    after_preflight = initial_count
    while time.monotonic() < deadline:
        after_preflight = views_count()
        if after_preflight == initial_count + 1:
            break
        time.sleep(0.25)
    if after_preflight != initial_count + 1:
        raise AssertionError(
            f"pre-outage queued view did not flush exactly once: before={initial_count}, after={after_preflight}"
        )
    before = after_preflight
    stop = subprocess.run(
        ["docker", "stop", REDIS_CONTAINER], capture_output=True, text=True, timeout=15, check=False
    )
    if stop.returncode != 0:
        raise RuntimeError(f"failed to stop disposable Redis: {stop.stderr[-500:]}")
    try:
        status = 0
        body_text = ""
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            status, _, _, body_text = read_request(
                "POST", f"/api/v1/reels/{REEL_ID}/view", token
            )
            if status == 503:
                break
            time.sleep(0.2)
        body = {}
        try:
            value = json.loads(body_text)
            body = value if isinstance(value, dict) else {}
        except Exception:
            pass
        if status != 503:
            raise AssertionError(
                "view endpoint must return retryable 503 while Redis is unavailable; "
                f"status={status}, body={body_text[:500]}"
            )
        if body.get("retryable") is not True or body.get("error") not in (
            "view_counter_unavailable", "view_recording_uncertain"
        ):
            raise AssertionError(f"missing explicit retryable fail-closed response: {body}")
        after = views_count()
        if after != before:
            raise AssertionError(
                "a Redis outage must not silently count a local-only view across replicas; "
                f"before={before}, after={after}"
            )
        report = {
            "target": BASE_URL,
            "reel_id": REEL_ID,
            "status": status,
            "error": body.get("error"),
            "retryable": body.get("retryable"),
            "db_views_before": before,
            "db_views_after": after,
            "passed": True,
        }
        REPORT_PATH.parent.mkdir(parents=True, exist_ok=True)
        REPORT_PATH.write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(json.dumps(report, indent=2))
    finally:
        start = subprocess.run(
            ["docker", "start", REDIS_CONTAINER], capture_output=True, text=True, timeout=15, check=False
        )
        if start.returncode != 0:
            raise RuntimeError(f"failed to restart disposable Redis: {start.stderr[-500:]}")


if __name__ == "__main__":
    main()
