#include "HttpClient.h"
#include <mutex>

namespace utils {

std::once_flag HttpClient::initFlag_;

size_t HttpClient::writeCb(char* ptr, size_t size, size_t nmemb, void* userdata) {
    auto* str = static_cast<std::string*>(userdata);
    size_t chunk = size * nmemb;
    constexpr size_t MAX_BODY = 2*1024*1024;
    // P1.24 FIX: check BEFORE append to avoid temporary 2MB+ overage
    if (str->size() + chunk > MAX_BODY) return 0; // abort transfer before RAM bomb
    // reserve ahead to avoid repeated reallocs for typical JSON (1-50KB) — only once
    if (str->empty() && str->capacity() < 4096) str->reserve(4096);
    str->append(ptr, chunk);
    return chunk;
}

void HttpClient::ensureGlobalInit() {
    std::call_once(initFlag_, []{ curl_global_init(CURL_GLOBAL_DEFAULT); });
}

HttpClient::HttpClient() { ensureGlobalInit(); }

// Thread-local CURL handle reused via curl_easy_reset -> zero alloc per request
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

HttpClient::Response HttpClient::postJson(const std::string& url, const std::string& jsonBody,
                                           const std::string& bearerOrKey, bool isBearer) {
    Response res;
    res.body.reserve(2048);
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* headers = nullptr;
    // RAII for headers
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    std::string auth = isBearer ? ("Authorization: Bearer " + bearerOrKey) : ("x-goog-api-key: " + bearerOrKey);
    headers = curl_slist_append(headers, "Content-Type: application/json");
    headers = curl_slist_append(headers, auth.c_str());
    hdrGuard.reset(headers);

    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_POST, 1L);
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)jsonBody.size());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, 15L);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 5L);
    // P2 FIX: لا تتبع redirects — الـredirect كان يعيد إرسال Authorization
    // وx-goog-api-key للهوست الجديد (تسريب credential). كل المزودين origins
    // ثابتة https بلا redirect مشروع.
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 0L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 3L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_NODELAY, 1L);
    curl_easy_setopt(curl, CURLOPT_BUFFERSIZE, 16384L);
    curl_easy_setopt(curl, CURLOPT_ACCEPT_ENCODING, ""); // gzip

    CURLcode code = curl_easy_perform(curl);
    if (code == CURLE_OK) curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
    else res.error = curl_easy_strerror(code);

    // headers freed by hdrGuard, curl NOT freed (reused)
    return res;
}

HttpClient::Response HttpClient::postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                                     const std::vector<std::string>& headers) {
    Response res;
    res.body.reserve(2048);
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* hlist = nullptr;
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    for (auto &h : headers) hlist = curl_slist_append(hlist, h.c_str());
    hdrGuard.reset(hlist);
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_POST, 1L);
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)jsonBody.size());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, hlist);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, 15L);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 5L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 3L);
    // P2 FIX: نفس منع الـredirect (تسريب Authorization) — انظر postJson.
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 0L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_NODELAY, 1L);
    curl_easy_setopt(curl, CURLOPT_BUFFERSIZE, 16384L);
    curl_easy_setopt(curl, CURLOPT_ACCEPT_ENCODING, "");
    auto c = curl_easy_perform(curl);
    if (c==CURLE_OK) curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
    else res.error = curl_easy_strerror(c);
    return res;
}

HttpClient::Response HttpClient::get(const std::string& url, const std::string& bearer) {
    Response res;
    res.body.reserve(2048);
    CURL* curl = getThreadCurl();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* headers = nullptr;
    auto hdrGuard = std::unique_ptr<struct curl_slist, decltype(&curl_slist_free_all)>(nullptr, &curl_slist_free_all);
    if (!bearer.empty()) {
        std::string auth = "Authorization: Bearer " + bearer;
        headers = curl_slist_append(headers, auth.c_str());
        hdrGuard.reset(headers);
    }
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_HTTPGET, 1L);
    if (headers) {
        curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
    }
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, 15L);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 5L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 3L);
    // P2 FIX: نفس منع الـredirect (تسريب Bearer) — انظر postJson.
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 0L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_NODELAY, 1L);
    curl_easy_setopt(curl, CURLOPT_BUFFERSIZE, 16384L);
    auto c = curl_easy_perform(curl);
    if (c==CURLE_OK) curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
    else res.error = curl_easy_strerror(c);
    return res;
}

} // namespace utils
