#pragma once
#include <string>
#include <memory>
#include <vector>
#include <mutex>
#include <curl/curl.h>
namespace utils {
class HttpClient {
public:
    HttpClient();
    ~HttpClient() = default;
    HttpClient(const HttpClient&) = delete;
    HttpClient& operator=(const HttpClient&) = delete;
    struct Response {
        long code = 0;
        long long contentLength = -1;
        std::string body;
        std::string error;
        std::string contentType;  // populated by head() from response headers
    };
    Response head(const std::string& url, long timeoutSec = 8L);
    Response getRange(const std::string& url, long long start, long long end, long timeoutSec = 8L);
    Response deleteObject(const std::string& url, long timeoutSec = 8L);
    Response deleteWithBasicAuthAndBody(const std::string& url,
                                        const std::string& username,
                                        const std::string& password,
                                        const std::string& body,
                                        long timeoutSec = 8L);
    Response postJson(const std::string& url, const std::string& jsonBody,
                      const std::string& bearerOrKey, bool isBearer = true, long timeoutSec = 8L);
    Response postJsonWithHeaders(const std::string& url, const std::string& jsonBody,
                                 const std::vector<std::string>& headers, long timeoutSec = 8L);
    Response get(const std::string& url, const std::string& bearer, long timeoutSec = 8L);
    Response getWithHeaders(const std::string& url, const std::vector<std::string>& headers,
                            long timeoutSec = 8L);
private:
    static size_t writeCb(char* ptr, size_t size, size_t nmemb, void* userdata);
    static size_t headerCb(char* ptr, size_t size, size_t nmemb, void* userdata);
    static void ensureGlobalInit();
    static CURL* getThreadCurl();
    static void applyCommon(CURL* curl, long timeoutSec);
    static Response perform(CURL* curl, Response&& res);
    static std::once_flag initFlag_;
};
}
