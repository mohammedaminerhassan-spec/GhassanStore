#include "Config.h"
#include <cstdlib>
#include <algorithm>
#include <cctype>
#include <charconv>
#include <sstream>
namespace utils {
namespace {
// Strict whole-string integer parsing (std::stoi accepts numeric prefixes
// like "12abc" -> 12, and std::stoull("-1") wraps to a huge value).
bool parseStrictInt64(const char* val, long long& out) {
    if (!val) return false;
    std::string s(val);
    const auto b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return false;
    const auto l = s.find_last_not_of(" \t\r\n");
    s = s.substr(b, l - b + 1);
    long long v = 0;
    const auto res = std::from_chars(s.data(), s.data() + s.size(), v);
    if (res.ec != std::errc() || res.ptr != s.data() + s.size()) return false;
    out = v;
    return true;
}
}  // namespace
std::string Config::getEnv(const std::string& key, const std::string& defaultValue) {
    const char* val = std::getenv(key.c_str());
    if (!val || *val == '\0') return defaultValue;
    std::string s(val);
    const auto b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return defaultValue;
    const auto l = s.find_last_not_of(" \t\r\n");
    return s.substr(b, l - b + 1);
}
int Config::getEnvInt(const std::string& key, int defaultValue) {
    long long v = 0;
    if (!parseStrictInt64(std::getenv(key.c_str()), v)) return defaultValue;
    if (v < -2147483648LL || v > 2147483647LL) return defaultValue;
    return static_cast<int>(v);
}
long long Config::getEnvLong(const std::string& key, long long defaultValue) {
    long long v = 0;
    return parseStrictInt64(std::getenv(key.c_str()), v) ? v : defaultValue;
}
bool Config::getEnvBool(const std::string& key, bool defaultValue) {
    const char* val = std::getenv(key.c_str());
    if (!val || !*val) return defaultValue;
    bool ignored = false;
    const bool v = strictEnvBool(key.c_str(), &ignored);
    return ignored ? defaultValue : v;
}
size_t Config::getEnvSize(const std::string& key, size_t defaultValue) {
    const char* val = std::getenv(key.c_str());
    if (!val) return defaultValue;
    std::string s(val);
    const auto b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return defaultValue;
    const auto l = s.find_last_not_of(" \t\r\n");
    s = s.substr(b, l - b + 1);
    unsigned long long v = 0;
    const auto res = std::from_chars(s.data(), s.data() + s.size(), v);
    if (res.ec != std::errc() || res.ptr != s.data() + s.size()) return defaultValue;
    return static_cast<size_t>(v);
}
template<typename T>
static T clampValue(T value, T min, T max) {
    return std::max(min, std::min(value, max));
}
void Config::loadFromEnv() {
    auto& c = config_;
    c.env = getEnv("ENV", "prod");
    c.pbkdf2Iterations = clampValue(getEnvInt("PBKDF2_ITERATIONS", 600000), 100000, 2000000);
    c.baseUrl = getEnv("BASE_URL", "");
    c.emailFrom = getEnv("RESEND_FROM_EMAIL", "");
    c.resetFromEmail = getEnv("RESET_FROM_EMAIL", "");
    c.resendApiKey = getEnv("RESEND_API_KEY", "");
    c.resendFromEmail = getEnv("RESEND_FROM_EMAIL", "");
    c.database.host = getEnv("POSTGRES_HOST", getEnv("DB_HOST", "db"));
    c.database.port = clampValue(getEnvInt("POSTGRES_PORT", 5432), 1, 65535);
    c.database.dbname = getEnv("POSTGRES_DB", "ghassanstore");
    c.database.user = getEnv("POSTGRES_USER", "ghassan");
    c.database.password = getEnv("POSTGRES_PASSWORD", "");
    c.database.sslmode = getEnv("POSTGRES_SSLMODE", "require");
    c.database.maxConnections = clampValue(getEnvInt("DB_CONNS", 16), 1, 32);
    c.redis.host = getEnv("REDIS_HOST", "redis");
    c.redis.port = clampValue(getEnvInt("REDIS_PORT", 6379), 1, 65535);
    c.redis.username = getEnv("REDIS_USERNAME", "");
    c.redis.password = getEnv("REDIS_PASSWORD", "");
    c.redis.poolSize = clampValue(getEnvInt("REDIS_POOL_SIZE", 16), 4, 32);
    c.jwt.secret = getEnv("JWT_SECRET", "");
    c.jwt.issuer = getEnv("JWT_ISSUER", "ghassanstore");
    c.jwt.audience = getEnv("JWT_AUDIENCE", "ghassanstore-api");
    c.jwt.accessTokenTtlMinutes = clampValue(getEnvInt("JWT_ACCESS_TTL_MIN", 15), 1, 1440);
    c.jwt.refreshTokenTtlDays = clampValue(getEnvInt("JWT_REFRESH_TTL_DAYS", 7), 1, 365);
    c.fcm.projectId = getEnv("FCM_PROJECT_ID", "");
    c.fcm.serviceAccountJson = getEnv("FCM_SERVICE_ACCOUNT_JSON", "");
    c.agora.appId = getEnv("AGORA_APP_ID", "");
    c.agora.appCertificate = getEnv("AGORA_APP_CERTIFICATE", "");
    c.paypal.clientId = getEnv("PAYPAL_CLIENT_ID", "");
    c.paypal.secret = getEnv("PAYPAL_SECRET", "");
    c.paypal.mode = getEnv("PAYPAL_MODE", "sandbox");
    c.paypal.webhookId = getEnv("PAYPAL_WEBHOOK_ID", "");
    c.paypal.baseUrl = getEnv("PAYPAL_BASE_URL", c.paypal.mode == "live" ? "https://api-m.paypal.com" : "https://api-m.sandbox.paypal.com");
    c.paypal.currency = getEnv("PAYPAL_CURRENCY", "USD");
    c.paypal.monthlyAmount = getEnv("PAYPAL_MONTHLY_AMOUNT", "49.00");
    c.paypal.yearlyAmount = getEnv("PAYPAL_YEARLY_AMOUNT", "499.00");
    c.media.storageMode = getEnv("STORAGE_MODE", "local");
    c.media.cdnBaseUrl = getEnv("CDN_BASE_URL", "");
    c.media.uploadEndpoint = getEnv("STORAGE_UPLOAD_ENDPOINT", "");
    c.media.uploadBucket = getEnv("STORAGE_UPLOAD_BUCKET", "");
    c.media.uploadRegion = getEnv("STORAGE_UPLOAD_REGION", "auto");
    c.media.uploadAccessKeyId = getEnv("STORAGE_UPLOAD_ACCESS_KEY_ID", "");
    c.media.uploadSecretAccessKey = getEnv("STORAGE_UPLOAD_SECRET_ACCESS_KEY", "");
    c.media.uploadPublicBase = getEnv("STORAGE_UPLOAD_PUBLIC_BASE", "");
    c.media.uploadMaxBytes = clampValue<long long>(getEnvLong("STORAGE_UPLOAD_MAX_BYTES", 64LL * 1024 * 1024), 1024, 64LL * 1024 * 1024);
    c.media.uploadExpires = clampValue<int>(getEnvInt("STORAGE_UPLOAD_EXPIRES", 900), 60, 3600);
    c.media.dailyQuotaMb = clampValue<long long>(getEnvLong("UPLOAD_DAILY_QUOTA_MB", 512), 16, 10240);
    c.media.purgeRetainDays = clampValue<int>(getEnvInt("MEDIA_PURGE_RETAIN_DAYS", 7), 1, 3650);
    c.media.orphanGraceDays = clampValue<int>(getEnvInt("MEDIA_ORPHAN_GRACE_DAYS", 1), 1, 3650);
    // Per-pool thread caps are tied to a 2-OCPU target: 32 threads in one
    // pool would oversubscribe the box many times over (WorkerPools also
    // trims by an aggregate budget at runtime).
    c.workerPools.cpuThreads = clampValue<int>(getEnvInt("CPU_THREADS", 2), 1, 8);
    c.workerPools.criticalThreads = clampValue<int>(getEnvInt("CRITICAL_THREADS", 3), 1, 8);
    c.workerPools.callThreads = clampValue<int>(getEnvInt("CALL_THREADS", 1), 1, 8);
    c.workerPools.adminThreads = clampValue<int>(getEnvInt("ADMIN_THREADS", 1), 1, 8);
    c.workerPools.healthThreads = clampValue<int>(getEnvInt("HEALTH_THREADS", 1), 1, 8);
    c.workerPools.readThreads = clampValue<int>(getEnvInt("READ_THREADS", 4), 1, 8);
    c.workerPools.chatThreads = clampValue<int>(getEnvInt("CHAT_THREADS", 2), 1, 8);
    c.workerPools.notifThreads = clampValue<int>(getEnvInt("NOTIF_THREADS", 2), 1, 8);
    c.workerPools.mediaThreads = clampValue<int>(getEnvInt("MEDIA_THREADS", 1), 1, 8);
    c.workerPools.webhookThreads = clampValue<int>(getEnvInt("WEBHOOK_THREADS", 1), 1, 8);
    c.workerPools.moderationThreads = clampValue<int>(getEnvInt("MODERATION_THREADS", 2), 1, 8);
    c.workerPools.aiThreads = clampValue<int>(getEnvInt("AI_THREADS", 2), 1, 8);
    c.workerPools.authThreads = clampValue<int>(getEnvInt("AUTH_THREADS", 2), 1, 8);
    c.workerPools.analyticsThreads = clampValue<int>(getEnvInt("ANALYTICS_THREADS", 1), 1, 8);
    c.workerPools.metricsThreads = clampValue<int>(getEnvInt("METRICS_THREADS", 1), 1, 8);
    c.workerPools.cpuQueueCapacity = clampValue<size_t>(getEnvSize("CPU_QUEUE_CAPACITY", 128), 1, 16384);
    c.workerPools.criticalQueueCapacity = clampValue<size_t>(getEnvSize("CRITICAL_QUEUE_CAPACITY", 128), 1, 16384);
    c.workerPools.callQueueCapacity = clampValue<size_t>(getEnvSize("CALL_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.adminQueueCapacity = clampValue<size_t>(getEnvSize("ADMIN_QUEUE_CAPACITY", 16), 1, 4096);
    c.workerPools.healthQueueCapacity = clampValue<size_t>(getEnvSize("HEALTH_QUEUE_CAPACITY", 8), 1, 2048);
    c.workerPools.readQueueCapacity = clampValue<size_t>(getEnvSize("READ_QUEUE_CAPACITY", 128), 1, 4096);
    c.workerPools.chatQueueCapacity = clampValue<size_t>(getEnvSize("CHAT_QUEUE_CAPACITY", 128), 1, 8192);
    c.workerPools.notifQueueCapacity = clampValue<size_t>(getEnvSize("NOTIF_QUEUE_CAPACITY", 128), 1, 4096);
    c.workerPools.mediaQueueCapacity = clampValue<size_t>(getEnvSize("MEDIA_QUEUE_CAPACITY", 16), 1, 8192);
    c.workerPools.webhookQueueCapacity = clampValue<size_t>(getEnvSize("WEBHOOK_QUEUE_CAPACITY", 64), 1, 8192);
    c.workerPools.moderationQueueCapacity = clampValue<size_t>(getEnvSize("MODERATION_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.aiQueueCapacity = clampValue<size_t>(getEnvSize("AI_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.authQueueCapacity = clampValue<size_t>(getEnvSize("AUTH_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.analyticsQueueCapacity = clampValue<size_t>(getEnvSize("ANALYTICS_QUEUE_CAPACITY", 64), 1, 4096);
    c.workerPools.metricsQueueCapacity = clampValue<size_t>(getEnvSize("METRICS_QUEUE_CAPACITY", 64), 1, 8192);
    c.governor.lightLimit = clampValue<int>(getEnvInt("GOVERNOR_LIGHT_LIMIT", 2048), 1, 100000);
    c.governor.normalLimit = clampValue<int>(getEnvInt("GOVERNOR_NORMAL_LIMIT", 128), 1, 10000);
    c.governor.heavyLimit = clampValue<int>(getEnvInt("GOVERNOR_HEAVY_LIMIT", 12), 1, 1000);
    c.governor.bulkLimit = clampValue<int>(getEnvInt("GOVERNOR_BULK_LIMIT", 2), 1, 100);
    c.logging.level = getEnv("LOG_LEVEL", "INFO");
    c.server.drogonThreads = clampValue<int>(getEnvInt("DROGON_THREADS", 2), 1, 8);
    c.server.wsMaxConnections = clampValue<int>(getEnvInt("WS_MAX_CONNECTIONS", 8000), 100, 50000);
    c.server.wsMultiInstance = getEnvBool("WS_MULTI_INSTANCE", false);
    c.server.shutdownDrainSeconds = clampValue<int>(getEnvInt("SHUTDOWN_DRAIN_SECONDS", 5), 1, 120);
}
void Config::validate() const {
    const auto& c = config_;
    if (c.jwt.secret.empty() || c.jwt.secret.size() < 32) {
        throw std::runtime_error("JWT_SECRET must be at least 32 characters");
    }
    if (c.isProd() && c.jwt.secret.size() < 64) {
        throw std::runtime_error("JWT_SECRET must be 64 hex chars in production");
    }
    if (c.isProd()) {
        const bool hexOnly = std::all_of(c.jwt.secret.begin(), c.jwt.secret.end(),
                                         [](unsigned char ch) { return std::isxdigit(ch) != 0; });
        if (!hexOnly) {
            throw std::runtime_error("JWT_SECRET must be 64 hex chars in production");
        }
    }
    if (c.database.host.empty() || c.database.dbname.empty() || c.database.user.empty()) {
        throw std::runtime_error("Database configuration incomplete");
    }
    if (c.database.password.empty() && c.isProd()) {
        // DATABASE_URL carries its own credentials (e.g. Neon pooled URLs):
        // the split POSTGRES_PASSWORD field is only required without it.
        const char* dbUrl = std::getenv("DATABASE_URL");
        const std::string dbUrlStr = dbUrl ? dbUrl : "";
        if (dbUrlStr.rfind("postgres://", 0) != 0 && dbUrlStr.rfind("postgresql://", 0) != 0) {
            throw std::runtime_error("Database password required in production");
        }
    }
    if (c.redis.password.empty() && c.isProd() && !strictEnvBool("REDIS_ALLOW_NO_PASSWORD")) {
        throw std::runtime_error("Redis password required in production (or set REDIS_ALLOW_NO_PASSWORD=1)");
    }
    // FCM / Gemini / PayPal are integrations, not core startup requirements:
    // main.cc already warns loudly when they are unconfigured and the
    // affected features degrade (push off, moderation fail-closed, payments
    // disabled). Throwing here would turn an optional integration into a
    // startup crash, so validate() stays fatal only for core config above.
    if (c.workerPools.cpuThreads < 1 || c.workerPools.cpuThreads > 32) {
        throw std::runtime_error("CPU_THREADS out of range");
    }
}
} // namespace utils