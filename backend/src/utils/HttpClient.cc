#include "HttpClient.h"
#include <mutex>
namespace utils {
std::once_flag HttpClient::initFlag_;
thread_local char g_curlErrBuf[CURL_ERROR_SIZE];
size_t HttpClient::writeCb(char* ptr, size_t size, size_t nmemb, void* userdata) {
    auto* str = static_cast<std::string*>(userdata);
    size_t chunk = size * nmemb;
    constexpr size_t MAX_BODY = 16*1024*1024;
    if (str->size() + chunk > MAX_BODY) return 0;
    if (str->empty() && str->capacity() < 4096) str->reserve(4096);
    str->append(ptr, chunk);
    return chunk;
}
size_t HttpClient::headerCb(char* ptr, size_t size, size_t nmemb, void* userdata) {
    auto* out = static_cast<std::string*>(userdata);
    const std::string line(ptr, size * nmemb);
    const std::string prefix = "content-type:";
    if (line.size() > prefix.size()) {
        bool match = true;
        for (std::size_t i = 0; i < prefix.size(); ++i) {
            char c = line[i];
            if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
            if (c != prefix[i]) { match = false; break; }
        }
        if (match) {
            std::string v = line.substr(prefix.size());
            while (!v.empty() && (v.back() == '\r' || v.back() == '\n' || v.back() == ' ' || v.back() == '\t')) v.pop_back();
            const std::size_t b = v.find_first_not_of(" \t");
            if (b != std::string::npos) *out = v.substr(b);
        }
    }
    return size * nmemb;
}
void HttpClient::ensureGlobalInit() {
    std::call_once(initFlag_, []{ curl_global_init(CURL_GLOBAL_DEFAULT); });
}
HttpClient::HttpClient() { ensureGlobalInit(); }
CURL* HttpClient::getThreadCurl() {
    thread_local CURL* tl = nullptr;
    thread_local struct Cleaner { ~Cleaner(){ if(tl) curl_easy_cleanup(tl); } } cleaner;
    if (!tl) {
        tl = curl_easy_init();
    } else {
        curl_easy_reset(tl);
    }
    return tl;
}
void HttpClient::applyCommon(CURL* curl, long timeoutSec) {
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, static_cast<long>(timeoutSec));
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 3L);
    curl_easy_setopt(curl, CURLOPT_LOW_SPEED_LIMIT, 1024L);
    // 15s, not 5s: LLM providers legitimately take 5-10s before the first
    // body byte (time-to-first-token). A 5s low-speed window aborted those
    // requests with CURLE_OPERATION_TIMEDOUT (HTTP 0) even though the
    // provider was healthy — Gemini moderation failed exactly this way.
    // Scale with the caller's budget: a 60s video-moderation POST must not
    // be aborted by a 15s low-speed window while the provider thinks.
    curl_easy_setopt(curl, CURLOPT_LOW_SPEED_TIME, timeoutSec > 15L ? timeoutSec : 15L);
    g_curlErrBuf[0] = '\0';
    curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, g_curlErrBuf);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 0L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 0L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_NODELAY, 1L);
    curl_easy_setopt(curl, CURLOPT_BUFFERSIZE, 16384L);
    curl_easy_setopt(curl, CURLOPT_ACCEPT_ENCODING, "");
#if LIBCURL_VERSION_NUM >= 0x073100
    curl_easy_setopt(curl, CURLOPT_HTTP_VERSION, CURL_HTTP_VERSION_2TLS);
#else
    curl_easy_setopt(curl, CURLOPT_HTTP_VERSION, CURL_HTTP_VERSION_1_1);
#endif
}
HttpClient::Response HttpClient::perform(CURL* curl, Response&& res) {
    CURLcode code = curl_easy_perform(curl);
    if (code == CURLE_OK) {
        curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
#if LIBCURL_VERSION_NUM >= 0x073700
        curl_off_t length = -1;
        if (curl_easy_getinfo(curl, CURLINFO_CONTENT_LENGTH_DOWNLOAD_T, &length) == CURLE_OK &&
            length >= 0) {
            res.contentLength = static_cast<long long>(length);
        }
#else
        double length = -1.0;
        if (curl_easy_getinfo(curl, CURLINFO_CONTENT_LENGTH_DOWNLOAD, &length) == CURLE_OK &&
            length >= 0.0) {
            res.contentLength = static_cast<long long>(length);
        }
#endif
    } else {
        res.code = 0;
        // Prefer libcurl's detailed error buffer (e.g. "Operation timed out
        // after 5000 milliseconds with 0 bytes received") over the generic
        // strerror text — callers log this, and the detail is what makes
        // transport failures diagnosable from logs alone.
        res.error = g_curlErrBuf[0] ? std::string(g_curlErrBuf) : curl_easy_strerror(code);
        res.body.clear();
    }
    return std::move(res);
}
HttpClient::Response HttpClient::head(const std::string& url, long timeoutSec) {
    Response res;
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_NOBODY, 1L);
    curl_easy_setopt(curl, CURLOPT_HEADERFUNCTION, &HttpClient::headerCb);
    curl_easy_setopt(curl, CURLOPT_HEADERDATA, &res.contentType);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}
HttpClient::Response HttpClient::getRange(const std::string& url, long long start, long long end, long timeoutSec) {
    Response res;
    if (start < 0 || end < start || end - start > 4095) {
        res.error = "invalid range";
        return res;
    }
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    const std::string range = std::to_string(start) + "-" + std::to_string(end);
    res.body.reserve(static_cast<std::size_t>(end - start + 1));
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_HTTPGET, 1L);
    curl_easy_setopt(curl, CURLOPT_RANGE, range.c_str());
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}

HttpClient::Response HttpClient::deleteObject(const std::string& url, long timeoutSec) {
    Response res;
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    res.body.reserve(256);
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_CUSTOMREQUEST, "DELETE");
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}

HttpClient::Response HttpClient::deleteWithBasicAuthAndBody(const std::string& url,
                                                            const std::string& username,
                                                            const std::string& password,
                                                            const std::string& body,
                                                            long timeoutSec) {
    Response res;
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* headers = nullptr;
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    headers = curl_slist_append(headers, "Content-Type: application/x-www-form-urlencoded");
    hdrGuard.reset(headers);
    res.body.reserve(1024);
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, body.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, static_cast<long>(body.size()));
    curl_easy_setopt(curl, CURLOPT_CUSTOMREQUEST, "DELETE");
    curl_easy_setopt(curl, CURLOPT_HTTPAUTH, CURLAUTH_BASIC);
    curl_easy_setopt(curl, CURLOPT_USERNAME, username.c_str());
    curl_easy_setopt(curl, CURLOPT_PASSWORD, password.c_str());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}
HttpClient::Response HttpClient::postJson(const std::string& url, const std::string& jsonBody,
                                           const std::string& bearerOrKey, bool isBearer, long timeoutSec) {
    Response res;
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* headers = nullptr;
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    std::string auth = isBearer ? ("Authorization: Bearer " + bearerOrKey) : ("x-goog-api-key: " + bearerOrKey);
    headers = curl_slist_append(headers, "Content-Type: application/json");
    headers = curl_slist_append(headers, auth.c_str());
    hdrGuard.reset(headers);
    res.body.reserve(2048);
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_POST, 1L);
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)jsonBody.size());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}
HttpClient::Response HttpClient::postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                                     const std::vector<std::string>& headers, long timeoutSec) {
    Response res;
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* hlist = nullptr;
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    for (auto &h : headers) hlist = curl_slist_append(hlist, h.c_str());
    hdrGuard.reset(hlist);
    res.body.reserve(2048);
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_POST, 1L);
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)jsonBody.size());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, hlist);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}
HttpClient::Response HttpClient::get(const std::string& url, const std::string& bearer, long timeoutSec) {
    std::vector<std::string> headers;
    if (!bearer.empty()) headers.emplace_back("Authorization: Bearer " + bearer);
    return getWithHeaders(url, headers, timeoutSec);
}
HttpClient::Response HttpClient::getWithHeaders(const std::string& url, const std::vector<std::string>& headers,
                                                long timeoutSec) {
    Response res;
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* hlist = nullptr;
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    for (auto &h : headers) hlist = curl_slist_append(hlist, h.c_str());
    if (hlist) hdrGuard.reset(hlist);
    res.body.reserve(2048);
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_HTTPGET, 1L);
    if (hlist) curl_easy_setopt(curl, CURLOPT_HTTPHEADER, hlist);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    applyCommon(curl, timeoutSec);
    return perform(curl, std::move(res));
}
}
