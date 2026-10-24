#include "Config.h"
#include <cstdlib>
#include <algorithm>
#include <cctype>
#include <sstream>
#include <charconv>
#include <system_error>
#include <string_view>
namespace utils {
std::string Config::getEnv(const std::string& key, const std::string& defaultValue) {
    const char* val = std::getenv(key.c_str());
    if (!val || *val == '\0') return defaultValue;
    std::string s(val);
    if (s.find_first_not_of(" \t\r\n") == std::string::npos) return defaultValue;
    return s;
}
namespace {
template <typename T>
T parseEnvInteger(const char* value, T defaultValue) {
    if (value == nullptr || *value == '\0') return defaultValue;
    const std::string_view input(value);
    T parsed{};
    const auto result = std::from_chars(input.data(), input.data() + input.size(), parsed, 10);
    // Require the complete value to be decimal digits (or a leading minus for signed types); reject whitespace, trailing junk, a leading plus, and overflow.
    if (result.ec != std::errc{} || result.ptr != input.data() + input.size()) return defaultValue;
    return parsed;
}
}
int Config::getEnvInt(const std::string& key, int defaultValue) {
    return parseEnvInteger<int>(std::getenv(key.c_str()), defaultValue);
}
long long Config::getEnvLong(const std::string& key, long long defaultValue) {
    return parseEnvInteger<long long>(std::getenv(key.c_str()), defaultValue);
}
bool Config::getEnvBool(const std::string& key, bool defaultValue) {
    const char* val = std::getenv(key.c_str());
    if (!val) return defaultValue;
    std::string s(val);
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char ch) {
        return static_cast<char>(std::tolower(ch));
    });
    if (s == "1" || s == "true" || s == "yes" || s == "on") return true;
    if (s == "0" || s == "false" || s == "no" || s == "off") return false;
    return defaultValue;
}
size_t Config::getEnvSize(const std::string& key, size_t defaultValue) {
    return parseEnvInteger<size_t>(std::getenv(key.c_str()), defaultValue);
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
    c.database.port = getEnvInt("POSTGRES_PORT", 5432);
    c.database.dbname = getEnv("POSTGRES_DB", "ghassanstore");
    c.database.user = getEnv("POSTGRES_USER", "ghassan");
    c.database.password = getEnv("POSTGRES_PASSWORD", "");
    c.database.sslmode = getEnv("POSTGRES_SSLMODE", "require");
    c.database.maxConnections = clampValue(getEnvInt("DB_CONNS", 10), 1, 32);
    c.database.isPooled = getEnvBool("DB_POOLED", false);
    c.redis.host = getEnv("REDIS_HOST", "redis");
    c.redis.port = getEnvInt("REDIS_PORT", 6379);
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
    c.neonRealtime.apiUrl = getEnv("NEON_REALTIME_API_URL", "");
    c.neonRealtime.secret = getEnv("NEON_REALTIME_SECRET", "");
    c.groq.assistantApiKey = getEnv("GROQ_ASSISTANT_API_KEY", "");
    c.groq.moderationApiKey = getEnv("GROQ_MODERATION_API_KEY", "");
    c.groq.chatModel = getEnv("GROQ_CHAT_MODEL", "qwen/qwen3.8-27b");
    c.groq.visionModel = getEnv("GROQ_VISION_MODEL", "qwen/qwen3.8-27b");
    c.groq.moderationModel = getEnv("GROQ_MODERATION_MODEL", "openai/gpt-oss-safeguard-20b");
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
    c.media.uploadMaxBytes = clampValue<long long>(getEnvLong("STORAGE_UPLOAD_MAX_BYTES", 64LL * 1024 * 1024), 1024, 1024LL * 1024 * 1024);
    c.media.uploadExpires = clampValue<int>(getEnvInt("STORAGE_UPLOAD_EXPIRES", 900), 60, 3600);
    c.media.dailyQuotaMb = clampValue<long long>(getEnvLong("UPLOAD_DAILY_QUOTA_MB", 512), 16, 10240);
    c.media.purgeRetainDays = clampValue<int>(getEnvInt("MEDIA_PURGE_RETAIN_DAYS", 7), 1, 3650);
    c.media.orphanGraceDays = clampValue<int>(getEnvInt("MEDIA_ORPHAN_GRACE_DAYS", 1), 1, 3650);
    c.workerPools.cpuThreads = clampValue<int>(getEnvInt("CPU_THREADS", 2), 1, 32);
    c.workerPools.criticalThreads = clampValue<int>(getEnvInt("CRITICAL_THREADS", 3), 1, 32);
    c.workerPools.callThreads = clampValue<int>(getEnvInt("CALL_THREADS", 1), 1, 32);
    c.workerPools.adminThreads = clampValue<int>(getEnvInt("ADMIN_THREADS", 1), 1, 32);
    c.workerPools.healthThreads = clampValue<int>(getEnvInt("HEALTH_THREADS", 1), 1, 32);
    c.workerPools.readThreads = clampValue<int>(getEnvInt("READ_THREADS", 4), 1, 32);
    c.workerPools.chatThreads = clampValue<int>(getEnvInt("CHAT_THREADS", 2), 1, 32);
    c.workerPools.notifThreads = clampValue<int>(getEnvInt("NOTIF_THREADS", 2), 1, 32);
    c.workerPools.mediaThreads = clampValue<int>(getEnvInt("MEDIA_THREADS", 1), 1, 32);
    c.workerPools.webhookThreads = clampValue<int>(getEnvInt("WEBHOOK_THREADS", 1), 1, 32);
    c.workerPools.moderationThreads = clampValue<int>(getEnvInt("MODERATION_THREADS", 2), 1, 32);
    c.workerPools.aiThreads = clampValue<int>(getEnvInt("AI_THREADS", 2), 1, 32);
    c.workerPools.authThreads = clampValue<int>(getEnvInt("AUTH_THREADS", 2), 1, 32);
    c.workerPools.analyticsThreads = clampValue<int>(getEnvInt("ANALYTICS_THREADS", 1), 1, 32);
    c.workerPools.metricsThreads = clampValue<int>(getEnvInt("METRICS_THREADS", 1), 1, 32);
    c.workerPools.cpuQueueCapacity = clampValue<size_t>(getEnvSize("CPU_QUEUE_CAPACITY", 128), 1, 16384);
    c.workerPools.criticalQueueCapacity = clampValue<size_t>(getEnvSize("CRITICAL_QUEUE_CAPACITY", 128), 1, 16384);
    c.workerPools.callQueueCapacity = clampValue<size_t>(getEnvSize("CALL_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.adminQueueCapacity = clampValue<size_t>(getEnvSize("ADMIN_QUEUE_CAPACITY", 16), 1, 4096);
    c.workerPools.healthQueueCapacity = clampValue<size_t>(getEnvSize("HEALTH_QUEUE_CAPACITY", 8), 1, 2048);
    c.workerPools.readQueueCapacity = clampValue<size_t>(getEnvSize("READ_QUEUE_CAPACITY", 128), 1, 32768);
    c.workerPools.chatQueueCapacity = clampValue<size_t>(getEnvSize("CHAT_QUEUE_CAPACITY", 128), 1, 16384);
    c.workerPools.notifQueueCapacity = clampValue<size_t>(getEnvSize("NOTIF_QUEUE_CAPACITY", 128), 1, 32768);
    c.workerPools.mediaQueueCapacity = clampValue<size_t>(getEnvSize("MEDIA_QUEUE_CAPACITY", 16), 1, 8192);
    c.workerPools.webhookQueueCapacity = clampValue<size_t>(getEnvSize("WEBHOOK_QUEUE_CAPACITY", 64), 1, 8192);
    c.workerPools.moderationQueueCapacity = clampValue<size_t>(getEnvSize("MODERATION_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.aiQueueCapacity = clampValue<size_t>(getEnvSize("AI_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.authQueueCapacity = clampValue<size_t>(getEnvSize("AUTH_QUEUE_CAPACITY", 32), 1, 8192);
    c.workerPools.analyticsQueueCapacity = clampValue<size_t>(getEnvSize("ANALYTICS_QUEUE_CAPACITY", 64), 1, 16384);
    c.workerPools.metricsQueueCapacity = clampValue<size_t>(getEnvSize("METRICS_QUEUE_CAPACITY", 64), 1, 8192);
    c.governor.lightLimit = clampValue<int>(getEnvInt("GOVERNOR_LIGHT_LIMIT", 2048), 1, 100000);
    c.governor.normalLimit = clampValue<int>(getEnvInt("GOVERNOR_NORMAL_LIMIT", 128), 1, 10000);
    c.governor.heavyLimit = clampValue<int>(getEnvInt("GOVERNOR_HEAVY_LIMIT", 12), 1, 1000);
    c.governor.bulkLimit = clampValue<int>(getEnvInt("GOVERNOR_BULK_LIMIT", 2), 1, 100);
    c.logging.level = getEnv("LOG_LEVEL", "INFO");
    c.logging.floodGuard = getEnvBool("LOG_FLOOD_GUARD", true);
    c.logging.floodWindowSec = clampValue<int>(getEnvInt("LOG_FLOOD_WINDOW_SEC", 5), 1, 3600);
    c.server.drogonThreads = clampValue<int>(getEnvInt("DROGON_THREADS", 2), 1, 32);
    c.server.maxBodySize = clampValue<int>(getEnvInt("MAX_BODY_SIZE", 16 * 1024 * 1024), 1024, 100 * 1024 * 1024);
    c.server.maxMemoryBodySize = clampValue<int>(getEnvInt("MAX_MEMORY_BODY_SIZE", 1 * 1024 * 1024), 1024, 10 * 1024 * 1024);
    c.server.wsMaxConnections = clampValue<int>(getEnvInt("WS_MAX_CONNECTIONS", 8000), 100, 200000);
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
    if (c.database.host.empty() || c.database.dbname.empty() || c.database.user.empty()) {
        throw std::runtime_error("Database configuration incomplete");
    }
    if (c.database.password.empty() && c.isProd()) {
        throw std::runtime_error("Database password required in production");
    }
    if (c.redis.password.empty() && c.isProd()) {
        throw std::runtime_error("Redis password required in production");
    }
    if (c.fcm.projectId.empty() && c.isProd()) {
        throw std::runtime_error("FCM_PROJECT_ID required in production");
    }
    if (c.groq.moderationApiKey.empty() && c.isProd()) {
        throw std::runtime_error("GROQ_MODERATION_API_KEY required in production");
    }
    if (c.paypal.clientId.empty() || c.paypal.secret.empty()) {
        throw std::runtime_error("PayPal credentials incomplete");
    }
    if (c.workerPools.cpuThreads < 1 || c.workerPools.cpuThreads > 32) {
        throw std::runtime_error("CPU_THREADS out of range");
    }
    if (c.server.maxBodySize < 1024) {
        throw std::runtime_error("MAX_BODY_SIZE too small");
    }
}
} // namespace utils