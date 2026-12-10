#include "HttpClient.h"

#include <drogon/HttpClient.h>
#include <drogon/HttpRequest.h>
#include <drogon/HttpResponse.h>
#include <drogon/utils/Utilities.h>
#include <trantor/net/EventLoopThreadPool.h>

#include <arpa/inet.h>
#include <sys/socket.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <charconv>
#include <chrono>
#include <future>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

namespace utils {
namespace {

constexpr std::size_t kMaxResponseBodyBytes = 16ULL * 1024ULL * 1024ULL;
// Redirect policy (accepted): redirects are NOT followed. A 3xx response is
// returned to the caller as-is and treated as failure (code != 200) by every
// caller. Do not add implicit following: provider/media endpoints here are
// fixed or allowlisted, and silent following would widen the SSRF surface.
constexpr std::size_t kMaxClientLoops = 4;
inline std::size_t clientLoopCount() {
    unsigned hc = std::thread::hardware_concurrency();
    if (hc == 0) hc = 2;
    return std::clamp<std::size_t>(hc, 2, kMaxClientLoops);
}

struct ParsedUrl {
    std::string baseUrl;
    std::string pathAndQuery;
    bool valid = false;
};

// SSRF guard for literal hosts: loopback/private/link-local/CGNAT/
// benchmark/reserved/multicast targets and localhost-style names are never
// fetched. DNS names are not resolved here (rebinding residual is accepted:
// callers pass provider/CDN/allowlisted-media URLs, and literal-target
// watering holes are the concrete exposure).
bool isBlockedLiteralHost(std::string host) {
    // Strip port and IPv6 brackets for the literal checks.
    if (!host.empty() && host.front() == '[') {
        const auto rb = host.find(']');
        if (rb == std::string::npos) return true;
        host = host.substr(1, rb - 1);
    } else {
        const auto colon = host.find(':');
        if (colon != std::string::npos) host = host.substr(0, colon);
    }
    const auto endsWith = [&host](const char* suffix) {
        const std::string s(suffix);
        return host.size() >= s.size() && host.compare(host.size() - s.size(), s.size(), s) == 0;
    };
    if (host == "localhost" || endsWith(".localhost") || endsWith(".local") || endsWith(".internal"))
        return true;
    unsigned char b[16] = {0};
    if (inet_pton(AF_INET, host.c_str(), b) == 1) {
        if (b[0] == 0 || b[0] == 10 || b[0] == 127) return true;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
        if (b[0] == 192 && b[1] == 168) return true;
        if (b[0] == 169 && b[1] == 254) return true;
        if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return true;
        if (b[0] == 198 && (b[1] == 18 || b[1] == 19)) return true;
        if (b[0] >= 224) return true;  // multicast + reserved
        return false;
    }
    if (inet_pton(AF_INET6, host.c_str(), b) == 1) {
        bool allZero = true;
        for (int i = 0; i < 16; ++i)
            if (b[i] != 0) { allZero = false; break; }
        if (allZero) return true;  // :: unspecified
        bool loopback = true;
        for (int i = 0; i < 15; ++i)
            if (b[i] != 0) { loopback = false; break; }
        if (loopback && b[15] == 1) return true;  // ::1
        if ((b[0] & 0xFE) == 0xFC) return true;   // fc00::/7 unique-local
        if (b[0] == 0xFE && (b[1] & 0xC0) == 0x80) return true;  // fe80::/10 link-local
        if (b[0] == 0xFF) return true;            // multicast
        // IPv4-mapped: classify by embedded IPv4.
        bool mapped = true;
        for (int i = 0; i < 10; ++i)
            if (b[i] != 0) { mapped = false; break; }
        if (mapped && b[10] == 0xFF && b[11] == 0xFF) {
            unsigned char v4[4] = {b[12], b[13], b[14], b[15]};
            if (v4[0] == 0 || v4[0] == 10 || v4[0] == 127) return true;
            if (v4[0] == 172 && v4[1] >= 16 && v4[1] <= 31) return true;
            if (v4[0] == 192 && v4[1] == 168) return true;
            if (v4[0] == 169 && v4[1] == 254) return true;
            if (v4[0] == 100 && v4[1] >= 64 && v4[1] <= 127) return true;
        }
        return false;
    }
    return false;
}

ParsedUrl parseUrl(std::string_view url) {
    ParsedUrl out;
    const auto schemeEnd = url.find("://");
    if (schemeEnd == std::string_view::npos) return out;

    std::string scheme(url.substr(0, schemeEnd));
    for (char& c : scheme) {
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    if (scheme != "http" && scheme != "https") return out;

    const auto hostStart = schemeEnd + 3;
    if (hostStart >= url.size()) return out;

    const auto pathStart = url.find_first_of("/?#", hostStart);
    const std::size_t hostEnd = pathStart == std::string_view::npos ? url.size() : pathStart;
    std::string hostPart(url.substr(hostStart, hostEnd - hostStart));
    // Userinfo in the authority is rejected: credentials in a fetch URL are
    // either a leak or a host-parse confusion vector, never legitimate here.
    if (hostPart.empty() || hostPart.find('@') != std::string::npos) return out;
    for (char& c : hostPart) {
        if (c != ':' && c != '[' && c != ']')
            c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    if (isBlockedLiteralHost(hostPart)) return out;

    out.baseUrl = scheme + "://" + hostPart;
    if (pathStart == std::string_view::npos) {
        out.pathAndQuery = "/";
    } else {
        std::size_t pathEnd = url.size();
        if (url[pathStart] == '#') {
            pathEnd = pathStart;  // fragment-only: no path
            out.pathAndQuery = "/";
        } else {
            const auto frag = url.find('#', pathStart);
            if (frag != std::string_view::npos) pathEnd = frag;
            out.pathAndQuery = url[pathStart] == '/'
                ? std::string(url.substr(pathStart, pathEnd - pathStart))
                : "/" + std::string(url.substr(pathStart, pathEnd - pathStart));
        }
    }
    out.valid = !out.baseUrl.empty();
    return out;
}

std::string reqResultToString(drogon::ReqResult r) {
    switch (r) {
        case drogon::ReqResult::Ok: return {};
        case drogon::ReqResult::BadResponse: return "bad response from peer";
        case drogon::ReqResult::NetworkFailure: return "network failure";
        case drogon::ReqResult::BadServerAddress: return "bad server address";
        case drogon::ReqResult::Timeout: return "request timed out";
        case drogon::ReqResult::HandshakeError: return "TLS handshake error";
        case drogon::ReqResult::InvalidCertificate: return "invalid TLS certificate";
        case drogon::ReqResult::EncryptionFailure: return "TLS encryption failure";
        default: return "http client error";
    }
}

void applyHeaderLines(const drogon::HttpRequestPtr& req, const std::vector<std::string>& headers) {
    for (const auto& line : headers) {
        const auto colon = line.find(':');
        if (colon == std::string::npos || colon == 0) continue;
        std::string key = line.substr(0, colon);
        while (!key.empty() && (key.back() == ' ' || key.back() == '\t')) key.pop_back();
        std::size_t valStart = colon + 1;
        while (valStart < line.size() && (line[valStart] == ' ' || line[valStart] == '\t')) {
            ++valStart;
        }
        std::string val = line.substr(valStart);
        while (!val.empty() && (val.back() == '\r' || val.back() == '\n')) val.pop_back();
        // Interior CR/LF or whitespace/control in the key would smuggle a
        // second header line; drop the header instead of forwarding it.
        if (key.find_first_of(" \t\r\n") != std::string::npos ||
            val.find_first_of("\r\n") != std::string::npos) continue;

        std::string lowerKey = key;
        for (char& c : lowerKey) {
            c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        }
        if (lowerKey == "content-type") {
            req->setContentTypeString(val);
        } else {
            req->addHeader(std::move(key), std::move(val));
        }
    }
}

class ClientPool {
public:
    static ClientPool& instance() {
        static ClientPool pool;
        return pool;
    }

    drogon::HttpClientPtr acquire(const std::string& baseUrl) {
        // Round-robin across loops: hash affinity pinned every request to a
        // host (e.g. all Gemini calls) onto ONE event-loop thread, so one
        // slow callback stalled all of that host's traffic. Round-robin
        // accepts per-loop keep-alive pools (one client per host per loop)
        // in exchange for spreading callback work across all loops.
        const std::size_t idx = rr_.fetch_add(1, std::memory_order_relaxed) % loopCount_;
        trantor::EventLoop* loop = loops_.getLoop(idx);
        std::lock_guard<std::mutex> lock(mu_[idx]);
        auto& map = clients_[idx];
        auto it = map.find(baseUrl);
        if (it != map.end()) return it->second;

        // Bound distinct-host growth (caller-supplied URLs): evict an
        // arbitrary idle entry; in-flight requests hold their own shared_ptr.
        if (map.size() >= 64) map.erase(map.begin());
        auto client = drogon::HttpClient::newHttpClient(baseUrl, loop);
        map.emplace(baseUrl, client);
        return client;
    }

private:
    ClientPool() : loopCount_(clientLoopCount()), loops_(loopCount_, "HttpClientLoop") {
        loops_.start();
    }

    const std::size_t loopCount_;
    trantor::EventLoopThreadPool loops_;
    std::atomic<std::size_t> rr_{0};
    std::mutex mu_[kMaxClientLoops];
    std::unordered_map<std::string, drogon::HttpClientPtr> clients_[kMaxClientLoops];
};

HttpClient::Response executeRequest(const std::string& url,
                                    const drogon::HttpRequestPtr& req,
                                    long timeoutSec,
                                    bool captureContentType = false) {
    HttpClient::Response out;
    const ParsedUrl parsed = parseUrl(url);
    if (!parsed.valid) {
        out.error = "invalid url";
        return out;
    }

    req->setPath(parsed.pathAndQuery);
    auto client = ClientPool::instance().acquire(parsed.baseUrl);
    if (!client) {
        out.error = "http client init failed";
        return out;
    }

    auto promise = std::make_shared<std::promise<HttpClient::Response>>();
    auto future = promise->get_future();
    // The Drogon response is handed to the calling thread through this
    // holder and its body is copied THERE, not inside the callback: the
    // callback runs on a shared client event loop, and copying up to 16MB
    // of body on it stalls every other host pinned to that loop. Written
    // by the callback before set_value, read after future readiness
    // (happens-before via the promise), so no extra synchronization.
    auto captured = std::make_shared<drogon::HttpResponsePtr>();
    const double timeout = timeoutSec > 0 ? static_cast<double>(timeoutSec) : 8.0;

    try {
    client->sendRequest(
        req,
        [promise, captured](drogon::ReqResult result, const drogon::HttpResponsePtr& resp) {
            HttpClient::Response res;
            if (result != drogon::ReqResult::Ok || !resp) {
                res.code = 0;
                res.error = reqResultToString(result);
                promise->set_value(std::move(res));
                return;
            }

            // Hand the response to the calling thread; body copy, size cap
            // and header parsing happen there (see `captured` above).
            *captured = resp;
            res.code = static_cast<long>(resp->statusCode());
            promise->set_value(std::move(res));
        },
        timeout);
    } catch (...) {
        // A synchronous throw from sendRequest must not strand the future:
        // complete it with an error instead of hanging the caller forever.
        try {
            HttpClient::Response res;
            res.code = 0;
            res.error = "http client failure";
            promise->set_value(std::move(res));
        } catch (...) {
        }
    }
    // Bounded wait: drogon enforces its own timeout, but never block the
    // calling (pool) thread past it if the callback is somehow lost.
    const auto waitSec = static_cast<long long>(timeoutSec > 0 ? timeoutSec : 8) + 5;
    if (future.wait_for(std::chrono::seconds(waitSec)) != std::future_status::ready) {
        out.error = "http client timeout";
        return out;
    }
    HttpClient::Response res = future.get();
    if (res.code != 0 && captured && *captured) {
        const drogon::HttpResponsePtr& resp = *captured;
        const std::string_view body = resp->body();
        if (body.size() > kMaxResponseBodyBytes) {
            res.code = 0;
            res.error = "response body exceeded 16MB limit";
            return res;
        }
        res.body.assign(body.data(), body.size());
        const std::string& cl = resp->getHeader("content-length");
        if (!cl.empty()) {
            long long parsedLen = -1;
            auto [ptr, ec] = std::from_chars(cl.data(), cl.data() + cl.size(), parsedLen);
            if (ec == std::errc() && ptr == cl.data() + cl.size() && parsedLen >= 0) {
                res.contentLength = parsedLen;
            }
        }
        if (res.contentLength < 0 && !res.body.empty()) {
            res.contentLength = static_cast<long long>(res.body.size());
        }
        if (captureContentType) {
            res.contentType = resp->getHeader("content-type");
        }
    }
    return res;
}

}  // namespace

HttpClient::Response HttpClient::head(const std::string& url, long timeoutSec) {
    auto req = drogon::HttpRequest::newHttpRequest();
    req->setMethod(drogon::Head);
    return executeRequest(url, req, timeoutSec, true);
}

HttpClient::Response HttpClient::getRange(const std::string& url, long long start, long long end, long timeoutSec) {
    if (start < 0 || end < start || end - start > 4095) {
        Response res;
        res.error = "invalid range";
        return res;
    }
    auto req = drogon::HttpRequest::newHttpRequest();
    req->setMethod(drogon::Get);
    req->addHeader("Range", "bytes=" + std::to_string(start) + "-" + std::to_string(end));
    return executeRequest(url, req, timeoutSec);
}

HttpClient::Response HttpClient::deleteObject(const std::string& url, long timeoutSec) {
    auto req = drogon::HttpRequest::newHttpRequest();
    req->setMethod(drogon::Delete);
    return executeRequest(url, req, timeoutSec);
}

HttpClient::Response HttpClient::postJson(const std::string& url, const std::string& jsonBody,
                                          const std::string& bearerOrKey, bool isBearer, long timeoutSec) {
    auto req = drogon::HttpRequest::newHttpRequest();
    req->setMethod(drogon::Post);
    req->setContentTypeCode(drogon::CT_APPLICATION_JSON);
    if (isBearer) {
        req->addHeader("Authorization", "Bearer " + bearerOrKey);
    } else {
        req->addHeader("x-goog-api-key", bearerOrKey);
    }
    req->setBody(jsonBody);
    return executeRequest(url, req, timeoutSec);
}

HttpClient::Response HttpClient::postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                                     const std::vector<std::string>& headers, long timeoutSec) {
    auto req = drogon::HttpRequest::newHttpRequest();
    req->setMethod(drogon::Post);
    req->setContentTypeCode(drogon::CT_APPLICATION_JSON);
    applyHeaderLines(req, headers);
    req->setBody(jsonBody);
    return executeRequest(url, req, timeoutSec);
}

HttpClient::Response HttpClient::get(const std::string& url, const std::string& bearer, long timeoutSec) {
    std::vector<std::string> headers;
    if (!bearer.empty()) headers.emplace_back("Authorization: Bearer " + bearer);
    return getWithHeaders(url, headers, timeoutSec);
}

HttpClient::Response HttpClient::getWithHeaders(const std::string& url, const std::vector<std::string>& headers,
                                                long timeoutSec) {
    auto req = drogon::HttpRequest::newHttpRequest();
    req->setMethod(drogon::Get);
    applyHeaderLines(req, headers);
    return executeRequest(url, req, timeoutSec);
}

}  // namespace utils
