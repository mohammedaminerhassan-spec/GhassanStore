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
// the variable but never echoes the value. This fails closed: a Groq key pasted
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
    int maxConnections = 10;
    bool isPooled = false;
    std::string toConnectionString() const {
        std::string conn = "host=" + host + " port=" + std::to_string(port) +
                           " dbname=" + escapeConnArg(dbname) + " user=" + escapeConnArg(user) +
                           " password=" + escapeConnArg(password);
        if (!sslmode.empty()) conn += " sslmode=" + sslmode;
        if (isPooled) {
            conn += " connect_timeout=30 keepalives=1 keepalives_idle=30";
        } else {
            conn += " connect_timeout=10 options='-c statement_timeout=30000 -c idle_in_transaction_session_timeout=30000'";
        }
        return conn;
    }
};
struct RedisConfig {
    std::string host = "127.0.0.1";
    int port = 6379;
    std::string username;
    std::string password;
    int poolSize = 16;
    std::string toConnectionString() const {
        std::string url = "redis://";
        if (!username.empty() && !password.empty()) {
            url += username + ":" + password + "@";
        } else if (!password.empty()) {
            url += ":" + password + "@";
        }
        url += host + ":" + std::to_string(port);
        return url;
    }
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
struct NeonRealtimeConfig {
    std::string apiUrl;
    std::string secret;
};
struct GroqConfig {
    std::string assistantApiKey;
    std::string moderationApiKey;
    std::string chatModel = "qwen/qwen3.8-27b";
    std::string visionModel = "qwen/qwen3.8-27b";
    std::string moderationModel = "openai/gpt-oss-safeguard-20b";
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
    bool floodGuard = true;
    int floodWindowSec = 5;
};
struct ServerConfig {
    int drogonThreads = 2;
    int maxBodySize = 16 * 1024 * 1024;
    int maxMemoryBodySize = 1 * 1024 * 1024;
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
    NeonRealtimeConfig neonRealtime;
    GroqConfig groq;
    PayPalConfig paypal;
    MediaConfig media;
    WorkerPoolConfig workerPools;
    GovernorConfig governor;
    LoggingConfig logging;
    ServerConfig server;
    std::string env = "prod";
    bool isProd() const { return env != "dev" && env != "staging"; }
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
    AppConfig& getMutable() { return config_; }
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