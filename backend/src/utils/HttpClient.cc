#include "HttpClient.h"

#include <curl/curl.h>

#include <arpa/inet.h>
#include <sys/socket.h>

#include <algorithm>
#include <cctype>
#include <charconv>
#include <cstring>
#include <mutex>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace utils {
namespace {

// C-2 streaming byte caps, enforced DURING transfer (write callback aborts
// past the limit; the over-cap body is never assigned to the response):
//   probes (getRange / HEAD) ...... 4KB range window
//   JSON/provider calls ........... 2MB
//   video-ish GET/POST URLs ....... 10MB
// Redirect policy (accepted): redirects are NOT followed (same as the old
// Drogon transport). A 3xx is returned as-is; callers treat code != 200 as
// failure. Concurrency is bounded by the caller worker pools, which
// WorkerPools sizes from the cgroup CPU quota (utils::cgroupCpuQuota) —
// the old Drogon loop pool is gone, so no separate loop count remains (M-8).
constexpr std::size_t kProbeMaxBodyBytes = 4096;
constexpr std::size_t kDefaultMaxBodyBytes = 2ULL * 1024ULL * 1024ULL;
constexpr std::size_t kVideoMaxBodyBytes = 10ULL * 1024ULL * 1024ULL;

bool looksLikeVideoUrl(std::string_view url) {
    const auto q = url.find_first_of("?#");
    const std::string_view path = q == std::string_view::npos ? url : url.substr(0, q);
    const auto dot = path.rfind('.');
    if (dot == std::string_view::npos) return false;
    std::string ext(path.substr(dot));
    for (char& c : ext) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return ext == ".mp4" || ext == ".mov" || ext == ".webm" || ext == ".mkv" ||
           ext == ".m4v" || ext == ".3gp" || ext == ".3g2";
}
std::size_t bodyLimitFor(const std::string& url) {
    return looksLikeVideoUrl(url) ? kVideoMaxBodyBytes : kDefaultMaxBodyBytes;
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
        if (b[0] >= 224) return true;
        return false;
    }
    if (inet_pton(AF_INET6, host.c_str(), b) == 1) {
        bool allZero = true;
        for (int i = 0; i < 16; ++i)
            if (b[i] != 0) { allZero = false; break; }
        if (allZero) return true;
        bool loopback = true;
        for (int i = 0; i < 15; ++i)
            if (b[i] != 0) { loopback = false; break; }
        if (loopback && b[15] == 1) return true;
        if ((b[0] & 0xFE) == 0xFC) return true;
        if (b[0] == 0xFE && (b[1] & 0xC0) == 0x80) return true;
        if (b[0] == 0xFF) return true;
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
    for (char& c : scheme) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    if (scheme != "http" && scheme != "https") return out;
    const auto hostStart = schemeEnd + 3;
    if (hostStart >= url.size()) return out;
    const auto pathStart = url.find_first_of("/?#", hostStart);
    const std::size_t hostEnd = pathStart == std::string_view::npos ? url.size() : pathStart;
    std::string hostPart(url.substr(hostStart, hostEnd - hostStart));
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
            pathEnd = pathStart;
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

// Validates caller header lines (same CR/LF smuggling rules as before) and
// returns clean "Key: Value" lines for CURLOPT_HTTPHEADER.
std::vector<std::string> sanitizeHeaderLines(const std::vector<std::string>& headers) {
    std::vector<std::string> out;
    out.reserve(headers.size());
    for (const auto& line : headers) {
        const auto colon = line.find(':');
        if (colon == std::string::npos || colon == 0) continue;
        std::string key = line.substr(0, colon);
        while (!key.empty() && (key.back() == ' ' || key.back() == '\t')) key.pop_back();
        std::size_t valStart = colon + 1;
        while (valStart < line.size() && (line[valStart] == ' ' || line[valStart] == '\t')) ++valStart;
        std::string val = line.substr(valStart);
        while (!val.empty() && (val.back() == '\r' || val.back() == '\n')) val.pop_back();
        if (key.find_first_of(" \t\r\n") != std::string::npos ||
            val.find_first_of("\r\n") != std::string::npos) continue;
        out.push_back(key + ": " + val);
    }
    return out;
}

struct Sink {
    std::string body;
    std::size_t maxBody{0};
    bool overflow{false};
    long long contentLength{-1};
    std::string contentType;
    bool captureContentType{false};
    bool expectBody{true};
};
std::size_t writeCb(void* ptr, std::size_t size, std::size_t nmemb, void* userdata) {
    Sink* s = static_cast<Sink*>(userdata);
    const std::size_t n = size * nmemb;
    if (s->overflow) return 0;
    if (s->expectBody && s->body.size() + n > s->maxBody) {
        s->overflow = true;
        return 0;  // abort transfer; body is never assigned over-cap
    }
    if (s->expectBody) s->body.append(static_cast<const char*>(ptr), n);
    return n;
}
std::size_t headerCb(void* ptr, std::size_t size, std::size_t nmemb, void* userdata) {
    Sink* s = static_cast<Sink*>(userdata);
    const std::size_t n = size * nmemb;
    const char* data = static_cast<const char*>(ptr);
    // Header lines end CRLF; match case-insensitively on the name.
    std::string_view line(data, n);
    const auto colon = line.find(':');
    if (colon != std::string_view::npos) {
        std::string_view name = line.substr(0, colon);
        std::string_view value = line.substr(colon + 1);
        while (!value.empty() && (value.front() == ' ' || value.front() == '\t')) value.remove_prefix(1);
        while (!value.empty() && (value.back() == ' ' || value.back() == '\t' ||
                                  value.back() == '\r' || value.back() == '\n'))
            value.remove_suffix(1);
        std::string lower(name);
        for (char& c : lower) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        if (lower == "content-length") {
            long long v = -1;
            const auto res = std::from_chars(value.data(), value.data() + value.size(), v);
            if (res.ec == std::errc() && res.ptr == value.data() + value.size() && v >= 0) {
                s->contentLength = v;
                // Pre-check: declared length over the cap aborts before body.
                if (s->expectBody && static_cast<unsigned long long>(v) > s->maxBody) {
                    s->overflow = true;
                    return 0;
                }
            }
        } else if (lower == "content-type" && s->captureContentType) {
            s->contentType.assign(value.data(), value.size());
        }
    }
    return n;
}

struct CurlRequest {
    std::string method;  // GET/HEAD/POST/DELETE
    std::vector<std::string> headers;
    std::string body;
    bool captureContentType{false};
    std::size_t maxBody{kDefaultMaxBodyBytes};
    bool expectBody{true};
};

HttpClient::Response executeRequest(const std::string& url, const CurlRequest& spec, long timeoutSec) {
    HttpClient::Response out;
    const ParsedUrl parsed = parseUrl(url);
    if (!parsed.valid) {
        out.error = "invalid url";
        return out;
    }
    static const bool globalInit = [] { return curl_global_init(CURL_GLOBAL_DEFAULT) == CURLE_OK; }();
    (void)globalInit;

    CURL* curl = curl_easy_init();
    if (!curl) {
        out.error = "http client init failed";
        return out;
    }
    struct CurlGuard {
        CURL* c;
        ~CurlGuard() { if (c) curl_easy_cleanup(c); }
    } guard{curl};

    const std::string fullUrl = parsed.baseUrl + parsed.pathAndQuery;
    const long timeout = timeoutSec > 0 ? timeoutSec : 8L;
    Sink sink;
    sink.maxBody = spec.maxBody;
    sink.expectBody = spec.expectBody;
    sink.captureContentType = spec.captureContentType;

    curl_slist* headerList = nullptr;
    for (const auto& h : spec.headers) headerList = curl_slist_append(headerList, h.c_str());
    struct SlistGuard {
        curl_slist* l;
        ~SlistGuard() { if (l) curl_slist_free_all(l); }
    } slistGuard{headerList};

    curl_easy_setopt(curl, CURLOPT_URL, fullUrl.c_str());
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, std::min<long>(timeout, 5L));
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 0L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headerList);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, &writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &sink);
    curl_easy_setopt(curl, CURLOPT_HEADERFUNCTION, &headerCb);
    curl_easy_setopt(curl, CURLOPT_HEADERDATA, &sink);
    if (spec.method == "HEAD") {
        curl_easy_setopt(curl, CURLOPT_NOBODY, 1L);
    } else if (spec.method == "POST") {
        curl_easy_setopt(curl, CURLOPT_POST, 1L);
        curl_easy_setopt(curl, CURLOPT_POSTFIELDS, spec.body.data());
        curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, static_cast<long>(spec.body.size()));
    } else if (spec.method == "DELETE") {
        curl_easy_setopt(curl, CURLOPT_CUSTOMREQUEST, "DELETE");
    } else {
        curl_easy_setopt(curl, CURLOPT_HTTPGET, 1L);
    }

    const CURLcode rc = curl_easy_perform(curl);
    long httpCode = 0;
    curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &httpCode);
    if (sink.overflow) {
        out.code = 0;
        out.error = "response body exceeded " + std::to_string(spec.maxBody) + " byte limit";
        return out;
    }
    if (rc != CURLE_OK) {
        out.code = 0;
        out.error = curl_easy_strerror(rc);
        return out;
    }
    out.code = httpCode;
    out.body = std::move(sink.body);
    out.contentLength = sink.contentLength;
    if (out.contentLength < 0 && !out.body.empty())
        out.contentLength = static_cast<long long>(out.body.size());
    if (spec.captureContentType) out.contentType = std::move(sink.contentType);
    return out;
}

}  // namespace

HttpClient::Response HttpClient::head(const std::string& url, long timeoutSec) {
    CurlRequest spec;
    spec.method = "HEAD";
    spec.captureContentType = true;
    spec.maxBody = 0;
    spec.expectBody = false;  // HEAD has no body; Content-Length stays informational
    return executeRequest(url, spec, timeoutSec);
}

HttpClient::Response HttpClient::getRange(const std::string& url, long long start, long long end, long timeoutSec) {
    if (start < 0 || end < start || end - start > 4095) {
        Response res;
        res.error = "invalid range";
        return res;
    }
    CurlRequest spec;
    spec.method = "GET";
    spec.headers.push_back("Range: bytes=" + std::to_string(start) + "-" + std::to_string(end));
    spec.maxBody = kProbeMaxBodyBytes;
    Response res = executeRequest(url, spec, timeoutSec);
    // Require 206: a 200 means the server ignored Range and the bytes are
    // not a probe window (discard them rather than validating wrong data).
    if (res.code != 206) {
        if (res.error.empty()) res.error = "range request not honored (expected 206)";
        res.body.clear();
    }
    return res;
}

HttpClient::Response HttpClient::deleteObject(const std::string& url, long timeoutSec) {
    CurlRequest spec;
    spec.method = "DELETE";
    spec.maxBody = bodyLimitFor(url);
    return executeRequest(url, spec, timeoutSec);
}

HttpClient::Response HttpClient::postJson(const std::string& url, const std::string& jsonBody,
                                          const std::string& bearerOrKey, bool isBearer, long timeoutSec) {
    CurlRequest spec;
    spec.method = "POST";
    spec.body = jsonBody;
    spec.maxBody = bodyLimitFor(url);
    spec.headers.push_back("Content-Type: application/json");
    if (isBearer) spec.headers.push_back("Authorization: Bearer " + bearerOrKey);
    else spec.headers.push_back("x-goog-api-key: " + bearerOrKey);
    return executeRequest(url, spec, timeoutSec);
}

HttpClient::Response HttpClient::postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                                     const std::vector<std::string>& headers, long timeoutSec) {
    CurlRequest spec;
    spec.method = "POST";
    spec.body = jsonBody;
    spec.maxBody = bodyLimitFor(url);
    spec.headers.push_back("Content-Type: application/json");
    auto clean = sanitizeHeaderLines(headers);
    spec.headers.insert(spec.headers.end(), clean.begin(), clean.end());
    return executeRequest(url, spec, timeoutSec);
}

HttpClient::Response HttpClient::get(const std::string& url, const std::string& bearer, long timeoutSec) {
    std::vector<std::string> headers;
    if (!bearer.empty()) headers.emplace_back("Authorization: Bearer " + bearer);
    return getWithHeaders(url, headers, timeoutSec);
}

HttpClient::Response HttpClient::getWithHeaders(const std::string& url, const std::vector<std::string>& headers,
                                                long timeoutSec) {
    CurlRequest spec;
    spec.method = "GET";
    spec.maxBody = bodyLimitFor(url);
    spec.headers = sanitizeHeaderLines(headers);
    return executeRequest(url, spec, timeoutSec);
}

}  // namespace utils
