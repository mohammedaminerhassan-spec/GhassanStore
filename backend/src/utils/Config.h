#pragma once
#include <string>
#include <optional>
#include <vector>
#include <unordered_map>
#include <mutex>
#include <stdexcept>
#include <algorithm>
#include <cstdlib>
#include <cctype>
#include "ApiUtil.h"
namespace utils {
// Strict boolean environment parsing for safety escape hatches.
//
// Accepts only 1/true (case-insensitive) as true and 0/false as false.
// Unset, empty and whitespace-only values are treated as "not set" (false)
// without being reported. Any other non-empty value is rejected (false) and
// flagged through `ignored` so the caller can log a single warning that names
// the variable but never echoes the value. This fails closed: a stray API key pasted
// into a boolean variable can never enable a permissive mode.
inline bool strictEnvBool(const char* name, bool* ignored = nullptr) {
    if (ignored) *ignored = false;
    const char* v = std::getenv(name);
    if (!v || !*v) return false;
    std::string s(v);
    std::transform(s.begin(), s.end(), s.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    const auto first = s.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return false;
    const auto last = s.find_last_not_of(" \t\r\n");
    s = s.substr(first, last - first + 1);
    if (s == "1" || s == "true") return true;
    if (s == "0" || s == "false") return false;
    if (ignored) *ignored = true;
    return false;
}
// RFC 3986 userinfo percent-encoding for Redis URLs: passwords containing
// @:/%#? would otherwise corrupt the URL authority or redirect the host.
inline std::string uriEncodeUserinfo(const std::string& v) {
    static const char* hex = "0123456789ABCDEF";
    std::string o;
    o.reserve(v.size());
    for (unsigned char c : v) {
        const bool unreserved = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                                (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_' || c == '~';
        if (unreserved) {
            o.push_back(static_cast<char>(c));
        } else {
            o.push_back('%');
            o.push_back(hex[(c >> 4) & 0x0F]);
            o.push_back(hex[c & 0x0F]);
        }
    }
    return o;
}
inline std::string escapeConnArg(const std::string& v) {
    std::string o;
    o.reserve(v.size() + 2);
    o.push_back('\'');
    for (char c : v) {
        if (c == '\\' || c == '\'') o.push_back('\\');
        o.push_back(c);
    }
    o.push_back('\'');
    return o;
}
struct DatabaseConfig {
    std::string host;
    int port = 5432;
    std::string dbname;
    std::string user;
    std::string password;
    std::string sslmode = "require";
    int maxConnections = 16;
};
struct RedisConfig {
    std::string host = "127.0.0.1";
    int port = 6379;
    std::string username;
    std::string password;
    int poolSize = 16;
};
struct JwtConfig {
    std::string secret;
    std::string issuer = "ghassanstore";
    std::string audience = "ghassanstore-api";
    int accessTokenTtlMinutes = 15;
    int refreshTokenTtlDays = 7;
};
struct FcmConfig {
    std::string projectId;
    std::string serviceAccountJson;
};
struct AgoraConfig {
    std::string appId;
    std::string appCertificate;
};
struct PayPalConfig {
    std::string clientId;
    std::string secret;
    std::string mode = "sandbox";
    std::string webhookId;
    std::string baseUrl;
    std::string currency = "USD";
    std::string monthlyAmount = "49.00";
    std::string yearlyAmount = "499.00";
};
struct MediaConfig {
    std::string storageMode = "local";
    std::string cdnBaseUrl;
    std::string uploadEndpoint;
    std::string uploadBucket;
    std::string uploadRegion = "auto";
    std::string uploadAccessKeyId;
    std::string uploadSecretAccessKey;
    std::string uploadPublicBase;
    long long uploadMaxBytes = 64 * 1024 * 1024;
    int uploadExpires = 900;
    long long dailyQuotaMb = 512;
    int purgeRetainDays = 7;
    int orphanGraceDays = 1;
};
struct WorkerPoolConfig {
    int cpuThreads = 2;
    int criticalThreads = 3;
    int callThreads = 1;
    int adminThreads = 1;
    int healthThreads = 1;
    int readThreads = 4;
    int chatThreads = 2;
    int notifThreads = 2;
    int mediaThreads = 1;
    int webhookThreads = 1;
    int moderationThreads = 2;
    int aiThreads = 2;
    int authThreads = 2;
    int analyticsThreads = 1;
    int metricsThreads = 1;
    // Queue capacities
    size_t cpuQueueCapacity = 128;
    size_t criticalQueueCapacity = 128;
    size_t callQueueCapacity = 32;
    size_t adminQueueCapacity = 16;
    size_t healthQueueCapacity = 8;
    size_t readQueueCapacity = 128;
    size_t chatQueueCapacity = 128;
    size_t notifQueueCapacity = 128;
    size_t mediaQueueCapacity = 16;
    size_t webhookQueueCapacity = 64;
    size_t moderationQueueCapacity = 32;
    size_t aiQueueCapacity = 32;
    size_t authQueueCapacity = 32;
    size_t analyticsQueueCapacity = 64;
    size_t metricsQueueCapacity = 64;
};
struct GovernorConfig {
    int lightLimit = 2048;
    int normalLimit = 128;
    int heavyLimit = 12;
    int bulkLimit = 2;
};
struct LoggingConfig {
    std::string level = "INFO";
};
struct ServerConfig {
    int drogonThreads = 2;
    int wsMaxConnections = 8000;
    bool wsMultiInstance = false;
    int shutdownDrainSeconds = 5;
};
struct AppConfig {
    DatabaseConfig database;
    RedisConfig redis;
    JwtConfig jwt;
    FcmConfig fcm;
    AgoraConfig agora;
    PayPalConfig paypal;
    MediaConfig media;
    WorkerPoolConfig workerPools;
    GovernorConfig governor;
    LoggingConfig logging;
    ServerConfig server;
    std::string env = "prod";
    bool isProd() const {
        std::string e = env;
        std::transform(e.begin(), e.end(), e.begin(),
                       [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
        const auto b = e.find_first_not_of(" \t\r\n");
        if (b == std::string::npos) return true;
        const auto l = e.find_last_not_of(" \t\r\n");
        e = e.substr(b, l - b + 1);
        return e != "dev" && e != "staging";
    }
    int pbkdf2Iterations = 600000;
    std::string baseUrl;
    std::string emailFrom;
    std::string resetFromEmail;
    std::string resendApiKey;
    std::string resendFromEmail;
};
class Config {
public:
    static Config& instance() {
        static Config cfg;
        return cfg;
    }
    const AppConfig& get() const { return config_; }
    void loadFromEnv();
    void validate() const;
private:
    Config() = default;
    AppConfig config_;
    static std::string getEnv(const std::string& key, const std::string& defaultValue = "");
    static int getEnvInt(const std::string& key, int defaultValue);
    static long long getEnvLong(const std::string& key, long long defaultValue);
    static bool getEnvBool(const std::string& key, bool defaultValue);
    static size_t getEnvSize(const std::string& key, size_t defaultValue);
};
} // namespace utils