#include "Config.h"
#include <cstdlib>
#include <algorithm>
#include <cctype>
namespace utils {
std::string Config::getEnv(const std::string& key, const std::string& defaultValue) {
    const char* val = std::getenv(key.c_str());
    if (!val || *val == '\0') return defaultValue;
    std::string s(val);
    const auto b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return defaultValue;
    const auto l = s.find_last_not_of(" \t\r\n");
    return s.substr(b, l - b + 1);
}
void Config::loadFromEnv() {
    auto& c = config_;
    // Only the fields consumed via get() live here (see Config.h). All other
    // settings are read at their point of use via strictEnvInt/getenv.
    c.database.maxConnections = static_cast<int>(strictEnvInt("DB_CONNS", 16, 1, 32));
    c.jwt.issuer = getEnv("JWT_ISSUER", "ghassanstore");
    c.jwt.audience = getEnv("JWT_AUDIENCE", "ghassanstore-api");
    c.server.drogonThreads = static_cast<int>(strictEnvInt("DROGON_THREADS", 2, 1, 8));
}
void Config::validate() const {
    // Fatal startup checks read the environment directly (the secret and
    // passwords are intentionally not stored in AppConfig anymore).
    const char* envRaw = std::getenv("ENV");
    std::string env = envRaw ? envRaw : "prod";
    std::transform(env.begin(), env.end(), env.begin(),
                   [](unsigned char ch) { return static_cast<char>(std::tolower(ch)); });
    const bool isProd = !(env == "dev" || env == "staging");
    const char* secretRaw = std::getenv("JWT_SECRET");
    const std::string secret = secretRaw ? secretRaw : "";
    if (secret.empty() || secret.size() < 32) {
        throw std::runtime_error("JWT_SECRET must be at least 32 characters");
    }
    if (isProd) {
        const bool hexOnly = secret.size() >= 64 &&
            std::all_of(secret.begin(), secret.end(),
                        [](unsigned char ch) { return std::isxdigit(ch) != 0; });
        if (!hexOnly) {
            throw std::runtime_error("JWT_SECRET must be 64 hex chars in production");
        }
        const char* pwRaw = std::getenv("POSTGRES_PASSWORD");
        const std::string pw = pwRaw ? pwRaw : "";
        if (pw.empty()) {
            const char* dbUrl = std::getenv("DATABASE_URL");
            const std::string dbUrlStr = dbUrl ? dbUrl : "";
            if (dbUrlStr.rfind("postgres://", 0) != 0 && dbUrlStr.rfind("postgresql://", 0) != 0) {
                throw std::runtime_error("Database password required in production");
            }
        }
        const char* redisPwRaw = std::getenv("REDIS_PASSWORD");
        const std::string redisPw = redisPwRaw ? redisPwRaw : "";
        if (redisPw.empty() && !strictEnvBool("REDIS_ALLOW_NO_PASSWORD")) {
            throw std::runtime_error("Redis password required in production (or set REDIS_ALLOW_NO_PASSWORD=1)");
        }
    }
    if (config_.jwt.issuer.empty() || config_.jwt.audience.empty()) {
        throw std::runtime_error("JWT issuer/audience must not be empty");
    }
    // FCM / Gemini / PayPal are integrations, not core startup requirements:
    // main.cc already warns loudly when they are unconfigured and the
    // affected features degrade (push off, moderation fail-closed, payments
    // disabled). Throwing here would turn an optional integration into a
    // startup crash, so validate() stays fatal only for core config above.
}
} // namespace utils
