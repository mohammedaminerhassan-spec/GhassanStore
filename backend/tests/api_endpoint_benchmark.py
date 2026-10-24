#!/usr/bin/env python3
"""Safe HTTP/WebSocket smoke sweep and per-endpoint latency report for a disposable backend."""
from __future__ import annotations

import base64
import concurrent.futures
import hashlib
import hmac
import json
import math
import os
import re
import statistics
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

import psycopg

ROOT = Path(__file__).resolve().parents[2]
CONTROLLERS = ROOT / "backend" / "src" / "controllers"
BASE_URL = os.environ.get("BACKEND_URL", "http://127.0.0.1:18080").rstrip("/")
JWT_SECRET = os.environ.get("JWT_SECRET", "")
DATABASE_URL = os.environ.get(
    "BENCH_DATABASE_URL",
    os.environ.get("DATABASE_URL", "postgresql://ghassan:postgres@127.0.0.1:15432/ghassanstore"),
)
REPEATS = max(1, min(10, int(os.environ.get("BENCH_REPEATS", "3"))))
WORKERS = max(1, min(12, int(os.environ.get("BENCH_WORKERS", "4"))))
TIMEOUT = max(1.0, min(15.0, float(os.environ.get("BENCH_TIMEOUT", "5"))))
REPORT = Path(os.environ.get("BENCH_REPORT_PATH", str(ROOT / "backend-endpoint-benchmark.json")))

ROUTE_RE = re.compile(
    r'ADD_METHOD_TO\s*\(\s*([\w:]+)::(\w+)\s*,\s*"([^"]+)"\s*,\s*(?:drogon::)?(Get|Post|Put|Patch|Delete|Head|Options)\s*\)',
    re.IGNORECASE,
)


def b64url(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def make_token(subject: str, email: str) -> str:
    if not JWT_SECRET:
        raise RuntimeError("JWT_SECRET must be supplied through the test-only environment file")
    now = int(time.time())
    header = b64url(b'{"alg":"HS256","typ":"JWT"}')
    payload = b64url(json.dumps({
        "sub": subject,
        "email": email,
        "iat": now,
        "exp": now + 900,
        "type": "access",
        "iss": "ghassanstore",
        "aud": "ghassanstore-api",
    }, separators=(",", ":")).encode())
    signing = f"{header}.{payload}".encode()
    key = JWT_SECRET.encode()
    signature = b64url(hmac.new(key, signing, hashlib.sha256).digest())
    return f"{header}.{payload}.{signature}"


def fixture_id(path: str, placeholder: str) -> str:
    lower = path.lower()
    p = placeholder.lower()
    if p == "reelid" or "reel" in lower:
        return "ci-reel"
    if p == "commentid" or "comments/" in lower:
        return "ci-comment"
    if "product" in lower:
        return "ci-product"
    if "conversation" in lower:
        return "ci-conversation"
    if "call" in lower:
        return "ci-call"
    if "order" in lower:
        return "ci-order"
    if "notification" in lower:
        return "ci-notification"
    if "user" in lower or p == "userid":
        return "ci-user"
    if "auth/account" in lower:
        return "ci-user"
    if "media/private" in lower:
        return "ci-private-object"
    return "ci-id"


def build_path(path: str) -> str:
    return re.sub(r"\{([^}]+)\}", lambda m: urllib.parse.quote(fixture_id(path, m.group(1))), path)


def route_inventory() -> list[dict[str, str]]:
    found: list[dict[str, str]] = []
    for header in sorted(CONTROLLERS.glob("*.h")):
        text = header.read_text(encoding="utf-8")
        for match in ROUTE_RE.finditer(text):
            klass, method, path, verb = match.groups()
            path = build_path(path)
            query: dict[str, str] = {}
            low = path.lower()
            if low == "/api/v1/products":
                query = {"limit": "20"}
            elif low == "/api/v1/reels":
                query = {"limit": "20"}
            elif "auth/check-email" in low:
                query = {"email": "ci-bench@example.invalid"}
            elif "autocomplete" in low:
                query = {"q": "ci"}
            elif low.endswith("/pending"):
                query = {"limit": "20"}
            elif low.endswith("/history"):
                query = {"limit": "20"}
            if query:
                path += "?" + urllib.parse.urlencode(query)
            found.append({
                "controller": klass,
                "handler": method,
                "method": verb.upper(),
                "path": path,
                "source": str(header.relative_to(ROOT)),
            })
    # Keep overloads (e.g. POST/PATCH order status) but do not repeat exact
    # duplicate route declarations if a header accidentally includes them twice.
    unique: dict[tuple[str, str, str], dict[str, str]] = {}
    for route in found:
        unique[(route["method"], route["path"], route["controller"] + "::" + route["handler"])] = route
    return list(unique.values())


def read_request(method: str, path: str, token: str | None) -> tuple[int, float, int, str]:
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = None
    if method not in ("GET", "HEAD", "OPTIONS"):
        body = b"{}"
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(BASE_URL + path, data=body, headers=headers, method=method)
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as response:
            raw = response.read(2_000_000)
            elapsed = (time.perf_counter() - started) * 1000
            return response.status, elapsed, len(raw), raw[:16000].decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        raw = exc.read(2_000_000)
        elapsed = (time.perf_counter() - started) * 1000
        return exc.code, elapsed, len(raw), raw[:16000].decode("utf-8", errors="replace")
    except Exception as exc:
        return 0, (time.perf_counter() - started) * 1000, 0, str(exc)[:500]


def percentile(samples: list[float], percent: int) -> float | None:
    if not samples:
        return None
    ordered = sorted(samples)
    idx = max(0, min(len(ordered) - 1, math.ceil(percent / 100 * len(ordered)) - 1))
    return round(ordered[idx], 3)


def summarize(samples: list[dict[str, Any]]) -> dict[str, Any]:
    durations = [float(s["latency_ms"]) for s in samples]
    statuses = Counter(str(s["status"]) for s in samples)
    return {
        "requests": len(samples),
        "status_counts": dict(sorted(statuses.items())),
        "mean_ms": round(statistics.fmean(durations), 3) if durations else None,
        "p50_ms": percentile(durations, 50),
        "p95_ms": percentile(durations, 95),
        "p99_ms": percentile(durations, 99),
        "max_ms": round(max(durations), 3) if durations else None,
        "bytes_mean": round(statistics.fmean([s["bytes"] for s in samples]), 1) if samples else None,
        "transport_errors": statuses.get("0", 0),
        "server_errors": sum(v for k, v in statuses.items() if k.isdigit() and 500 <= int(k) <= 599),
    }


def json_body(response_text: str) -> dict[str, Any]:
    try:
        val = json.loads(response_text)
        return val if isinstance(val, dict) else {}
    except Exception:
        return {}


def run_view_contract(user_token: str, admin_token: str) -> dict[str, Any]:
    with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
        with conn.cursor() as cursor:
            cursor.execute("UPDATE reels SET views_count=0, views_last_batch_seq=0 WHERE id='ci-reel'")
            if cursor.rowcount != 1:
                raise AssertionError("CI fixture ci-reel is missing from the database")
        conn.commit()

    path = "/api/v1/reels/ci-reel/view"
    first_status, first_ms, _, first_text = read_request("POST", path, user_token)
    second_status, second_ms, _, second_text = read_request("POST", path, user_token)
    first = json_body(first_text)
    second = json_body(second_text)
    if first_status != 200 or first.get("deduped") is not False:
        raise AssertionError(f"first view should queue exactly once; status={first_status} body={first_text[:500]}")
    if second_status != 200 or second.get("deduped") is not True:
        raise AssertionError(f"repeat view should be deduped; status={second_status} body={second_text[:500]}")

    deadline = time.monotonic() + 15.0
    views = -1
    while time.monotonic() < deadline:
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT views_count FROM reels WHERE id='ci-reel'")
                row = cursor.fetchone()
                views = int(row[0]) if row else -1
        if views == 1:
            break
        time.sleep(0.25)
    if views != 1:
        raise AssertionError(f"one unique view should flush as exactly one DB count; got views_count={views}")

    redis_container = os.environ.get("CI_REDIS_CONTAINER", "")
    redis_down: dict[str, Any] = {"tested": False}
    if redis_container:
        stopped = False
        try:
            stop = subprocess.run(
                ["docker", "stop", redis_container],
                capture_output=True, text=True, timeout=15, check=False,
            )
            if stop.returncode != 0:
                raise RuntimeError(f"could not stop disposable Redis: {stop.stderr[-400:]}")
            stopped = True
            deadline = time.monotonic() + 8.0
            unavailable_status = 0
            unavailable_body = ""
            while time.monotonic() < deadline:
                unavailable_status, _, _, unavailable_body = read_request(
                    "POST", path, admin_token
                )
                if unavailable_status == 503:
                    break
                time.sleep(0.3)
            if unavailable_status != 503:
                raise AssertionError(
                    "when Redis is down, Reel view must fail closed with 503; "
                    f"got {unavailable_status} body={unavailable_body[:400]}"
                )
            with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
                with conn.cursor() as cursor:
                    cursor.execute("SELECT views_count FROM reels WHERE id='ci-reel'")
                    after = int(cursor.fetchone()[0])
            if after != 1:
                raise AssertionError(f"Redis outage must not increment views via process-local fallback; got {after}")
            redis_down = {"tested": True, "http_status": unavailable_status, "db_views_unchanged": after}
        finally:
            if stopped:
                start = subprocess.run(
                    ["docker", "start", redis_container],
                    capture_output=True, text=True, timeout=15, check=False,
                )
                if start.returncode != 0:
                    raise RuntimeError(f"could not restart disposable Redis: {start.stderr[-400:]}")
    return {
        "path": path,
        "first_status": first_status,
        "first_deduped": first.get("deduped"),
        "second_status": second_status,
        "second_deduped": second.get("deduped"),
        "db_views_after_flush": views,
        "first_latency_ms": round(first_ms, 3),
        "duplicate_latency_ms": round(second_ms, 3),
        "redis_outage_fail_closed": redis_down,
    }


def post_json(path: str, payload: dict[str, Any], token: str, timeout: float = TIMEOUT) -> tuple[int, float, str]:
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
    req = urllib.request.Request(
        BASE_URL + path, data=json.dumps(payload).encode(), headers=headers, method="POST"
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            code = response.status
            text = response.read(200000).decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        code = exc.code
        text = exc.read(200000).decode("utf-8", errors="replace")
    return code, (time.perf_counter() - started) * 1000, text


def request_json(
    method: str, path: str, payload: dict[str, Any], token: str, timeout: float = TIMEOUT
) -> tuple[int, float, str]:
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
    req = urllib.request.Request(
        BASE_URL + path,
        data=json.dumps(payload).encode(),
        headers=headers,
        method=method,
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            status = response.status
            text = response.read(200000).decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        status = exc.code
        text = exc.read(200000).decode("utf-8", errors="replace")
    return status, (time.perf_counter() - started) * 1000, text


def run_core_endpoint_contracts(user_token: str, admin_token: str) -> dict[str, Any]:
    results: dict[str, Any] = {}

    def get_json(name: str, path: str, token: str, expected_status: int = 200) -> dict[str, Any]:
        status, latency, _, raw = read_request("GET", path, token)
        if status != expected_status:
            raise AssertionError(f"{name} expected HTTP {expected_status}, got {status}: {raw[:500]}")
        body = json_body(raw)
        results[name] = {"status": status, "latency_ms": round(latency, 3)}
        return body

    # Exercise representative successful reads, not only auth/validation failures.
    me = get_json("auth_me", "/api/v1/auth/me", user_token)
    if not me:
        raise AssertionError("auth/me returned an empty object for a seeded authenticated user")

    # Exercise authenticated profile persistence end-to-end and restore the
    # disposable fixture even if an assertion fails.
    me_user = me.get("user") if isinstance(me.get("user"), dict) else {}
    original_profile = {
        "name": str(me_user.get("name") or "CI User"),
        "phone": str(me_user.get("phone") or ""),
        "avatar_uri": str(me_user.get("avatar_uri") or ""),
        "cover_uri": str(me_user.get("cover_uri") or ""),
    }
    profile_payload = {
        "name": "CI Profile Update Contract",
        "phone": "0612345678",
        "avatar_uri": "https://cdn.example.invalid/ci-profile-avatar.jpg",
        "cover_uri": "https://cdn.example.invalid/ci-profile-cover.jpg",
    }
    try:
        profile_status, profile_ms, profile_text = request_json(
            "PUT", "/api/v1/auth/me", profile_payload, user_token
        )
        profile_response = json_body(profile_text)
        profile_user = profile_response.get("user") if isinstance(profile_response.get("user"), dict) else {}
        if profile_status != 200:
            raise AssertionError(
                f"auth_update_profile expected HTTP 200, got {profile_status}: {profile_text[:500]}"
            )
        expected_profile = {
            "name": profile_payload["name"],
            "phone": "+212612345678",
            "avatar_uri": profile_payload["avatar_uri"],
            "cover_uri": profile_payload["cover_uri"],
        }
        for key, expected in expected_profile.items():
            if profile_user.get(key) != expected:
                raise AssertionError(
                    f"auth_update_profile response {key} mismatch: expected {expected!r}, got {profile_user.get(key)!r}"
                )
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "SELECT name, phone, avatar_uri, cover_uri FROM merchants WHERE id = %s",
                    ("ci-user",),
                )
                row = cursor.fetchone()
            conn.commit()
        if row != (
            expected_profile["name"], expected_profile["phone"],
            expected_profile["avatar_uri"], expected_profile["cover_uri"],
        ):
            raise AssertionError(f"auth_update_profile was not persisted to PostgreSQL: {row!r}")
        results["auth_update_profile"] = {
            "status": profile_status,
            "latency_ms": round(profile_ms, 3),
            "phone_normalized": True,
            "persisted": True,
        }
    finally:
        restore_status, _, restore_text = request_json(
            "PUT", "/api/v1/auth/me", original_profile, user_token
        )
        if restore_status != 200:
            raise AssertionError(
                f"auth_update_profile fixture restoration failed: {restore_status}: {restore_text[:500]}"
            )
    product = get_json("product_detail", "/api/v1/products/ci-product", user_token)
    if not product:
        raise AssertionError("product detail returned an empty object for seeded ci-product")
    reel = get_json("reel_detail", "/api/v1/reels/ci-reel", user_token)
    if not reel:
        raise AssertionError("Reel detail returned an empty object for seeded ci-reel")
    get_json("reel_comments_list", "/api/v1/reels/ci-reel/comments", user_token)
    get_json("admin_stats", "/api/v1/admin/stats?period=week", admin_token)

    plans = get_json("public_payment_plans", "/api/v1/payments/plans", user_token)
    if not isinstance(plans.get("plans"), list) or len(plans["plans"]) < 1:
        raise AssertionError(f"payments/plans must return a nonempty plans array: {plans}")

    notifications = get_json("notifications_list", "/api/v1/notifications", user_token)
    notification_items = notifications.get("notifications")
    if not isinstance(notification_items, list) or not any(
        isinstance(item, dict) and item.get("id") == "ci-notification"
        for item in notification_items
    ):
        raise AssertionError(f"notifications list did not return the seeded fixture: {notifications}")

    read_status, read_ms, read_text = request_json(
        "POST", "/api/v1/notifications/ci-notification/read", {}, user_token
    )
    if read_status != 200:
        raise AssertionError(f"mark notification read failed: {read_status} {read_text[:500]}")
    with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
        with conn.cursor() as cursor:
            cursor.execute("SELECT is_read FROM notifications WHERE id=%s", ("ci-notification",))
            read_row = cursor.fetchone()
        conn.commit()
    if read_row != (True,):
        raise AssertionError(f"mark notification read was not persisted: {read_row!r}")
    results["notification_mark_read"] = {"status": read_status, "latency_ms": round(read_ms, 3)}

    delete_status, delete_ms, delete_text = request_json(
        "DELETE", "/api/v1/notifications/ci-notification", {}, user_token
    )
    if delete_status != 200:
        raise AssertionError(f"delete notification failed: {delete_status} {delete_text[:500]}")
    with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
        with conn.cursor() as cursor:
            cursor.execute("SELECT 1 FROM notifications WHERE id=%s", ("ci-notification",))
            deleted_row = cursor.fetchone()
        conn.commit()
    if deleted_row is not None:
        raise AssertionError("delete notification returned success but row remained in PostgreSQL")
    results["notification_delete"] = {"status": delete_status, "latency_ms": round(delete_ms, 3)}

    # Follow/unfollow checks both the response and the persisted relationship,
    # and always removes the fixture relationship afterward.
    follow_status, follow_ms, follow_raw = request_json(
        "POST", "/api/v1/users/follow", {"following_id": "ci-admin"}, user_token
    )
    follow = json_body(follow_raw)
    if follow_status != 200 or follow.get("ok") is not True:
        raise AssertionError(f"follow failed: status={follow_status} body={follow_raw[:500]}")
    results["social_follow"] = {"status": follow_status, "latency_ms": round(follow_ms, 3)}
    try:
        following = get_json("social_following", "/api/v1/users/following?limit=20", user_token)
        values = following.get("following")
        if not isinstance(values, list) or "ci-admin" not in values:
            raise AssertionError(f"following list did not contain persisted ci-admin relationship: {following}")
    finally:
        unfollow_status, unfollow_ms, _, unfollow_raw = read_request(
            "DELETE", "/api/v1/users/follow/ci-admin", user_token
        )
        if unfollow_status != 200:
            raise AssertionError(
                f"follow cleanup failed: status={unfollow_status} body={unfollow_raw[:500]}"
            )
        results["social_unfollow"] = {
            "status": unfollow_status, "latency_ms": round(unfollow_ms, 3)
        }

    # Like/unlike is idempotent at the DB boundary; cleanup is repeated even if
    # one assertion fails so the benchmark fixture has no lasting social state.
    like_status, like_ms, like_raw = request_json(
        "POST", "/api/v1/reels/ci-reel/like", {"liked": True}, user_token
    )
    like = json_body(like_raw)
    if like_status != 200 or like.get("liked") is not True:
        raise AssertionError(f"reel like failed: status={like_status} body={like_raw[:500]}")
    results["reel_like"] = {"status": like_status, "latency_ms": round(like_ms, 3)}
    try:
        unlike_status, unlike_ms, unlike_raw = request_json(
            "POST", "/api/v1/reels/ci-reel/like", {"liked": False}, user_token
        )
        unlike = json_body(unlike_raw)
        if unlike_status != 200 or unlike.get("liked") is not False:
            raise AssertionError(f"reel unlike failed: status={unlike_status} body={unlike_raw[:500]}")
        results["reel_unlike"] = {"status": unlike_status, "latency_ms": round(unlike_ms, 3)}
    finally:
        cleanup_status, _, cleanup_raw = request_json(
            "POST", "/api/v1/reels/ci-reel/like", {"liked": False}, user_token
        )
        if cleanup_status != 200:
            raise AssertionError(f"reel-like cleanup failed: {cleanup_status} {cleanup_raw[:400]}")

    # Run a disposable call through ringing -> accepted -> ended, and then remove
    # the record. Push delivery is best-effort; provider credentials are not needed.
    call_id: int | None = None
    try:
        call_status, call_ms, call_raw = request_json(
            "POST", "/api/v1/calls/initiate",
            {"callee_id": "ci-admin", "call_type": "voice"}, user_token
        )
        created = json_body(call_raw)
        call_data = created.get("call") if isinstance(created.get("call"), dict) else {}
        try:
            call_id = int(call_data.get("id"))
        except (TypeError, ValueError):
            call_id = None
        if call_status != 200 or call_id is None:
            raise AssertionError(f"call initiation failed: status={call_status} body={call_raw[:500]}")
        results["call_initiate"] = {"status": call_status, "latency_ms": round(call_ms, 3)}

        respond_status, respond_ms, respond_raw = request_json(
            "POST", f"/api/v1/calls/{call_id}/respond", {"action": "accept"}, admin_token
        )
        if respond_status != 200:
            raise AssertionError(f"call accept failed: status={respond_status} body={respond_raw[:500]}")
        results["call_accept"] = {"status": respond_status, "latency_ms": round(respond_ms, 3)}

        end_status, end_ms, end_raw = request_json(
            "POST", f"/api/v1/calls/{call_id}/end", {}, user_token
        )
        if end_status != 200:
            raise AssertionError(f"call end failed: status={end_status} body={end_raw[:500]}")
        results["call_end"] = {"status": end_status, "latency_ms": round(end_ms, 3)}
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT status FROM calls WHERE id=%s", (call_id,))
                row = cursor.fetchone()
                if row is None or row[0] != "ended":
                    raise AssertionError(f"call lifecycle was not persisted as ended: {row}")
            conn.commit()
    finally:
        if call_id is not None:
            with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
                with conn.cursor() as cursor:
                    cursor.execute("DELETE FROM calls WHERE id=%s", (call_id,))
                conn.commit()

    # Order lifecycle validates transactional stock reservation, idempotent retry,
    # and buyer cancellation restoring inventory. Restore the fixture stock in the
    # cleanup transaction whether a request succeeds or fails.
    idem_key = "ci-api-benchmark-order"
    with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
        with conn.cursor() as cursor:
            cursor.execute("SELECT quantity FROM products WHERE id=%s", ("ci-product",))
            row = cursor.fetchone()
            if row is None:
                raise AssertionError("seed product ci-product missing")
            stock_before = int(row[0])
            cursor.execute("DELETE FROM orders WHERE buyer_id=%s AND idempotency_key=%s", ("ci-user", idem_key))
            cursor.execute("UPDATE products SET quantity=%s WHERE id=%s", (max(stock_before, 10), "ci-product"))
            stock_before = max(stock_before, 10)
        conn.commit()

    order_id: str | None = None
    try:
        payload = {"product_id": "ci-product", "quantity": 1, "idempotency_key": idem_key}
        create_status, create_ms, create_raw = request_json(
            "POST", "/api/v1/orders", payload, user_token
        )
        created = json_body(create_raw)
        order = created.get("order") if isinstance(created.get("order"), dict) else {}
        order_id = str(order.get("id", "")) or None
        if create_status not in (200, 201) or order_id is None:
            raise AssertionError(f"order creation failed: status={create_status} body={create_raw[:700]}")
        results["order_create"] = {"status": create_status, "latency_ms": round(create_ms, 3)}

        duplicate_status, duplicate_ms, duplicate_raw = request_json(
            "POST", "/api/v1/orders", payload, user_token
        )
        duplicate = json_body(duplicate_raw)
        if duplicate_status != 200 or duplicate.get("duplicate") is not True:
            raise AssertionError(
                f"same idempotency key did not return the original order: "
                f"status={duplicate_status} body={duplicate_raw[:500]}"
            )
        results["order_idempotent_retry"] = {
            "status": duplicate_status, "latency_ms": round(duplicate_ms, 3)
        }
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT quantity FROM products WHERE id=%s", ("ci-product",))
                after_duplicate = int(cursor.fetchone()[0])
            conn.commit()
        if after_duplicate != stock_before - 1:
            raise AssertionError(
                f"idempotent order retry changed stock twice: before={stock_before}, after={after_duplicate}"
            )

        cancel_status, cancel_ms, cancel_raw = request_json(
            "PATCH", f"/api/v1/orders/{urllib.parse.quote(order_id)}/status",
            {"status": "cancelled"}, user_token
        )
        if cancel_status != 200:
            raise AssertionError(f"buyer cancellation failed: status={cancel_status} body={cancel_raw[:500]}")
        results["order_cancel"] = {"status": cancel_status, "latency_ms": round(cancel_ms, 3)}
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT status FROM orders WHERE id=%s", (order_id,))
                order_row = cursor.fetchone()
                cursor.execute("SELECT quantity FROM products WHERE id=%s", ("ci-product",))
                restored_stock = int(cursor.fetchone()[0])
            conn.commit()
        if order_row is None or order_row[0] != "cancelled" or restored_stock != stock_before:
            raise AssertionError(
                f"order cancel side-effects incorrect: status={order_row}, stock={restored_stock}, expected={stock_before}"
            )
    finally:
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute("DELETE FROM orders WHERE buyer_id=%s AND idempotency_key=%s", ("ci-user", idem_key))
                cursor.execute("UPDATE products SET quantity=%s WHERE id=%s", (stock_before, "ci-product"))
            conn.commit()

    # A product that is pending moderation and hidden must never be purchasable.
    hidden_product_id = "ci-hidden-product"
    hidden_idem_key = "ci-hidden-product-order"
    with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
        with conn.cursor() as cursor:
            cursor.execute(
                "SELECT quantity,is_visible,moderation_status FROM products WHERE id=%s",
                (hidden_product_id,),
            )
            hidden_row = cursor.fetchone()
            if hidden_row is None:
                raise AssertionError("seed product ci-hidden-product missing")
            hidden_stock_before = int(hidden_row[0])
            if hidden_row[1] is not False or hidden_row[2] != "pending":
                raise AssertionError(
                    f"hidden product fixture must be pending and invisible, got {hidden_row}"
                )
            cursor.execute(
                "DELETE FROM orders WHERE buyer_id=%s AND idempotency_key=%s",
                ("ci-user", hidden_idem_key),
            )
        conn.commit()
    try:
        hidden_status, hidden_ms, hidden_raw = request_json(
            "POST", "/api/v1/orders",
            {"product_id": hidden_product_id, "quantity": 1, "idempotency_key": hidden_idem_key},
            user_token,
        )
        hidden_body = json_body(hidden_raw)
        if hidden_status != 404 or hidden_body.get("error") != "product_not_found":
            raise AssertionError(
                "hidden/pending product must be rejected before order/stock mutation: "
                f"status={hidden_status} body={hidden_raw[:500]}"
            )
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute("SELECT quantity FROM products WHERE id=%s", (hidden_product_id,))
                hidden_stock_after = int(cursor.fetchone()[0])
                cursor.execute(
                    "SELECT count(*) FROM orders WHERE buyer_id=%s AND idempotency_key=%s",
                    ("ci-user", hidden_idem_key),
                )
                hidden_order_count = int(cursor.fetchone()[0])
            conn.commit()
        if hidden_stock_after != hidden_stock_before or hidden_order_count != 0:
            raise AssertionError(
                "rejected hidden product order changed data: "
                f"stock {hidden_stock_before}->{hidden_stock_after}, orders={hidden_order_count}"
            )
        results["hidden_product_order_rejected"] = {
            "status": hidden_status, "latency_ms": round(hidden_ms, 3),
            "stock_unchanged": True, "order_rows": 0,
        }
    finally:
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "DELETE FROM orders WHERE buyer_id=%s AND idempotency_key=%s",
                    ("ci-user", hidden_idem_key),
                )
                cursor.execute(
                    "UPDATE products SET quantity=%s WHERE id=%s",
                    (hidden_stock_before, hidden_product_id),
                )
            conn.commit()
    return results


def run_external_fail_closed(user_token: str, admin_token: str) -> dict[str, Any]:
    results: dict[str, Any] = {}
    external_enabled = os.environ.get("RUN_EXTERNAL_SANDBOX_TESTS", "0") == "1"
    storage_enabled = os.environ.get("RUN_STORAGE_SANDBOX_TESTS", "0") == "1"
    provider_timeout = max(TIMEOUT, min(90.0, float(os.environ.get("PROVIDER_TEST_TIMEOUT", "45"))))

    # Provider-backed moderation must either return an evaluated verdict or fail closed.
    mod_status, mod_ms, mod_text = post_json(
        "/api/v1/moderation/check",
        {
            "title": "CI benign test item",
            "category": "test",
            "description": "ordinary household item",
            "language": "en",
        },
        user_token,
        provider_timeout if external_enabled else TIMEOUT,
    )
    moderation = json_body(mod_text)
    has_mod_key = bool(os.environ.get("GROQ_MODERATION_API_KEY", "").strip())
    if external_enabled and has_mod_key:
        if mod_status not in (200, 201) or moderation.get("evaluated") is not True:
            raise AssertionError(
                "GROQ_MODERATION_API_KEY is configured for an opted-in sandbox run, "
                f"but moderation did not evaluate successfully: status={mod_status} body={mod_text[:500]}"
            )
        if not isinstance(moderation.get("is_safe"), bool):
            raise AssertionError(f"evaluated moderation response has no boolean is_safe: {mod_text[:500]}")
        mod_mode = "sandbox_provider_evaluated"
    else:
        if mod_status not in (200, 201, 503):
            raise AssertionError(f"keyless moderation returned unexpected status={mod_status} body={mod_text[:500]}")
        if mod_status in (200, 201):
            if moderation.get("evaluated") is False and moderation.get("is_safe") is not False:
                raise AssertionError("provider-unavailable moderation must fail closed")
            if moderation.get("is_safe") is True and moderation.get("evaluated") is not True:
                raise AssertionError("moderation returned a safe verdict without a successful evaluation")
        mod_mode = "fail_closed_no_provider_key"
    results["moderation"] = {
        "status": mod_status, "latency_ms": round(mod_ms, 3),
        "mode": mod_mode, "evaluated": moderation.get("evaluated"),
        "is_safe": moderation.get("is_safe"), "verdict": moderation.get("verdict"),
    }

    # Agora token signing is local cryptography, not a paid remote API call. The
    # test fixture provides fake well-formed credentials; sandbox values may be
    # opted in explicitly by supplying them in .env.test.local.
    agora_status, agora_ms, agora_text = post_json(
        "/api/v1/agora/token", {"channel": "ci-agora-channel", "uid": 7007}, user_token
    )
    agora = json_body(agora_text)
    app_id = os.environ.get("AGORA_APP_ID", "")
    cert = os.environ.get("AGORA_APP_CERTIFICATE", "")
    if app_id and cert:
        if agora_status not in (200, 201) or not str(agora.get("token", "")).startswith("006"):
            raise AssertionError(f"configured Agora token generation failed: status={agora_status} body={agora_text[:500]}")
        if agora.get("channel") != "ci-agora-channel" or int(agora.get("uid", 0)) != 7007:
            raise AssertionError(f"Agora token response does not match request: {agora_text[:500]}")
        agora_mode = "token_generated"
    else:
        if agora_status != 503:
            raise AssertionError(f"Agora without credentials should fail closed; status={agora_status} body={agora_text[:500]}")
        agora_mode = "missing_credentials"
    results["agora_token"] = {
        "status": agora_status, "latency_ms": round(agora_ms, 3),
        "mode": agora_mode, "token_generated": bool(agora.get("token")),
    }

    # PayPal is pinned to sandbox by run-runtime-smoke.sh. With no opt-in or no
    # credentials, the endpoint must fail before network I/O. With explicit
    # opt-in it creates an uncaptured sandbox order and cleans the local row.
    paypal_id = os.environ.get("PAYPAL_CLIENT_ID", "").strip()
    paypal_secret = os.environ.get("PAYPAL_SECRET", "").strip()
    if external_enabled and paypal_id and paypal_secret:
        pay_status, pay_ms, pay_text = post_json(
            "/api/v1/payments/create-order", {"plan_id": "premium_monthly"}, user_token,
            provider_timeout,
        )
        pay_body = json_body(pay_text)
        order_id = str(pay_body.get("order_id", ""))
        if pay_status not in (200, 201) or not order_id:
            raise AssertionError(f"opted-in PayPal sandbox order creation failed: status={pay_status} body={pay_text[:500]}")
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "DELETE FROM subscriptions WHERE user_id=%s AND paypal_order_id=%s",
                    ("ci-user", order_id),
                )
            conn.commit()
        paypal_mode = "sandbox_order_created_and_local_row_cleaned"
    else:
        pay_status, pay_ms, pay_text = post_json(
            "/api/v1/payments/create-order", {"plan_id": "premium_monthly"}, user_token
        )
        pay_body = json_body(pay_text)
        if pay_status != 503 or pay_body.get("error") != "paypal_unavailable":
            raise AssertionError(
                f"keyless PayPal create-order should fail closed before network; "
                f"status={pay_status} body={pay_text[:500]}"
            )
        paypal_mode = "fail_closed_no_credentials"
    results["paypal"] = {
        "status": pay_status, "latency_ms": round(pay_ms, 3),
        "mode": paypal_mode, "error": pay_body.get("error"),
    }

    # A valid presign request should either produce a signed upload intent in an
    # explicitly opted-in disposable bucket, or return the documented 501 path.
    presign_payload = {
        "type": "product", "kind": "product",
        "content_type": "image/jpeg", "size_bytes": 1024,
    }
    presign_status, presign_ms, presign_text = post_json(
        "/api/v1/media/presign", presign_payload, admin_token
    )
    presign = json_body(presign_text)
    if storage_enabled:
        if presign_status not in (200, 201) or not presign.get("upload_url") or not presign.get("object_key"):
            raise AssertionError(
                f"opted-in disposable storage presign failed: status={presign_status} body={presign_text[:500]}"
            )
        with psycopg.connect(DATABASE_URL, connect_timeout=5) as conn:
            with conn.cursor() as cursor:
                cursor.execute(
                    "DELETE FROM media_assets WHERE owner_id=%s AND object_key=%s",
                    ("ci-admin", str(presign["object_key"])),
                )
                cursor.execute("SELECT release_upload_bytes(%s,%s::bigint)", ("ci-admin", "1024"))
            conn.commit()
        presign_mode = "signed_upload_url_created_and_fixture_cleaned"
    else:
        if presign_status != 501 or presign.get("error") != "direct_upload_not_available":
            raise AssertionError(
                f"local storage without presigner should report documented fallback; "
                f"status={presign_status} body={presign_text[:500]}"
            )
        presign_mode = "local_storage_fallback"
    results["media_presign"] = {
        "status": presign_status, "latency_ms": round(presign_ms, 3),
        "mode": presign_mode, "upload_url_returned": bool(presign.get("upload_url")),
    }
    return results


def run_websocket_smoke(user_token: str) -> dict[str, Any]:
    try:
        from websockets.sync.client import connect
    except Exception as exc:
        return {"tested": False, "reason": f"websockets package unavailable: {exc}"}
    uri = "ws" + BASE_URL[4:] + "/api/v1/ws/chat"
    started = time.perf_counter()
    try:
        with connect(
            uri,
            additional_headers={"Authorization": "Bearer " + user_token},
            open_timeout=5,
            close_timeout=2,
            max_size=1_000_000,
        ) as ws:
            # The connection might be closed asynchronously if the ban check fails.
            # Receiving the initial frame makes the test cover the post-upgrade handler.
            try:
                first_message = ws.recv(timeout=2)
            except TimeoutError:
                first_message = None
            if first_message is not None and not isinstance(first_message, (str, bytes)):
                raise AssertionError("unexpected websocket first-frame type")
    except Exception as exc:
        raise AssertionError(f"authenticated chat WebSocket handshake failed: {type(exc).__name__}: {exc}") from exc
    return {
        "tested": True,
        "handshake_and_connection_ms": round((time.perf_counter() - started) * 1000, 3),
        "received_initial_frame": first_message is not None,
    }


def main() -> int:
    if not JWT_SECRET:
        raise RuntimeError("JWT_SECRET is required; source the disposable backend/.env.test.example")
    live_status, live_ms, _, live_text = read_request("GET", "/api/v1/health/live", None)
    if live_status != 200:
        raise AssertionError(f"backend liveness endpoint failed: {live_status} {live_text[:300]}")
    ready_status, ready_ms, _, ready_text = read_request("GET", "/api/v1/health/ready", None)
    if ready_status != 200:
        raise AssertionError(f"backend is not ready (DB/Redis health required): {ready_status} {ready_text[:500]}")
    ready = json_body(ready_text)
    if ready.get("db") != "up" or ready.get("redis") is not True:
        raise AssertionError(f"backend readiness must confirm DB+Redis are up; got {ready}")

    user_token = make_token("ci-user", "ci-user@example.invalid")
    admin_token = make_token("ci-admin", "ci-admin@example.invalid")
    inventory = route_inventory()
    if len(inventory) < 35:
        raise AssertionError(f"HTTP route inventory unexpectedly small ({len(inventory)} routes)")

    tasks: list[tuple[dict[str, str], int]] = []
    for route in inventory:
        repeats = REPEATS if route["method"] in ("GET", "HEAD", "OPTIONS") else 1
        for idx in range(repeats):
            tasks.append((route, idx))

    raw_samples: dict[tuple[str, str, str], list[dict[str, Any]]] = defaultdict(list)
    with concurrent.futures.ThreadPoolExecutor(max_workers=WORKERS) as executor:
        future_map = {}
        for route, idx in tasks:
            token = None
            if route["method"] in ("GET", "HEAD", "OPTIONS"):
                token = admin_token if "/admin/" in route["path"] else user_token
            future = executor.submit(read_request, route["method"], route["path"], token)
            future_map[future] = route
        for future in concurrent.futures.as_completed(future_map):
            route = future_map[future]
            status, latency_ms, size, body = future.result()
            key = (route["method"], route["path"], route["controller"] + "::" + route["handler"])
            raw_samples[key].append({
                "status": status, "latency_ms": latency_ms, "bytes": size, "body": body,
            })

    endpoints = []
    unexpected_server_errors = []
    transport_errors = []
    for route in inventory:
        key = (route["method"], route["path"], route["controller"] + "::" + route["handler"])
        samples = raw_samples[key]
        summary = summarize(samples)
        record = {
            **route,
            **summary,
            "samples_ms": [round(float(s["latency_ms"]), 3) for s in samples],
        }
        endpoints.append(record)
        for s in samples:
            code = int(s["status"])
            if code == 0:
                transport_errors.append({"method": route["method"], "path": route["path"], "error": s["body"][:200]})
            elif 500 <= code <= 599:
                lower = route["path"].lower()
                allowed_degraded = (
                    code in (501, 502, 503)
                    and (
                        "/api/v1/ai/" in lower
                        or "/api/v1/moderation/" in lower
                        or "/api/v1/agora/" in lower
                        or "/api/v1/payments/" in lower
                        or "/api/v1/media/presign" in lower
                        or "/api/v1/media/upload" in lower
                    )
                )
                if not allowed_degraded:
                    unexpected_server_errors.append({
                        "method": route["method"], "path": route["path"],
                        "status": code, "body": s["body"][:300],
                    })

    view_contract = run_view_contract(user_token, admin_token)
    core_contracts = run_core_endpoint_contracts(user_token, admin_token)
    fail_closed = run_external_fail_closed(user_token, admin_token)
    websocket = run_websocket_smoke(user_token)

    endpoint_summaries = [x for x in endpoints if x["p95_ms"] is not None]
    endpoint_summaries.sort(key=lambda x: float(x["p95_ms"]), reverse=True)
    report = {
        "target": BASE_URL,
        "generated_at_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "methodology": {
            "registered_http_routes": len(inventory),
            "read_repeat_count": REPEATS,
            "write_validation_requests_per_route": 1,
            "workers": WORKERS,
            "timeout_seconds": TIMEOUT,
            "writes_are_unauthenticated_in_route_sweep": True,
            "note": (
                "The broad sweep measures and validates routing/auth/validation without authenticated "
                "mutations. Dedicated disposable-fixture tests exercise Reel views and keyless provider "
                "failure paths. Provider success flows require separately supplied sandbox credentials."
            ),
        },
        "readiness": {"status": ready_status, "latency_ms": round(ready_ms, 3), "body": ready},
        "liveness": {"status": live_status, "latency_ms": round(live_ms, 3)},
        "endpoint_count": len(endpoints),
        "total_samples": sum(x["requests"] for x in endpoints),
        "overall": {
            "requests": sum(x["requests"] for x in endpoints),
            "transport_errors": len(transport_errors),
            "unexpected_server_errors": len(unexpected_server_errors),
            "mean_endpoint_p95_ms": round(statistics.fmean(
                [float(x["p95_ms"]) for x in endpoint_summaries]
            ), 3) if endpoint_summaries else None,
        },
        "view_counter_contract": view_contract,
        "core_endpoint_contracts": core_contracts,
        "provider_fail_closed": fail_closed,
        "websocket": websocket,
        "slowest_endpoints_by_p95": endpoint_summaries[:20],
        "endpoints": sorted(endpoints, key=lambda x: (x["controller"], x["method"], x["path"])),
        "transport_errors_detail": transport_errors,
        "unexpected_server_errors_detail": unexpected_server_errors,
    }
    REPORT.parent.mkdir(parents=True, exist_ok=True)
    REPORT.write_text(json.dumps(report, indent=2, sort_keys=True), encoding="utf-8")
    print(json.dumps({
        "report": str(REPORT),
        "registered_http_routes": len(inventory),
        "total_samples": report["total_samples"],
        "transport_errors": len(transport_errors),
        "unexpected_server_errors": len(unexpected_server_errors),
        "view_counter_contract": view_contract,
        "core_endpoint_contracts": core_contracts,
        "provider_fail_closed": fail_closed,
        "websocket": websocket,
        "slowest_endpoints_by_p95": [
            {k: e[k] for k in ("method", "path", "p95_ms", "p99_ms", "status_counts")}
            for e in endpoint_summaries[:10]
        ],
    }, indent=2))
    if transport_errors or unexpected_server_errors:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
