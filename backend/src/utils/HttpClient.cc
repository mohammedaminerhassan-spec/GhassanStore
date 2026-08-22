#include "HttpClient.h"

namespace apputils {

HttpClient::HttpClient() {
    curl_ = curl_easy_init();
}

HttpClient::~HttpClient() {
    if (headers_) curl_slist_free_all(headers_);
    if (curl_) curl_easy_cleanup(curl_);
}

size_t HttpClient::writeCb(char* ptr, size_t size, size_t nmemb, void* userdata) {
    auto* str = static_cast<std::string*>(userdata);
    str->append(ptr, size * nmemb);
    return size * nmemb;
}

HttpClient::Response HttpClient::postJson(const std::string& url, const std::string& jsonBody,
                                          const std::string& bearerOrKey, bool isBearer) {
    std::lock_guard<std::mutex> lk(mtx_);
    Response res;
    if (!curl_) return res;
    std::string auth = isBearer ? ("Authorization: Bearer " + bearerOrKey) : ("x-goog-api-key: " + bearerOrKey);
    // reset headers
    if (headers_) { curl_slist_free_all(headers_); headers_=nullptr; }
    headers_ = curl_slist_append(headers_, "Content-Type: application/json");
    headers_ = curl_slist_append(headers_, auth.c_str());

    curl_easy_reset(curl_);
    curl_easy_setopt(curl_, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl_, CURLOPT_POST, 1L);
    curl_easy_setopt(curl_, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl_, CURLOPT_HTTPHEADER, headers_);
    curl_easy_setopt(curl_, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl_, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl_, CURLOPT_TIMEOUT, 30L);
    curl_easy_setopt(curl_, CURLOPT_FOLLOWLOCATION, 1L);

    CURLcode code = curl_easy_perform(curl_);
    if (code == CURLE_OK) curl_easy_getinfo(curl_, CURLINFO_RESPONSE_CODE, &res.code);
    return res;
}

HttpClient::Response HttpClient::postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                                     const std::vector<std::string>& headers) {
    std::lock_guard<std::mutex> lk(mtx_);
    Response res;
    if (!curl_) return res;
    if (headers_) { curl_slist_free_all(headers_); headers_=nullptr; }
    for (auto &h : headers) headers_ = curl_slist_append(headers_, h.c_str());
    curl_easy_reset(curl_);
    curl_easy_setopt(curl_, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl_, CURLOPT_POST, 1L);
    curl_easy_setopt(curl_, CURLOPT_POSTFIELDS, jsonBody.c_str());
    curl_easy_setopt(curl_, CURLOPT_HTTPHEADER, headers_);
    curl_easy_setopt(curl_, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl_, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl_, CURLOPT_TIMEOUT, 30L);
    auto c = curl_easy_perform(curl_);
    if (c==CURLE_OK) curl_easy_getinfo(curl_, CURLINFO_RESPONSE_CODE, &res.code);
    return res;
}

HttpClient::Response HttpClient::get(const std::string& url, const std::string& bearer) {
    std::lock_guard<std::mutex> lk(mtx_);
    Response res;
    if (!curl_) return res;
    if (headers_) { curl_slist_free_all(headers_); headers_=nullptr; }
    std::string auth = "Authorization: Bearer " + bearer;
    headers_ = curl_slist_append(headers_, auth.c_str());
    curl_easy_reset(curl_);
    curl_easy_setopt(curl_, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl_, CURLOPT_HTTPGET, 1L);
    curl_easy_setopt(curl_, CURLOPT_HTTPHEADER, headers_);
    curl_easy_setopt(curl_, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl_, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl_, CURLOPT_TIMEOUT, 30L);
    auto c = curl_easy_perform(curl_);
    if (c==CURLE_OK) curl_easy_getinfo(curl_, CURLINFO_RESPONSE_CODE, &res.code);
    return res;
}

HttpClient::Response HttpClient::getSimple(const std::string& url) {
    std::lock_guard<std::mutex> lk(mtx_);
    Response res;
    if (!curl_) return res;
    if (headers_) { curl_slist_free_all(headers_); headers_=nullptr; }
    curl_easy_reset(curl_);
    curl_easy_setopt(curl_, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl_, CURLOPT_HTTPGET, 1L);
    curl_easy_setopt(curl_, CURLOPT_WRITEFUNCTION, writeCb);
    curl_easy_setopt(curl_, CURLOPT_WRITEDATA, &res.body);
    curl_easy_setopt(curl_, CURLOPT_TIMEOUT, 10L);
    curl_easy_setopt(curl_, CURLOPT_FOLLOWLOCATION, 1L);
    auto c = curl_easy_perform(curl_);
    if (c==CURLE_OK) curl_easy_getinfo(curl_, CURLINFO_RESPONSE_CODE, &res.code);
    return res;
}

} // namespace apputils
