#include "CallController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "ChatWsController.h"
#include "../services/FcmService.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/WorkerPools.h"
#include <drogon/utils/Utilities.h>
#include <algorithm>
#include <chrono>
#include <mutex>
#include <unordered_map>
#include <vector>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
using namespace drogon;
namespace {
class CallInitiateLimiter {
public:
    bool allow(const std::string& caller) {
        using Clock = std::chrono::steady_clock;
        const auto now = Clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        // Sweeping 20k entries on every call once the map grows is O(N)
        // work on the hot path. Sweep periodically; the hard map cap below
        // still bounds memory when the caller population is highly diverse.
        if (calls_.size() > 20000 && (++sweepTicks_ % 64U == 0U)) {
            for (auto it = calls_.begin(); it != calls_.end();) {
                auto& v = it->second;
                v.erase(std::remove_if(v.begin(), v.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), v.end());
                if (v.empty()) it = calls_.erase(it);
                else ++it;
            }
        }
        // Bound attacker-controlled cardinality as well as per-caller rate.
        // A large burst of distinct authenticated IDs can otherwise grow this
        // map indefinitely while every entry is still within the 60-second window.
        constexpr std::size_t kMaxTrackedCallers = 25000;
        if (calls_.find(caller) == calls_.end() && calls_.size() >= kMaxTrackedCallers) {
            // At cap: sweep expired entries, then evict the single stalest
            // caller instead of rejecting new callers outright (which let an
            // attacker with many authenticated IDs lock out every legit new
            // caller until restart).
            for (auto it = calls_.begin(); it != calls_.end();) {
                auto& v = it->second;
                v.erase(std::remove_if(v.begin(), v.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), v.end());
                if (v.empty()) it = calls_.erase(it);
                else ++it;
            }
            if (calls_.size() >= kMaxTrackedCallers) {
                auto stalest = calls_.begin();
                for (auto it = calls_.begin(); it != calls_.end(); ++it) {
                    const auto a = stalest->second.empty() ? Clock::time_point{} : stalest->second.back();
                    const auto b = it->second.empty() ? Clock::time_point{} : it->second.back();
                    if (b < a) stalest = it;
                }
                calls_.erase(stalest);
            }
        }
        auto& vec = calls_[caller];
        vec.erase(std::remove_if(vec.begin(), vec.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), vec.end());
        if (vec.size() >= 10) return false;
        vec.push_back(now);
        return true;
    }
private:
    std::mutex mtx_;
    std::size_t sweepTicks_{0};
    std::unordered_map<std::string, std::vector<std::chrono::steady_clock::time_point>> calls_;
} callInitiateLimiter;
static std::atomic<int> s_activeRingingCalls{0};
// Clamped decrement: load-then-subtract races could drive the counter
// negative (self-healed by the periodic recount, but keep it exact).
void decActiveRinging() {
    int current = s_activeRingingCalls.load(std::memory_order_relaxed);
    while (current > 0) {
        if (s_activeRingingCalls.compare_exchange_weak(current, current - 1,
                std::memory_order_relaxed, std::memory_order_relaxed)) break;
    }
}
}
void CallController::expireStaleRingingCalls() noexcept {
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) return;
        // Batch-capped: a single unbounded UPDATE over a large stale backlog
        // holds row locks on every expired call at once. Expire in bounded
        // batches (200/batch, ≤10 batches per sweep; the 30 s cadence in
        // main drains any remainder promptly).
        std::size_t expiredTotal = 0;
        for (int batch = 0; batch < 10; ++batch) {
            auto part = db->execSqlSync(
                "UPDATE calls SET status='missed' WHERE ctid IN ("
                "  SELECT ctid FROM calls WHERE status='ringing' "
                "  AND ring_expires_at IS NOT NULL AND ring_expires_at < NOW() "
                "  ORDER BY ring_expires_at ASC LIMIT 200) "
                "RETURNING id, caller_id, callee_id");
            const std::size_t partSize = part.size();
            expiredTotal += partSize;
            for (auto& row : part) {
                long long callId = 0;
                std::string callerId, calleeId;
                try { callId = row["id"].as<long long>(); } catch (...) {}
                try { callerId = row["caller_id"].as<std::string>(); } catch (...) {}
                try { calleeId = row["callee_id"].as<std::string>(); } catch (...) {}
                ::utils::JsonBuilder wsB;
                wsB.beginObj().strField("type", "call_missed").intField("call_id", callId).endObj();
                const std::string ws = wsB.take();
                if (!callerId.empty()) ChatWsController::sendToUser(callerId, ws);
                if (!calleeId.empty() && calleeId != callerId)
                    ChatWsController::sendToUser(calleeId, ws);
                LOG_INFO << "call_missed: expired call id=" << callId;
            }
            if (partSize < 200) break;
        }
        if (expiredTotal > 0) {
            int current = s_activeRingingCalls.load(std::memory_order_relaxed);
            while (current > 0) {
                const int next = std::max(0, current - static_cast<int>(expiredTotal));
                if (s_activeRingingCalls.compare_exchange_weak(current, next,
                        std::memory_order_relaxed, std::memory_order_relaxed)) break;
            }
        }
        // Periodic reconciliation: rebuild counter from DB to correct any drift
        try {
            auto active = db->execSqlSync(
                "SELECT COUNT(*) AS active_count FROM calls WHERE status='ringing' "
                "AND ring_expires_at IS NOT NULL AND ring_expires_at > NOW()");
            if (!active.empty()) {
                s_activeRingingCalls.store(active[0]["active_count"].as<int>(), std::memory_order_relaxed);
            }
        } catch (...) {}
    } catch (...) {}
}
void CallController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void CallController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = ::utils::JsonIn::parseBody(req);
    std::string calleeId = j?(*j).get("callee_id","").asString():"";
    if (calleeId.empty() && j) {
        if ((*j).isMember("calleeId")) calleeId = (*j)["calleeId"].asString();
        else if ((*j).isMember("callee_id") && (*j)["callee_id"].isInt64()) calleeId = std::to_string((*j)["callee_id"].asInt64());
    }
    if (calleeId.empty()) calleeId = req->getParameter("callee_id");
    std::string callType = j?(*j).get("call_type","").asString():"";
    if (callType.empty() && j && (*j).isMember("callType")) callType = (*j)["callType"].asString();
    if (callType.empty()) callType="voice";
    if (callType!="voice" && callType!="video") {
        auto r = ::utils::jsonError("invalid call_type"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const std::string callerId = ::utils::bearerUid(req);
    if (callerId.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(callerId)) { cb(::utils::accountSuspendedResponse()); return; }
    // NOTE: the stale-call sweep is NOT run here. It is an UPDATE ...
    // RETURNING over the whole `calls` table and it is already scheduled
    // every 30 seconds (see main.cc). Running it on every call-initiate
    // request doubled the write load on `calls` and added a full UPDATE
    // round-trip to the critical path of every single call.
    if (!callInitiateLimiter.allow(callerId)) {
        auto r = ::utils::jsonError("too_many_calls"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    if (calleeId.empty() || calleeId==callerId) {
        auto r = ::utils::jsonError("invalid callee_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (calleeId.size() > 128) {
        auto r = ::utils::jsonError("invalid callee_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        // One round-trip for callee existence (not banned) + caller display
        // name/avatar. Caller ban/existence already established by
        // callerActive() above; the empty-result fallback below preserves
        // the original 404-vs-403 distinction on races.
        auto parties = db->execSqlSync(
            "SELECT c.id AS callee_id, COALESCE(p.name,'Caller') AS caller_name, COALESCE(p.avatar_uri,'') AS caller_avatar "
            "FROM merchants c, merchants p "
            "WHERE c.id=$1 AND c.is_banned=false AND p.id=$2", calleeId, callerId);
        if (parties.empty()) {
            auto calleeOnly = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1 AND is_banned=false", calleeId);
            if (calleeOnly.empty()) { auto r = ::utils::jsonError("callee not found"); r->setStatusCode(k404NotFound); cb(r); return; }
            auto r = ::utils::jsonError("forbidden"); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        // Callee-busy gate (mirrors the Agora-token participant predicates:
        // status IN ('ringing','accepted')): a callee already ringing
        // (unexpired) or in an accepted call — in either participant role —
        // rejects new initiations instead of stacking ringing calls.
        {
            auto busy = db->execSqlSync(
                "SELECT 1 FROM calls WHERE (caller_id=$1 OR callee_id=$1) "
                "AND (status='accepted' OR (status='ringing' "
                "AND (ring_expires_at IS NULL OR ring_expires_at > NOW()))) LIMIT 1",
                calleeId);
            if (!busy.empty()) {
                auto r = ::utils::jsonError("call_busy"); r->setStatusCode(k409Conflict); cb(r); return;
            }
        }
        std::string callerName = parties[0]["caller_name"].isNull() ? std::string("Caller") : parties[0]["caller_name"].as<std::string>();
        if (callerName.empty()) callerName = "Caller";
        std::string avatar = parties[0]["caller_avatar"].isNull() ? std::string{} : parties[0]["caller_avatar"].as<std::string>();
        std::string channel = "call_" + drogon::utils::getUuid();
        auto res = db->execSqlSync(
            "INSERT INTO calls (channel,caller_id,callee_id,call_type,status,ring_expires_at) "
            "VALUES ($1,$2,$3,$4,'ringing', NOW() + INTERVAL '60 seconds') RETURNING id",
            channel, callerId, calleeId, callType);
        if (res.empty()) { auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r); return; }
        long long callId = res[0]["id"].as<long long>();
        s_activeRingingCalls.fetch_add(1, std::memory_order_relaxed);
        std::vector<std::string> tokens;
        try {
            auto tr = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 10", calleeId);
            for (auto &row : tr) {
                std::string t = row["token"].as<std::string>();
                if (!t.empty()) tokens.push_back(t);
            }
        } catch (const std::exception& e) {
            LOG_WARN << "call_push: token fetch failed for callee=" << calleeId << ": " << e.what();
        } catch (...) {}
        if (!tokens.empty() && g_fcm) {
            long long cid = callId;
            std::string ch = channel, ct = callType, cn = callerName, av = avatar, crid = callerId;
            for (const auto& tok : tokens) {
                const auto sendTask = [tok, cid, ch, ct, cn, av, crid] {
                    bool sent = false;
                    // A single attempt: the push is a best-effort notification
                    // and the callee is also reached over the WebSocket. The
                    // previous 3-attempt loop slept up to 450 ms per token
                    // (4.5 s for ten tokens) inside a worker thread.
                    try {
                        sent = g_fcm->sendCallIncoming(tok, cid, ch, ct, crid, cn, av);
                    } catch (...) {}
                    if (!sent) {
                        LOG_WARN << "call_push: failed to deliver push notification for callId=" << cid;
                    }
                };
                if (!::utils::WorkerPools::notificationPool().enqueue(sendTask)) {
                    // Never fall back to the critical pool: that pool serves
                    // order creation, payments and product writes, and
                    // starving it because the notification pool is saturated
                    // turns a push backlog into a transaction outage.
                    LOG_WARN << "call_push: notificationPool full, dropping push notification for callId=" << cid;
                }
            }
        }
        {
            ::utils::JsonBuilder wsB;
            wsB.beginObj().strField("type", "call_incoming").intField("call_id", callId).strField("channel", channel).strField("call_type", callType).strField("actor_id", callerId).strField("actor_name", callerName).strField("actor_avatar", avatar).endObj();
            ChatWsController::sendToUser(calleeId, wsB.take());
        }
        ::utils::JsonBuilder out;
        out.beginObj().key("call").beginObj().intField("id", callId).strField("channel", channel).strField("call_type", callType).strField("caller_id", callerId).strField("callee_id", calleeId).endObj().endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void CallController::respond(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req, id](auto&& workerCb) {
            this->respondBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void CallController::respondBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    auto j = ::utils::JsonIn::parseBody(req);
    std::string action = j?(*j).get("action","accept").asString():"accept";
    if (action.empty() && j && (*j).isMember("status")) action = (*j)["status"].asString();
    if (action != "accept" && action != "decline") {
        auto r = ::utils::jsonError("invalid action (must be 'accept' or 'decline')"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const std::string userId = ::utils::bearerUid(req);
    if (userId.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(userId)) { cb(::utils::accountSuspendedResponse()); return; }
    long long callId = 0;
    try {
        callId = std::stoll(id);
    } catch (...) {
        auto r = ::utils::jsonError("invalid_call_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, channel FROM calls WHERE id=$1::bigint", std::to_string(callId));
        if (chk.empty()) {
            auto r = ::utils::jsonError("call_not_found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["callee_id"].as<std::string>() != userId) {
            auto r = ::utils::jsonError("forbidden"); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        std::string status = (action=="accept" ? "accepted" : "declined");
        // ring_expires_at is authoritative even if the 30 s sweep has not
        // run yet: an expired ringing call can no longer be accepted.
        auto changed = action == "accept"
            ? db->execSqlSync("UPDATE calls SET status='accepted', accepted_at=COALESCE(accepted_at,NOW()) WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' AND (ring_expires_at IS NULL OR ring_expires_at > NOW()) RETURNING id", std::to_string(callId), userId)
            : db->execSqlSync("UPDATE calls SET status='declined' WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' AND (ring_expires_at IS NULL OR ring_expires_at > NOW()) RETURNING id", std::to_string(callId), userId);
        if (changed.empty()) { auto r = ::utils::jsonError("call_not_ringing"); r->setStatusCode(k409Conflict); cb(r); return; }
        decActiveRinging();
        std::string callerId = chk[0]["caller_id"].as<std::string>();
        std::string ch = chk[0]["channel"].as<std::string>();
        ::utils::JsonBuilder wsB;
        wsB.beginObj().strField("type", (action=="accept") ? "call_accepted" : "call_declined").intField("call_id", callId).strField("channel", ch).endObj();
        ChatWsController::sendToUser(callerId, wsB.take());
        ::utils::JsonBuilder out;
        out.beginObj().strField("message", status).strField("status", status).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void CallController::end(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req, id](auto&& workerCb) {
            this->endBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void CallController::endBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string userId = ::utils::bearerUid(req);
    if (userId.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(userId)) { cb(::utils::accountSuspendedResponse()); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        long long cid = 0; try { cid = std::stoll(id); } catch(...) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, status FROM calls WHERE id=$1::bigint", std::to_string(cid));
        if (chk.empty()) { auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["caller_id"].as<std::string>() != userId && chk[0]["callee_id"].as<std::string>() != userId) { auto r = ::utils::jsonError("forbidden"); r->setStatusCode(k403Forbidden); cb(r); return; }
        auto changed = db->execSqlSync("UPDATE calls SET status='ended', ended_at=NOW(), duration_seconds=CASE WHEN accepted_at IS NOT NULL THEN GREATEST(0, EXTRACT(EPOCH FROM (NOW()-accepted_at))::INTEGER) ELSE NULL END WHERE id=$1::bigint AND status IN ('ringing','accepted') RETURNING id", std::to_string(cid));
        if (changed.empty()) { auto r = ::utils::jsonError("call_already_ended"); r->setStatusCode(k409Conflict); cb(r); return; }
        if (chk[0]["status"].as<std::string>() == "ringing") {
            decActiveRinging();
        }
        {
            std::string callerId = chk[0]["caller_id"].as<std::string>();
            std::string calleeId = chk[0]["callee_id"].as<std::string>();
            ::utils::JsonBuilder wsB;
            wsB.beginObj().strField("type", "call_ended").intField("call_id", cid).endObj();
            const std::string ws = wsB.take();
            ChatWsController::sendToUser(callerId, ws);
            if (calleeId != callerId) ChatWsController::sendToUser(calleeId, ws);
        }
        ::utils::JsonBuilder out;
        out.beginObj().strField("message", "ended").strField("status", "ended").endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void CallController::history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // FIX #5: history is a read-only UNION ALL query â€” run it on readPool(),
    // NOT callPool(). callPool has only 1 thread reserved for real-time
    // call signaling (initiate / respond / end). Blocking it on a DB read
    // caused call-setup latency for every concurrent history request.
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->historyBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Light);
}
void CallController::historyBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string userId = ::utils::bearerUid(req);
    if (userId.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(userId)) { cb(::utils::accountSuspendedResponse()); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto res = db->execSqlSync("SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM (SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM calls WHERE caller_id=$1 UNION ALL SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM calls WHERE callee_id=$1) q ORDER BY created_at DESC LIMIT 50", userId);
        ::utils::JsonBuilder out;
        out.beginObj().key("calls").beginArr();
        int callCount = 0;
        for (auto &r: res) {
            out.beginObj().intField("id", r["id"].as<long long>()).strField("channel", r["channel"].as<std::string>())
               .strField("call_type", r["call_type"].as<std::string>()).strField("status", r["status"].as<std::string>());
            try{out.strField("caller_id", r["caller_id"].as<std::string>());}catch(...){}
            try{out.strField("callee_id", r["callee_id"].as<std::string>());}catch(...){}
            try{out.strField("created_at", r["created_at"].as<std::string>());}catch(...){}
            out.endObj();
            ++callCount;
        }
        out.endArr().intField("count", callCount).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto resp = ::utils::jsonError("internal"); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}
