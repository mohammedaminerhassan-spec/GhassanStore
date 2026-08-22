#pragma once
#include <string>
#include <memory>
#include <vector>
#include <mutex>
#include <curl/curl.h>

/**
 * Thin RAII wrapper around libcurl — smart pointers, no leaks.
 * Used for FCM, Gemini 2.5 Flash, Groq.
 */
namespace apputils {

class HttpClient {
public:
    HttpClient();
    ~HttpClient();
    HttpClient(const HttpClient&) = delete;
    HttpClient& operator=(const HttpClient&) = delete;

    struct Response { long code = 0; std::string body; };

    // POST json with headers, body is json string
    Response postJson(const std::string& url, const std::string& jsonBody,
                      const std::string& bearerOrKey, bool isBearer = true);

    // POST json with raw headers vector
    Response postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                 const std::vector<std::string>& headers);

    Response get(const std::string& url, const std::string& bearer);
    Response getSimple(const std::string& url);

private:
    CURL* curl_;
    struct curl_slist* headers_ = nullptr;
    mutable std::mutex mtx_;
    static size_t writeCb(char* ptr, size_t size, size_t nmemb, void* userdata);
};

} // namespace apputils
