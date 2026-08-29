#pragma once
#include <string>
#include <memory>
#include <vector>
#include <curl/curl.h>

/**
 * Thin RAII wrapper around libcurl — pointer-safe + lightweight.
 * Fix P1: كل طلب ينشئ CURL* خاص به (لا مشاركة + لا mutex) => يتحمل آلاف الطلبات المتزامنة
 * بدون حجب. RAII عبر curl_easy_cleanup + curl_slist_free_all لكل استدعاء.
 * Used for FCM, Gemini 2.5 Flash, Groq.
 */
namespace utils {

class HttpClient {
public:
    HttpClient() = default;
    ~HttpClient() = default;
    HttpClient(const HttpClient&) = delete;
    HttpClient& operator=(const HttpClient&) = delete;

    struct Response { long code = 0; std::string body; std::string error; };

    // POST json with headers, body is json string
    Response postJson(const std::string& url, const std::string& jsonBody,
                      const std::string& bearerOrKey, bool isBearer = true);

    // POST json with raw headers vector
    Response postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                 const std::vector<std::string>& headers);

    Response get(const std::string& url, const std::string& bearer);

private:
    static size_t writeCb(char* ptr, size_t size, size_t nmemb, void* userdata);
};

} // namespace utils
