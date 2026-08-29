#include "HttpClient.h"

namespace utils {

size_t HttpClient::writeCb(char* ptr, size_t size, size_t nmemb, void* userdata) {
    auto* str = static_cast<std::string*>(userdata);
    str->append(ptr, size * nmemb);
    return size * nmemb;
}

HttpClient::Response HttpClient::postJson(const std::string& url, const std::string& jsonBody,
                                          const std::string& bearerOrKey, bool isBearer) {
    Response res;
    CURL* curl = curl_easy_init();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* headers = nullptr;
    std::string auth = isBearer ? ("Authorization: Bearer " + bearerOrKey) : ("x-goog-api-key: " + bearerOrKey);
    headers = curl_slist_append(headers, "Content-Type: application/json");
    headers = curl_slist_append(headers, auth.c_str());

    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_POST, 1L);
    curl_easy_setopt(curl, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE, (long)jsonBody.size());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, 15L);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 5L);
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 1L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 3L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    curl_easy_setopt(curl, CURLOPT_ACCEPT_ENCODING, ""); // gzip

    CURLcode code = curl_easy_perform(curl);
    if (code == CURLE_OK) curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
    else res.error = curl_easy_strerror(code);

    curl_slist_free_all(headers);
    curl_easy_cleanup(curl);
    return res;
}

HttpClient::Response HttpClient::postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                                     const std::vector<std::string>& headers) {
    Response res;
    CURL* curl = curl_easy_init();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* hlist = nullptr;
    for (auto &h : headers) hlist = curl_slist_append(hlist, h.c_str());
    // ensure content-type if not provided
    bool hasCT = false;
    for (auto &h: headers) if (h.find("Content-Type") != std::string::npos) hasCT=true;
    if (!hasCT && !jsonBody.empty()) {
        // if body looks like json, add header. For token exchange (form), caller passes correct header
        // keep as is
    }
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
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 1L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    curl_easy_setopt(curl, CURLOPT_ACCEPT_ENCODING, "");
    auto c = curl_easy_perform(curl);
    if (c==CURLE_OK) curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
    else res.error = curl_easy_strerror(c);
    curl_slist_free_all(hlist);
    curl_easy_cleanup(curl);
    return res;
}

HttpClient::Response HttpClient::get(const std::string& url, const std::string& bearer) {
    Response res;
    CURL* curl = curl_easy_init();
    if (!curl) { res.error = "curl init failed"; return res; }
    struct curl_slist* headers = nullptr;
    std::string auth = "Authorization: Bearer " + bearer;
    headers = curl_slist_append(headers, auth.c_str());
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_HTTPGET, 1L);
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, headers);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, 15L);
    curl_easy_setopt(curl, CURLOPT_CONNECTTIMEOUT, 5L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYPEER, 1L);
    curl_easy_setopt(curl, CURLOPT_SSL_VERIFYHOST, 2L);
    curl_easy_setopt(curl, CURLOPT_MAXREDIRS, 3L);
    curl_easy_setopt(curl, CURLOPT_FOLLOWLOCATION, 1L);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_TCP_KEEPALIVE, 1L);
    auto c = curl_easy_perform(curl);
    if (c==CURLE_OK) curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &res.code);
    else res.error = curl_easy_strerror(c);
    curl_slist_free_all(headers);
    curl_easy_cleanup(curl);
    return res;
}

} // namespace utils
